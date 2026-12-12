package com.example.domain.srs

import com.example.domain.model.MemoryRating
import com.example.domain.model.StudyState
import com.example.domain.model.UnderstandingRating

/**
 * Yadora's scheduling layer on top of the memory models: [Fsrs6] is live, [Fsrs] (FSRS-5) is frozen
 * for replaying old history.
 *
 * Adapts FSRS (designed for Q/A flashcards) to Yadora's study-review model:
 *
 *  1. The FIRST event is "I just studied this topic". AddUnit seeds a neutral placeholder state via
 *     [firstStudy] and makes the topic due ON its study date. The first rating happens on the review
 *     screen (review #0): it seeds the real memory state from the rating and schedules the first
 *     check-in, capped by [FIRST_STUDY_MAX_DAYS].
 *  2. Every later [review] takes a memory rating (Forgot/Hard/Good/Easy) AND an understanding rating.
 *     - The memory model sees ONLY the memory rating: stability and difficulty never depend on
 *       understanding.
 *     - Understanding runs on a SECOND CLOCK ([remediationDays]): Partial or Confused sets a short
 *       repair deadline and the topic returns at whichever date is earlier. Each consecutive answer
 *       that leaves understanding unrepaired doubles that deadline, and a repair that would land on
 *       or after the memory date is dropped, so the clock can never loop a topic forever. Legacy
 *       FSRS-5 replay still applies the old ×0.9/×0.8 multiplier, because that is the schedule those
 *       users received.
 *  3. Important (high-yield) topics schedule for a higher retention target: see [effectiveRetention].
 *  4. The memory interval is multiplied by [calibrationScale], learned from the user's OWN recall
 *     outcomes ([RecallCalibration]): the default weights describe an average Anki user, and a
 *     learner who forgets faster than that gets shorter intervals without touching a setting.
 *
 * Preview, commit and replay all go through the SAME [review] call, so the interval is consistent.
 * The exam date never feeds this scheduler; it is decorative by design.
 */
object MedScheduler {

    /** Target recall probability for ordinary items. */
    const val BASE_RETENTION = 0.90

    /**
     * LEGACY: the fixed high-yield target from before retention became a user setting. Nothing schedules
     * with it any more; the live rule is [effectiveRetention] (the user's target + 0.03, capped at 0.97
     * and never below the normal target). Kept because older notes and exports refer to it. For scale:
     * under FSRS-6 a 0.93 target buys ~0.61x the interval that 0.90 buys for the same stability, and the
     * gap compounds, because earlier reviews happen at higher recall and grow stability less.
     */
    const val HIGH_YIELD_RETENTION = 0.93

    /**
     * The range [Fsrs] will accept. Outside it, `FsrsParameters` THROWS rather than degrading, so
     * every value reaching it must already be inside — see [safeRetention].
     */
    const val MIN_RETENTION = 0.70
    const val MAX_RETENTION = 0.99

    /** User-chosen desired retention (0.85..0.97), set from Settings at startup; defaults to BASE. */
    var userRetention: Double
        get() = configuration.retention
        set(value) = updateModel { it.with(retention = value) }

    /**
     * Last line of defence for the retention target. The Settings slider is bounded to 0.85..0.97,
     * but a RESTORED BACKUP writes `desired_retention` straight into [userRetention] with no UI in
     * the way, and `MedReviewApplication` re-reads it on every cold start. Before this clamp, one
     * hand-edited or corrupt backup made `FsrsParameters`' `require()` throw on every single review,
     * on every launch, permanently — with nothing on screen explaining why. A nonsensical setting
     * must degrade to a sane schedule, never brick the app's core loop.
     */
    private fun safeRetention(value: Double): Double =
        if (value.isFinite()) value.coerceIn(MIN_RETENTION, MAX_RETENTION) else BASE_RETENTION

    /**
     * Multiplier on every FSRS-6 memory interval, learned from this user's own recall outcomes.
     *
     * The default weights were fitted on millions of Anki flashcard reviews; a Yadora topic is a
     * bigger unit than a flashcard and a given learner may forget faster or slower than that
     * average. [RecallCalibration] estimates ONE number from the last few hundred real recall
     * reviews — the stability scale that makes the model's predicted recall rate match the rate
     * actually observed — shrinks it toward 1 while evidence is thin, and clamps it to 0.5..2.
     *
     * It scales the INTERVAL only, never the stored state: the memory model keeps its own
     * arithmetic, and the correction is equivalent to a per-user retention adjustment. Each review
     * log records the scale in force, so replay reproduces the interval a past review was given.
     * Refreshed from the logs right before anything schedules with it — the start of a review session,
     * the Important toggle's reschedule, a rating correction — and 1.0 until evidence exists.
     */
    var calibrationScale: Double
        get() = configuration.calibration
        internal set(value) = updateModel { it.with(calibration = value) }

    /**
     * An FSRS-6 weight set: the published defaults (id 0) or one fitted to THIS learner by
     * [Fsrs6Optimizer] and stored in `memory_parameter_sets`. Model identity is (model, set): a stored
     * stability is only meaningful together with the weights that produced it, exactly as it is only
     * meaningful with the model.
     */
    class ParameterSet(
        val id: Long,
        weights: DoubleArray,
        /**
         * When this set began scheduling (0 for the published defaults). Only reviews after it are prospective
         * evidence about the set: a rating correction replays older rows under the set a topic is on now and
         * stamps them with it, and those recomputed predictions were never made at review time (a fitted set
         * was even trained on their outcomes). The calibration and its Progress card read evidence from here on.
         */
        val activatedAt: Long = 0L,
    ) {
        private val vector = weights.copyOf()
        val weights: DoubleArray get() = vector.copyOf()
        internal fun sameAs(other: ParameterSet): Boolean =
            id == other.id && activatedAt == other.activatedAt && vector.contentEquals(other.vector)

        init {
            require(Fsrs6Optimizer.withinBounds(vector)) { "FSRS-6 parameter set $id is outside the reference bounds" }
        }
    }

    val DEFAULT_PARAMETER_SET = ParameterSet(0L, Fsrs6Parameters.DEFAULT_WEIGHTS)

    /** Immutable across a suspension. Arrays are copied in both directions, including retired sets.
     * The repository publishes the registry, active set and calibration in a single volatile write.
     * No lock is held over Room calls. A library replacement invalidates even an identical set id. */
    class MemoryModelSnapshot internal constructor(
        val active: ParameterSet,
        known: Map<Long, DoubleArray>,
        val retention: Double,
        val calibration: Double,
        val loaded: Boolean,
        internal val library: Any,
    ) {
        private val registry = known.mapValues { it.value.copyOf() }
        internal fun known() = registry.mapValues { it.value.copyOf() }
        fun weightsFor(id: Long): DoubleArray = when (id) {
            0L -> DEFAULT_PARAMETER_SET.weights
            active.id -> active.weights
            else -> registry[id]?.copyOf() ?: error("unknown FSRS-6 parameter set $id")
        }

        internal fun with(
            active: ParameterSet = this.active,
            known: Map<Long, DoubleArray> = registry,
            retention: Double = this.retention,
            calibration: Double = this.calibration,
            loaded: Boolean = this.loaded,
        ) = MemoryModelSnapshot(active, known, retention, calibration, loaded, library)
    }

    @Volatile
    private var configuration = MemoryModelSnapshot(DEFAULT_PARAMETER_SET, emptyMap(), BASE_RETENTION, 1.0, false, Any())

    fun snapshot(): MemoryModelSnapshot = configuration

    @Synchronized
    private fun updateModel(update: (MemoryModelSnapshot) -> MemoryModelSnapshot) {
        configuration = update(configuration)
    }

