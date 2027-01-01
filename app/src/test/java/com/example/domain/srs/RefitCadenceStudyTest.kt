package com.example.domain.srs

import com.example.data.repository.MedReviewRepository
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.sqrt

/**
 * The adoption gate under REPEATED looks, with the real optimizer (GitHub issue 48).
 *
 * [Fsrs6OptimizerGateTest] judges single fits. The app asks again after every 20% more evidence or 30 days
 * ([MedReviewRepository.refitPersonalModel]), so what matters to a learner is whether ANY of two years of looks changes
 * their model wrongly, and what that costs them. Here a learner is simulated day by day: topics are added, the day's due
 * reviews are done up to the limit on the intervals the app would give (the weights in use, the calibration scale, the
 * first-study cap, the fuzz), recall is drawn from a TRUE memory, and the real [Fsrs6Optimizer.fitAndValidate] runs
 * whenever the app would run it. Every attempt counts, refused ones too. Each learner is run twice on the same random
 * draws, with and without the personal model, so its effect on what they know is paired. One simplification: the
 * calibration scale is refreshed once a week here, and at every session in the app.
 *
 * A short version runs with the other tests. The study itself (docs/SENSITIVITY.md, "Repeated refits with the real
 * optimizer") takes minutes: set the environment variable YADORA_STUDY to a world's name, or to "all".
 */
class RefitCadenceStudyTest {

    /** What a simulated learner's memory really does, and how they rate it. */
    private class World(
        val name: String,
        val truth: DoubleArray = Fsrs6Parameters.DEFAULT_WEIGHTS,
        /** Log-sd of a persistent multiplier on each topic's true stability: 0 = every topic forgets like the average. */
        val topicSpread: Double = 0.0,
        /** The share of forgotten reviews the learner reports as Hard. */
        val lapsesCalledHard: Double = 0.0,
    )

    private class Topic(val id: Int, val multiplier: Double, var truth: MemoryState, var app: MemoryState, var defaults: MemoryState, day: Int) {
        val grades = ArrayList<Int>()
        val gaps = ArrayList<Double>()
        val days = ArrayList<Int>()
        val order = ArrayList<Long>()
        var last = day
        var due = day
        var interval = 0.0
    }

    /** One adoption and what the set did afterwards, judged by the TRUE recall probabilities, not by the ratings. */
    private class Adoption(val day: Int, val lengthening: Double) {
        var reviews = 0
        var gain = 0.0 // sum over later reviews of expected log loss, the defaults' minus the set's
    }

    private class Result(
        val attempts: Int,
        val adoptions: List<Adoption>,
        /** Attempts that predicted the ratings better and were still refused (never lengthen, or the grade order). */
        val refusedThoughBetter: Int,
        val retired: Int,
        val reviews: Int,
        val recall: Double,
        val weakestTenth: Double,
    )

    private fun grade(v: Int) = GRADES[v - 1]

    /**
     * The same draw for the same learner, topic and review in both arms of a pair. Mixed (SplitMix64), not
     * `Random(seed).nextDouble()`: the first numbers of neighbouring seeds of Kotlin's generator are related (after one
     * lapse the next draw was a lapse 1 to 4% of the time instead of 10%), which made a learner no model describes, and
     * the gate then changed the model of 6 "default" learners in 10.
     */
    private fun draw(seed: Int, topic: Int, n: Int, k: Int): Double =
        (mix(mix(mix(mix(seed.toLong()) + topic) + n) + k) ushr 11) * (1.0 / (1L shl 53))

    private fun mix(v: Long): Long {
        var z = v + -0x61c8864680b583ebL
        z = (z xor (z ushr 30)) * -0x40a7b892e31b1a47L
        z = (z xor (z ushr 27)) * -0x6b2fb644ecceee15L
        return z xor (z ushr 31)
    }

    private fun trueStep(s: MemoryState, r: Double, g: Grade, p: Fsrs6Parameters) = MemoryState(
        (if (g == Grade.Again) Fsrs6.postLapseStability(s, r, p) else Fsrs6.recallStability(s, r, g, p)).coerceAtLeast(Fsrs6.S_MIN),
        Fsrs6.nextDifficulty(s.difficulty, g, p),
    )

    private fun expectedLoss(p: Double, predicted: Double) = -p * ln(predicted) - (1 - p) * ln(1 - predicted)

