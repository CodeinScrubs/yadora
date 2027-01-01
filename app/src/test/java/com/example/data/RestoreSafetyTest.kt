package com.example.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.MedReviewApplication
import com.example.data.local.entity.StudyUnitEntity
import com.example.data.repository.MedReviewRepository
import com.example.domain.model.MemoryRating
import com.example.domain.model.SessionKind
import com.example.domain.model.UnderstandingRating
import com.example.domain.srs.MedScheduler
import com.example.notifications.TopicNotifications
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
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
 * What an outside audit of 1.1.1 found in backup and restore (2026-12-27), each reproduced against the code before it was
 * fixed. One rule runs through all of them: a restore replaces everything or nothing, and what it replaced can come back.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RestoreSafetyTest {

    private val app get() = ApplicationProvider.getApplicationContext<MedReviewApplication>()
    private val repo get() = app.repository
    private val dao get() = app.database.studyUnitDao()
    private val day = 86_400_000L
    private val base = 1_768_046_400_000L // 2026-01-10, noon UTC
    private val safetyCopy get() = app.filesDir.resolve("last_before_restore_backup.json")
    private val previousCopy get() = app.filesDir.resolve("last_before_restore_backup.json.previous")

    @Before fun empty() { runBlocking { BackupManager.deleteAllData(app); repo.refreshMemoryModel(true) } }

    @After fun defaults() { MedScheduler.userRetention = 0.90 }

    private suspend fun topic(title: String, notes: String? = null, prompt: String? = null, at: Long = base): Long = repo.insertUnit(
        StudyUnitEntity(
            title = title, notes = notes, recallPrompt = prompt, studyType = "Topic", createdAt = at, studiedAt = at,
            updatedAt = at, nextReviewAt = at, modelDueAt = at, memoryModel = "FSRS-6",
        )
    )

    private suspend fun rate(id: Long, at: Long = base) = repo.rateUnit(
        id, at, MemoryRating.Good, UnderstandingRating.Clear, sessionKind = SessionKind.TOPIC, reviewDurationMs = 1000,
    )!!

    private suspend fun refusal(json: String): Throwable? = runCatching { BackupManager.restoreFromJson(app, json) }.exceptionOrNull()
    private suspend fun titles() = dao.getAllActiveOnce().map { it.title }.sorted()

    /** `{"studyUnits":[]}` was a valid backup and replaced a whole library with nothing. */
    @Test
    fun `a file without topics does not replace a library that has some`() = runBlocking {
        topic("Keep me")
        val wholeButEmpty = JSONObject(BackupManager.buildBackupJson(app)).put("studyUnits", JSONArray()).toString()
        for (json in listOf("""{"studyUnits":[]}""", wholeButEmpty)) {
            assertTrue(refusal(json) is BackupManager.NoTopics)
            assertEquals(listOf("Keep me"), titles())
            assertFalse("and it made no safety copy", safetyCopy.exists())
        }
        BackupManager.deleteAllData(app)
        assertEquals("an empty app may take an empty file", 0, BackupManager.restoreFromJson(app, wholeButEmpty))
    }

    /** The list of required fields is only right while it is exactly what the writer writes. */
    @Test
    fun `the required fields are the ones the writer writes`() = runBlocking {
        val id = topic("A", notes = "n", prompt = "p")
        rate(id)
        repo.insertSubject("Cardiology")
        app.database.categoryDao().insertSystem(com.example.data.local.entity.SystemEntity(name = "Heart"))
        app.database.memoryParameterSetDao().insert(
            com.example.data.local.entity.MemoryParameterSetEntity(
                createdAt = base, status = "REJECTED",
                weights = com.example.domain.srs.Fsrs6Optimizer.encode(com.example.domain.srs.Fsrs6Parameters.DEFAULT_WEIGHTS),
                comparedWithSetId = 0, availableReviews = 700, trainReviews = 560, testReviews = 140, currentLogLoss = 0.36,
                candidateLogLoss = 0.37, currentRmseBins = 0.09, candidateRmseBins = 0.09, currentAuc = 0.7, candidateAuc = 0.7,
                zScore = -1.0,
            )
        )
        val file = JSONObject(BackupManager.buildBackupJson(app))
        for (section in BackupSchema.SECTIONS) {
            val written = file.getJSONArray(section).getJSONObject(0).keys().asSequence().toSet()
            assertEquals(section, written, BackupSchema.fields(section))
        }
        assertEquals("and its own file restores", 1, BackupManager.restoreFromJson(app, file.toString()))
    }

    /**
     * A missing field took its default: without `reviewCount` a topic came back as never rated, without `memoryModel` as
     * FSRS-5 with an FSRS-6 stability, without `title` as a blank row.
     */
    @Test
    fun `a current file that lacks a field or holds the wrong kind is refused`() = runBlocking {
        val id = topic("Keep me")
        rate(id)
        val good = BackupManager.buildBackupJson(app)
        var refused = 0
        for (section in listOf("studyUnits", "reviewLogs", "eventLogs")) for (field in BackupSchema.fields(section)) {
            for (damage in listOf<(JSONObject) -> Unit>({ it.remove(field) }, { it.put(field, if (it.opt(field).let { v -> v is String || v is Boolean }) 7 else true) })) {
                val bad = JSONObject(good)
                damage(bad.getJSONArray(section).getJSONObject(0))
                assertTrue("$section.$field", refusal(bad.toString()).let { it is IllegalArgumentException || it is org.json.JSONException })
                refused++
            }
        }
        for (section in BackupSchema.SECTIONS) {
            assertNotNull("without $section", refusal(JSONObject(good).apply { remove(section) }.toString()))
        }
        assertTrue(refused > 60)
        assertEquals(listOf("Keep me"), titles())
        assertEquals(1, app.database.reviewLogDao().getLogsForUnitOnce(id).size)

        // An older format did not have every field: those keep their defaults.
        val older = JSONObject(good).put("backupVersion", 9)
        older.getJSONArray("reviewLogs").getJSONObject(0).apply { remove("studyMinutes"); remove("loggedAt") }
        assertEquals(1, BackupManager.restoreFromJson(app, older.toString()))
        assertEquals(-1, app.database.reviewLogDao().getLogsForUnitOnce(id).single().studyMinutes)
    }

    /** A review saved while the file was being read was in neither the restored library nor the copy made before it. */
    @Test
    fun `a review saved while a backup is being read stops the restore`() = runBlocking {
        val id = topic("Keep me")
        val file = BackupManager.buildBackupJson(app)
        assertEquals(1, BackupManager.restoreFromJson(app, file))
        val earlierCopy = safetyCopy.readText()

        var rated = false
        val input = object : java.io.ByteArrayInputStream(file.toByteArray()) {
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (!rated) { rated = true; runBlocking { rate(id) } }
                return super.read(b, off, len)
            }
        }
        val stopped = runCatching {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { BackupManager.restoreFromStream(app, input) }
        }.exceptionOrNull()
        assertTrue("$stopped", rated && stopped is BackupManager.ChangedMeanwhile)
        assertEquals("the review is still there", 1, app.database.reviewLogDao().getLogsForUnitOnce(id).size)
        assertEquals("and so is the copy from before the last restore that did happen", earlierCopy, safetyCopy.readText())
        assertFalse(previousCopy.exists())
        assertEquals("trying again works, and keeps the review in the copy", 1, BackupManager.restoreFromJson(app, file))
        assertEquals(1, JSONObject(safetyCopy.readText()).getJSONArray("reviewLogs").length())
    }

    /** The copy of the replaced library was made and never offered: no one but the app can read its private files. */
    @Test
    fun `the library a restore replaced can be brought back, and forth`() = runBlocking {
        topic("Old library")
        val old = BackupManager.buildBackupJson(app)
        BackupManager.deleteAllData(app)
        assertNull("nothing to bring back yet", BackupManager.beforeLastRestore(app))
        val mine = topic("Mine")
        rate(mine)
        topic("Mine too")

        BackupManager.restoreFromJson(app, old)
        assertEquals(listOf("Old library"), titles())
        assertEquals(2, BackupManager.beforeLastRestore(app)!!.topics)

        assertEquals(2, BackupManager.undoLastRestore(app))
        assertEquals(listOf("Mine", "Mine too"), titles())
        assertEquals("with its reviews", 1, app.database.reviewLogDao().getLogsForUnitOnce(mine).size)
        assertEquals(1, BackupManager.undoLastRestore(app))
        assertEquals("undone twice is where one was", listOf("Old library"), titles())
        assertFalse(app.cacheDir.resolve("undo_restore.json").exists())

        BackupManager.deleteAllData(app)
        assertNull("deleting all data deletes the copy too", BackupManager.beforeLastRestore(app))
        assertFalse(safetyCopy.exists() || previousCopy.exists())
        BackupManager.restoreFromJson(app, old)
        assertNull("restoring onto an empty app replaced nothing", BackupManager.beforeLastRestore(app))
    }

    /** The limit is on the learner's own words; the reader counted the app's too, so a topic at the limit never came back. */
    @Test
    fun `a topic exactly at the size limit comes back`() = runBlocking {
        val notes = "a".repeat(BackupInput.MAX_RECORD_TEXT_BYTES - 1)
        val id = topic("T", notes = notes)
        val out = java.io.ByteArrayOutputStream()
        assertTrue("the writer says this phone can restore it", BackupManager.writeBackup(app, out))
        assertEquals(1, BackupManager.restoreFromJson(app, out.toString("UTF-8")))
        assertEquals(notes.length, dao.getUnitById(id)!!.notes!!.length)
    }

    /** Two topics that fit made one that no backup could bring back. */
    @Test
    fun `a merge that would grow a topic past the limit changes nothing`() = runBlocking {
        val keep = topic("A", notes = "a".repeat(810_000))
        val other = topic("B", prompt = "b".repeat(760_000))
        rate(other)
        assertTrue(runCatching { repo.mergeUnits(keep, listOf(other)) }.exceptionOrNull() is MedReviewRepository.TextTooLong)
        assertEquals("no review moved", 1, app.database.reviewLogDao().getLogsForUnitOnce(other).size)
        assertNull(dao.getUnitById(other)!!.deletedAt)
        assertNull(dao.getUnitById(keep)!!.recallPrompt)
        assertTrue(app.database.eventLogDao().getAll().none { it.type == RecomputedPredictions.MERGE_EVENT })
    }

    /** A subject's name has no reason to be long, and an endless one made the whole backup unrestorable. */
    @Test
    fun `an endless subject name is cut, and a restore never refuses the app's own file`() = runBlocking {
        topic("A")
        val id = repo.insertSubject("a".repeat(2_000_000))
        val stored = app.database.categoryDao().getAllSubjectsOnce().single { it.id == id }.name
        assertEquals(MedReviewRepository.MAX_SUBJECT_NAME, stored.length)
        assertEquals(1, BackupManager.restoreFromJson(app, BackupManager.buildBackupJson(app)))
    }

    /** Dates before 1970 are negative numbers, and the pickers offer those years: one such topic blocked every restore. */
    @Test
    fun `a study date before 1970 comes back, a missing one is refused`() = runBlocking {
        val in1960 = -314_971_200_000L
        val id = topic("Long ago", at = in1960)
        val file = BackupManager.buildBackupJson(app)
        assertEquals(1, BackupManager.restoreFromJson(app, file))
        assertEquals(in1960, dao.getUnitById(id)!!.studiedAt)
        val zero = JSONObject(file).apply { getJSONArray("studyUnits").getJSONObject(0).put("studiedAt", 0) }.toString()
        assertTrue(refusal(zero) is IllegalArgumentException)
    }

    /** One file must give two phones the same schedule: an unreadable value is dropped, not left at the phone's own. */
    @Test
    fun `a setting of the wrong kind goes back to its default`() = runBlocking {
        topic("A")
        val file = JSONObject(BackupManager.buildBackupJson(app))
        file.getJSONObject("settings").put("desired_retention", "high").put("alarm_mode", "yes").put("exam_name", 5)
        val prefs = app.getSharedPreferences("medreview_settings", Context.MODE_PRIVATE)
        prefs.edit().putFloat("desired_retention", 0.95f).putString("exam_name", "Mine").commit()
        BackupManager.restoreFromJson(app, file.toString())
        assertFalse(prefs.contains("desired_retention"))
        assertFalse(prefs.contains("exam_name"))
        assertEquals(0.90, MedScheduler.userRetention, 1e-6) // kept as a Float
    }

    /** The reminder time and the exam date were checked like a topic's dates, and one bad one refused the whole library. */
    @Test
    fun `a reminder time or an exam date of the wrong kind does not cost the restore`() = runBlocking {
        topic("A")
        val prefs = app.getSharedPreferences("medreview_settings", Context.MODE_PRIVATE)
        prefs.edit().putInt("reminder_hour", 7).putInt("reminder_minute", 30).putLong("exam_date", 1_800_000_000_000L).commit()
        val file = JSONObject(BackupManager.buildBackupJson(app))
        file.getJSONObject("settings").put("reminder_hour", "eight").put("reminder_minute", 30.5).put("exam_date", "June")
        assertEquals(1, BackupManager.restoreFromJson(app, file.toString()))
        for (key in listOf("reminder_hour", "reminder_minute", "exam_date")) assertFalse("$key goes to its default", prefs.contains(key))

        file.getJSONObject("settings").put("reminder_hour", 99).put("reminder_minute", 15.0).put("exam_date", 1_800_000_000_000L)
        assertEquals(1, BackupManager.restoreFromJson(app, file.toString()))
        assertEquals("out of range is brought into it", 23, prefs.getInt("reminder_hour", -1))
        assertEquals("15.0 is a whole number", 15, prefs.getInt("reminder_minute", -1))
        assertEquals(1_800_000_000_000L, prefs.getLong("exam_date", 0L))
        // A topic's own dates stay strict.
        file.getJSONArray("studyUnits").getJSONObject(0).put("nextReviewAt", "soon")
        assertTrue(runCatching { BackupManager.restoreFromJson(app, file.toString()) }.isFailure)
    }

    /** "Every topic is erased" includes the long notes the topic form kept aside, and the folder it was allowed to use. */
    @Test
    fun `delete all data takes the half-written notes and the backup folder's permission`() = runBlocking {
        val drafts = com.example.ui.add.DraftTextSaver(com.example.ui.add.DraftTextSaver.dir(app))
        val saved = drafts.store("a private note ".repeat(3_000))
        assertTrue(drafts.load(saved) != null)
        val folder = android.net.Uri.parse("content://com.android.externalstorage.documents/tree/primary%3AYadora")
        AutoBackup.enable(app, folder)
        assertEquals(1, app.contentResolver.persistedUriPermissions.size)
        BackupManager.deleteAllData(app)
        assertEquals(null, drafts.load(saved))
        assertFalse(AutoBackup.isOn(app))
        assertEquals("the app keeps no access to the folder", 0, app.contentResolver.persistedUriPermissions.size)
    }

    /** Swiped away until the next reminder: after a restore the same id can be another topic. */
    @Test
    fun `a restore forgets which topics were swiped away`() = runBlocking {
        val id = topic("A")
        val file = BackupManager.buildBackupJson(app)
        TopicNotifications.hide(app, id)
        assertEquals(setOf(id), TopicNotifications.hidden(app))
        BackupManager.restoreFromJson(app, file)
        assertEquals(emptySet<Long>(), TopicNotifications.hidden(app))
    }

    /** An Undo is for the review this screen saved. After a restore the same ids can hold the same rows, and are not it. */
    @Test
    fun `undo refuses a review from before a restore`() = runBlocking {
        val id = topic("A")
        val review = rate(id)
        BackupManager.restoreFromJson(app, BackupManager.buildBackupJson(app))
        assertFalse(repo.undoReview(review))
        assertEquals(1, app.database.reviewLogDao().getLogsForUnitOnce(id).size)
        assertTrue("a review made since can be", repo.undoReview(rate(id, base + 3 * day)))
    }
}