    internal fun publishMemoryModel(active: ParameterSet, known: Map<Long, DoubleArray>, scale: Double?) =
        updateModel { old ->
            old.with(active = active, known = known, loaded = true,
                calibration = scale ?: if (active.sameAs(old.active)) old.calibration else 1.0)
        }

    internal fun invalidateLibrary(retention: Double? = null) = updateModel { old ->
        MemoryModelSnapshot(DEFAULT_PARAMETER_SET, emptyMap(), retention ?: old.retention, 1.0, false, Any())
    }

    // Single-field setters remain for test fixtures. Production changes the registry through publishMemoryModel.
    var activeParameterSet: ParameterSet
        get() = configuration.active
        internal set(value) = updateModel { it.with(active = value) }
    var knownParameterSets: Map<Long, DoubleArray>
        get() = configuration.known()
        internal set(value) = updateModel { it.with(known = value) }
    var parameterSetsLoaded: Boolean
        get() = configuration.loaded
        internal set(value) = updateModel { it.with(loaded = value) }

    fun weightsFor(id: Long): DoubleArray = configuration.weightsFor(id)

    /** [weightsFor] for DRAWING only: an unknown set falls back to the defaults instead of failing a screen. */
    private fun weightsOrDefault(id: Long): DoubleArray =
        runCatching { weightsFor(id) }.getOrDefault(Fsrs6Parameters.DEFAULT_WEIGHTS)

    /** The schedule never asks for a review sooner than the next day. */
    const val MIN_INTERVAL_DAYS = 1.0

    /**
     * The one interval ceiling, in days. Both parameter classes default to it (pinned by
     * `IntervalCeilingTest`) and the fuzz clamps to it. A year is a PRODUCT choice, not FSRS's:
     * the reference lets intervals run to decades, but the flat FSRS-6 tail is extrapolated far
     * beyond the data it was fitted on, a topic is bigger than a flashcard, and a learner who wants
     * to stay exam-ready is better served by one calm yearly touch on mature material than by a
     * four-year gap the model cannot vouch for. Cost: at most one review per mature topic per year.
     */
    const val MAX_INTERVAL_DAYS = 365.0

    /**
     * Ceiling on how many lapses the Library's "weakest first" sort counts: lapseCount never decays, so
     * uncapped, one bad stretch years ago would outrank a topic that is weak right now. (The review queue
     * no longer counts lapses at all; see [priorityScore].)
     */
    const val MAX_SCORED_LAPSES = 5

    /**
     * After a lapse (Forgot) the item enters a short relearning step the next day, regardless of the
     * computed stability — the "relearn tomorrow" behaviour the product promises.
     */
    const val RELEARN_STEP_DAYS = 1.0

    /** A freshly studied topic's first reminder stays within this calm window. */
    const val FIRST_REVIEW_MIN_DAYS = 1.0
    const val FIRST_REVIEW_MAX_DAYS = 3.0

    /**
     * The FIRST review after a brand-new study is capped to this calm window, no matter how easy the
     * topic felt. Subjective ease right after studying is NOT proof of delayed recall (the forgetting
     * curve is steepest early), so an "Easy" first study should not be pushed ~2 weeks out before its
     * first check. Later reviews (reviewNumber >= 1) use the full, unbounded FSRS interval.
     */
    const val FIRST_STUDY_MAX_DAYS = 5.0

    /**
     * Understanding multipliers applied on top of the FSRS interval (Clear = 1.0). Kept deliberately
     * MINOR — a small nudge sooner for weaker understanding, not a big swing — since understanding is a
     * product-layer signal, not part of the validated recall model.
     */
    const val UNDERSTANDING_PARTIAL_FACTOR = 0.90
    const val UNDERSTANDING_CONFUSED_FACTOR = 0.80

    /**
     * Which memory model owns a state. The ids match `ReviewLogEntity.schedulerVersion`, so a log
     * always says which model produced it and history replays under that model rather than today's.
     */
    enum class MemoryModel(val id: String) {
        FSRS_5("FSRS-5"),
        FSRS_6("FSRS-6");

        companion object {
            /** Legacy/blank ids mean pre-versioning rows, which were all FSRS-5. */
            fun of(id: String): MemoryModel = entries.firstOrNull { it.id == id } ?: FSRS_5
        }
    }

    /**
     * UNDERSTANDING REMEDIATION — the second clock, in days. Null means nothing to repair.
     *
     * Replaces the old "multiply the memory interval by 0.8/0.9" approach, which was incoherent at
     * long intervals: a topic the user says they do NOT understand still disappeared for 80 days
     * after a 100-day memory prediction. Scaling a memory prediction was never the right tool for a
     * comprehension problem — they are different questions and now get different clocks. The memory
     * prediction is preserved exactly; the topic simply surfaces at whichever date comes first.
     *
     * A Forgot already relearns tomorrow, so its entry is consistent rather than additive.
     * These day counts are POLICY, not fitted constants (see the note in CLAUDE.md).
     *
     * BACKOFF (POLICY YADORA-6). [unrepairedStreak] is how many answers in a row, immediately before
     * this one, left understanding unrepaired (see [continuesUnrepairedStreak]). Each one doubles the
     * repair deadline: Good + Partial repairs in 3 days, then 6, 12, 24… A repair that is asked for
     * and not done has told the scheduler something — re-quizzing every three days was not fixing
     * it — so the clock backs off instead of looping a topic forever while its memory date sits
     * months away. [review] additionally drops a deadline that would land on or after the memory
     * date, because such a "repair" repairs nothing sooner. A lapse never backs off: relearning
     * tomorrow is the memory clock's promise, not the understanding clock's.
     */
    fun remediationDays(
        memoryRating: MemoryRating,
        understanding: UnderstandingRating,
        unrepairedStreak: Int = 0,
    ): Double? {
        val base = when {
            memoryRating == MemoryRating.Forgot -> return 1.0
            understanding == UnderstandingRating.Confused -> 1.0
            understanding == UnderstandingRating.Partial -> when (memoryRating) {
                MemoryRating.Hard -> 2.0
                MemoryRating.Good -> 3.0
                MemoryRating.Easy -> 4.0
                MemoryRating.Forgot -> 1.0 // unreachable: handled above
            }
            else -> return null // Clear: memory schedule stands on its own
        }
        // Bounded exponent: 2^30 days is already far past any interval this scheduler can issue, and
        // the cap keeps a corrupt or synthetic history from overflowing to infinity.
        return base * Math.pow(REPAIR_BACKOFF_FACTOR, unrepairedStreak.coerceIn(0, 30).toDouble())
    }

    /** How much each consecutive unrepaired answer lengthens the repair deadline. POLICY (YADORA-6). */
    const val REPAIR_BACKOFF_FACTOR = 2.0

    /**
     * Does this answer extend an unrepaired-understanding streak? Partial or Confused on a successful
     * recall does; Clear ends it (understanding was repaired); a lapse ends it too, because the
     * material is about to be relearned and the next repair cycle starts fresh. Takes the strings a
     * review log stores, so the live path and the history replay apply one rule to one source.
     */
    fun continuesUnrepairedStreak(memoryRating: String, understandingRating: String): Boolean =
        memoryRating != MemoryRating.Forgot.name &&
            (understandingRating == UnderstandingRating.Partial.name || understandingRating == UnderstandingRating.Confused.name)

