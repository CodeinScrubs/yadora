package com.example.ui

import androidx.test.core.app.ApplicationProvider
import com.example.MedReviewApplication
import com.example.data.AnalyticsExporter
import com.example.data.local.entity.ReviewLogEntity
import com.example.ui.add.DraftTextSaver
import com.example.ui.progress.countStep
import com.example.ui.progress.retentionEntries
import com.example.ui.review.nearDayWord
import com.example.ui.theme.memoryStateColor
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.TimeZone

/** What the screens show and hand out, as an outside audit of 1.1.1 found it wrong (2026-12-27). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ScreenDataTest {

    private val app get() = ApplicationProvider.getApplicationContext<MedReviewApplication>()
    private val zone = ZoneId.of("Asia/Tehran")
    private fun at(text: String) = LocalDateTime.parse(text).atZone(zone).toInstant().toEpochMilli()

    private fun recall(day: LocalDate, rating: String, type: String = "RECALL") = ReviewLogEntity(
        studyUnitId = 1, reviewedAt = day.atTime(21, 0).atZone(zone).toInstant().toEpochMilli(), memoryRating = rating,
        understandingRating = "Clear", previousIntervalDays = 1.0, nextIntervalDays = 2.0, previousState = "Learning",
        nextState = "Building", logType = type,
    )

    /** The chart repeated the last rate on each later day without a review, with a dot that says "measured". */
    @Test
    fun `the retention chart shows the days that were measured and no others`() {
        val today = LocalDate.of(2026, 12, 27)
        val now = today.atTime(9, 0).atZone(zone).toInstant().toEpochMilli()
        assertTrue("a last review 36 days ago is no point", retentionEntries(listOf(recall(today.minusDays(36), "Good")), now, zone).isEmpty())
        val points = retentionEntries(
            listOf(
                recall(today.minusDays(13), "Good"), recall(today.minusDays(13), "Forgot"),
                recall(today.minusDays(5), "Hard"), recall(today.minusDays(2), "Easy", type = "FIRST_STUDY"),
                recall(today, "Forgot"), recall(today.minusDays(14), "Good"),
            ),
            now, zone,
        )
        assertEquals(listOf(0f to 50f, 8f to 100f, 13f to 0f), points.map { it.x to it.y })
    }

    /** "today" on a button for a topic that came back the next morning: under half a day is not the same day. */
    @Test
    fun `a button says today only for today`() {
        val evening = at("2026-12-27T21:00")
        assertEquals("today", nearDayWord(at("2026-12-27T23:00"), evening, zone, "en"))
        assertEquals("tomorrow", nearDayWord(at("2026-12-28T07:00"), evening, zone, "en"))
        assertEquals("فردا", nearDayWord(at("2026-12-28T07:00"), evening, zone, "fa"))
        assertEquals("morgen", nearDayWord(at("2026-12-28T07:00"), evening, zone, "de"))
        assertEquals("overdue already", "today", nearDayWord(at("2026-12-20T07:00"), evening, zone, "en"))
        assertNull("from half a day on, the figure in days", nearDayWord(at("2026-12-28T20:00"), evening, zone, "en"))
    }

    /** Lists judged by the date stay on yesterday's if nothing tells them the day, or the zone, changed. */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun `a change of zone is a tick, a minute on the same day is not`() = runTest {
        val before = TimeZone.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("Asia/Tehran"))
            var ticks = 0
            val job = launch { dayTicks().collect { ticks++ } }
            advanceTimeBy(5)
            assertEquals("once at the start", 1, ticks)
            TimeZone.setDefault(TimeZone.getTimeZone("Pacific/Auckland"))
            advanceTimeBy(61_000)
            assertEquals(2, ticks)
            job.cancel()
        } finally {
            TimeZone.setDefault(before)
        }
    }

    /** Android ends an app whose saved state passes about a megabyte: a long unsaved note went with it. */
    @Test
    fun `a long draft is kept in a file, a short one in the saved state`() {
        val dir = kotlin.io.path.createTempDirectory("drafts").toFile()
        val saver = DraftTextSaver(dir)
        for (short in listOf("", "Appendicitis", "f:not a file", "ف".repeat(DraftTextSaver.INLINE_CHARS))) {
            assertEquals(short, saver.load(saver.store(short)))
        }
        assertEquals("nothing on disk for those", 0, dir.list()!!.size)

        val chapter = "نارسایی قلب. ".repeat(100_000)
        val saved = saver.store(chapter)
        assertTrue("only a name is saved: ${saved.length} characters", saved.length < 100)
        assertEquals(chapter, saver.load(saved))
        assertEquals("the same text twice is one file", saved, saver.store(chapter))
        assertEquals(1, dir.list()!!.size)
        assertNotEquals(saved, saver.store("$chapter."))
        assertEquals("another process finds it", chapter, DraftTextSaver(dir).load(saved))
        dir.deleteRecursively()
        assertNull("cleared by the system: the field starts empty, nothing crashes", saver.load(saved))

        // Where it cannot be written, the part that fits is kept.
        val blocked = DraftTextSaver(java.io.File(kotlin.io.path.createTempFile().toFile(), "drafts"))
        assertEquals(DraftTextSaver.INLINE_CHARS, blocked.load(blocked.store(chapter))!!.length)
    }

    private fun fault() = IllegalStateException("no such topic: Chest pain, my notes\nsecond line of my notes", RuntimeException("at my(clinic) today"))

    /** An exception's message can quote what the learner typed, and the research file goes to someone else. */
    @Test
    fun `the exported crash log locates the fault without quoting anything`() {
        val written = "=== Sun Dec 27 10:00:00 IRST 2026 · v1.1.1 · samsung SM-A528B · SDK 34\n" + android.util.Log.getStackTraceString(fault())
        val kept = AnalyticsExporter.withoutMessages(written)
        for (private in listOf("Chest", "notes", "clinic", "second line")) assertFalse(private, kept.contains(private))
        assertTrue(kept, kept.startsWith("=== Sun Dec 27 10:00:00 IRST 2026 · v1.1.1 · samsung SM-A528B · SDK 34\njava.lang.IllegalStateException\n\tat com.example.ui.ScreenDataTest.fault("))
        assertTrue(kept, kept.contains("Caused by: java.lang.RuntimeException"))

        val log = java.io.File(app.filesDir, "crash.log")
        try {
            log.writeText(written)
            val json = runBlocking { AnalyticsExporter.buildJson(app) }
            assertFalse(json.contains("Chest pain"))
            assertTrue(json.contains("java.lang.IllegalStateException"))
        } finally {
            log.delete()
        }
    }

    /** Above 4,000 reviews a day's axis had no step at all; below, it must stay whole and short. */
    @Test
    fun `a count axis has whole steps and at most five ticks`() {
        for (max in listOf(1f, 2f, 3f, 4f, 5f, 8f, 9f, 17f, 40f, 41f, 99f, 130f, 999f, 4_000f, 4_001f, 9_999f, 250_000f)) {
            val step = countStep(max)
            val steps = kotlin.math.ceil(max / step).toInt()
            assertTrue("$max in steps of $step is $steps steps", step >= 1 && steps in 1..4)
        }
        assertEquals(1, countStep(4f))
        assertEquals(2, countStep(5f))
        assertEquals(50, countStep(199f))
        assertEquals(2_000, countStep(4_001f))
    }

    /** In the dark theme Strong and Learning were one and the same green. */
    @Test
    fun `each memory state has a colour of its own in both themes`() {
        val states = listOf("New", "Learning", "Building", "Strong", "NeedsRelearn")
        for (dark in listOf(false, true)) {
            val colours = states.associateWith { memoryStateColor(it, dark) }
            assertEquals("dark=$dark $colours", states.size, colours.values.toSet().size)
        }
    }
}