    private fun live(world: World, seed: Int, days: Int, personal: Boolean): Result {
        val truthP = Fsrs6Parameters(weights = world.truth)
        val defaultP = Fsrs6Parameters()
        val rng = kotlin.random.Random(mix(seed * 7919L + 17)) // the library only: the same in both arms
        val topics = ArrayList<Topic>()
        var active: DoubleArray? = null
        var activeP = defaultP
        var scale = 1.0
        val evidencePredicted = ArrayList<Double>()
        val evidenceRecalled = ArrayList<Boolean>()
        val adoptions = ArrayList<Adoption>()
        var attempts = 0
        var refusedThoughBetter = 0
        var retired = 0
        var lastAttemptDay = -1
        var lastAttemptReviews = 0
        var eligible = 0
        var reviews = 0
        var savedId = 0L

        /** The app's interval (MedScheduler.review on FSRS-6): the relearn step, the scale, the bounds, the first-study cap, the fuzz. */
        fun schedule(t: Topic, day: Int, grade: Int) {
            val n = t.grades.size
            var interval = if (grade == 1) 1.0 else {
                val memory = (Fsrs6.intervalDays(t.app.stability, RETENTION, activeP) * scale).coerceIn(MedScheduler.MIN_INTERVAL_DAYS, MedScheduler.MAX_INTERVAL_DAYS)
                if (n == 1) minOf(memory, MedScheduler.FIRST_STUDY_MAX_DAYS) else memory
            }
            if (interval >= 3.0) interval = maxOf(3.0, interval * (0.95 + 0.1 * draw(seed, t.id, n, 5)))
            t.interval = interval
            t.last = day
            t.due = day + maxOf(1, floor(interval).toInt())
        }

        fun log(t: Topic, day: Int, gap: Double, reported: Int) {
            t.grades += reported
            t.gaps += gap
            t.days += day
            t.order += ++savedId
        }

        for (day in 0 until days) {
            if (day % 7 == 0) scale = RecallCalibration.scale(
                evidencePredicted.takeLast(RecallCalibration.WINDOW).toDoubleArray(),
                evidenceRecalled.takeLast(RecallCalibration.WINDOW).toBooleanArray(),
                activeP,
            )
            // New topics six days a week, rated on the day.
            if (day % 7 != 6) repeat(NEW_PER_DAY) {
                val u = rng.nextDouble()
                val first = if (u < 0.25) 4 else if (u < 0.8) 3 else 2
                val multiplier = if (world.topicSpread == 0.0) 1.0 else exp(world.topicSpread * gaussian(rng))
                val t = Topic(
                    topics.size, multiplier, Fsrs6.initialState(grade(first), truthP),
                    Fsrs6.initialState(grade(first), activeP), Fsrs6.initialState(grade(first), defaultP), day,
                )
                topics += t
                log(t, day, 0.0, first)
                schedule(t, day, first)
            }
            val due = topics.filter { it.due <= day && it.last < day }.sortedBy { it.due }.take(LIMIT)
            for (t in due) {
                val gap = (day - t.last).toDouble()
                val n = t.grades.size
                val p = Fsrs6.retrievability(gap, t.truth.stability * t.multiplier, truthP)
                val honest = if (draw(seed, t.id, n, 0) >= p) 1
                    else draw(seed, t.id, n, 1).let { if (it < 0.2) 2 else if (it < 0.9) 3 else 4 }
                val reported = if (honest == 1 && draw(seed, t.id, n, 2) < world.lapsesCalledHard) 2 else honest
                val predicted = Fsrs6.retrievability(gap, t.app.stability, activeP)
                val byDefaults = Fsrs6.retrievability(gap, t.defaults.stability, defaultP)
                if (active != null) adoptions.last().let {
                    it.reviews++
                    it.gain += expectedLoss(p, byDefaults) - expectedLoss(p, predicted)
                }
                if (RecallCalibration.isEvidence(gap, t.interval)) {
                    evidencePredicted += predicted
                    evidenceRecalled += reported > 1
                }
                t.truth = trueStep(t.truth, p, grade(honest), truthP)
                t.app = Fsrs6.nextState(t.app, gap, grade(reported), activeP)
                t.defaults = Fsrs6.nextState(t.defaults, gap, grade(reported), defaultP)
                log(t, day, gap, reported)
                schedule(t, day, reported)
                eligible++
                reviews++
            }

            // The app's own routine, once a day: enough evidence, and enough of it new.
            val dueForAFit = eligible >= Fsrs6Optimizer.MIN_REVIEWS_FOR_A_FIT &&
                (lastAttemptDay < 0 || eligible >= lastAttemptReviews * MedReviewRepository.REFIT_EVIDENCE_GROWTH ||
                    (day - lastAttemptDay) * DAY >= MedReviewRepository.REFIT_MAX_AGE_MS)
            if (!personal || !dueForAFit) continue
            val histories = topics.map { t ->
                Fsrs6Optimizer.History(
                    t.grades.toIntArray(), t.gaps.toDoubleArray(), LongArray(t.days.size) { t.days[it] * DAY }, t.order.toLongArray(),
                )
            }
            fun use(weights: DoubleArray?) {
                active = weights
                activeP = weights?.let { Fsrs6Parameters(weights = it) } ?: defaultP
                evidencePredicted.clear()
                evidenceRecalled.clear()
                scale = 1.0
                for (t in topics) {
                    var s = Fsrs6.initialState(grade(t.grades[0]), activeP)
                    for (i in 1 until t.grades.size) s = Fsrs6.nextState(s, t.gaps[i], grade(t.grades[i]), activeP)
                    t.app = s
                }
            }
            val report = Fsrs6Optimizer.fitAndValidate(histories, active ?: Fsrs6Parameters.DEFAULT_WEIGHTS, retention = RETENTION)
            if (report.verdict == Fsrs6Optimizer.Verdict.NOT_ENOUGH_DATA) continue
            attempts++
            lastAttemptDay = day
            lastAttemptReviews = eligible
            // The set in use is held to the same rules at every look (ActiveModelSafetyTest).
            val unsafe = active?.let { !Fsrs6Optimizer.keepsGradeOrder(it) || Fsrs6Optimizer.lengthening(histories, it, RETENTION) > 1.0 } ?: false
            if (report.verdict == Fsrs6Optimizer.Verdict.ACCEPTED) {
                adoptions += Adoption(day, report.lengthening)
                use(report.weights)
            } else {
                if (report.zScore >= Fsrs6Optimizer.ACCEPT_Z) refusedThoughBetter++
                if (unsafe) {
                    retired++
                    use(null)
                }
            }
        }
        val known = topics.map { Fsrs6.retrievability((days - it.last).toDouble(), it.truth.stability * it.multiplier, truthP) }.sorted()
        return Result(
            attempts, adoptions, refusedThoughBetter, retired, reviews,
            recall = known.average(), weakestTenth = known.take((known.size / 10).coerceAtLeast(1)).average(),
        )
    }