    /**
     * The streak in force BEFORE the next answer, from a topic's history in chronological order as
     * (memoryRating, understandingRating) pairs: how many of the most recent answers, counted back
     * from the last one, all left understanding unrepaired.
     */
    fun unrepairedStreak(history: List<Pair<String, String>>): Int {
        var streak = 0
        for (i in history.indices.reversed()) {
            if (continuesUnrepairedStreak(history[i].first, history[i].second)) streak++ else break
        }
        return streak
    }

    /**
     * Did the policy that produced a log back off the repair clock? Only YADORA-6 onward does; a
     * row stamped with an older policy replays its repair deadline the way it was actually given.
     * Blank means a pre-v5 row, which replays under the current policy like the rest of the code.
     */
    fun backsOffRepairClock(policyVersion: String): Boolean = when (policyVersion) {
        "YADORA-1", "YADORA-2", "YADORA-3", "YADORA-4", "YADORA-5" -> false
        else -> true
    }

    /**
     * Does the policy that produced a log keep a repair deadline by comparing it with the memory interval as finally
     * scheduled, the ±5% fuzz included? Only YADORA-7 onward does; older rows replay the comparison they were given,
     * before the fuzz. Blank means a pre-v5 row, which replays under the current policy like the rest of the code.
     */
    fun comparesRepairAfterFuzz(policyVersion: String): Boolean = when (policyVersion) {
        "YADORA-1", "YADORA-2", "YADORA-3", "YADORA-4", "YADORA-5", "YADORA-6" -> false
        else -> true
    }

    /**
     * The understanding repair deadline that applies, given the memory interval as it is finally scheduled
     * ([finalIntervalDays], fuzz included), under [policyVersion]. One rule for the preview, the commit and the replay.
     *
     * YADORA-7: a deadline is kept when it comes before that interval. YADORA-6 decided against the interval before the
     * fuzz, so a deadline inside the fuzz band was dropped and the topic came back up to 5% after its repair date (an
     * outside audit, 2026-10-04: a 4-day repair dropped for a memory date 4.05 days out, 76 minutes later, which can cross
     * midnight); a row stamped with it replays that way. A lapse keeps its relearn step either way.
     */
    fun repairDays(outcome: Outcome, memoryRating: MemoryRating, finalIntervalDays: Double, policyVersion: String): Double? =
        if (!comparesRepairAfterFuzz(policyVersion)) outcome.remediationDays
        else outcome.candidateRemediationDays?.takeIf { memoryRating == MemoryRating.Forgot || it < finalIntervalDays }

    /** Everything the UI/persistence needs after a scheduling decision. */
    data class Outcome(
        val state: MemoryState,
        val intervalDays: Double,
        /** Recall probability measured at review time, BEFORE the state was updated. */
        val retrievabilityAtReview: Double,
        val reason: ReviewReason,
        /**
         * The FSRS interval BEFORE the understanding multiplier. Fuzz eligibility must be decided
         * from this, not from [intervalDays]: near the 3-day threshold, Clear (3.2d) would fuzz while
         * Partial (2.88d) wouldn't, silently breaking the exact ×0.9/×0.8 ratio invariant.
         */
        val baseIntervalDays: Double = intervalDays,
        /**
         * The UNDERSTANDING clock, in days, or null when there is nothing to repair. Never folded
         * into [intervalDays] — the caller stores it separately and shows the topic on whichever
         * date is earlier. FSRS-5 (legacy replay) always reports null, because under that policy
         * understanding was a multiplier and is already inside [intervalDays].
         */
        val remediationDays: Double? = null,
        /**
         * The repair deadline BEFORE it is compared with the memory date: what [repairDays] keeps or drops against the
         * interval as finally scheduled (YADORA-7). [remediationDays] is that decision made before the fuzz (YADORA-6).
         */
        val candidateRemediationDays: Double? = remediationDays,
    )

    /**
     * Structured rationale for a scheduling decision. The sentence the user reads is built by the review
     * screen (ReviewViewModel.buildReasonText), which knows both clocks; this only carries the inputs.
     */
    data class ReviewReason(
        val memoryRating: MemoryRating?,
        val understanding: UnderstandingRating?,
        val highYield: Boolean,
        val intervalDays: Double,
        val firstStudy: Boolean = false,
    )

    fun MemoryRating.toGrade(): Grade = when (this) {
        MemoryRating.Forgot -> Grade.Again
        MemoryRating.Hard -> Grade.Hard
        MemoryRating.Good -> Grade.Good
        MemoryRating.Easy -> Grade.Easy
    }

    private fun params(highYield: Boolean, retentionOverride: Double? = null) = FsrsParameters(
        requestRetention = retentionOverride?.let { safeRetention(it) } ?: effectiveRetention(highYield),
    )

    /**
     * Daily review cap, clamped on READ.
     *
     * Same rule as [safeRetention], and for the same reason: prefs can hold anything (a corrupt
     * file, a value written by an older build), and this number reaches `List.take()`, which throws
     * on a negative count. A bad setting must degrade to a sane queue, never crash reviewing.
     */
    fun safeDailyLimit(raw: Int): Int = raw.coerceIn(1, 500)

    /** The daily limit when nothing sane is stored. */
    const val DEFAULT_DAILY_LIMIT = 50

    /**
     * The daily limit as Settings stores it — a Float from a stepped Slider — read as the whole number
     * the user picked. Compose's slider interpolates in Float, so its 70 and 130 stops were stored as
     * 69.99999 and 129.99998, and truncating with toInt() made those limits 69 and 129 in the queue,
     * the Today count and the backlog plan. Rounded instead; a non-finite value degrades to the default
     * like any other corrupt setting.
     */
    fun safeDailyLimit(stored: Float): Int =
        safeDailyLimit(if (stored.isFinite()) Math.round(stored) else DEFAULT_DAILY_LIMIT)

    /**
     * The retention target actually in force for an item, logged per review for later tuning.
     *
     * Important topics get the user's target + 0.03, capped at 0.97 and never BELOW the normal target.
     * Without that floor, a target above 0.97 (reachable only through a restored backup; the slider
     * stops at 0.97) clipped the bump under the normal target, so important topics came back LATER than
     * ordinary ones.
     */
    fun effectiveRetention(highYield: Boolean, model: MemoryModelSnapshot = snapshot()): Double {
        val base = safeRetention(model.retention)
        return if (highYield) maxOf(base, (base + 0.03).coerceAtMost(0.97)) else base
    }

    /**
     * Version tag written into every NEW review log. Old logs keep the tag they were written with,
     * which is exactly what lets history replay under the model that produced it.
     */
    const val SCHEDULER_VERSION = "FSRS-6"

    /**
     * Version of the YADORA POLICY BUNDLE around the memory model — everything product-layer:
     * understanding factors (1.0/0.9/0.8), relearn step (1d), first-study caps (1–3d seed, 5d first
     * rating), high-yield retention (+0.03), fuzz (±5%, base ≥ 3d), max interval (365d). Bump this
     * whenever ANY of those numbers changes; each review log stores the version + the understanding
     * factor actually applied, so history replays under its original policy instead of the new one.
     */
    // YADORA-5: three FSRS-6 equations were corrected to match py-fsrs 6.3.1 exactly (unclamped
    // D0(Easy) in mean reversion, lapse bounded by the short-term branch, same-day Good/Easy cannot
    // shrink stability) plus the reference stability floor. Live intervals move, so the stamp moves.
    // YADORA-6: the understanding repair clock backs off (doubles per consecutive unrepaired answer
    // and is dropped once it would not beat the memory date), and the memory interval is multiplied
    // by the per-user calibration scale, which every log now records.
    // YADORA-7 (2026-10-04): a repair deadline is kept when it beats the memory interval as finally scheduled, fuzz
    // included (repairDays); YADORA-6 compared it with the interval before the fuzz.
    // YADORA-8 (2026-10-09): on FSRS-6, fuzz may not cross below its three-day eligibility boundary.
    // YADORA-9 (2026-10-09): FSRS-6 follows py-fsrs 6.3.2, whose same-day Hard cannot shrink stability (6.3.1 floored
    // only Good and Easy); a review stamped YADORA-8 or earlier replays 6.3.1's equation ([floorsSameDayHard]).
    // The old policies and frozen FSRS-5 retain their exact factors/intervals for replay.
    const val POLICY_VERSION = "YADORA-9"

