package com.example.ui.add

import android.os.Looper
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import com.example.MedReviewApplication
import com.example.data.local.entity.StudyUnitEntity
import com.example.ui.i18n.EnglishStrings
import com.example.ui.i18n.LocalStrings
import com.example.ui.theme.MyApplicationTheme
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Choices on the Add screen that did something else than they said, or nothing (found 2027-01-01). */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = RobolectricDeviceQualifiers.Pixel8, sdk = [36])
class AddScreenChoicesTest {

    @get:Rule val compose = createComposeRule()

    private val strings = EnglishStrings
    private val app get() = ApplicationProvider.getApplicationContext<MedReviewApplication>()

    private fun waitForText(text: String) =
        compose.waitUntil(timeoutMillis = 10_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }

    private var left = 0

    /** Until the form has closed. The save resumes on the main thread, which a check that reads no UI does not let run. */
    private fun waitUntilClosed() = compose.waitUntil(timeoutMillis = 10_000) { compose.waitForIdle(); left == 1 }

    private fun frames() = repeat(60) { compose.mainClock.advanceTimeByFrame(); shadowOf(Looper.getMainLooper()).idle() }

    private fun addScreen() {
        compose.setContent {
            MyApplicationTheme(languageCode = "en") {
                CompositionLocalProvider(LocalStrings provides strings) { AddUnitScreen(app.repository, unitId = null, onBack = { left++ }) }
            }
        }
        waitForText(strings.topicTitleLabel)
    }

    /** A Persian and an Arabic keyboard write ی and ک as different characters that look the same. */
    @Test
    fun `a subject typed on the other keyboard is the subject that exists`() {
        val id = runBlocking { app.repository.insertSubject("پزشکی اجتماعی") }
        addScreen()
        // A dialog opened from a menu never counts as idle for the test clock (with it up nothing is redrawn: 0 recompositions
        // in 200 frames, in either language), so this part steps the clock by hand.
        compose.onNodeWithText(strings.noSubject).performScrollTo()
        compose.mainClock.autoAdvance = false
        compose.onNodeWithText(strings.noSubject).performClick()
        frames()
        compose.onNodeWithText("پزشکی اجتماعی").assertExists()
        compose.onNodeWithText(strings.addNewSubject).performClick()
        frames()
        compose.onNode(hasSetTextAction() and hasText(strings.subjectName)).performTextReplacement(" پزشكي اجتماعي ")
        frames()
        compose.onNodeWithText(strings.add).performClick()
        frames()
        compose.mainClock.autoAdvance = true
        // The existing subject is chosen under its own spelling, and no second one was made.
        waitForText("پزشکی اجتماعی")
        compose.onAllNodes(hasSetTextAction())[0].performTextReplacement("Screening")
        compose.onNodeWithText(strings.save).performClick()
        waitUntilClosed()
        runBlocking {
            assertEquals(listOf("پزشکی اجتماعی"), app.repository.allSubjects.first().map { it.name })
            assertEquals(id, app.database.studyUnitDao().getAllActiveOnce().single().subjectId)
        }
    }

    @Test
    fun `an archived topic with the same title is offered, and a new one keeps what was typed`() {
        val archived = runBlocking {
            app.repository.insertUnit(StudyUnitEntity(title = "Asthma", studyType = "Topic", notes = "old notes", nextReviewAt = 1, archived = true))
        }
        addScreen()
        compose.onAllNodes(hasSetTextAction())[0].performTextReplacement("Asthma")
        compose.onNodeWithText(strings.save).performClick()
        waitForText("Already in your archive")
        // Nothing typed but the title: nothing would be lost, so nothing is said about it.
        compose.onNodeWithText("\"Asthma\" is in your archive. Restoring it keeps its whole review history.").assertExists()
        compose.onNodeWithText(strings.cancel).performClick()

        compose.onNode(hasSetTextAction() and hasText(strings.notesExplanation)).performScrollTo().performTextReplacement("new notes")
        compose.onNodeWithText(strings.save).performClick()
        waitForText("Already in your archive")
        compose.onNodeWithText("\"Asthma\" is in your archive. Restoring it keeps its whole review history. What you typed here is not added to it.").assertExists()
        compose.onNodeWithText("Create new").performClick()
        waitUntilClosed()
        runBlocking {
            val made = app.database.studyUnitDao().getAllActiveOnce().single()
            assertEquals("Asthma" to "new notes", made.title to made.notes)
            val kept = app.repository.getUnitById(archived)!!
            assertTrue(kept.archived)
            assertEquals("old notes", kept.notes)
        }
    }

    @Test
    fun `the Important switch is one control with its label`() {
        addScreen()
        val important = compose.onNode(hasText(strings.highYieldTopic) and isToggleable())
        important.performScrollTo().assertIsOff()
        important.performClick().assertIsOn()
        compose.onAllNodes(hasSetTextAction())[0].performTextReplacement("Sepsis")
        compose.onNodeWithText(strings.save).performClick()
        waitUntilClosed()
        val saved = runBlocking { app.database.studyUnitDao().getAllActiveOnce().singleOrNull() }
        assertNotNull(saved)
        assertTrue(saved!!.highYield)
    }
}
