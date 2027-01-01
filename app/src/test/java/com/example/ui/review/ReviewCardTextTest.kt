package com.example.ui.review

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import com.example.MedReviewApplication
import com.example.data.local.entity.StudyUnitEntity
import com.example.ui.i18n.AppStrings
import com.example.ui.i18n.EnglishStrings
import com.example.ui.i18n.GermanStrings
import com.example.ui.i18n.LocalStrings
import com.example.ui.theme.MyApplicationTheme
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What the topic card says about a topic's past is true (found 2027-01-01): which study this is, and one day as one day. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ReviewCardTextTest {

    @get:Rule val compose = createComposeRule()

    private val day = 86_400_000L
    private val app get() = ApplicationProvider.getApplicationContext<MedReviewApplication>()

    private fun open(unit: StudyUnitEntity, strings: AppStrings) {
        val id = runBlocking { app.repository.insertUnit(unit) }
        compose.setContent {
            MyApplicationTheme(languageCode = strings.languageCode) {
                CompositionLocalProvider(LocalStrings provides strings) {
                    ReviewSessionScreen(repository = app.repository, unitId = id, onNavigateToEdit = {}, onFinish = {})
                }
            }
        }
        waitForText(unit.title)
    }

    private fun waitForText(text: String) {
        compose.waitUntil(timeoutMillis = 10_000) { compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }
    }

    /** Added today, studied five days ago, and rated once: the first rating is that study, so this is the second. */
    private fun backDated(now: Long) = StudyUnitEntity(
        title = "Nephrotic syndrome", studyType = "Topic", stability = 2.3, difficulty = 5.0, retrievability = 0.9, state = "Learning",
        studiedAt = now - 5 * day, createdAt = now, lastReviewedAt = now - day - 60_000L, nextReviewAt = now - 60_000L, modelDueAt = now - 60_000L,
        currentIntervalDays = 1.0, reviewCount = 1, memoryModel = "FSRS-6",
    )

    @Test
    fun `the first review of a back-dated topic is its second study`() {
        open(backDated(System.currentTimeMillis()), EnglishStrings)
        compose.onAllNodesWithText("2nd study").assertCountEquals(1)
        compose.onNodeWithText("Interval: 1 day · Last: 1d ago").performScrollTo()
    }

    @Test
    fun `one day is one day in German`() {
        open(backDated(System.currentTimeMillis()), GermanStrings)
        compose.onAllNodesWithText("2. Lerneinheit").assertCountEquals(1)
        compose.onNodeWithText("Abstand: 1 Tag · Zuletzt: vor 1 Tag").performScrollTo()
    }

    /** "Scheduled from this moment" is not true for a topic the learner back-dated: it counts from the day of the study. */
    @Test
    fun `the first rating says what its schedule counts from`() {
        val now = System.currentTimeMillis()
        fun unrated(studiedAt: Long) = StudyUnitEntity(
            title = "Asthma", studyType = "Topic", stability = 1.0, difficulty = 5.0, retrievability = 1.0, state = "New",
            studiedAt = studiedAt, createdAt = now, nextReviewAt = studiedAt, modelDueAt = studiedAt, memoryModel = "FSRS-6",
        )
        open(unrated(now - 20 * day), EnglishStrings)
        waitForText("counts from the day you studied it")
        compose.onAllNodesWithText("scheduled from this moment", substring = true).assertCountEquals(0)
    }

    @Test
    fun `the first rating of a topic studied today counts from now`() {
        val now = System.currentTimeMillis()
        open(
            StudyUnitEntity(
                title = "Asthma", studyType = "Topic", stability = 1.0, difficulty = 5.0, retrievability = 1.0, state = "New",
                studiedAt = now, createdAt = now, nextReviewAt = now, modelDueAt = now, memoryModel = "FSRS-6",
            ),
            EnglishStrings,
        )
        waitForText("scheduled from this moment")
    }
}