    /**
     * Did the policy that produced a log follow py-fsrs 6.3.2, where a same-day Hard review cannot shrink stability?
     * Only YADORA-9 onward does (the owner's decision, 2026-10-09); a row stamped earlier replays py-fsrs 6.3.1's
     * same-day equation, which floored only Good and Easy. Blank means a pre-v5 row, which replays under the current
     * policy like the rest of the code. FSRS-5 is frozen and never asks.
     */
    fun floorsSameDayHard(policyVersion: String): Boolean = when (policyVersion) {
        "YADORA-1", "YADORA-2", "YADORA-3", "YADORA-4", "YADORA-5", "YADORA-6", "YADORA-7", "YADORA-8" -> false
        else -> true
    }

    /**
     * Did the policy that produced a given log damp the first-study prior? Only YADORA-3 onward does.
     *
     * Replay must reproduce what ACTUALLY happened, not re-decide history under today's rules — the
     * same principle that makes each log store its own understanding factor and retention target. A
     * log stamped YADORA-1/2 therefore keeps the undamped seed when its topic's history is replayed.
     */
    fun dampsFirstStudyPrior(policyVersion: String): Boolean = when (policyVersion) {
        "YADORA-1", "YADORA-2" -> false
        else -> true
    }

    /**
     * The memory state seeded by a FIRST graded rating.
     *
     * POLICY YADORA-3: the rating's own FSRS initial stability is shrunk toward the neutral "Good"
     * prior (geometric mean) instead of being used raw. A rating given moments after studying
     * measures CURRENT FLUENCY, not durable memory — the well-documented judgment-of-learning
     * illusion — whereas FSRS's S₀(Easy) ≈ 15.7 d was fitted on genuine *delayed* recall of
     * flashcards. Treating "that felt easy" as fifteen days of proven stability claims evidence we
     * have not collected yet, and it is the value that then decides how the second review is
     * interpreted, so the error propagates.
     *
     * Shrinking keeps the ordering the user actually expressed (Hard < Medium < Easy) while halving
     * how far the most over-confident answer can reach: Easy 15.7 d → 7.1 d, Medium 3.2 d unchanged,
     * Hard 1.2 d → 1.9 d. The first interval is still capped by [FIRST_STUDY_MAX_DAYS], and the
     * second review is a real retrieval that corrects the estimate quickly in either direction.
     *
     * DIFFICULTY is deliberately left undamped: it is bounded to 1..10, mean-reverts toward D₀(Easy)
     * on every subsequent review, and does not set the interval directly the way stability does.
     */
    fun firstRatingState(grade: Grade, p: FsrsParameters, damp: Boolean = true): MemoryState {
        val raw = Fsrs.initialState(grade, p)
        if (!damp) return raw
        val neutral = Fsrs.initialState(Grade.Good, p).stability
        return raw.copy(stability = kotlin.math.sqrt(raw.stability * neutral))
    }

    /**
     * The difficulty label a first-study memory-rating stands for (the UI buttons say
     * Easy/Medium/Hard but store the FSRS grade mapping). Logged separately so first-study data
     * stays semantically honest in exports.
     */
    fun difficultyLabelFor(rating: MemoryRating): String = when (rating) {
        MemoryRating.Easy -> "Easy"
        MemoryRating.Good -> "Medium"
        MemoryRating.Hard -> "Hard"
        MemoryRating.Forgot -> "Hard" // not reachable from the first-study UI; safe fallback
    }

    /** Public so the commit path can LOG the factor it applied (per-log policy snapshot, DB v5). */
    fun understandingFactor(understanding: UnderstandingRating): Double = when (understanding) {
        UnderstandingRating.Clear -> 1.0
        UnderstandingRating.Partial -> UNDERSTANDING_PARTIAL_FACTOR
        UnderstandingRating.Confused -> UNDERSTANDING_CONFUSED_FACTOR
    }

    /**
     * Seed the memory state for a topic studied for the first time. No forced recall; the first
     * reminder is 1..3 days out. Understanding sets the initial grade (how well it stuck).
     */
    fun firstStudy(
        understanding: UnderstandingRating,
        highYield: Boolean = false,
    ): Outcome {
        val p = params(highYield)
        val seedGrade = when (understanding) {
            UnderstandingRating.Clear -> Grade.Good      // S0 ~3d
            UnderstandingRating.Partial -> Grade.Hard    // S0 ~1.2d
            UnderstandingRating.Confused -> Grade.Again  // S0 ~0.4d (floored to 1d below)
        }
        val state = Fsrs.initialState(seedGrade, p)
        val interval = Fsrs.intervalDays(state.stability, p.requestRetention)
            .coerceIn(FIRST_REVIEW_MIN_DAYS, FIRST_REVIEW_MAX_DAYS)
        return Outcome(
            state = state,
            intervalDays = interval,
            retrievabilityAtReview = 1.0,
            reason = ReviewReason(null, understanding, highYield, interval, firstStudy = true),
        )
    }

