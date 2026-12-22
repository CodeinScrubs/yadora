package com.example.ui.review

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.example.MedReviewApplication
import com.example.data.local.entity.StudyUnitEntity
import com.example.domain.model.ReviewDay
import com.example.ui.i18n.EnglishStrings
import com.example.ui.i18n.LocalStrings
import com.example.ui.theme.MyApplicationTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.ZoneId

/**
 * The rating screen as the owner decided it (2026-10-09), driven through the real screen: Forgot goes on to the
 * understanding question like every answer, and that step offers the review's day and the optional minutes; what was
 * chosen is what the log records.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RatingScreenRedesignTest {

    @get:Rule val compose = createComposeRule()

    private fun waitForText(text: String) {
        compose.waitUntil(timeoutMillis = 10_000) { compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }
    }

    /** The owner's rule, and what the Add screen promises: the schedule counts from the rating, not from the adding. */
    @Test
    fun `a topic added days ago and rated now counts as studied now`() {
        val app = ApplicationProvider.getApplicationContext<MedReviewApplication>()
        val added = System.currentTimeMillis() - 4 * 86_400_000L
        val id = runBlocking {
            app.repository.insertUnit(
                StudyUnitEntity(
                    title = "Added on Monday, studied on Thursday", studyType = "Topic", stability = 1.0, difficulty = 5.0,
                    retrievability = 1.0, state = "New", createdAt = added, studiedAt = added,
                    nextReviewAt = added, modelDueAt = added, memoryModel = "FSRS-6",
                )
            )
        }
        compose.setContent {
            MyApplicationTheme(languageCode = "en") {
                CompositionLocalProvider(LocalStrings provides EnglishStrings) {
                    ReviewSessionScreen(repository = app.repository, unitId = id, onNavigateToEdit = {}, onFinish = {})
                }
            }
        }
        waitForText("How difficult was this topic?")
        compose.onNodeWithText("Medium").performClick()
        waitForText("Studied: today")
        val before = System.currentTimeMillis()
        compose.onNode(hasText(EnglishStrings.urClear, substring = true)).performScrollTo().performClick()
        waitForText("Saved")
        val log = runBlocking { app.database.reviewLogDao().getLogsForUnitOnce(id).single() }
        assertTrue("saved for now", log.reviewedAt >= before)
        val row = runBlocking { app.repository.getUnitById(id)!! }
        assertTrue("so it is not due again at once", row.nextReviewAt > System.currentTimeMillis())
    }

    @Test
    fun `a first rating of a topic back-dated by the learner starts from that day`() {
        val app = ApplicationProvider.getApplicationContext<MedReviewApplication>()
        val now = System.currentTimeMillis()
        val day = 86_400_000L
        val zone = ZoneId.systemDefault()
        val studiedAt = now - 20 * day
        val id = runBlocking {
            app.repository.insertUnit(
                StudyUnitEntity(
                    title = "Delayed first rating test", studyType = "Topic", stability = 1.0, difficulty = 5.0,
                    retrievability = 1.0, state = "New", studiedAt = studiedAt,
                    nextReviewAt = studiedAt, modelDueAt = studiedAt, memoryModel = "FSRS-6",
                )
            )
        }
        compose.setContent {
            MyApplicationTheme(languageCode = "en") {
                CompositionLocalProvider(LocalStrings provides EnglishStrings) {
                    ReviewSessionScreen(repository = app.repository, unitId = id, onNavigateToEdit = {}, onFinish = {})
                }
            }
        }
        waitForText("How difficult was this topic?")
        // The first-study flow uses difficulty labels (Easy / Medium / Hard), not recall grades.
        compose.onNodeWithText("Medium").performClick()
        waitForText(EnglishStrings.understandingNowQuestion)

        val expectedDay = ReviewDay.day(studiedAt, zone)
        val expectedMillis = expectedDay.atTime(12, 0).atZone(zone).toInstant().toEpochMilli()
        val expectedLabel = com.example.ui.i18n.AppDate.weekdayDate(false, expectedMillis, false)
        waitForText("Studied: $expectedLabel")
        // The selected historical study date must remain present in its own menu, even though it is older than seven days.
        compose.onNodeWithText("Studied: $expectedLabel").performClick()
        compose.onNodeWithText("today").performClick()
        waitForText("Studied: today")
        compose.onNodeWithText("Studied: today").performClick()
        compose.onNodeWithText(expectedLabel).performClick()
        waitForText("Studied: $expectedLabel")
    }

    @Test
    fun `Forgot asks about understanding, and the review's day and minutes are what the log records`() {
        val app = ApplicationProvider.getApplicationContext<MedReviewApplication>()
        val now = System.currentTimeMillis()
        val day = 86_400_000L
        val id = runBlocking {
            app.repository.insertUnit(
                StudyUnitEntity(
                    title = "Iron deficiency anaemia: treatment", studyType = "Topic", stability = 3.0, difficulty = 5.0,
                    retrievability = 0.9, state = "Building", studiedAt = now - 12 * day, lastReviewedAt = now - 6 * day,
                    nextReviewAt = now - day, modelDueAt = now - day, currentIntervalDays = 5.0, reviewCount = 2,
                    memoryModel = "FSRS-6",
                )
            )
        }
        val strings = EnglishStrings
        compose.setContent {
            MyApplicationTheme(languageCode = "en") {
                CompositionLocalProvider(LocalStrings provides strings) {
                    ReviewSessionScreen(repository = app.repository, unitId = id, onNavigateToEdit = {}, onFinish = {})
                }
            }
        }
        waitForText(strings.ratingFail)
        compose.onNodeWithText(strings.ratingFailMeaning).performScrollTo().performClick()

        // Forgot no longer commits at once: the understanding question, with the day and the minutes above it.
        waitForText(strings.understandingNowQuestion)
        assertEquals("nothing is saved before the last answer", 0, runBlocking { app.database.reviewLogDao().getLogsForUnitOnce(id).size })
        compose.onNodeWithText("About how long? (optional)").performScrollTo()
        compose.onNodeWithText("30 min").performScrollTo().performClick()
        compose.onNodeWithText("Reviewed: today", substring = true).performScrollTo().performClick()
        waitForText("yesterday")
        compose.onNodeWithText("yesterday").performClick()
        waitForText("Reviewed: yesterday")
        compose.onNode(hasText(strings.urConfused, substring = true)).performScrollTo().performClick()

        waitForText("Saved")
        // Forgot, said for yesterday: due again yesterday + 1 day, so from today.
        waitForText("due again from today")
        val log = runBlocking { app.database.reviewLogDao().getLogsForUnitOnce(id).single() }
        assertEquals("Forgot", log.memoryRating)
        assertEquals("the understanding answer after Forgot is recorded", "Confused", log.understandingRating)
        assertEquals(30, log.studyMinutes)
        val zone = ZoneId.systemDefault()
        assertEquals("it happened yesterday", ReviewDay.day(now, zone).minusDays(1), ReviewDay.day(log.reviewedAt, zone))
        assertTrue("it was saved now", log.loggedAt >= now && log.loggedAt - log.reviewedAt >= 12 * 3_600_000L)
    }
}
