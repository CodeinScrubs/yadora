package com.example.data

import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.example.MedReviewApplication
import com.example.data.local.entity.EventLogEntity
import com.example.data.local.entity.MemoryParameterSetEntity
import com.example.data.local.entity.REVIEW_HISTORY_ORDER
import com.example.data.local.entity.ReviewLogEntity
import com.example.data.local.entity.StudyUnitEntity
import com.example.data.repository.MedReviewRepository
import com.example.domain.model.MemoryRating
import com.example.domain.model.ReviewDay
import com.example.domain.model.ReviewMethod
import com.example.domain.model.SessionKind
import com.example.domain.model.StudyMinutes
import com.example.domain.model.UnderstandingRating
import com.example.domain.srs.Fsrs6
import com.example.domain.srs.Fsrs6Optimizer
import com.example.domain.srs.Fsrs6Parameters
import com.example.domain.srs.Grade
import com.example.domain.srs.MedScheduler
import com.example.ui.add.AddUnitViewModel
import com.example.ui.review.previewReturnDays
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.time.ZoneId
import java.util.TimeZone
import kotlin.random.Random

/**
 * Learners who do anything, in any order. The other tests pin one rule each, on the sequence somebody thought of; this one
 * draws the sequence: rating (also for an earlier day, or from a screen that is out of date), Undo, "Not today" for one
 * topic or for all, the Edit screen's Save, corrections of an answer or its day, archive, trash, purge, merge, a personal
 * weight set adopted and dropped, a new retention target, a trip to another time zone, a clock set back, a backup
 * restored. Everything runs through the app's own code, and after every step the whole database must still agree with
 * itself and nothing else may have moved.
 *
 * Its first 248 learners (2027-01-01) found three recorded facts a recalculation rewrote (the first study's prediction and
 * its gap, the interval in force before a review) and days the pilot toolkit counted in the wrong time zone.
 *
 * Each learner's research export goes to app/build/random-use, where tools/pilot/analyze.py replays every review in it
 * (CI does). The learners are the same on every run: a failure names the seed and the last steps, and
 * YADORA_RANDOM_SEEDS=from-to runs others.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RandomUseTest {

    private val day = 86_400_000L
    private val app get() = ApplicationProvider.getApplicationContext<MedReviewApplication>()
    private val repo get() = app.repository
    private val db get() = app.database

    @Test
    fun `whatever a learner does, the library agrees with itself`() {
        val chosen = System.getenv("YADORA_RANDOM_SEEDS")?.split('-')?.let { it[0].toLong()..it[1].toLong() }
        val zone = TimeZone.getDefault()
        val out = File(System.getProperty("user.dir"), "build/random-use").apply { if (chosen == null) deleteRecursively(); mkdirs() }
        try {
            for (seed in chosen ?: 1L..DEFAULT_SEEDS) {
                TimeZone.setDefault(TimeZone.getTimeZone("Asia/Tehran"))
                runBlocking { BackupManager.deleteAllData(app) }
                Learner(seed).live(out)
            }
        } finally {
            TimeZone.setDefault(zone)
            MedScheduler.invalidateLibrary(MedScheduler.BASE_RETENTION)
        }
    }

    private data class Library(
        val units: Map<Long, StudyUnitEntity>,
        val logs: Map<Long, List<ReviewLogEntity>>,
        val events: List<EventLogEntity>,
        val sets: List<MemoryParameterSetEntity>,
    )

    private suspend fun library() = Library(
        units = (db.studyUnitDao().getAllActiveOnce() + db.studyUnitDao().getArchivedOnce() + db.studyUnitDao().getRecentlyDeletedOnce())
            .associateBy { it.id },
        logs = db.reviewLogDao().getAllLogsOnce().groupBy { it.studyUnitId }.mapValues { it.value.sortedWith(REVIEW_HISTORY_ORDER) },
        events = db.eventLogDao().getAll(),
        sets = db.memoryParameterSetDao().getAll(),
    )

    private inner class Learner(private val seed: Long) {
        // Neighbouring seeds give Kotlin's generator correlated first draws: mix them (SplitMix64).
        private val rnd = Random(mix(seed))
        private val start = java.time.LocalDate.of(2025, 10, 28).atTime(20, 0).atZone(ZoneId.of("Asia/Tehran")).toInstant().toEpochMilli()
        private var now = start
        private val travels = seed % 3 == 0L
        private val clockGoesBack = seed % 3 == 1L
        private val steps = ArrayList<String>()
        private val everMerged = HashSet<Long>()
        private var lastRated: Pair<MedReviewRepository.RatedReview, List<ReviewLogEntity>>? = null
        private var earlierPreview: MedScheduler.MemoryModelSnapshot? = null
        private var made = 0

        private fun <T> List<T>.pick(): T = this[rnd.nextInt(size)]
        private fun chance(p: Double) = rnd.nextDouble() < p
        private val zone get() = ZoneId.systemDefault()

        fun live(out: File) {
            try {
                runBlocking {
                    TimeZoneLog.recordIfChanged(app, now = start)
                    repeat(4) { add() }
                    // Not for a traveller: FSRS-5 kept no day counts, so the app counts them where the topic crosses to FSRS-6,
                    // and the toolkit where each review was made.
                    if (!travels && chance(0.5)) legacyTopic()
                    repeat(STEPS) { step() }
                    finish(out)
                }
            } catch (e: Throwable) {
                throw AssertionError("seed $seed after ${steps.size} steps: ${e.message}\n" + steps.takeLast(25).joinToString("\n"), e)
            }
        }

        private suspend fun step() {
            now += (rnd.nextDouble() * (if (chance(0.1)) 12 else 2) * day).toLong().coerceAtLeast(60_000L)
            val before = library()
            val active = before.units.values.filter { !it.archived && it.deletedAt == null }
            val archived = before.units.values.filter { it.archived && it.deletedAt == null }
            val trash = before.units.values.filter { it.deletedAt != null }
            val withHistory = before.units.values.filter { it.deletedAt == null && it.id in before.logs }
            when (rnd.nextInt(104)) {
                in 0..7 -> if (active.size < 14) add()
                in 8..52 -> if (active.isNotEmpty()) rate(pickForReview(active), before)
                in 53..58 -> if (active.isNotEmpty()) notToday(active.pick(), before)
                in 59..66 -> if (active.isNotEmpty()) edit(active.pick(), before)
                in 67..74 -> if (withHistory.isNotEmpty()) correct(withHistory.pick(), before)
                in 75..77 -> if (active.isNotEmpty()) only(active.pick(), before, "archive") { repo.archiveUnits(listOf(it)) }
                in 78..80 -> if (archived.isNotEmpty()) only(archived.pick(), before, "unarchive") { repo.unarchiveUnit(it) }
                in 81..82 -> if (archived.isNotEmpty()) only(archived.pick(), before, "delete") { repo.softDeleteUnits(listOf(it)) }
                in 83..84 -> if (trash.isNotEmpty()) only(trash.pick(), before, "restore from trash") { repo.restoreDeletedUnit(it) }
                85 -> purge(before)
                in 86..88 -> merge(active, before)
                in 89..90 -> personalModel(before)
                91 -> newTarget()
                in 92..93 -> if (travels) travel()
                in 94..95 -> if (clockGoesBack) { now -= (rnd.nextDouble() * 3 * day).toLong(); steps += "clock set back" }
                in 96..97 -> replay(withHistory, before)
                in 98..99 -> lateUndo(before)
                100 -> backupAndRestore()
                in 101..102 -> notTodayForAll(before)
                else -> look(before)
            }
            check(library())
        }

        private fun pickForReview(active: List<StudyUnitEntity>): StudyUnitEntity {
            val due = active.filter { it.nextReviewAt <= now }
            return if (due.isNotEmpty() && chance(0.75)) due.pick() else active.pick()
        }

        private suspend fun add() {
            val studied = if (chance(0.25)) now - rnd.nextInt(1, 6) * day else now
            val seedState = MedScheduler.firstStudy(UnderstandingRating.Partial, highYield = false).state
            val id = repo.insertUnit(
                StudyUnitEntity(
                    title = "Topic ${++made}", studyType = "Topic", highYield = chance(0.2), stability = seedState.stability,
                    difficulty = seedState.difficulty, retrievability = 1.0, state = "New", studiedAt = studied, createdAt = now, updatedAt = now,
                    nextReviewAt = studied, modelDueAt = studied, currentIntervalDays = 0.0, memoryModel = MedScheduler.CURRENT_MODEL.id,
                )
            )
            steps += "add $id"
        }

        /** A topic last reviewed before FSRS-6 went live: its row and logs as an old build left them. */
        private suspend fun legacyTopic() {
            val studied = now - 60 * day
            val fsrs5 = MedScheduler.MemoryModel.FSRS_5.id
            val id = repo.insertUnit(
                StudyUnitEntity(
                    title = "Topic ${++made} (old)", studyType = "Topic", studiedAt = studied, createdAt = studied, nextReviewAt = studied,
                    modelDueAt = studied, memoryModel = fsrs5,
                )
            )
            var at = studied + 3_600_000L
            repeat(rnd.nextInt(1, 5)) { i ->
                repo.insertReviewLog(
                    ReviewLogEntity(
                        studyUnitId = id, reviewedAt = at, memoryRating = ratings.pick().name, understandingRating = "Clear",
                        previousIntervalDays = 0.0, nextIntervalDays = 1.0, previousState = "New", nextState = "Learning",
                        logType = if (i == 0) "FIRST_STUDY" else "RECALL", schedulerVersion = fsrs5, schedulerPolicyVersion = "YADORA-4",
                        wasImportantAtReview = 0, desiredRetentionAtReview = 0.9,
                    )
                )
                at += (rnd.nextDouble(1.0, 12.0) * day).toLong()
            }
            repo.replayHistory(id) // what the old build had computed from these answers
            assertEquals(fsrs5, repo.getUnitById(id)!!.memoryModel)
            steps += "legacy topic $id"
        }

        private suspend fun rate(unit: StudyUnitEntity, before: Library) {
            repo.refreshMemoryModel(recalibrate = true) // what opening the review screen does
            val at = if (chance(0.15)) {
                val earliest = ReviewDay.earliestForRating(unit.lastReviewedAt, unit.studiedAt, now, zone)
                val back = java.time.temporal.ChronoUnit.DAYS.between(earliest, ReviewDay.day(now, zone)).toInt()
                ReviewDay.timeForRating(ReviewDay.day(now, zone).minusDays(rnd.nextInt(0, back + 1).toLong()), now, unit.lastReviewedAt, zone)
            } else now
            val memory = ratings.pick()
            val understanding = understandings.pick()
            val questions = if (chance(0.3)) rnd.nextInt(1, 21) else null
            val preview = MedScheduler.snapshot()
            val shown = repo.projectOntoCurrentModel(unit)
            val promised = previewReturnDays(shown, at, memory, understanding, repo.unrepairedStreak(unit.id), preview)
            earlierPreview?.takeIf { it.library !== preview.library || !it.active.sameAs(preview.active) }?.let { old ->
                steps += "rate ${unit.id} on an old preview"
                assertRefused(before) { rateFrom(unit, at, memory, understanding, old) }
            }
            earlierPreview = preview
            steps += "rate ${unit.id} $memory/$understanding at ${at - start}"
            val rated = repo.rateUnit(
                unit.id, at, memory, understanding, methods = if (questions != null) setOf(ReviewMethod.Questions) else emptySet(),
                questionsCorrect = questions?.let { rnd.nextInt(0, it + 1) }, questionsTotal = questions,
                sessionKind = SessionKind.entries.pick(), reviewDurationMs = 1_000, studyMinutes = (StudyMinutes.CHOICES + StudyMinutes.NOT_GIVEN).pick(),
                loggedAt = now, preview = preview, previewed = unit,
            )
            assertNotNull("the topic is active, so it can be rated", rated)
            val after = library()
            assertEquals("what Undo goes back to is the stored row", unit, rated!!.before)
            assertEquals("what was reported is what was stored", rated.after, after.units[unit.id])
            assertEquals("the button's date is the topic's date", at + (promised * day).toLong(), after.units.getValue(unit.id).nextReviewAt)
            assertEquals("one log more", before.logs[unit.id].orEmpty().size + 1, after.logs.getValue(unit.id).size)
            assertEquals("saved last", rated.logId, after.logs.getValue(unit.id).last().id)
            othersUntouched(before, after, setOf(unit.id))
            if (chance(0.25)) {
                assertTrue("nothing happened since, so Undo works", repo.undoReview(rated))
                steps += "undo"
                assertEquals("Undo leaves the library as it was", before, library())
                assertTrue("once", !repo.undoReview(rated))
                assertEquals(before, library())
            } else {
                lastRated = rated to after.logs.getValue(unit.id)
                // A second screen still shows the topic as it was before this review.
                if (chance(0.1)) assertRefused(after) { rateFrom(unit, now, memory, understanding, preview) }
            }
        }

        private suspend fun rateFrom(
            shown: StudyUnitEntity, at: Long, memory: MemoryRating, understanding: UnderstandingRating, preview: MedScheduler.MemoryModelSnapshot,
        ) = repo.rateUnit(
            shown.id, at, memory, understanding, sessionKind = SessionKind.TOPIC, reviewDurationMs = 1_000, loggedAt = now,
            preview = preview, previewed = shown,
        )

        private suspend fun assertRefused(library: Library, rate: suspend () -> Any?) {
            val refused = runCatching { rate() }.exceptionOrNull()
            assertTrue("an answer to what the screen no longer holds is not saved: $refused", refused is MedReviewRepository.StaleModelPreview)
            assertEquals(library, library())
        }

        /** Undo from a screen left open while other things happened: all of it, or nothing. */
        private suspend fun lateUndo(before: Library) {
            val (rated, logsThen) = lastRated ?: return
            lastRated = null
            val id = rated.before.id
            val untouched = before.units[id] == rated.after && before.logs[id] == logsThen
            val undone = repo.undoReview(rated)
            steps += "late undo of log ${rated.logId} on $id: $undone"
            val after = library()
            if (untouched) assertTrue("nothing happened to it since", undone)
            if (undone) {
                assertEquals("its review is gone", before.logs.getValue(id).dropLast(1), after.logs[id].orEmpty())
                assertEquals("its schedule is back", memoryOf(rated.before), memoryOf(after.units.getValue(id)))
                assertEquals("other topics", before.units - id, after.units - id)
                assertEquals("other histories", before.logs - id, after.logs - id)
            } else assertEquals("refused, so nothing moved", before, after)
        }

        private suspend fun notToday(unit: StudyUnitEntity, before: Library) {
            val until = ReviewDay.day(now, zone).plusDays(1).atTime(8, 0).atZone(zone).toInstant().toEpochMilli()
            steps += "not today ${unit.id}"
            repo.procrastinateUnit(unit.id, until)
            val after = library()
            othersUntouched(before, after, setOf(unit.id))
            val row = after.units.getValue(unit.id)
            assertTrue("never sooner", row.nextReviewAt >= unit.nextReviewAt)
            assertEquals("not a review", memoryOf(unit), memoryOf(row))
            assertEquals(before.logs, after.logs)
        }

        /** The reminder's "Not today": every due review goes to tomorrow morning, a first rating stays due. */
        private suspend fun notTodayForAll(before: Library) {
            val today = ReviewDay.day(now, zone)
            val endOfToday = today.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli() - 1
            val tomorrow = today.plusDays(1).atTime(8, 0).atZone(zone).toInstant().toEpochMilli()
            steps += "not today, all"
            db.studyUnitDao().procrastinateAllDue(endOfToday, tomorrow, now)
            val after = library()
            assertEquals(before.logs, after.logs)
            for ((id, was) in before.units) {
                val row = after.units.getValue(id)
                if (!was.archived && was.reviewCount > 0 && was.nextReviewAt <= endOfToday) {
                    assertEquals(tomorrow, row.nextReviewAt)
                    assertEquals("not a review", memoryOf(was), memoryOf(row))
                } else assertEquals("not due, archived or never rated", was, row)
            }
        }

        /** The Edit screen's own Save ([AddUnitViewModel.saveUnit]), with the form filled from the row as it is. */
        private suspend fun edit(unit: StudyUnitEntity, before: Library) {
            val vm = AddUnitViewModel(repo)
            vm.loadUnit(unit.id)
            waitFor("the form") { vm.existingUnit?.id == unit.id }
            val important = if (chance(0.3)) !unit.highYield else unit.highYield
            val studied = if (chance(0.25)) unit.studiedAt + rnd.nextInt(-4, 3) * day else unit.studiedAt
            val next = if (chance(0.2)) now + rnd.nextInt(0, 30) * day else unit.nextReviewAt
            steps += "edit ${unit.id} important=$important studied=${studied - unit.studiedAt} next=${next - unit.nextReviewAt}"
            var saved = false
            var failed = false
            vm.saveUnit(
                title = unit.title, subjectId = unit.subjectId, systemId = null, studyType = "Topic", prompt = "scope", keyPoints = null,
                notes = "notes ${rnd.nextInt(100)}", source = "", highYield = important, studiedAt = studied, nextReviewAt = next,
                onSaved = { saved = true }, onError = { failed = true }, loadedStudiedAt = unit.studiedAt, loadedNextReviewAt = unit.nextReviewAt,
            )
            waitFor("the save") { saved || failed }
            assertTrue("the save went through", saved)
            val after = library()
            othersUntouched(before, after, setOf(unit.id))
            val row = after.units.getValue(unit.id)
            assertEquals(important, row.highYield)
            if (next != unit.nextReviewAt) assertEquals("the date the learner picked", next, row.nextReviewAt)
            if (unit.reviewCount > 0) {
                assertEquals("the memory state is the ratings', not the form's", unit.stability, row.stability, 0.0)
                assertEquals(unit.reviewCount, row.reviewCount)
                if (next == unit.nextReviewAt) assertTrue("Important never postpones", row.nextReviewAt <= unit.nextReviewAt)
            }
        }

        private suspend fun correct(unit: StudyUnitEntity, before: Library) {
            val logs = before.logs.getValue(unit.id)
            val index = rnd.nextInt(logs.size)
            val log = logs[index]
            val memory = if (chance(0.7)) ratings.pick() else MemoryRating.valueOf(log.memoryRating)
            val understanding = if (chance(0.5)) understandings.pick() else null
            val previous = logs.getOrNull(index - 1)?.reviewedAt
            val next = logs.getOrNull(index + 1)?.reviewedAt
            val range = if (chance(0.4)) ReviewDay.correctionRange(previous, next, now, zone) else null
            val moved = range?.let {
                val days = java.time.temporal.ChronoUnit.DAYS.between(it.start, it.endInclusive).coerceAtMost(40)
                ReviewDay.timeForCorrection(it.endInclusive.minusDays(rnd.nextLong(0, days + 1)), log.reviewedAt, previous, next, now, zone)
            }
            steps += "correct ${unit.id} log ${log.id} (${index + 1} of ${logs.size}) ${log.memoryRating}>$memory ${log.understandingRating}>$understanding moved=${moved?.minus(log.reviewedAt)}"
            repo.editReviewRating(unit.id, log.id, memory, understanding, newReviewedAt = moved, now = now)
            val after = library()
            othersUntouched(before, after, setOf(unit.id))
            val corrected = after.logs.getValue(unit.id)
            assertEquals("the same reviews", logs.map { it.id }, corrected.map { it.id })
            assertEquals(memory.name, corrected[index].memoryRating)
            if (understanding != null) assertEquals(understanding.name, corrected[index].understandingRating)
            assertEquals(moved ?: log.reviewedAt, corrected[index].reviewedAt)
            for (i in logs.indices) if (i != index) {
                assertEquals("another answer", logs[i].memoryRating to logs[i].understandingRating, corrected[i].memoryRating to corrected[i].understandingRating)
                assertEquals(logs[i].reviewedAt, corrected[i].reviewedAt)
            }
        }

        private suspend fun only(unit: StudyUnitEntity, before: Library, what: String, action: suspend (Long) -> Unit) {
            steps += "$what ${unit.id}"
            action(unit.id)
            val after = library()
            othersUntouched(before, after, setOf(unit.id))
            assertEquals("$what is not a review", memoryOf(unit), memoryOf(after.units.getValue(unit.id)))
            assertEquals(before.logs, after.logs)
        }

        private suspend fun purge(before: Library) {
            val gone = before.units.values.filter { it.deletedAt != null }.map { it.id }.toSet()
            steps += "purge $gone"
            repo.purgeExpiredDeleted(graceMillis = -60_000L)
            val after = library()
            assertEquals(before.units.keys - gone, after.units.keys)
            assertEquals(before.logs - gone, after.logs)
            othersUntouched(before, after, gone)
        }

        private suspend fun merge(active: List<StudyUnitEntity>, before: Library) {
            val chosen = active.shuffled(rnd).take(rnd.nextInt(2, 4))
            if (chosen.size < 2) return
            val keep = chosen.first()
            val others = chosen.drop(1)
            steps += "merge ${others.map { it.id }} into ${keep.id}"
            val merged = repo.mergeUnits(keep.id, others.map { it.id })
            val after = library()
            assertEquals(merged, after.units[keep.id])
            everMerged += keep.id
            othersUntouched(before, after, chosen.map { it.id }.toSet())
            assertEquals("no review is lost", chosen.flatMap { before.logs[it.id].orEmpty() }.map { it.id }.sorted(), after.logs[keep.id].orEmpty().map { it.id })
            assertEquals("the earliest date", chosen.minOf { it.nextReviewAt }, merged!!.nextReviewAt)
            for (o in others) {
                assertNotNull(after.units.getValue(o.id).deletedAt)
                assertNull(after.logs[o.id])
            }
        }

        private suspend fun personalModel(before: Library) {
            if (before.sets.any { it.status == MemoryParameterSetEntity.ACTIVE } && chance(0.6)) {
                steps += "personal model off"
                repo.useDefaultMemoryModel(now)
            } else {
                steps += "personal model adopted"
                val stretch = rnd.nextDouble(0.5, 1.0)
                val w = Fsrs6Parameters.DEFAULT_WEIGHTS.copyOf().also { for (i in 0..3) it[i] *= stretch; it[20] = rnd.nextDouble(0.12, 0.4) }
                repo.inTransaction {
                    db.memoryParameterSetDao().retireActive(now)
                    db.memoryParameterSetDao().insert(
                        MemoryParameterSetEntity(
                            createdAt = now, status = MemoryParameterSetEntity.ACTIVE, weights = Fsrs6Optimizer.encode(w), comparedWithSetId = 0,
                            availableReviews = 700, trainReviews = 560, testReviews = 140, currentLogLoss = 0.36, candidateLogLoss = 0.33,
                            currentRmseBins = 0.09, candidateRmseBins = 0.05, currentAuc = 0.70, candidateAuc = 0.73, zScore = 6.0, activatedAt = now,
                        )
                    )
                }
                repo.refreshMemoryModel()
            }
            val after = library()
            assertEquals("no topic moves", before.units, after.units)
            assertEquals(before.logs, after.logs)
        }

        private fun newTarget() {
            MedScheduler.userRetention = rnd.nextInt(85, 98) / 100.0
            app.getSharedPreferences("medreview_settings", 0).edit().putFloat("desired_retention", MedScheduler.userRetention.toFloat()).commit()
            MedScheduler.userRetention = app.getSharedPreferences("medreview_settings", 0).getFloat("desired_retention", 0.9f).toDouble()
            steps += "target ${MedScheduler.userRetention}"
        }

        private suspend fun travel() {
            TimeZone.setDefault(TimeZone.getTimeZone(listOf("Asia/Tehran", "Europe/Berlin", "America/Los_Angeles", "Pacific/Auckland").pick()))
            TimeZoneLog.recordIfChanged(app, now = now)
            steps += "in ${TimeZone.getDefault().id}"
        }

        /** Recomputing a history that nobody corrected changes nothing. */
        private suspend fun replay(withHistory: List<StudyUnitEntity>, before: Library) {
            val unit = withHistory.filter { u ->
                // A merge's average is not what a replay of the answers gives.
                u.id !in everMerged
            }.ifEmpty { return }.pick()
            steps += "replay ${unit.id}"
            repo.replayHistory(unit.id)
            val after = library()
            othersUntouched(before, after, setOf(unit.id))
            assertEquals("the row", unit, after.units.getValue(unit.id).copy(updatedAt = unit.updatedAt))
            val logs = before.logs.getValue(unit.id)
            // Older rows of a topic that crossed to another weight set take that set's numbers, as a correction gives them.
            if (logs.all { it.parameterSetId == unit.parameterSetId && it.schedulerVersion == unit.memoryModel }) {
                assertEquals("the reviews", "", differences(logs, after.logs.getValue(unit.id)))
            }
        }

        private suspend fun backupAndRestore() {
            steps += "backup and restore"
            val before = library()
            val file = BackupManager.buildBackupJson(app)
            BackupManager.restoreFromJson(app, file)
            lastRated?.let { (rated, _) -> assertTrue("a screen from before the restore cannot undo into it", !repo.undoReview(rated)) }
            lastRated = null
            assertEquals("the same library comes back", before, library())
            assertEquals("and the same file", withoutClock(file), withoutClock(BackupManager.buildBackupJson(app)))
            TimeZoneLog.recordIfChanged(app, now = now) // as the next app start does
        }

        /** Everything that only reads. */
        private suspend fun look(before: Library) {
            steps += "look"
            repo.todayPlan(rnd.nextInt(1, 20), now)
            repo.reviewAheadQueue(now)
            AnalyticsExporter.buildJson(app)
            BackupManager.buildBackupJson(app)
            repo.refreshMemoryModel(recalibrate = true)
            val scale = MedScheduler.calibrationScale
            assertTrue("the calibration shortens and never lengthens: $scale", scale in 0.5..1.0)
            assertEquals(before, library())
            optimizerReadsTheSameMemory(before)
        }

        /** The histories the personal model learns from lead to the states the scheduler stored. */
        private suspend fun optimizerReadsTheSameMemory(library: Library) {
            val owner = library.logs.values.flatten().associate { it.id to it.studyUnitId }
            val weights = library.sets.associate { it.id to Fsrs6Optimizer.decode(it.weights) }
            for (h in repo.trainingHistories()) {
                val unit = library.units.getValue(owner.getValue(h.validationOrder.last()))
                if (unit.memoryModel != MedScheduler.CURRENT_MODEL.id) continue
                val p = Fsrs6Parameters(weights = weights[unit.parameterSetId] ?: Fsrs6Parameters.DEFAULT_WEIGHTS)
                fun grade(i: Int) = Grade.entries.first { it.value == h.grades[i] }
                var s = Fsrs6.initialState(grade(0), p)
                for (i in 1 until h.grades.size) s = Fsrs6.nextState(s, h.elapsedDays[i], grade(i), p, h.floorHard[i])
                assertEquals("topic ${unit.id}: stability", unit.stability, s.stability, 1e-9 * unit.stability)
                assertEquals("topic ${unit.id}: difficulty", unit.difficulty, s.difficulty, 1e-9)
            }
        }

        private fun othersUntouched(before: Library, after: Library, changed: Set<Long>) {
            assertEquals("other topics", before.units - changed, after.units - changed)
            assertEquals("other histories", before.logs - changed, after.logs - changed)
            assertEquals("nothing already recorded is rewritten", before.events, after.events.filter { e -> e.id <= (before.events.maxOfOrNull { it.id } ?: 0L) })
        }

        private fun memoryOf(u: StudyUnitEntity) =
            listOf(u.stability, u.difficulty, u.retrievability, u.state, u.reviewCount, u.lapseCount, u.lastReviewedAt, u.modelDueAt, u.understandingDueAt, u.memoryModel, u.parameterSetId)

        private fun check(library: Library) {
            val readable = library.sets.filter { it.status != MemoryParameterSetEntity.REJECTED }.map { it.id }.toSet() + 0L
            for (u in library.units.values) {
                val logs = library.logs[u.id].orEmpty()
                val graded = logs.filterIndexed { i, l -> i == 0 || l.logType != "FIRST_STUDY" }
                val at = "topic ${u.id}"
                assertEquals("$at: reviews counted", graded.size, u.reviewCount)
                assertEquals("$at: lapses counted", graded.count { it.memoryRating == "Forgot" }, u.lapseCount)
                assertEquals("$at: rated or not", graded.isEmpty(), u.lastReviewedAt == null)
                assertEquals("$at: its date", u.deferredUntil ?: listOfNotNull(u.modelDueAt, u.understandingDueAt).min(), u.nextReviewAt)
                assertTrue("$at: stability ${u.stability}", u.stability.isFinite() && u.stability > 0)
                assertTrue("$at: difficulty ${u.difficulty}", u.difficulty in 1.0..10.0)
                assertTrue("$at: recall ${u.retrievability}", u.retrievability in 0.0..1.0)
                assertTrue("$at: interval ${u.currentIntervalDays}", u.currentIntervalDays in 0.0..MedScheduler.MAX_INTERVAL_DAYS * 1.05)
                assertTrue("$at: weight set ${u.parameterSetId}", u.parameterSetId in readable)
                assertTrue("$at: the first review is the only seed", graded.drop(1).none { it.logType == "FIRST_STUDY" })
                for (l in logs) assertTrue("$at log ${l.id}: $l", l.retrievabilityAtReview in 0.0..1.0 && l.elapsedDays >= 0 && l.parameterSetId in readable)
            }
            assertTrue("no review without its topic", library.units.keys.containsAll(library.logs.keys))
            // Each review saved by this build kept its first prediction and its entry in the growth record.
            val saved = library.logs.values.flatten().filter { it.loggedAt > 0 }.map { it.id }
            for (type in listOf("REVIEW_FORECAST", "STUDY_ACTION")) {
                val of = library.events.filter { it.type == type }.groupingBy { it.detail!!.removePrefix("log=").substringBefore(' ').toLong() }.eachCount()
                assertTrue("one $type per review", saved.all { of[it] == 1 })
            }
        }

        private suspend fun finish(out: File) {
            val text = AnalyticsExporter.buildJson(app)
            val issues = JSONObject(text).getJSONObject("consistency")
            assertEquals("the export's self-check: $issues", 0, issues.getInt("issueCount"))
            File(out, "learner_%03d.json".format(seed)).writeText(text)
            backupAndRestore()
        }

        private fun waitFor(what: String, done: () -> Boolean) {
            val end = System.currentTimeMillis() + 15_000
            while (!done()) {
                shadowOf(Looper.getMainLooper()).idle()
                if (System.currentTimeMillis() > end) throw AssertionError("timed out waiting for $what")
                Thread.sleep(1)
            }
        }
    }

    /** What changed between two versions of the same rows, field by field: a whole row printed twice hides it. */
    private fun differences(before: List<ReviewLogEntity>, after: List<ReviewLogEntity>): String =
        if (before.map { it.id } != after.map { it.id }) "${before.map { it.id }} became ${after.map { it.id }}"
        else before.zip(after).filter { (a, b) -> a != b }.joinToString("; ") { (a, b) ->
            val x = a.toString().removeSuffix(")").split(", ")
            val y = b.toString().removeSuffix(")").split(", ")
            "log ${a.id} (${a.logType}): " + x.zip(y).filter { it.first != it.second }.joinToString { "${it.first} became ${it.second}" }
        }

    private fun withoutClock(backup: String) = JSONObject(backup).apply { remove("exportedAt"); remove("createdAt") }.toString()

    private companion object {
        const val DEFAULT_SEEDS = 16L
        const val STEPS = 150
        val ratings = listOf(
            MemoryRating.Forgot, MemoryRating.Hard, MemoryRating.Hard, MemoryRating.Good, MemoryRating.Good, MemoryRating.Good, MemoryRating.Easy,
        )
        val understandings = listOf(UnderstandingRating.Clear, UnderstandingRating.Clear, UnderstandingRating.Partial, UnderstandingRating.Confused)

        fun mix(seed: Long): Long {
            var z = seed * -0x61c8864680b583ebL
            z = (z xor (z ushr 30)) * -0x40a7b892e31b1a47L
            z = (z xor (z ushr 27)) * -0x6b2fb644ecceee15L
            return z xor (z ushr 31)
        }
    }
}