    /**
     * Compute the next schedule for a review. Single source of truth for both preview and commit.
     *
     * @param reviewNumber the unit's review count BEFORE this review. 0 = first graded recall, which
     *        establishes the FSRS initial state so the rating sets a meaningful interval instead of
     *        collapsing everything to 1 day.
     */
    fun review(
        stability: Double,
        difficulty: Double,
        elapsedDays: Double,
        memoryRating: MemoryRating,
        understanding: UnderstandingRating,
        highYield: Boolean,
        reviewNumber: Int = 1,
        // History replay passes the retention that was IN FORCE at the original review (stored per-log
        // since DB v4), so editing an old rating after changing settings replays the past faithfully
        // instead of rewriting it under today's settings. Live reviews leave this null.
        desiredRetentionOverride: Double? = null,
        // Same idea for the understanding multiplier (stored per-log since DB v5): if the policy's
        // factors ever change, replay applies the factor that was ORIGINALLY used. Live reviews and
        // rating EDITS leave this null (an edited rating should get the current policy's factor).
        understandingFactorOverride: Double? = null,
        // Replay passes the damping rule of the policy that ORIGINALLY produced the log, so editing a
        // rating never silently re-decides old history under today's policy. Live reviews use current.
        dampFirstStudyPrior: Boolean = true,
        // Which memory model computes this transition. REQUIRED, deliberately: a default here would be
        // a trap. A new call site that forgot the parameter would silently schedule on the retired model,
        // compile, run and look right. The caller always knows which model owns the state it hands in,
        // so it must say so.
        model: MemoryModel,
        // How many answers in a row before this one left understanding unrepaired (see
        // [unrepairedStreak]). Zero is exactly right for a topic with no such history, which is what
        // every test constructs; the live path and the replay derive it from the topic's logs.
        unrepairedStreak: Int = 0,
        // Replay passes the calibration scale that was IN FORCE at the original review (stored per-log
        // since DB v7), so a scale that has since moved never rewrites an untouched interval. Live
        // reviews leave this null and use [calibrationScale].
        calibrationScaleOverride: Double? = null,
        // Replay passes whether the policy that produced the log backed off the repair clock; a row
        // stamped YADORA-5 or older keeps the flat deadline it was actually given.
        backOffRepairClock: Boolean = true,
        // Which FSRS-6 weight set computes this transition: null = the active set, otherwise the set the
        // row being replayed is on. Ignored by FSRS-5, which is frozen on its own weights.
        parameterSetId: Long? = null,
        // Replay passes the same-day rule of the policy that produced the log ([floorsSameDayHard]): a row stamped
        // YADORA-8 or earlier keeps py-fsrs 6.3.1's same-day Hard. Live reviews use the current policy's.
        floorSameDayHard: Boolean = true,
        configuration: MemoryModelSnapshot = snapshot(),
    ): Outcome {
        val retention = desiredRetentionOverride ?: effectiveRetention(highYield, configuration)
        if (model == MemoryModel.FSRS_6) {
            return reviewFsrs6(
                stability, difficulty, elapsedDays, memoryRating, understanding,
                highYield, reviewNumber, retention,
                unrepairedStreak = if (backOffRepairClock) unrepairedStreak else 0,
                calibrationScale = calibrationScaleOverride ?: configuration.calibration,
                weights = configuration.weightsFor(parameterSetId ?: configuration.active.id),
                floorSameDayHard = floorSameDayHard,
            )
        }
        val p = params(highYield, retention)
        val before = MemoryState(stability = stability, difficulty = difficulty)
        val grade = memoryRating.toGrade()

        val rAtReview = Fsrs.retrievability(elapsedDays, before.stability)
        // FSRS models MEMORY only — understanding never contaminates stability/difficulty.
        val newState = if (reviewNumber <= 0) {
            firstRatingState(grade, p, dampFirstStudyPrior)
        } else {
            Fsrs.nextState(before, elapsedDays, grade, p)
        }

        val baseInterval: Double
        val interval: Double
        if (memoryRating == MemoryRating.Forgot) {
            baseInterval = RELEARN_STEP_DAYS
            interval = RELEARN_STEP_DAYS
        } else {
            // Product layer: understanding is a transparent multiplier on top of the FSRS interval.
            var fsrsInterval = Fsrs.intervalDays(newState.stability, p.requestRetention)
            // First study: keep the first check-in in a calm window (see FIRST_STUDY_MAX_DAYS) so a
            // just-studied "Easy" topic isn't scheduled ~2 weeks out before it's ever recalled.
            if (reviewNumber <= 0) fsrsInterval = fsrsInterval.coerceAtMost(FIRST_STUDY_MAX_DAYS)
            baseInterval = fsrsInterval
            val factor = understandingFactorOverride ?: understandingFactor(understanding)
            interval = (fsrsInterval * factor)
                .coerceIn(MIN_INTERVAL_DAYS, p.maximumIntervalDays)
        }

        return Outcome(
            state = newState,
            intervalDays = interval,
            retrievabilityAtReview = rAtReview,
            reason = ReviewReason(memoryRating, understanding, highYield, interval),
            baseIntervalDays = baseInterval,
        )
    }

    /**
     * FSRS-6 scheduling. Two things differ from the FSRS-5 path above, both deliberate:
     *
     *  1. NO understanding multiplier. Understanding gets its own clock ([remediationDays]) instead
     *     of scaling a memory prediction it has no business scaling. [Outcome.intervalDays] is the
     *     pure memory interval, and the caller stores the remediation deadline separately.
     *  2. NO first-study damping. YADORA-3 shrank FSRS-5's S0(Easy)=15.69 by hand because an
     *     immediate post-study rating cannot justify two weeks of proven stability. FSRS-6's own
     *     refit already lowers it to 8.30 — a FITTED value replacing a hand-chosen one, which is
     *     the main reason this migration is worth doing. Damping on top would double-count.
     *
     * The calm first-study ceiling still applies: a first rating is a self-assessment, not a
     * measured retrieval, whichever model is doing the arithmetic.
     *
     * The memory interval is multiplied by [calibrationScale] BEFORE the caps: the scale is a
     * per-user correction to the model's stability estimate (see [RecallCalibration]), so it
     * belongs where the stability is turned into days, and the caps keep their promises after it.
     */
    private fun reviewFsrs6(
        stability: Double,
        difficulty: Double,
        elapsedDays: Double,
        memoryRating: MemoryRating,
        understanding: UnderstandingRating,
        highYield: Boolean,
        reviewNumber: Int,
        desiredRetentionOverride: Double?,
        unrepairedStreak: Int,
        calibrationScale: Double,
        weights: DoubleArray,
        floorSameDayHard: Boolean,
    ): Outcome {
        val p = params6(highYield, desiredRetentionOverride, weights)
        val before = MemoryState(stability = stability, difficulty = difficulty)
        val grade = memoryRating.toGrade()

        val modelDays = completedModelDays(elapsedDays)
        val rAtReview = Fsrs6.retrievability(modelDays, before.stability, p)
        val newState = if (reviewNumber <= 0) {
            Fsrs6.initialState(grade, p)
        } else {
            Fsrs6.nextState(before, modelDays, grade, p, floorSameDayHard)
        }

        val baseInterval: Double
        val interval: Double
        if (memoryRating == MemoryRating.Forgot) {
            baseInterval = RELEARN_STEP_DAYS
            interval = RELEARN_STEP_DAYS
        } else {
            var fsrsInterval = Fsrs6.intervalDays(newState.stability, p.requestRetention, p) *
                RecallCalibration.safeScale(calibrationScale)
            if (reviewNumber <= 0) fsrsInterval = fsrsInterval.coerceAtMost(FIRST_STUDY_MAX_DAYS)
            baseInterval = fsrsInterval
            interval = fsrsInterval.coerceIn(MIN_INTERVAL_DAYS, p.maximumIntervalDays)
        }

        // A repair deadline that would not beat the memory date repairs nothing sooner, so it is not
        // a deadline at all; only a genuinely earlier one is kept. A lapse keeps its relearn step. This is the
        // YADORA-6 decision, before the fuzz; callers apply the policy's own rule with [repairDays].
        val candidate = remediationDays(memoryRating, understanding, unrepairedStreak)
        val repair = candidate?.takeIf { memoryRating == MemoryRating.Forgot || it < interval }

        return Outcome(
            state = newState,
            intervalDays = interval,
            retrievabilityAtReview = rAtReview,
            reason = ReviewReason(memoryRating, understanding, highYield, interval),
            baseIntervalDays = baseInterval,
            remediationDays = repair,
            candidateRemediationDays = candidate,
        )
    }

    /** The model that schedules NEW reviews. Older states are projected onto it before they are used. */
    val CURRENT_MODEL = MemoryModel.FSRS_6

    /**
     * Recall probability under the model a topic is actually ON.
     *
     * Both models are built to pass through 0.9 at t = stability, but their curves diverge sharply
     * away from that point (FSRS-6's trainable decay gives a much heavier tail than FSRS-5's fixed
     * -0.5). Drawing one topic's memory on the other model's curve — or logging a retrievability
     * measured on the wrong curve — would quietly contradict the schedule the user was actually given.
     */
    fun retrievability(
        elapsedDays: Double,
        stability: Double,
        model: MemoryModel,
        // The weight set the stability was computed under. A set the registry does not hold draws on the
        // defaults rather than failing a screen; scheduling paths never come through here.
        parameterSetId: Long = activeParameterSet.id,
    ): Double = when (model) {
        MemoryModel.FSRS_5 -> Fsrs.retrievability(elapsedDays, stability)
        MemoryModel.FSRS_6 ->
            Fsrs6.retrievability(elapsedDays, stability, Fsrs6Parameters(weights = weightsOrDefault(parameterSetId)))
    }

