package com.example.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.MedReviewApplication
import com.example.data.local.entity.EventLogEntity
import com.example.data.local.entity.MemoryParameterSetEntity
import com.example.data.local.entity.StudyUnitEntity
import com.example.data.repository.MedReviewRepository
import com.example.domain.model.MemoryRating
import com.example.domain.model.SessionKind
import com.example.domain.model.UnderstandingRating
import com.example.domain.srs.Fsrs6Optimizer
import com.example.domain.srs.Fsrs6Parameters
import com.example.domain.srs.MedScheduler
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * What an outside audit of 1.1.1 found around edits and corrections (2026-12-27): a change of one thing must not undo what
 * the learner had decided about another. Each was reproduced against the code before it was fixed.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ScheduleAfterEditTest {

    private val app get() = ApplicationProvider.getApplicationContext<MedReviewApplication>()
    private val repo get() = app.repository
    private val db get() = app.database
    private val day = 86_400_000L
    private val base = 1_768_046_400_000L // 2026-01-10, noon UTC

    @Before fun empty() { runBlocking { BackupManager.deleteAllData(app); repo.refreshMemoryModel(true) } }

    @After fun defaults() {
        app.getSharedPreferences("medreview_settings", Context.MODE_PRIVATE).edit().clear().commit()
        MedScheduler.activeParameterSet = MedScheduler.DEFAULT_PARAMETER_SET
        MedScheduler.knownParameterSets = emptyMap()
        MedScheduler.calibrationScale = 1.0
    }

    private suspend fun topic(title: String = "A", prompt: String? = null, at: Long = base): Long = repo.insertUnit(
        StudyUnitEntity(
            title = title, recallPrompt = prompt, studyType = "Topic", createdAt = at, studiedAt = at, updatedAt = at,
            nextReviewAt = at, modelDueAt = at, memoryModel = "FSRS-6",
        )
    )

    private suspend fun rate(id: Long, at: Long, memory: MemoryRating = MemoryRating.Good, previewed: StudyUnitEntity? = null) = repo.rateUnit(
        id, at, memory, UnderstandingRating.Clear, sessionKind = SessionKind.TOPIC, reviewDurationMs = 1000, previewed = previewed,
    )!!

    private suspend fun row(id: Long) = repo.getUnitById(id)!!

    /** Everything a schedule consists of. */
    private fun schedule(u: StudyUnitEntity) =
        listOf(u.stability, u.difficulty, u.nextReviewAt, u.modelDueAt, u.understandingDueAt, u.deferredUntil, u.currentIntervalDays, u.reviewCount)

    /** Two screens open on one topic: the second answer was saved as a review of the first, seconds later. */
    @Test
    fun `an answer to a topic rated elsewhere since is not saved`() = runBlocking {
        val id = topic()
        val shown = row(id)
        rate(id, base, previewed = shown)
        val refused = runCatching { rate(id, base + 1000, previewed = shown) }.exceptionOrNull()
        assertTrue("$refused", refused is MedReviewRepository.StaleModelPreview && refused.reviewedMeanwhile)
        assertEquals(1, db.reviewLogDao().getLogsForUnitOnce(id).size)
        rate(id, base + 3 * day, previewed = row(id))
        assertEquals("shown as it is now, it can be rated", 2, db.reviewLogDao().getLogsForUnitOnce(id).size)
    }

    /**
     * Since YADORA-2 a rated topic's schedule counts from its ratings, not from its study date. Moving that date replayed
     * the history all the same, and dropped a date the learner had picked, the Important switch and a merge's average.
     */
    @Test
    fun `a study date moved on a rated topic leaves its schedule alone`() = runBlocking {
        val deferred = topic("Deferred")
        rate(deferred, base); rate(deferred, base + 4 * day)
        repo.updateUnit(row(deferred).let { it.copy(nextReviewAt = it.modelDueAt + 90 * day, deferredUntil = it.modelDueAt + 90 * day) })

        val important = topic("Important")
        rate(important, base); rate(important, base + 4 * day)
        val longer = row(important)
        repo.updateUnit(repo.tightenedForImportant(longer.copy(highYield = true)))
        assertTrue("the switch brought it forward", row(important).modelDueAt < longer.modelDueAt)

        val merged = topic("Merged")
        rate(merged, base); rate(merged, base + 4 * day)
        val copy = topic("Copy")
        rate(copy, base + 3 * day, MemoryRating.Easy)
        repo.mergeUnits(merged, listOf(copy))

        for (id in listOf(deferred, important, merged)) {
            val before = row(id)
            repo.updateUnitMovingStudyDate(before.copy(studiedAt = base - 2 * day))
            val after = row(id)
            assertEquals(before.title, schedule(before), schedule(after))
            assertEquals(base - 2 * day, after.studiedAt)
            assertEquals("the first rating's own day count follows", 2.0, db.reviewLogDao().getLogsForUnitOnce(id).minBy { it.id }.elapsedDays, 0.0)
        }
        // The first rating rates that study, so the study was not after it.
        repo.updateUnitMovingStudyDate(row(deferred).copy(studiedAt = base + 30 * day))
        assertEquals(base, row(deferred).studiedAt)
    }

    /** An unrated topic is due on its study date. The model's own date stayed on the old one under a date the learner set. */
    @Test
    fun `an unrated topic's model date moves with its study date, under the date the learner picked`() = runBlocking {
        val id = topic()
        val picked = base + 40 * day
        repo.updateUnit(row(id).copy(nextReviewAt = picked, deferredUntil = picked))
        repo.updateUnitMovingStudyDate(row(id).copy(studiedAt = base + 7 * day))
        assertEquals(listOf(picked, picked, base + 7 * day), row(id).let { listOf(it.nextReviewAt, it.deferredUntil, it.modelDueAt) })
    }

    /** Correcting an old answer brought a topic forward by the hundred days its learner had put it off. */
    @Test
    fun `a corrected answer keeps the date the learner picked, while it still means something`() = runBlocking {
        val id = topic()
        val first = rate(id, base)
        rate(id, base + 4 * day)
        val far = row(id).modelDueAt + 100 * day
        repo.updateUnit(row(id).copy(nextReviewAt = far, deferredUntil = far))
        repo.editReviewRating(id, first.logId, MemoryRating.Hard, UnderstandingRating.Clear)
        assertEquals(far, row(id).nextReviewAt)
        assertEquals(far, row(id).deferredUntil)

        // Put off by one day, and a corrected answer that brings the topic back later than that: nothing is put off now.
        val near = row(id).modelDueAt + day
        repo.updateUnit(row(id).copy(nextReviewAt = near, deferredUntil = near))
        repo.editReviewRating(id, first.logId, MemoryRating.Easy, UnderstandingRating.Clear)
        assertTrue(row(id).modelDueAt > near)
        assertNull(row(id).deferredUntil)
        assertEquals(row(id).modelDueAt, row(id).nextReviewAt)
    }

    /** The replay gave a topic switched to Important since its last review its longer interval back. */
    @Test
    fun `a corrected answer keeps a topic switched to Important on its shorter interval`() = runBlocking {
        val id = topic()
        val first = rate(id, base)
        rate(id, base + 4 * day)
        repo.updateUnit(repo.tightenedForImportant(row(id).copy(highYield = true)))
        repo.editReviewRating(id, first.logId, MemoryRating.Easy, UnderstandingRating.Clear)
        val after = row(id)
        val target = MedScheduler.effectiveRetention(true)
        val allowed = MedScheduler.scheduledIntervalDays(after.stability, target, MedScheduler.CURRENT_MODEL, after.parameterSetId)
        assertTrue(after.highYield)
        assertTrue("${after.currentIntervalDays} days at most $allowed", (after.modelDueAt - after.lastReviewedAt!!) / day.toDouble() <= allowed + 1e-6)
    }

    /**
     * Switched on under one calibration and corrected under another, the date moved; switched off and on again under a
     * higher target, the longer interval came back (RandomUseTest, 2027-01-01).
     */
    @Test
    fun `a correction that leaves the last review alone leaves the Important interval alone`() = runBlocking {
        for (importantAtReview in listOf(false, true)) {
            val id = topic(at = base)
            repo.updateUnit(row(id).copy(highYield = importantAtReview))
            val first = rate(id, base)
            rate(id, base + 4 * day)
            MedScheduler.calibrationScale = 0.7
            repo.updateUnit(repo.tightenedForImportant(row(id).copy(highYield = true)))
            val before = row(id)
            assertTrue("brought forward", before.currentIntervalDays < db.reviewLogDao().getLogsForUnitOnce(id).maxBy { it.id }.nextIntervalDays)
            repo.editReviewRating(id, first.logId, MemoryRating.Good, UnderstandingRating.Partial)
            assertEquals("only an old understanding changed", schedule(before), schedule(row(id)))
            repo.editReviewRating(id, first.logId, MemoryRating.Easy, UnderstandingRating.Partial)
            val after = row(id)
            val allowed = MedScheduler.scheduledIntervalDays(after.stability, MedScheduler.effectiveRetention(true), MedScheduler.CURRENT_MODEL, after.parameterSetId)
            assertTrue("still Important: ${after.currentIntervalDays} days at most $allowed", after.currentIntervalDays <= allowed + 1e-6)
        }
    }

    /**
     * Which predictions a correction recomputed was read through every merge of the topic, before and after: a second merge
     * of a copy restored from the trash hid the first one's, and a correction made after a merge marked the survivor's own.
     */
    @Test
    fun `a correction is followed through each merge made after it, and no other`() = runBlocking {
        val a = topic("A"); val b = topic("B"); val c = topic("C")
        val first = rate(b, base)
        val later = rate(b, base + 5 * day)
        repo.editReviewRating(b, first.logId, MemoryRating.Hard, UnderstandingRating.Clear)
        repo.mergeUnits(a, listOf(b))
        suspend fun recomputed(id: Long) = RecomputedPredictions.ids(db.reviewLogDao().getLogsForUnitOnce(id), db.eventLogDao().getCorrectionEvents())
        assertEquals(setOf(later.logId), recomputed(a))
        repo.restoreDeletedUnit(b)
        rate(b, base + 8 * day)
        repo.mergeUnits(c, listOf(b))
        assertEquals("still, after the copy went into another topic", setOf(later.logId), recomputed(a))
    }

    @Test
    fun `a copy corrected after its merge marks nothing of the survivor's`() {
        fun event(id: Long, type: String, unit: Long, detail: String) = EventLogEntity(id = id, at = 1000, type = type, unitId = unit, detail = detail)
        fun log(id: Long, unit: Long) = com.example.data.local.entity.ReviewLogEntity(
            id = id, studyUnitId = unit, reviewedAt = id, memoryRating = "Good", understandingRating = "Clear",
            previousIntervalDays = 1.0, nextIntervalDays = 2.0, previousState = "Learning", nextState = "Building",
        )
        val merge = event(1, RecomputedPredictions.MERGE_EVENT, 1, "2")
        val fix = event(2, RecomputedPredictions.EVENT, 2, "log=50 upto=60 memory=Good>Hard understanding=Clear>Clear")
        val logs = listOf(log(55, 1), log(56, 2))
        assertEquals("topic 2 came back from the trash with a history of its own", setOf(56L), RecomputedPredictions.ids(logs, listOf(merge, fix)))
        // Corrected first, then merged: its logs moved to topic 1, and are followed there.
        assertEquals(setOf(55L, 56L), RecomputedPredictions.ids(logs, listOf(fix, merge)))
    }

    /** The scope field exists to tell two topics of one title apart, and did not. */
    @Test
    fun `the same title with another scope is another topic`() = runBlocking {
        topic("Asthma", prompt = "Diagnosis")
        assertFalse(repo.isDuplicate("Asthma", null, "", "", recallPrompt = "Treatment"))
        assertTrue(repo.isDuplicate("asthma ", null, "", "", recallPrompt = " diagnosis"))
        assertTrue("a topic without a scope covers its whole title", repo.isDuplicate("Asthma", null, "", "", recallPrompt = ""))
    }

    /** SQLite takes 999 ids in one statement before Android 12. */
    @Test
    fun `a thousand topics can be merged, corrected and purged at once`() = runBlocking {
        val keep = topic("Keep")
        val ids = repo.inTransaction { (1..1_100).map { topic("Copy $it") } }
        val fixed = rate(ids.last(), base)
        rate(ids.last(), base + 4 * day)
        repo.editReviewRating(ids.last(), fixed.logId, MemoryRating.Hard, UnderstandingRating.Clear)
        assertNotNull(repo.mergeUnits(keep, ids))
        assertEquals("the last one's reviews came along", 2, db.reviewLogDao().getLogsForUnitOnce(keep).size)
        repo.refreshMemoryModel(recalibrate = true)
        repo.inTransaction { ids.forEach { db.studyUnitDao().updateUnit(row(it).copy(deletedAt = 1_000L)) } }
        repo.purgeExpiredDeleted()
        assertEquals("only the survivor is left", 1, db.studyUnitDao().countAllOnce())
    }

    /** The switch said off and the fitted set went on scheduling when Settings was left at once. */
    @Test
    fun `a switched-off personal model stops scheduling even if the switch was interrupted`() = runBlocking {
        val weights = Fsrs6Parameters.DEFAULT_WEIGHTS.copyOf().also { it[2] *= 0.75 }
        val set = db.memoryParameterSetDao().insert(
            MemoryParameterSetEntity(
                createdAt = base, status = MemoryParameterSetEntity.ACTIVE, weights = Fsrs6Optimizer.encode(weights),
                comparedWithSetId = 0, availableReviews = 800, trainReviews = 800, testReviews = 600, currentLogLoss = .4,
                candidateLogLoss = .3, currentRmseBins = .1, candidateRmseBins = .1, currentAuc = .6, candidateAuc = .7,
                zScore = 3.0, activatedAt = base,
            )
        )
        repo.refreshMemoryModel(true)
        assertEquals(set, MedScheduler.activeParameterSet.id)
        // What the switch does, and the daily job again if the process ended before the database was told.
        PersonalModelWorker.finishSwitchOff(app)
        assertNull(db.memoryParameterSetDao().getActive())
        assertEquals(0L, MedScheduler.activeParameterSet.id)
        val events = db.eventLogDao().getAll().size
        PersonalModelWorker.finishSwitchOff(app)
        assertEquals("and only once", events, db.eventLogDao().getAll().size)
    }
}
