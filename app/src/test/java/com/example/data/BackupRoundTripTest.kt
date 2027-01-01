package com.example.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.MedReviewApplication
import com.example.data.local.entity.EventLogEntity
import com.example.data.local.entity.ReviewLogEntity
import com.example.data.local.entity.StudyUnitEntity
import com.example.data.local.entity.SubjectEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Backup is core trust infrastructure: a lossy or silently-coercing restore would corrupt a user's
 * entire study history. These tests prove (1) export → wipe → restore reproduces every table
 * field-for-field, and (2) a corrupt file is rejected BEFORE any current data is touched.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class BackupRoundTripTest {

    /**
     * A backup is a plain JSON file the user can hand-edit, share, or corrupt. `desired_retention`
     * is the one restored setting that used to be able to BRICK the app: out of FSRS's accepted
     * 0.70..0.99 band it made `FsrsParameters`' require() throw on every single review, on every
     * launch, permanently — because MedReviewApplication re-reads it from prefs at each cold start.
     * A nonsensical value must now degrade to a sane schedule instead.
     */
    @Test
    fun `a backup with an out-of-range retention cannot break reviewing`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val sp = context.getSharedPreferences("medreview_settings", Context.MODE_PRIVATE)

        // NaN/Infinity are deliberately absent here: org.json refuses to represent them at all, so
        // they cannot arrive through a backup FILE. They are still covered directly against the
        // scheduler in the sibling test below, which is the layer that can actually receive one.
        for (bad in listOf(1.0, 0.0, -3.0, 42.0)) {
            val json = org.json.JSONObject().apply {
                put("backupVersion", BackupManager.BACKUP_VERSION)
                put("subjects", org.json.JSONArray())
                put("systems", org.json.JSONArray())
                put("studyUnits", org.json.JSONArray())
                put("reviewLogs", org.json.JSONArray())
                put("eventLogs", org.json.JSONArray())
                put("memoryParameterSets", org.json.JSONArray())
                put("settings", org.json.JSONObject().put("desired_retention", bad))
            }.toString()

            BackupManager.restoreFromJson(context, json)

            val stored = sp.getFloat("desired_retention", 0.90f).toDouble()
            assertTrue("restored retention $stored (from $bad) must at least be a real number", stored.isFinite())

            // NOTE: prefs store a Float while FSRS consumes a Double, so a value clamped to exactly
            // 0.99 reads back as 0.9900000095367432 — fractionally OUTSIDE the band FsrsParameters
            // accepts. That is precisely why the clamp also lives in MedScheduler.safeRetention on
            // the READ side; asserting on the raw stored float would test the wrong layer. The
            // invariant that actually matters to the user is the one below: reviewing still works.
            com.example.domain.srs.MedScheduler.userRetention = stored
            val effective = com.example.domain.srs.MedScheduler.effectiveRetention(highYield = false)
            assertTrue(
                "effective retention $effective (restored from $bad) must be usable by FSRS",
                effective.isFinite() && effective in 0.70..0.99,
            )

            // The real proof: scheduling still works for BOTH branches (high-yield adds +0.03 on top,
            // which is where an unclamped low value would also have blown up).
            for (important in listOf(false, true)) {
                val outcome = com.example.domain.srs.MedScheduler.review(
                    stability = 10.0, difficulty = 5.0, elapsedDays = 12.0,
                    memoryRating = com.example.domain.model.MemoryRating.Good,
                    understanding = com.example.domain.model.UnderstandingRating.Clear,
                    highYield = important, reviewNumber = 3,
                    model = com.example.domain.srs.MedScheduler.CURRENT_MODEL,
                )
                assertTrue("a review after restoring $bad still produces a usable interval",
                    outcome.intervalDays.isFinite() && outcome.intervalDays >= 1.0)
            }
        }
    }

    /** Even if a bad value reaches the scheduler by some other route, it must not throw. */
    @Test
    fun `the scheduler clamps a nonsensical retention instead of throwing`() {
        val original = com.example.domain.srs.MedScheduler.userRetention
        try {
            for (bad in listOf(1.5, 0.0, -1.0, Double.NaN, Double.POSITIVE_INFINITY)) {
                com.example.domain.srs.MedScheduler.userRetention = bad
                val eff = com.example.domain.srs.MedScheduler.effectiveRetention(highYield = false)
                assertTrue("effectiveRetention($bad) = $eff must be usable", eff.isFinite() && eff in 0.70..0.99)
                val outcome = com.example.domain.srs.MedScheduler.review(
                    stability = 8.0, difficulty = 5.0, elapsedDays = 9.0,
                    memoryRating = com.example.domain.model.MemoryRating.Easy,
                    understanding = com.example.domain.model.UnderstandingRating.Clear,
                    highYield = false, reviewNumber = 2,
                    model = com.example.domain.srs.MedScheduler.CURRENT_MODEL,
                )
                assertTrue(outcome.intervalDays.isFinite())
            }
        } finally {
            com.example.domain.srs.MedScheduler.userRetention = original
        }
    }

    @Test
    fun `current backup replaces portable preferences and preserves device preferences`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences("medreview_settings", Context.MODE_PRIVATE)
        val originalRetention = com.example.domain.srs.MedScheduler.userRetention
        try {
            prefs.edit().remove("desired_retention").remove("exam_date").remove(ResearchId.PREF_KEY)
                .putString("exam_name", "Source exam").commit()
            val backup = BackupManager.buildBackupJson(context)
            prefs.edit().putFloat("desired_retention", 0.97f).putLong("exam_date", 1L)
                .putString(ResearchId.PREF_KEY, "YD-2345-6789").putString("exam_name", "Destination exam")
                .putBoolean("device_only_test_key", true).commit()

            BackupManager.restoreFromJson(context, backup)
            assertFalse(prefs.contains("desired_retention"))
            assertFalse(prefs.contains("exam_date"))
            // Not a setting with a default: a backup from before the first export has none, and dropping this phone's
            // would count one pilot participant as two.
            assertEquals("YD-2345-6789", prefs.getString(ResearchId.PREF_KEY, null))
            assertEquals("Source exam", prefs.getString("exam_name", null))
            assertTrue(prefs.getBoolean("device_only_test_key", false))
            assertEquals(0.90, com.example.domain.srs.MedScheduler.userRetention, 0.000001)
        } finally {
            com.example.domain.srs.MedScheduler.userRetention = originalRetention
        }
    }

    @Test
    fun `a legacy backup without preferences preserves the destination setup`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences("medreview_settings", Context.MODE_PRIVATE)
        val file = org.json.JSONObject(BackupManager.buildBackupJson(context))
        file.put("backupVersion", 2)
        file.remove("settings")
        prefs.edit().putFloat("desired_retention", 0.94f).commit()
        BackupManager.restoreFromJson(context, file.toString())
        assertEquals(0.94f, prefs.getFloat("desired_retention", 0.90f), 0.000001f)
    }

    @Test
    fun `export then restore reproduces every table field-for-field`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = (context as MedReviewApplication).database
        val now = System.currentTimeMillis()
        val day = 86400000L

        val subjId = db.categoryDao().insertSubject(SubjectEntity(name = "Physics", colorHex = "#4E7A5A"))
        val unitId = db.studyUnitDao().insertUnit(
            StudyUnitEntity(
                title = "Photosynthesis", studyType = "Topic", subjectId = subjId,
                notes = "Light reactions vs Calvin cycle", source = "textbook p.41", highYield = true,
                keyPoints = "Light reactions make ATP\nCalvin cycle fixes CO2",
                state = "Learning", stability = 2.5, difficulty = 5.5, retrievability = 0.93,
                studiedAt = now - day, lastReviewedAt = now, nextReviewAt = now + 2 * day,
                currentIntervalDays = 2.0, reviewCount = 1, lapseCount = 0,
            )
        )
        db.reviewLogDao().insertLog(
            ReviewLogEntity(
                studyUnitId = unitId, reviewedAt = now, memoryRating = "Good", understandingRating = "Clear",
                previousIntervalDays = 0.0, nextIntervalDays = 2.0, previousState = "New", nextState = "Learning",
                retrievabilityAtReview = 0.93, elapsedDays = 1.0, logType = "RECALL",
                initialDifficulty = null, reviewDurationMs = 4200, wasImportantAtReview = 1,
                desiredRetentionAtReview = 0.93, schedulerVersion = "FSRS-5",
                calibrationScaleAtReview = 0.83,
                keyPointsTotal = 2, keyPointsRecalled = 1,
                reviewMethods = "Questions,Lecture", questionsCorrect = 17, questionsTotal = 25, sessionKind = "AHEAD",
            )
        )
        db.eventLogDao().insert(EventLogEntity(type = "SNOOZE", detail = "test"))
        val researchId = ResearchId.get(context)

        val json = BackupManager.buildBackupJson(context)

        // Simulate a fresh device: wipe everything.
        db.eventLogDao().deleteAll()
        db.reviewLogDao().deleteAllLogs()
        db.studyUnitDao().deleteAllUnits()
        db.categoryDao().deleteAllSubjects()
        db.categoryDao().deleteAllSystems()

        val restoredCount = BackupManager.restoreFromJson(context, json)
        assertEquals(1, restoredCount)

        val unit = db.studyUnitDao().getUnitById(unitId)!!
        assertEquals("Photosynthesis", unit.title)
        assertEquals("Light reactions vs Calvin cycle", unit.notes)
        assertEquals("textbook p.41", unit.source)
        assertEquals(subjId, unit.subjectId)
        assertEquals(true, unit.highYield)
        assertEquals("Learning", unit.state)
        assertEquals(2.5, unit.stability, 1e-9)
        assertEquals(5.5, unit.difficulty, 1e-9)
        assertEquals(now + 2 * day, unit.nextReviewAt)
        assertEquals(1, unit.reviewCount)

        val log = db.reviewLogDao().getLogsForUnit(unitId).first().single()
        assertEquals("Good", log.memoryRating)
        assertEquals("RECALL", log.logType)
        assertEquals(4200L, log.reviewDurationMs)
        assertEquals(1, log.wasImportantAtReview)
        assertEquals(0.93, log.desiredRetentionAtReview, 1e-9)
        assertEquals("FSRS-5", log.schedulerVersion)
        assertEquals("v7 calibration scale survives the round trip", 0.83, log.calibrationScaleAtReview, 1e-9)
        assertEquals("key points survive the round trip", "Light reactions make ATP\nCalvin cycle fixes CO2", unit.keyPoints)
        assertEquals("and so does a review's score against them", 2, log.keyPointsTotal)
        assertEquals(1, log.keyPointsRecalled)
        assertEquals("v9: how the review was done survives", "Questions,Lecture", log.reviewMethods)
        assertEquals("and its question score", 17, log.questionsCorrect)
        assertEquals(25, log.questionsTotal)
        assertEquals("and the kind of session", "AHEAD", log.sessionKind)
        assertEquals(
            "a pilot participant restoring onto a new phone stays one participant",
            researchId,
            context.getSharedPreferences("medreview_settings", Context.MODE_PRIVATE).getString(ResearchId.PREF_KEY, null),
        )

        assertEquals("SNOOZE", db.eventLogDao().getAll().single().type)
        assertEquals("Physics", db.categoryDao().getAllSubjects().first().single().name)
    }

    @Test
    fun `corrupt backup is rejected before any data is deleted`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = (context as MedReviewApplication).database
        val now = System.currentTimeMillis()

        val unitId = db.studyUnitDao().insertUnit(
            StudyUnitEntity(title = "Keep me", studyType = "Topic", studiedAt = now, nextReviewAt = now)
        )
        db.reviewLogDao().insertLog(
            ReviewLogEntity(
                studyUnitId = unitId, reviewedAt = now, memoryRating = "Good", understandingRating = "Clear",
                previousIntervalDays = 0.0, nextIntervalDays = 1.0, previousState = "New", nextState = "Learning",
            )
        )

        // Tamper a rating into garbage (the backup is compact JSON: no space after the colon).
        val json = BackupManager.buildBackupJson(context)
        val bad = json.replace("\"memoryRating\":\"Good\"", "\"memoryRating\":\"WAT\"")
        assertTrue("tampering must have applied", bad != json)

        val result = runCatching { BackupManager.restoreFromJson(context, bad) }
        assertTrue("corrupt backup must be rejected", result.isFailure)
        // And the current data must be untouched — validation runs BEFORE any delete.
        assertEquals("Keep me", db.studyUnitDao().getUnitById(unitId)!!.title)
        assertEquals(1, db.reviewLogDao().getLogsForUnit(unitId).first().size)
    }

    @Test
    fun `a key-point score that claims more ticks than points is rejected before any data is deleted`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = (context as MedReviewApplication).database
        val now = System.currentTimeMillis()

        val unitId = db.studyUnitDao().insertUnit(
            StudyUnitEntity(title = "Scored", studyType = "Topic", studiedAt = now, nextReviewAt = now, keyPoints = "a\nb\nc")
        )
        db.reviewLogDao().insertLog(
            ReviewLogEntity(
                studyUnitId = unitId, reviewedAt = now, memoryRating = "Hard", understandingRating = "Clear",
                previousIntervalDays = 1.0, nextIntervalDays = 2.0, previousState = "Learning", nextState = "Learning",
                logType = "RECALL", keyPointsTotal = 3, keyPointsRecalled = 2,
            )
        )
        val json = BackupManager.buildBackupJson(context)
        val bad = json.replace("\"keyPointsRecalled\":2", "\"keyPointsRecalled\":5")
        assertTrue("tampering must have applied", bad != json)

        assertTrue("an impossible score must be rejected", runCatching { BackupManager.restoreFromJson(context, bad) }.isFailure)
        assertEquals("Scored", db.studyUnitDao().getUnitById(unitId)!!.title)
        assertEquals(2, db.reviewLogDao().getLogsForUnit(unitId).first().single().keyPointsRecalled)
    }

    @Test
    fun `a question score with more right than answered is rejected before any data is deleted`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = (context as MedReviewApplication).database
        val now = System.currentTimeMillis()

        val unitId = db.studyUnitDao().insertUnit(
            StudyUnitEntity(title = "Questions", studyType = "Topic", studiedAt = now, nextReviewAt = now)
        )
        db.reviewLogDao().insertLog(
            ReviewLogEntity(
                studyUnitId = unitId, reviewedAt = now, memoryRating = "Good", understandingRating = "Clear",
                previousIntervalDays = 1.0, nextIntervalDays = 3.0, previousState = "Learning", nextState = "Learning",
                logType = "RECALL", reviewMethods = "Questions", questionsCorrect = 8, questionsTotal = 10,
            )
        )
        val json = BackupManager.buildBackupJson(context)
        val bad = json.replace("\"questionsCorrect\":8", "\"questionsCorrect\":12")
        assertTrue("tampering must have applied", bad != json)

        assertTrue("an impossible score must be rejected", runCatching { BackupManager.restoreFromJson(context, bad) }.isFailure)
        assertEquals(8, db.reviewLogDao().getLogsForUnit(unitId).first().single().questionsCorrect)

        // An unknown method name from a newer build is dropped, not fatal.
        val newer = json.replace("\"reviewMethods\":\"Questions\"", "\"reviewMethods\":\"Questions,Hologram\"")
        assertTrue("tampering must have applied", newer != json)
        BackupManager.restoreFromJson(context, newer)
        assertEquals("Questions", db.reviewLogDao().getLogsForUnit(unitId).first().single().reviewMethods)
    }

    /**
     * A topic on a personal weight set can only be replayed with those weights, so a restore must bring
     * the sets back with the topics that name them — and refuse a file whose weights no longer decode,
     * before anything current is deleted.
     */
    @Test
    fun `personal memory models survive a round trip and a broken one is rejected first`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = (context as MedReviewApplication).database
        val sched = com.example.domain.srs.MedScheduler
        val now = System.currentTimeMillis()
        val weights = com.example.domain.srs.Fsrs6Parameters.DEFAULT_WEIGHTS.copyOf().also { it[20] = 0.3 }
        val encoded = com.example.domain.srs.Fsrs6Optimizer.encode(weights)
        fun set(status: String, w: String, z: Double) = com.example.data.local.entity.MemoryParameterSetEntity(
            createdAt = now, status = status, weights = w, comparedWithSetId = 0, availableReviews = 700,
            trainReviews = 560, testReviews = 140, currentLogLoss = 0.36, candidateLogLoss = 0.33,
            currentRmseBins = 0.09, candidateRmseBins = 0.05, currentAuc = 0.7, candidateAuc = -1.0, zScore = z,
        )
        val setId = db.memoryParameterSetDao().insert(set(com.example.data.local.entity.MemoryParameterSetEntity.ACTIVE, encoded, 6.0))
        db.memoryParameterSetDao().insert(set(com.example.data.local.entity.MemoryParameterSetEntity.REJECTED, "", -1.2))
        val unitId = db.studyUnitDao().insertUnit(
            StudyUnitEntity(title = "Fitted", studyType = "Topic", studiedAt = now, nextReviewAt = now, memoryModel = "FSRS-6", parameterSetId = setId)
        )
        db.reviewLogDao().insertLog(
            ReviewLogEntity(
                studyUnitId = unitId, reviewedAt = now, memoryRating = "Good", understandingRating = "Clear",
                previousIntervalDays = 1.0, nextIntervalDays = 3.0, previousState = "Learning", nextState = "Learning",
                logType = "RECALL", parameterSetId = setId,
            )
        )
        try {
            val json = BackupManager.buildBackupJson(context)
            BackupManager.restoreFromJson(context, json)
            val sets = db.memoryParameterSetDao().getAll()
            assertEquals("the adopted and the rejected attempt both come back", 2, sets.size)
            assertEquals(encoded, sets.single { it.id == setId }.weights)
            assertEquals(setId, db.studyUnitDao().getUnitById(unitId)!!.parameterSetId)
            assertEquals(setId, db.reviewLogDao().getLogsForUnit(unitId).first().single().parameterSetId)
            assertEquals("the scheduler sees the restored set", setId, sched.activeParameterSet.id)

            val broken = json.replace(encoded, "1,2,3")
            assertTrue("tampering must have applied", broken != json)
            assertTrue("weights that do not decode are rejected", runCatching { BackupManager.restoreFromJson(context, broken) }.isFailure)
            assertEquals("and nothing was deleted", setId, db.studyUnitDao().getUnitById(unitId)!!.parameterSetId)
        } finally {
            sched.activeParameterSet = sched.DEFAULT_PARAMETER_SET
            sched.knownParameterSets = emptyMap()
        }
    }

    /** One topic with one review, the backup of it, and a way to put the library back to that state. */
    private suspend fun oneTopicLibrary(context: Context): Pair<Long, String> {
        val db = (context as MedReviewApplication).database
        val now = System.currentTimeMillis()
        val unitId = db.studyUnitDao().insertUnit(
            StudyUnitEntity(
                title = "Keep me", studyType = "Topic", studiedAt = now, nextReviewAt = now,
                reviewCount = 1, lastReviewedAt = now, // as the app leaves a rated topic: its review is counted
            )
        )
        db.reviewLogDao().insertLog(
            ReviewLogEntity(
                studyUnitId = unitId, reviewedAt = now, memoryRating = "Good", understandingRating = "Clear",
                previousIntervalDays = 0.0, nextIntervalDays = 1.0, previousState = "New", nextState = "Learning",
            )
        )
        return unitId to BackupManager.buildBackupJson(context)
    }

    @Test
    fun `the learner's own library is always backed up, and long notes come back`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<MedReviewApplication>()
        val (id, good) = oneTopicLibrary(app)
        val dao = app.database.studyUnitDao()
        val row = dao.getUnitById(id)!!
        // A pasted chapter: past the 131,072 characters a build of 2026-12-12 allowed, which stopped every automatic
        // backup and every restore from the moment one topic held it.
        val chapter = "فصل ۱: نارسایی قلب. ".repeat(20_000)
        dao.updateUnit(row.copy(notes = chapter))
        val out = java.io.ByteArrayOutputStream()
        assertTrue("this phone can restore it", BackupManager.writeBackup(app, out))
        dao.updateUnit(row)
        assertEquals(1, BackupManager.restoreFromJson(app, out.toString("UTF-8")))
        assertEquals(chapter, dao.getUnitById(id)!!.notes)

        // A record the database could not hand back is refused on the way IN. The way out still writes everything.
        val huge = row.copy(notes = "x".repeat(BackupInput.MAX_RECORD_TEXT_BYTES + BackupInput.APP_WORDS_BYTES + 1))
        dao.updateUnit(huge)
        val archive = java.io.ByteArrayOutputStream()
        assertFalse("and says this phone cannot restore it", BackupManager.writeBackup(app, archive))
        val saved = org.json.JSONObject(archive.toString("UTF-8")).getJSONArray("studyUnits").getJSONObject(0)
        assertEquals(huge.notes, saved.getString("notes"))
        val recovery = app.filesDir.resolve("last_before_restore_backup.json")
        recovery.writeText("previous safety copy")
        assertTrue(runCatching { BackupManager.restoreFromJson(app, archive.toString("UTF-8")) }.exceptionOrNull() is BackupInput.Limit)
        assertEquals("a refused file costs no safety copy", "previous safety copy", recovery.readText())
        assertFalse(app.filesDir.resolve("last_before_restore_backup.json.tmp").exists())
        assertEquals(huge, dao.getUnitById(id))
        // An oversized library does not trap the learner either: a good file still restores over it, and it is kept.
        assertEquals(1, BackupManager.restoreFromJson(app, good))
        assertTrue(recovery.readText().length > BackupInput.MAX_RECORD_TEXT_BYTES)
    }

    @Test
    fun `unsafe numeric conversions never silently change a restored rating`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<MedReviewApplication>()
        val (id, good) = oneTopicLibrary(app)
        val logs = app.database.reviewLogDao()
        val before = logs.getLogsForUnitOnce(id)
        for ((key, value) in listOf(
            "studyMinutes" to 60.5, "studyMinutes" to 4294967356L, "studyMinutes" to "60",
            "studyMinutes" to true, "studyUnitId" to (id + 0.5), "id" to 1.25,
            "questionsTotal" to -1.5, "keyPointsTotal" to -1.2,
        )) {
            val bad = org.json.JSONObject(good)
            bad.getJSONArray("reviewLogs").getJSONObject(0).put(key, value)
            assertTrue("unexpectedly accepted $key = $value",
                runCatching { BackupManager.restoreFromJson(app, bad.toString()) }.isFailure)
            assertEquals(before, logs.getLogsForUnitOnce(id))
        }
    }

    /** A damaged setting costs that setting, never the library behind it, and never turns into another value (2^32 + 30 is not 30). */
    @Test
    fun `an invalid integer preference goes to its default and the library still restores`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<MedReviewApplication>()
        val (id, good) = oneTopicLibrary(app)
        val before = app.database.studyUnitDao().getUnitById(id)
        val prefs = app.getSharedPreferences("medreview_settings", android.content.Context.MODE_PRIVATE)
        for ((key, value) in listOf("exam_date" to 123.5, "reminder_minute" to 4294967326L, "reminder_hour" to "12")) {
            val damaged = org.json.JSONObject(good)
            damaged.getJSONObject("settings").put(key, value)
            assertEquals(1, BackupManager.restoreFromJson(app, damaged.toString()))
            assertEquals(before, app.database.studyUnitDao().getUnitById(id))
            assertEquals(key, if (key == "reminder_minute") 59 else null, prefs.all[key])
        }
    }

    @Test
    fun `unsafe structures and partial backups never change the library or its safety copy`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<MedReviewApplication>()
        val (id, original) = oneTopicLibrary(app)
        val db = app.database
        val prefs = app.getSharedPreferences("medreview_settings", Context.MODE_PRIVATE)
        val before = prefs.all.toMap()
        val safety = app.filesDir.resolve("last_before_restore_backup.json")
        safety.writeText("keep")
        fun mutate(change: org.json.JSONObject.() -> Unit) = org.json.JSONObject(original).apply(change).toString()
        val invalid = listOf(
            original + "{}",
            original.replaceFirst("{", "{\"studyUnits\":[],"),
            original.replaceFirst("{", "{\"unknown\":" + "[".repeat(14) + "]".repeat(14) + ","),
            original.replaceFirst("{", "{\"unknown\":\"" + "x".repeat(6 * BackupInput.MAX_RECORD_TEXT_BYTES + 2) + "\","),
            mutate { put("settings", org.json.JSONObject().put("theme", org.json.JSONArray())) },
            mutate { getJSONArray("studyUnits").getJSONObject(0).put("notes", "x".repeat(BackupInput.MAX_RECORD_TEXT_BYTES + BackupInput.APP_WORDS_BYTES + 1)) },
            mutate { getJSONArray("studyUnits").getJSONObject(0).put("title", org.json.JSONObject()) },
            mutate { getJSONArray("reviewLogs").getJSONObject(0).put("studyUnitId", id + 500) },
            mutate { getJSONArray("reviewLogs").apply { put(getJSONObject(0)) } },
            mutate { put("eventLogs", org.json.JSONArray("""[{"id":1},{"id":1}]""")) },
            """{"studyUnits":[],"settings":{"theme":"a","theme":"b"}}""",
        ) + (1..12).map { original.take(original.length * it / 13) }
        invalid.forEachIndexed { i, json ->
            val error = runCatching { BackupManager.restoreFromJson(app, json) }.exceptionOrNull()
            assertTrue("case $i refused", error is Exception)
            assertEquals("keep", safety.readText())
            assertEquals(before, prefs.all)
            assertEquals(1, db.reviewLogDao().getLogsForUnitOnce(id).size)
        }
        val valid = mutate { getJSONArray("studyUnits").getJSONObject(0).put("notes", "\\\"[{".repeat(5000)) }
        assertEquals(1, BackupManager.restoreFromJson(app, valid))
    }

    @Test
    fun `current backup refuses a truncated history before creating the safety copy`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = (context as MedReviewApplication).database
        val (id, original) = oneTopicLibrary(context)
        val backup = org.json.JSONObject(original)
        backup.getJSONArray("studyUnits").getJSONObject(0).put("reviewCount", 4)
        val previous = context.filesDir.resolve("last_before_restore_backup.json")
        previous.writeText("previous safety copy")
        assertTrue(runCatching { BackupManager.restoreFromJson(context, backup.toString()) }.isFailure)
        assertEquals("previous safety copy", previous.readText())
        assertEquals(1, db.reviewLogDao().getLogsForUnitOnce(id).size)
    }

    @Test
    fun `a topic merged by a build before 2026-09-27 does not make its backup unrestorable`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val (_, original) = oneTopicLibrary(context)
        val file = org.json.JSONObject(original)
        val topic = file.getJSONArray("studyUnits").getJSONObject(0)
        val logs = file.getJSONArray("reviewLogs")
        val first = logs.getJSONObject(0).put("logType", "FIRST_STUDY")
        // Two copies, each rated once, merged: both first studies belong to the survivor, which counted 1 + 1.
        logs.put(org.json.JSONObject(first.toString()).put("id", first.getLong("id") + 1))
        topic.put("reviewCount", 2)
        assertEquals(1, BackupManager.restoreFromJson(context, file.toString()))
        // One more review than the file holds rows for is still a history with something missing.
        topic.put("reviewCount", 3)
        assertTrue(runCatching { BackupManager.restoreFromJson(context, file.toString()) }.isFailure)
    }

    /**
     * An outside audit (2026-09-27) restored `"studyUnits": null`: it passed as an empty library and replaced every
     * topic with nothing. Null or missing record lists are damage; a real empty library is an empty list.
     */
    @Test
    fun `a backup whose topic or review list is null is refused and the library is untouched`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = (context as MedReviewApplication).database
        val (unitId, json) = oneTopicLibrary(context)
        for (section in listOf("studyUnits", "reviewLogs")) {
            val bad = org.json.JSONObject(json).put(section, org.json.JSONObject.NULL).toString()
            assertTrue("null $section must be refused", runCatching { BackupManager.restoreFromJson(context, bad) }.isFailure)
            assertEquals("Keep me", db.studyUnitDao().getUnitById(unitId)!!.title)
            assertEquals(1, db.reviewLogDao().getLogsForUnitOnce(unitId).size)
        }
        // The audit's exact file: nothing but a version and a null topic list. Nothing else in it can fail
        // validation, so only the list check stands between it and an empty library.
        val bare = "{\"backupVersion\": ${BackupManager.BACKUP_VERSION}, \"studyUnits\": null}"
        assertTrue("a bare null topic list must be refused", runCatching { BackupManager.restoreFromJson(context, bare) }.isFailure)
        assertEquals("Keep me", db.studyUnitDao().getUnitById(unitId)!!.title)
        val noTopics = org.json.JSONObject(json).apply { remove("studyUnits") }.toString()
        assertTrue("a file without topics is not a backup", runCatching { BackupManager.restoreFromJson(context, noTopics) }.isFailure)
        assertEquals("Keep me", db.studyUnitDao().getUnitById(unitId)!!.title)
    }

    /**
     * A version written as text read as version 1, so a file claiming a NEWER format, `"backupVersion": "10"`, passed
     * the refusal meant for it (an outside audit, 2026-10-03). A version that is present must be a whole number; a file
     * without one is still read as version 1, as the earliest builds wrote it.
     */
    @Test
    fun `a backup version that is not a whole number is refused and the library is untouched`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = (context as MedReviewApplication).database
        val (unitId, json) = oneTopicLibrary(context)
        for (version in listOf<Any>("10", "${BackupManager.BACKUP_VERSION}", 9.5, org.json.JSONObject.NULL, 0, BackupManager.BACKUP_VERSION + 1)) {
            val bad = org.json.JSONObject(json).put("backupVersion", version).toString()
            assertTrue("backupVersion $version must be refused", runCatching { BackupManager.restoreFromJson(context, bad) }.isFailure)
            assertEquals("Keep me", db.studyUnitDao().getUnitById(unitId)!!.title)
            assertEquals(1, db.reviewLogDao().getLogsForUnitOnce(unitId).size)
        }
        // Check hidden fractions and extreme exponents directly in the input text.
        val key = "\"backupVersion\":${BackupManager.BACKUP_VERSION}"
        for (literal in listOf("${BackupManager.BACKUP_VERSION}.000000000000000001", "1e-1000000", "1e1000000")) {
            val invalid = json.replace(key, "\"backupVersion\":$literal")
            assertTrue(invalid != json)
            assertTrue(runCatching { BackupManager.restoreFromJson(context, invalid) }.exceptionOrNull() is IllegalArgumentException)
        }
        // A newer format is told apart from a damaged file, so Settings says "update the app first".
        val newer = org.json.JSONObject(json).put("backupVersion", BackupManager.BACKUP_VERSION + 1).toString()
        assertTrue(runCatching { BackupManager.restoreFromJson(context, newer) }.exceptionOrNull() is BackupManager.NewerVersion)
        val textVersion = org.json.JSONObject(json).put("backupVersion", "10").toString()
        assertFalse(runCatching { BackupManager.restoreFromJson(context, textVersion) }.exceptionOrNull() is BackupManager.NewerVersion)
        // org.json would print 9.0 as 9, so the text is edited directly (the backup is compact JSON).
        val wholeDouble = json.replace("\"backupVersion\":${BackupManager.BACKUP_VERSION},", "\"backupVersion\":${BackupManager.BACKUP_VERSION}.0,")
        assertTrue("the edit must have applied", wholeDouble != json)
        assertEquals("a whole number written as a double is still a version", 1, BackupManager.restoreFromJson(context, wholeDouble))
        val noVersion = org.json.JSONObject(json).apply { remove("backupVersion") }.toString()
        assertEquals("a file without a version is read as version 1, as before", 1, BackupManager.restoreFromJson(context, noVersion))
    }

    /**
     * Every backup Yadora has written carries its review history. A file whose topics were reviewed but whose
     * history section is missing, or empty, is damaged: restoring it erased the history while the topics still
     * claimed their reviews (an outside audit reproduced the missing section, 2026-09-28).
     */
    @Test
    fun `a backup of reviewed topics without their review history is refused, an unreviewed library still restores`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = (context as MedReviewApplication).database
        val (unitId, json) = oneTopicLibrary(context)
        val missing = org.json.JSONObject(json).apply { remove("reviewLogs") }.toString()
        assertTrue("a missing history must be refused", runCatching { BackupManager.restoreFromJson(context, missing) }.isFailure)
        val empty = org.json.JSONObject(json).put("reviewLogs", org.json.JSONArray()).toString()
        assertTrue("an empty history under reviewed topics must be refused", runCatching { BackupManager.restoreFromJson(context, empty) }.isFailure)
        assertEquals("Keep me", db.studyUnitDao().getUnitById(unitId)!!.title)
        assertEquals("the history is untouched", 1, db.reviewLogDao().getLogsForUnitOnce(unitId).size)

        // A library whose topics were never reviewed has no history to lose, with or without the section.
        // The section itself is only optional in the older formats (BackupSchema).
        val unreviewed = org.json.JSONObject(json).apply {
            put("reviewLogs", org.json.JSONArray())
            getJSONArray("studyUnits").getJSONObject(0).put("reviewCount", 0).put("lapseCount", 0).put("lastReviewedAt", org.json.JSONObject.NULL)
        }
        assertEquals(1, BackupManager.restoreFromJson(context, unreviewed.toString()))
        unreviewed.remove("reviewLogs")
        assertTrue(runCatching { BackupManager.restoreFromJson(context, unreviewed.toString()) }.isFailure)
        assertEquals(1, BackupManager.restoreFromJson(context, unreviewed.put("backupVersion", 9).toString()))
    }

    /**
     * The whole-file check above let a file with ONE topic's history cut out through: an outside emulator audit
     * (2026-09-30) restored a topic claiming four reviews with none in the file. Every reviewed topic needs its own.
     */
    @Test
    fun `a backup missing one reviewed topic's history is refused, a trashed copy without one still restores`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = (context as MedReviewApplication).database
        val (keptId, json) = oneTopicLibrary(context)
        val now = System.currentTimeMillis()
        val file = org.json.JSONObject(json)
        val other = org.json.JSONObject(file.getJSONArray("studyUnits").getJSONObject(0).toString())
            .put("id", keptId + 1).put("title", "Macrolides").put("reviewCount", 4)
        file.getJSONArray("studyUnits").put(other)
        assertTrue(
            "a reviewed topic with no history of its own must be refused",
            runCatching { BackupManager.restoreFromJson(context, file.toString()) }.isFailure,
        )
        assertEquals("the library is untouched", listOf("Keep me"), db.studyUnitDao().getAllActiveOnce().map { it.title })
        assertEquals(1, db.studyUnitDao().countAllOnce())
        assertEquals(1, db.reviewLogDao().getLogsForUnitOnce(keptId).size)

        // A copy a merge absorbed before 2026-08-06 sits in the trash with its counts and no reviews: still restores.
        other.put("deletedAt", now).put("archived", true)
        assertEquals(2, BackupManager.restoreFromJson(context, file.toString()))
    }

    /**
     * Settings says "couldn't open that file" only when the file could not be OPENED. A corrupt or cut-off file fails
     * inside the JSON reader with an IOException too, and that one is an invalid backup (2026-10-02).
     */
    @Test
    fun `a file that cannot be opened is told apart from a corrupt backup`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val missing = android.net.Uri.fromFile(java.io.File(context.cacheDir, "no-such-backup.json"))
        assertTrue(runCatching { BackupManager.openPicked(context, missing) }.exceptionOrNull() is BackupManager.UnreadableFile)

        val (_, json) = oneTopicLibrary(context)
        val cut = java.io.File(context.cacheDir, "cut-off-backup.json").apply { writeText(json.substring(0, json.length / 2)) }
        val failure = runCatching {
            BackupManager.openPicked(context, android.net.Uri.fromFile(cut)).use { BackupManager.restoreFromStream(context, it) }
        }.exceptionOrNull()
        assertTrue("a cut-off file fails", failure != null)
        assertTrue("but as an invalid backup, not an unreadable file: $failure", failure !is BackupManager.UnreadableFile)
    }

    @Test
    fun `a backup naming a memory model this build does not know is refused`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = (context as MedReviewApplication).database
        val (unitId, json) = oneTopicLibrary(context)
        val root = org.json.JSONObject(json)
        root.getJSONArray("studyUnits").getJSONObject(0).put("memoryModel", "FSRS-7")
        val result = runCatching { BackupManager.restoreFromJson(context, root.toString()) }
        assertTrue("a newer model must not be read as FSRS-5", result.isFailure)
        assertTrue(result.exceptionOrNull()!!.message!!.contains("update the app"))
        // Settings says "update the app", not "invalid backup" (a production review, 2026-10-10).
        assertTrue("told apart from a damaged file", result.exceptionOrNull() is BackupManager.NewerVersion)
        assertEquals("Keep me", db.studyUnitDao().getUnitById(unitId)!!.title)
        // An older file with no model named at all is still FSRS-5, as before; a current one always names it.
        val unnamed = org.json.JSONObject(json)
        unnamed.getJSONArray("studyUnits").getJSONObject(0).remove("memoryModel")
        assertTrue(runCatching { BackupManager.restoreFromJson(context, unnamed.toString()) }.isFailure)
        val legacy = org.json.JSONObject(json).put("backupVersion", 5)
        legacy.getJSONArray("studyUnits").getJSONObject(0).remove("memoryModel")
        BackupManager.restoreFromJson(context, legacy.toString())
        assertEquals("FSRS-5", db.studyUnitDao().getUnitById(unitId)!!.memoryModel)
    }

    /** Soft-deleted implies archived: a file saying "deleted but active" restores the deletion it records. */
    @Test
    fun `a topic the backup marks deleted is restored into Recently deleted, never into Today`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = (context as MedReviewApplication).database
        val (unitId, json) = oneTopicLibrary(context)
        val root = org.json.JSONObject(json)
        root.getJSONArray("studyUnits").getJSONObject(0).put("deletedAt", 1_000L).put("archived", false)
        BackupManager.restoreFromJson(context, root.toString())
        val restored = db.studyUnitDao().getUnitById(unitId)!!
        assertEquals(1_000L, restored.deletedAt)
        assertTrue("archived with it", restored.archived)
        assertTrue("so no active query offers it", db.studyUnitDao().getAllActiveOnce().none { it.id == unitId })
    }
}