    /**
     * How long a stability buys at a given retention target, under the model that owns it.
     *
     * The inverse of [retrievability] and equally model-specific: at 0.93 the same stability is worth
     * ~0.67 S under FSRS-5 and ~0.61 S under FSRS-6. Any code that re-derives an interval outside
     * [review] must go through here, or it will schedule on a curve the next real review disagrees with.
     */
    fun intervalDays(
        stability: Double,
        requestRetention: Double,
        model: MemoryModel,
        parameterSetId: Long = activeParameterSet.id,
    ): Double = when (model) {
        MemoryModel.FSRS_5 -> Fsrs.intervalDays(stability, requestRetention)
        MemoryModel.FSRS_6 ->
            Fsrs6.intervalDays(stability, requestRetention, Fsrs6Parameters(weights = weightsFor(parameterSetId)))
    }

    /**
     * [intervalDays] as the SCHEDULE would issue it: with the per-user [calibrationScale] applied on
     * the live model. Anything that writes a due date from a stored stability outside [review] (the
     * Important toggle's immediate reschedule) must use this, or it sets a date the next real review
     * disagrees with. FSRS-5 is frozen and never scaled.
     */
    fun scheduledIntervalDays(
        stability: Double,
        requestRetention: Double,
        model: MemoryModel,
        parameterSetId: Long = activeParameterSet.id,
    ): Double =
        intervalDays(stability, requestRetention, model, parameterSetId) *
            (if (model == MemoryModel.FSRS_6) RecallCalibration.safeScale(calibrationScale) else 1.0)

    /**
     * One step of a history projection: rebuild a memory state under the CURRENT model from a past
     * rating. `null` means "this is the first graded rating", which seeds rather than transitions.
     *
     * Used to carry a topic from FSRS-5 onto FSRS-6 by replaying what the user actually did, since
     * the stored stability itself is not portable between models.
     */
    fun projectStep(
        previous: MemoryState?,
        elapsedDays: Double,
        memoryRating: MemoryRating,
        highYield: Boolean,
        // The weight set being projected ONTO. The caller reads the active set once for a whole history,
        // so a refresh landing mid-projection cannot split one topic across two sets.
        weights: DoubleArray = activeParameterSet.weights,
        // The same-day rule of the policy that produced this rating ([floorsSameDayHard]), as a rating correction's
        // replay applies it: one history, one reconstruction.
        floorSameDayHard: Boolean = true,
    ): MemoryState {
        val p = params6(highYield, weights = weights)
        val grade = memoryRating.toGrade()
        return if (previous == null) Fsrs6.initialState(grade, p)
        else Fsrs6.nextState(previous, completedModelDays(elapsedDays), grade, p, floorSameDayHard)
    }

    /**
     * Elapsed time as the memory model expects it: COMPLETED whole days.
     *
     * The reference measures a review's age with a whole-day difference, and the weights were fitted
     * on histories recorded that way. Feeding fractional days runs the model outside the domain it
     * was fitted on. It also injects noise Yadora cannot justify: on a day-granularity app, reviewing
     * a topic at 22:00 instead of 09:00 must not earn a different interval than reviewing it that
     * morning -- same calendar day, same evidence.
     *
     * Applied on the FSRS-6 path ONLY. The FSRS-5 path stays fractional because it is frozen: it has
     * to keep reproducing the schedules users were actually given, deviations included.
     *
     * The same-day branch is unaffected -- floor(x) < 1 exactly when x < 1.
     */
    /**
     * Elapsed time between two instants, measured the way the OWNING model expects.
     *
     * FSRS-6 gets whole LOCAL CALENDAR DAYS, not floored elapsed milliseconds, because that is what
     * the queue means by "due". A topic reviewed at 20:00 with a one-day interval is due at 20:00
     * tomorrow, but the day-granularity queue offers it from 00:00 tomorrow — so a learner who
     * reviews at 09:00 was, in elapsed-millisecond terms, only 13 hours late from the previous
     * review. Flooring that gives ZERO completed days, which routes a genuine next-day review into
     * the SAME-DAY branch and hands out a ~5% stability bump instead of a real one. It also leaves a
     * discontinuity at the previous review's hour: review before it and you lose a day, after it and
     * you do not. Calendar days remove both problems, and they match the fitted domain — the FSRS
     * weights come from Anki histories, where elapsed time is a difference of day numbers.
     *
     * FSRS-5 keeps fractional elapsed milliseconds because it is frozen and must keep reproducing
     * the schedules users were actually given.
     *
     * The cost: a calendar-day count depends on the device time zone. A review is counted in the zone the phone is in
     * when it happens, which is the live rule. A REPLAY no longer counts again in today's zone: it reads back the count
     * each review was scheduled with ([storedModelDays], since 2026-10-04).
     */
    fun modelElapsedDays(fromMillis: Long, toMillis: Long, model: MemoryModel, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): Double = when (model) {
        MemoryModel.FSRS_5 -> ((toMillis - fromMillis) / 86400000.0).coerceAtLeast(0.0)
        MemoryModel.FSRS_6 -> java.time.temporal.ChronoUnit.DAYS
            .between(java.time.Instant.ofEpochMilli(fromMillis).atZone(zone).toLocalDate(),
                java.time.Instant.ofEpochMilli(toMillis).atZone(zone).toLocalDate())
            .coerceAtLeast(0L).toDouble()
    }

    /**
     * The day count a review was scheduled with, as a REPLAY of [model] may reuse it: an FSRS-6 recall recorded by FSRS-6
     * stores whole local calendar days, counted in the zone the phone was in then. Null when the stored value is not in
     * that model's units (an FSRS-5 row, a first study, a row from before counts were stored, a fraction): the replay
     * then counts again from the two times ([modelElapsedDays]).
     *
     * Counting again in the phone's CURRENT zone rebuilt states a topic never had once the zone had changed: two reviews
     * at 23:30 and 00:30 in Tehran are one day apart, the same two in UTC none, and an outside audit (2026-10-04) measured
     * a replayed stability of 2.31 days where the live one was 7.32. Every other input a replay needs was already read
     * back from the log (the target, importance, policy, calibration); since 2026-10-04 this one is too. A MERGED history
     * interleaves copies whose counts run from their own copies' reviews, so callers count it again (`merged`).
     */
    fun storedModelDays(storedElapsedDays: Double, schedulerVersion: String, logType: String, model: MemoryModel): Double? =
        storedElapsedDays.takeIf {
            model == MemoryModel.FSRS_6 && schedulerVersion == MemoryModel.FSRS_6.id && logType == "RECALL" &&
                it.isFinite() && it >= 0.0 && it == kotlin.math.floor(it)
        }

    /** The elapsed days a replay feeds [model] for one review: its stored count when that is reusable, else counted again. */
    /**
     * Where a re-encoding exposure (a later FIRST_STUDY row, only a merge makes one) leaves a replay's clock: at the
     * exposure, never before the review the clock already stands at. A merged copy can be saved after a later review
     * of the other copy and still be dated earlier (rated "Studied: <an earlier day>", ReviewDay), and moving the clock
     * back to it measured the next review from before a review that had happened, and the topic's due dates with it (a
     * production review, 2026-10-10). Every reconstruction applies it: the correction's replay, the projection, the
     * optimizer's histories and `tools/pilot/analyze.py` (`replay_unit`). For a history in time order it is the
     * exposure's own time, as before.
     */
    fun exposureClock(clock: Long, exposureAt: Long): Long = maxOf(clock, exposureAt)