    private fun gaussian(rng: kotlin.random.Random): Double =
        sqrt(-2.0 * ln(1.0 - rng.nextDouble())) * kotlin.math.cos(2.0 * Math.PI * rng.nextDouble())

    private fun study(world: World, learners: Int, days: Int, threads: Int): List<Pair<Result, Result>> {
        val pool = Executors.newFixedThreadPool(threads)
        try {
            return pool.invokeAll((1..learners).map { i ->
                Callable { live(world, 500 + i, days, personal = true) to live(world, 500 + i, days, personal = false) }
            }).map { it.get() }
        } finally {
            pool.shutdown()
        }
    }

    /** A 95% interval for a share of learners. */
    private fun wilson(hits: Int, n: Int): String {
        val z = 1.959963984540054
        val p = hits.toDouble() / n
        val d = 1 + z * z / n
        val mid = (p + z * z / (2 * n)) / d
        val half = z * sqrt(p * (1 - p) / n + z * z / (4.0 * n * n)) / d
        return f("%d of %d, %.1f%% [%.1f, %.1f]", hits, n, 100 * p, 100 * maxOf(0.0, mid - half), 100 * (mid + half))
    }

    private fun f(format: String, vararg args: Any?) = format.format(Locale.ROOT, *args)

    private fun meanAndInterval(xs: List<Double>): String {
        val mean = xs.average()
        val se = sqrt(xs.sumOf { (it - mean) * (it - mean) } / (xs.size - 1).coerceAtLeast(1) / xs.size)
        return f("%+.2f [%+.2f, %+.2f]", mean, mean - 1.96 * se, mean + 1.96 * se)
    }

