package com.example

import android.os.Build
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.data.BackupInput
import com.example.data.BackupManager
import com.example.data.local.entity.EventLogEntity
import com.example.data.local.entity.ReviewLogEntity
import com.example.data.local.entity.StudyUnitEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * How much history a phone can restore: the measurement behind `BackupInput.heapBudget` (docs/INTEGRITY.md).
 *
 * It REPLACES THE APP'S LIBRARY, so it runs only on an emulator and only when asked for by name and size:
 *
 *     adb -s <emulator> shell am instrument -w -e class com.example.RestoreMemoryTest -e reviews 60000 \
 *         com.yadora.app.test/androidx.test.runner.AndroidJUnitRunner
 *
 * It fills the library with that many reviews (generated, the size real ones have), writes a backup, and restores it
 * over the same library, which is the most a restore ever holds. `-e live 1` forces a garbage collection at every
 * sample, so the peak it logs (tag RestoreMemory) is what is really held rather than garbage not collected yet.
 */
@RunWith(AndroidJUnit4::class)
class RestoreMemoryTest {
    @Test
    fun restoresALibraryOfThisSize() = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        val reviews = args.getString("reviews")?.toIntOrNull() ?: 0
        assumeTrue("give -e reviews N", reviews > 0)
        assumeTrue("an emulator only: this replaces the library", Build.HARDWARE in setOf("ranchu", "goldfish"))
        val live = args.getString("live") == "1"

        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as MedReviewApplication
        val db = app.database
        val topics = (reviews / 9).coerceAtLeast(1) // the simulated years hold about nine reviews a topic
        fillLibrary(app, topics, reviews)

        val file = app.cacheDir.resolve("restore-memory.json")
        var fits = false
        val writePeak = peakOf(live) { fits = file.outputStream().use { BackupManager.writeBackup(app, it) } }
        report("wrote $reviews reviews, $topics topics, ${2 * reviews} events: ${file.length() / MB} MB; peak ${writePeak / MB} MB; fits=$fits")
        try {
            var outcome = "restored"
            val start = System.currentTimeMillis()
            val restorePeak = peakOf(live) {
                try {
                    assertEquals(topics, file.inputStream().use { BackupManager.restoreFromStream(app, it) })
                } catch (_: BackupInput.Limit) {
                    outcome = "REFUSED"
                }
            }
            report("$outcome in ${(System.currentTimeMillis() - start) / 1000} s; peak ${restorePeak / MB} MB of ${Runtime.getRuntime().maxMemory() / MB}")
            // Whatever happened, nothing is lost: the library is whole, and the export told the truth about this phone.
            assertEquals(reviews, db.reviewLogDao().getAllLogsOnce().size)
            assertEquals("what the export says and what the restore does", if (fits) "restored" else "REFUSED", outcome)
        } finally {
            file.delete()
        }
    }

    private suspend fun fillLibrary(app: MedReviewApplication, topics: Int, reviews: Int) {
        val db = app.database
        db.clearAllTables()
        val day = 86_400_000L
        val start = System.currentTimeMillis() - 900 * day
        for (chunk in (1..topics).chunked(500)) {
            db.studyUnitDao().insertUnits(chunk.map { i ->
                StudyUnitEntity(
                    id = i.toLong(), title = "نارسایی قلب و درمان آن، مبحث $i", studyType = "Topic", stability = 40.0, difficulty = 5.0,
                    retrievability = 0.9, state = "Strong", createdAt = start, studiedAt = start, nextReviewAt = start + 950 * day,
                    modelDueAt = start + 950 * day, reviewCount = reviews / topics, memoryModel = "FSRS-6",
                    notes = "یادداشت کوتاه دربارهٔ این مبحث و نکته‌های مهم آن. ".repeat(6), source = "Harrison, chapter $i",
                )
            })
        }
        val forecast = "v=1 " + "raw=0.9012345678901234 stability=12.345678901234567 difficulty=5.123456789012345 ".repeat(5).take(456)
        for (chunk in (1..reviews).chunked(1_000)) {
            db.reviewLogDao().insertLogs(chunk.map { i ->
                val at = start + i * (800 * day / reviews)
                ReviewLogEntity(
                    id = i.toLong(), studyUnitId = (i % topics + 1).toLong(), reviewedAt = at, loggedAt = at, memoryRating = "Good",
                    understandingRating = "Clear", previousIntervalDays = 12.3456789, nextIntervalDays = 34.56789012,
                    previousState = "Building", nextState = "Strong", retrievabilityAtReview = 0.9012345, elapsedDays = 13.0,
                    logType = "RECALL", schedulerVersion = "FSRS-6", schedulerPolicyVersion = "YADORA-9", reviewMethods = "Questions,Reading",
                    questionsCorrect = 17, questionsTotal = 20, sessionKind = "PLAN", studyMinutes = 20,
                )
            })
            db.eventLogDao().insertAll(chunk.flatMap { i ->
                val at = start + i * (800 * day / reviews)
                val unit = (i % topics + 1).toLong()
                listOf(
                    EventLogEntity(at = at, type = "REVIEW_FORECAST", unitId = unit, detail = "$forecast log=$i"),
                    EventLogEntity(at = at, type = "STUDY_ACTION", unitId = unit, detail = "rating=Good session=PLAN"),
                )
            })
        }
    }

    /** The most memory in use while [block] runs, sampled from another thread. */
    private suspend fun peakOf(live: Boolean, block: suspend () -> Unit): Long {
        val runtime = Runtime.getRuntime()
        var peak = 0L
        val sampler = Thread {
            try {
                while (true) {
                    if (live) runtime.gc()
                    peak = maxOf(peak, runtime.totalMemory() - runtime.freeMemory())
                    Thread.sleep(if (live) 150 else 10)
                }
            } catch (_: InterruptedException) {
            }
        }
        runtime.gc()
        sampler.start()
        try {
            block()
        } finally {
            sampler.interrupt()
            sampler.join()
        }
        return peak
    }

    private fun report(line: String) {
        Log.i("RestoreMemory", line)
    }

    private companion object {
        const val MB = 1024 * 1024L
    }
}