    fun replayElapsedDays(
        fromMillis: Long,
        toMillis: Long,
        model: MemoryModel,
        storedElapsedDays: Double,
        schedulerVersion: String,
        logType: String,
        merged: Boolean,
    ): Double = (if (merged) null else storedModelDays(storedElapsedDays, schedulerVersion, logType, model))
        ?: modelElapsedDays(fromMillis, toMillis, model)

    private fun localDate(millis: Long): java.time.LocalDate =
        java.time.Instant.ofEpochMilli(millis).atZone(java.time.ZoneId.systemDefault()).toLocalDate()

    fun completedModelDays(elapsedDays: Double): Double =
        kotlin.math.floor(elapsedDays.coerceAtLeast(0.0))

    /** FSRS-6 parameters, sharing the same clamped retention policy as the FSRS-5 path. */
    private fun params6(highYield: Boolean, retentionOverride: Double? = null, weights: DoubleArray) = Fsrs6Parameters(
        weights = weights,
        requestRetention = retentionOverride?.let { safeRetention(it) } ?: effectiveRetention(highYield),
    )

    /**
     * Anki-style interval fuzz (±5%), applied ON TOP of [review]'s interval by the preview, commit,
     * and replay paths alike. Purpose: topics studied together stop being locked in the same review
     * cohort forever (spiky 40-review days), and the user can't "calendar-memorize" a fixed pattern.
     *
     * Design constraints this deliberately satisfies:
     *  - DETERMINISTIC per (unitId, reviewCount): preview == commit == replay, always. The seed is
     *    the unit's PRIOR review count (0, 1, 2, …) — strictly increasing per review, unlike the
     *    the reviewNumber, which is 0 for every first rating and so would not vary per review).
     *  - MULTIPLICATIVE: the same factor applies to Clear/Partial/Confused previews of the same
     *    review, so the transparent understanding ratios (×0.9 / ×0.8) are preserved exactly.
     *  - Never fuzzes short BASE intervals (< 3 days): relearn-tomorrow and other tight early
     *    reviews stay precisely where the science put them. Eligibility is decided from
     *    [baseIntervalDays] (pre-understanding), NOT the final interval — otherwise near the 3-day
     *    boundary Clear would fuzz while Partial wouldn't, breaking the exact-ratio invariant on
     *    frozen FSRS-5. FSRS-6 has no understanding multiplier; YADORA-8 floors eligible fuzz at three
     *    days so an otherwise longer memory interval cannot jump below an unfuzzed shorter interval.
     *
     * NOTE: first-study intervals are NOT categorically exempt, and that is deliberate. A Good or
     * Easy first rating lands on a base interval of ~3–5 days (the [FIRST_STUDY_MAX_DAYS] cap), which
     * clears the 3-day threshold and therefore does get jittered. That is exactly the behaviour we
     * want: someone who adds five topics in one study session would otherwise have all five come due
     * on precisely the same day, forever. Only Hard/Forgot first ratings (base < 3d) stay unfuzzed.
     */
    fun fuzzedInterval(
        intervalDays: Double,
        baseIntervalDays: Double,
        unitId: Long,
        reviewCount: Int,
        // Must be the SAME condition review() used to apply the cap, not "reviewCount == 0": after a
        // merge the earliest log in a combined history can be a RECALL, so the counter is 0 while the
        // event is not a first study — clamping that to five days would corrupt a mature schedule.
        isFirstStudy: Boolean = false,
        policyVersion: String = POLICY_VERSION,
        model: MemoryModel = CURRENT_MODEL,
    ): Double {
        if (baseIntervalDays < 3.0) return intervalDays
        val rng = kotlin.random.Random(unitId * 31L + reviewCount)
        val factor = 1.0 + rng.nextDouble(-0.05, 0.05)
        // Fuzz is the LAST step before a due date is written, so it must not be able to nudge an
        // interval past the ceiling review() just enforced — the same MAX_INTERVAL_DAYS both
        // parameter classes default to.
        // Without this floor, a 3.10-day Good can fuzz below an unfuzzed 2.99-day Hard on the
        // same state and seed. FSRS-5 has an understanding multiplier: its interval can legitimately
        // be below its base, so its frozen replay does not use the FSRS-6 boundary rule.
        val minimum = if (model == MemoryModel.FSRS_6 && preservesFuzzBoundary(policyVersion)) 3.0 else MIN_INTERVAL_DAYS
        val fuzzed = (intervalDays * factor).coerceIn(minimum, MAX_INTERVAL_DAYS)
        // FIRST_STUDY_MAX_DAYS is a PROMISE ("your first check-in lands within five days"), not a
        // suggestion. review() capped the interval before the understanding multiplier, but fuzz runs
        // afterwards and could add up to +5% on top — turning an advertised 5.0-day ceiling into 5.25.
        return if (isFirstStudy) fuzzed.coerceAtMost(FIRST_STUDY_MAX_DAYS) else fuzzed
    }

    private fun preservesFuzzBoundary(policyVersion: String): Boolean = when (policyVersion) {
        "YADORA-1", "YADORA-2", "YADORA-3", "YADORA-4", "YADORA-5", "YADORA-6", "YADORA-7" -> false
        else -> true // Unstamped rows are backfilled under the current policy, like the other replay rules.
    }

    /** Convenience for the rating-button preview; identical math to [review]. */
    fun previewIntervalDays(
        stability: Double,
        difficulty: Double,
        elapsedDays: Double,
        memoryRating: MemoryRating,
        understanding: UnderstandingRating,
        highYield: Boolean,
        reviewNumber: Int = 1,
        model: MemoryModel,
    ): Double = review(
        stability, difficulty, elapsedDays, memoryRating, understanding, highYield, reviewNumber, model = model,
    ).intervalDays

