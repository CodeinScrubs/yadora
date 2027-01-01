package com.example.ui.progress

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import com.example.MedReviewApplication
import com.example.data.local.entity.StudyUnitEntity
import com.example.ui.i18n.EnglishStrings
import com.example.ui.i18n.LocalStrings
import com.example.ui.theme.MyApplicationTheme
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Progress's "Strength by Subject" names what it counts. It called every topic that is not Strong "weak", new and building
 * ones included, while the Library's "Weak" filter lists other topics under the same word (found 2027-01-01).
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = RobolectricDeviceQualifiers.Pixel8, sdk = [36])
class SubjectStrengthTest {

    @get:Rule val compose = createComposeRule()

    private val app get() = ApplicationProvider.getApplicationContext<MedReviewApplication>()

    @Test
    fun `a subject's topics are strong or not strong yet, and topics without a subject have no row`() {
        val now = System.currentTimeMillis()
        runBlocking {
            val subject = app.repository.insertSubject("Cardiology")
            fun topic(title: String, state: String, of: Long?) = StudyUnitEntity(
                title = title, studyType = "Topic", subjectId = of, state = state, stability = 5.0, difficulty = 5.0, retrievability = 0.9,
                studiedAt = now, lastReviewedAt = now, nextReviewAt = now + 86_400_000L, modelDueAt = now + 86_400_000L,
                currentIntervalDays = 1.0, reviewCount = 1, memoryModel = "FSRS-6",
            )
            app.repository.insertUnit(topic("Heart failure", "Strong", subject))
            app.repository.insertUnit(topic("Endocarditis", "Building", subject))
            app.repository.insertUnit(topic("Angina", "New", subject))
            app.repository.insertUnit(topic("Loose topic", "Building", null))
        }
        compose.setContent {
            MyApplicationTheme(languageCode = "en") {
                CompositionLocalProvider(LocalStrings provides EnglishStrings) { ProgressScreen(repository = app.repository) }
            }
        }
        compose.waitUntil(10_000) { compose.onAllNodes(hasScrollAction()).fetchSemanticsNodes().isNotEmpty() }
        compose.waitUntil(10_000) {
            runCatching { compose.onNode(hasScrollAction()).performScrollToNode(hasText("2 not strong yet")) }.isSuccess
        }
        compose.onNodeWithText("Cardiology").assertExists()
        compose.onNodeWithText("1 strong").assertExists()
        compose.onNodeWithText("Strength by Subject").assertExists()
        org.junit.Assert.assertTrue(compose.onAllNodesWithText("weak", substring = true).fetchSemanticsNodes().isEmpty())
    }
}