    private fun report(world: World, runs: List<Pair<Result, Result>>, days: Int) {
        val n = runs.size
        val changed = runs.filter { it.first.adoptions.isNotEmpty() }
        val all = runs.flatMap { it.first.adoptions }.filter { it.reviews > 0 }
        println("REFIT ${world.name}: $n learners, $days days, ${runs.sumOf { it.first.attempts } / n.toDouble()} looks each, " +
            "${runs.sumOf { it.first.reviews } / n} reviews each")
        println("REFIT ${world.name}: changed model within a year ${wilson(runs.count { r -> r.first.adoptions.any { it.day < 365 } }, n)}; " +
            "by the end ${wilson(changed.size, n)}; first change on day (median) ${changed.map { it.first.adoptions.first().day }.sorted().let { if (it.isEmpty()) "-" else it[it.size / 2].toString() }}")
        println("REFIT ${world.name}: adoptions ${all.size}, of which worse than the defaults on true recall ${all.count { it.gain < 0 }}; " +
            f("mean gain %.5f nats a review; ", all.map { it.gain / it.reviews }.average()) +
            f("intervals x%.2f; ", exp(all.map { ln(it.lengthening) }.average())) +
            "refused though better ${runs.sumOf { it.first.refusedThoughBetter }} looks in ${runs.count { it.first.refusedThoughBetter > 0 }} learners; retired later ${runs.sumOf { it.first.retired }}")
        val of = changed.ifEmpty { runs }
        println("REFIT ${world.name}: with minus without the personal model (${if (changed.isEmpty()) "all learners" else "the ${of.size} who got one"}): " +
            "recall ${meanAndInterval(of.map { 100 * (it.first.recall - it.second.recall) })} points, " +
            "weakest tenth ${meanAndInterval(of.map { 100 * (it.first.weakestTenth - it.second.weakestTenth) })}, " +
            "reviews ${meanAndInterval(of.map { 100.0 * (it.first.reviews - it.second.reviews) / it.second.reviews })}%; " +
            f("without: recall %.1f%%, weakest tenth %.1f%%", 100 * of.map { it.second.recall }.average(), 100 * of.map { it.second.weakestTenth }.average()))
    }

    @Test
    fun `a year of repeated refits leaves a learner the defaults describe alone`() {
        val runs = study(World("defaults"), learners = 10, days = 365, threads = 2)
        report(World("defaults"), runs, 365)
        assertTrue("the app looks again and again", runs.all { it.first.attempts >= 5 })
        assertTrue("changed the model of ${runs.count { it.first.adoptions.isNotEmpty() }} of ${runs.size}", runs.count { it.first.adoptions.isNotEmpty() } <= 1)
    }

    @Test
    fun `the whole study`() {
        val asked = System.getenv("YADORA_STUDY").orEmpty()
        assumeTrue("set YADORA_STUDY to run it", asked.isNotEmpty())
        val learners = System.getenv("YADORA_STUDY_LEARNERS")?.toInt() ?: 200
        val threads = System.getenv("YADORA_STUDY_THREADS")?.toInt() ?: 4
        for (world in WORLDS) if (asked == "all" || asked == world.name) report(world, study(world, learners, 730, threads), 730)
    }

    private companion object {
        val GRADES = Grade.entries.sortedBy { it.value }
        const val DAY = 86_400_000L
        const val RETENTION = 0.9
        const val NEW_PER_DAY = 3
        const val LIMIT = 50

        fun weights(initial: Double, growth: Double, curve: Double) = Fsrs6Parameters.DEFAULT_WEIGHTS.copyOf().also {
            for (i in 0..3) it[i] *= initial
            it[8] = growth
            it[20] = curve
        }

        val WORLDS = listOf(
            World("defaults"),
            // Every topic has its own lasting speed (log-sd 0.5), the average learner's in the middle.
            World("uneven-topics", topicSpread = 0.5),
            // The defaults' memory, but three forgotten topics in ten are reported Hard.
            World("generous", lapsesCalledHard = 0.3),
            // First studies 40% weaker and slower growth; and the strong departure of Fsrs6OptimizerGateTest.
            World("moderate", truth = weights(0.6, 1.6, 0.1542)),
            World("strong", truth = weights(0.4, 1.3, 0.35)),
        )
    }
}