    /**
     * Ordering score for the due queue and the overdue-redistribution plan. Higher = review sooner /
     * recover first. SINGLE source of truth for "which items matter most": the review-session daily cap
     * and the Today redistribution both call this, so their notion of priority can never drift apart.
     *
     * Three terms (2026-09-29, validated at the owner's request; `tools/pilot/experiments.py`, docs/RESEARCH.md 2.4):
     * - IMPORTANCE, the learner's own Important flag: [IMPORTANT_PRIORITY], as much as 20 days of lateness;
     * - LATENESS on the model's and the repair clock: [LATENESS_PER_DAY] a day, uncapped, so nothing can starve;
     * - the REVIEW VALUE ([reviewValue]), how much a review now would strengthen the topic: [QUEUE_VALUE_WEIGHT]
     *   times it, capped at [QUEUE_VALUE_CAP], as much as 40 days of lateness.
     * The order only matters when more is due than the day allows (the daily limit, a backlog, the Spread-out
     * plan); otherwise every due topic is reviewed today whatever the order.
     *
     * Why the value term: under a binding limit, lateness alone gave the day's slots to whatever had waited
     * longest, mature topics a review barely changes included (FSRS-6's curve is flat at high stability), while
     * young topics whose next review would multiply their stability slid past due. In simulated backlogs (16
     * paired seeds each) the value term knew more at the one-year quiz than lateness alone wherever the limit
     * bound for weeks, and tied after a holiday, where it bound briefly; it lifted the weakest tenth of topics
     * too. On two years of the real app at a daily limit of 25 (TwoYearSoakTest's learner) exam-day recall rose
     * from 94.1% to 95.6% and the weakest tenth from 66.6% to 76.4%.
     *
     * Why LINEAR lateness and the CAP: the value came from an outside report ("Whittle index plus concave
     * aging", 2026-09-28) whose ln(1 + days) lateness let topics wait 150 to 290 days past due when the limit
     * bound for weeks, against 22 to 65 for lateness alone. With linear lateness and the cap the longest wait was
     * 24 to 84 days, and a topic is never passed over by one more than 40 days less overdue (Important aside). The
     * cap did not bind at the default load in simulation; it stops an extreme state (a very small stability, a
     * personal weight set with a steep gain) from jumping the queue. The report's write-off below 10% recall and
     * its repair bonus were not taken.
     *
     * What is deliberately NOT in it (2026-09-24, `tools/pilot/experiments.py`, docs/RESEARCH.md 2.4):
     * the old bonuses for weak states (NeedsRelearn +80, Learning +40, Building +20) and for past lapses
     * (+10 each, up to 5). They were set by LABEL, large (+80 is 16 days of lateness) and blind to how far
     * recall had actually fallen. In five simulated backlogs (heavy load, over-confident first ratings, a
     * holiday, fast and slow forgetters; 16 paired seeds each) lateness alone knew more on average through the
     * year in all five (+0.12 to +0.55 points) and at the one-year quiz in four (+0.12 to +0.32; the fifth
     * equal within noise), never less. Both bonuses cost; the lapse term more in most worlds. Lateness alone
     * also beat lowest-recall-first, highest-recall-first and lateness relative to the interval.
     */
    fun priorityScore(
        highYield: Boolean,
        /**
         * The MEMORY MODEL's own due date, not the effective one.
         *
         * Deferring is a scheduling choice, not evidence about memory — so it must not lower a
         * topic's urgency. Ranking by `nextReviewAt` did exactly that: every "Not today" reset the
         * effective date to tomorrow, so a user who tapped it daily kept their topics at zero
         * overdue pressure forever, while a user who simply ignored the notification accumulated it.
         * The app rewarded active procrastination with a quieter queue.
         *
         * Whether a deferred topic is OFFERED is still governed by `nextReviewAt` — the deferral is
         * honoured. This only decides the order among topics already in today's queue.
         */
        modelDueAt: Long,
        now: Long,
        /** Fallback for a row that predates modelDueAt and was never backfilled. */
        effectiveDueAt: Long = modelDueAt,
        /**
         * The UNDERSTANDING repair deadline, when one is pending. It is the scheduler's own date, not a
         * user deferral, so a repair left unanswered builds urgency exactly like an overdue memory
         * review. Ranking used to read only [modelDueAt], so a topic whose 3-day repair had waited for
         * weeks scored no lateness at all while its memory date was still far away.
         */
        understandingDueAt: Long? = null,
        /** The topic's memory state, for the review value; null (an unrated topic) scores lateness alone. */
        memory: QueueMemory? = null,
    ): Double {
        var score = 0.0
        if (highYield) score += IMPORTANT_PRIORITY
        val modelReference = if (modelDueAt > 0L) modelDueAt else effectiveDueAt
        val dueReference = understandingDueAt?.takeIf { it > 0L }?.let { minOf(modelReference, it) } ?: modelReference
        val overdueDays = (now - dueReference) / 86400000.0
        if (overdueDays > 0) score += overdueDays * LATENESS_PER_DAY
        if (memory != null) score += minOf(QUEUE_VALUE_WEIGHT * reviewValue(memory, now), QUEUE_VALUE_CAP)
        return score
    }

    /** What the queue reads of a rated topic: its state, when it was last reviewed, and the model and set it is on. */
    data class QueueMemory(
        val stability: Double,
        val difficulty: Double,
        val lastReviewedAt: Long,
        val model: MemoryModel,
        val parameterSetId: Long,
    )

    /** What each day past due adds to [priorityScore]. */
    const val LATENESS_PER_DAY = 5.0

    /** What Important adds to [priorityScore]: as much as 20 days of lateness. */
    const val IMPORTANT_PRIORITY = 100.0

    /** Weight of the review value in [priorityScore]. */
    const val QUEUE_VALUE_WEIGHT = 80.0

    /** The most the review value can add: as much as 40 days of lateness, so it never passes over a topic longer. */
    const val QUEUE_VALUE_CAP = 200.0

    /**
     * What reviewing a topic NOW is worth to memory: (1 − R) · R · the relative stability gain of a Good review,
     * on the topic's own model and weight set. It is large for a topic whose recall is falling and whose next
     * successful review would multiply its stability (a young topic), and small for one a review would barely
     * change (a mature topic, whose flat curve can wait). 0 when it cannot be computed; a queue order must never
     * fail a screen.
     */
    fun reviewValue(memory: QueueMemory, now: Long): Double = runCatching {
        val s = memory.stability.coerceAtLeast(Fsrs6.S_MIN)
        val elapsed = modelElapsedDays(memory.lastReviewedAt, now, memory.model)
        val r = retrievability(elapsed, s, memory.model, memory.parameterSetId)
        val afterGood = when (memory.model) {
            MemoryModel.FSRS_5 -> Fsrs.nextState(MemoryState(s, memory.difficulty), elapsed, Grade.Good).stability
            MemoryModel.FSRS_6 -> Fsrs6.nextState(
                MemoryState(s, memory.difficulty), completedModelDays(elapsed), Grade.Good,
                Fsrs6Parameters(weights = weightsOrDefault(memory.parameterSetId)),
            ).stability
        }
        val value = (1.0 - r) * r * ((afterGood - s) / s).coerceAtLeast(0.0)
        if (value.isFinite() && value >= 0.0) value else 0.0
    }.getOrDefault(0.0)

    /**
     * Derive a mastery state from the memory model (replacing the old review-count thresholds, which
     * were decoupled from scheduling). Mastery tracks stability so the badge and the scheduler agree.
     */
    /** Stability at which a topic stops being "Learning". POLICY, not a measured boundary. */
    const val BUILDING_STABILITY_DAYS = 7.0

    /** Stability at which a topic counts as "Strong". POLICY, not a measured boundary. */
    const val STRONG_STABILITY_DAYS = 21.0

    fun masteryState(stability: Double, justForgot: Boolean): StudyState = when {
        justForgot -> StudyState.NeedsRelearn
        stability < BUILDING_STABILITY_DAYS -> StudyState.Learning
        stability < STRONG_STABILITY_DAYS -> StudyState.Building
        else -> StudyState.Strong
    }

    /**
     * The [review] reviewNumber for a rating event, shared by the LIVE review flow and the history
     * replay so the two can never disagree.
     *
     * The FIRST graded rating is ALWAYS review #0, whether the user rates on the day they studied or
     * three weeks later. It seeds the memory model from the rating itself ([Fsrs.initialState]) and is
     * capped by [FIRST_STUDY_MAX_DAYS].
     *
     * POLICY-2 CHANGE (was: a back-dated first rating counted as a recall after a gap). The old rule
     * ran the FSRS recall update against the neutral placeholder state AddUnit seeds — an S≈1.18/D≈6.49
     * that the user never chose and no review ever measured. Because that placeholder stability is tiny,
     * any real gap produced a low retrievability, and a confident rating against it exploded the
     * interval while ALSO bypassing the first-study cap (which only applied at reviewNumber 0):
     * the same topic rated "Easy" scored 5 days when rated on its study day, but ~43 days when rated
     * five days later, and ~108 days when back-dated a month. That cliff is what made overdue topics
     * feel like the scheduler had broken.
     *
     * A first rating is a subjective difficulty judgement, not a measured recall, so it must not be fed
     * into the recall-update path at all. The elapsed gap is deliberately NOT used here: after this one
     * capped check-in the model has real measured data and intervals expand quickly and honestly.
     */
    fun effectiveReviewNumber(priorReviewCount: Int): Int = priorReviewCount
}
