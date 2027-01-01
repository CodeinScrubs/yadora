package com.example.ui.library

import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import com.example.MedReviewApplication
import com.example.data.local.entity.StudyUnitEntity
import com.example.ui.i18n.EnglishStrings
import com.example.ui.i18n.LocalStrings
import com.example.ui.theme.MyApplicationTheme
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

/**
 * An action that could not be written (a full phone) used to close its dialog and clear the selection as if it had worked
 * (an outside audit, 2026-12-27).
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = RobolectricDeviceQualifiers.Pixel8, sdk = [36])
class LibraryActionsTest {

    @get:Rule val compose = createComposeRule()

    private val app get() = ApplicationProvider.getApplicationContext<MedReviewApplication>()

    private fun waitForText(text: String) =
        compose.waitUntil(timeoutMillis = 10_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }

    @Test
    fun `an archive that fails says so and keeps the selection, and works the next time`() {
        val now = System.currentTimeMillis()
        runBlocking {
            for (title in listOf("Appendicitis", "Pancreatitis")) app.repository.insertUnit(
                StudyUnitEntity(title = title, studyType = "Topic", studiedAt = now, nextReviewAt = now, modelDueAt = now, memoryModel = "FSRS-6")
            )
        }
        val sql = app.database.openHelper.writableDatabase
        compose.setContent {
            MyApplicationTheme(languageCode = "en") {
                CompositionLocalProvider(LocalStrings provides EnglishStrings) { LibraryScreen(repository = app.repository) }
            }
        }
        waitForText("Appendicitis")
        compose.onNodeWithText("Appendicitis").performTouchInput { longClick() }
        waitForText(EnglishStrings.selectAll)

        fun archive() {
            compose.onNodeWithContentDescription("Archive Selected").performClick()
            compose.waitUntil(5_000) { compose.onAllNodesWithText("Archive").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Archive").performClick()
        }
        // What a write meets on a full phone.
        sql.execSQL("CREATE TRIGGER full BEFORE UPDATE ON study_units BEGIN SELECT RAISE(ABORT, 'disk full'); END")
        try {
            archive()
            compose.waitUntil(10_000) { compose.waitForIdle(); ShadowToast.shownToastCount() > 0 }
            assertTrue(ShadowToast.getTextOfLatestToast(), ShadowToast.getTextOfLatestToast().contains("nothing was changed"))
            assertTrue("still selecting", compose.onAllNodesWithText(EnglishStrings.selectAll).fetchSemanticsNodes().isNotEmpty())
        } finally {
            sql.execSQL("DROP TRIGGER full")
        }
        compose.onNodeWithText("Archive").performClick() // the dialog is still open: try again
        compose.waitUntil(10_000) { compose.onAllNodesWithText(EnglishStrings.selectAll).fetchSemanticsNodes().isEmpty() }
        assertEquals(listOf("Pancreatitis"), runBlocking { app.database.studyUnitDao().getAllActiveOnce().map { it.title } })
    }

    private fun topics(vararg titles: String, archived: Boolean = false) = runBlocking {
        val now = System.currentTimeMillis()
        for (title in titles) app.repository.insertUnit(
            StudyUnitEntity(
                title = title, studyType = "Topic", studiedAt = now, nextReviewAt = now, modelDueAt = now, memoryModel = "FSRS-6",
                archived = archived,
            )
        )
    }

    private var back: OnBackPressedDispatcher? = null

    private fun library() = compose.setContent {
        MyApplicationTheme(languageCode = "en") {
            back = LocalOnBackPressedDispatcherOwner.current!!.onBackPressedDispatcher
            CompositionLocalProvider(LocalStrings provides EnglishStrings) { LibraryScreen(repository = app.repository) }
        }
    }

    private fun gone(text: String) =
        compose.waitUntil(10_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isEmpty() }

    /** A selection can span searches, and "Select all" used to drop what an earlier search had added to it. */
    @Test
    fun `select all adds the listed topics to the selection`() {
        topics("Appendicitis", "Asthma", "Asthma treatment")
        library()
        waitForText("Appendicitis")
        compose.onNodeWithText("Appendicitis").performTouchInput { longClick() }
        waitForText("1 Selected")
        compose.onAllNodes(hasSetTextAction())[0].performTextReplacement("asthma")
        gone("Appendicitis")
        compose.onNodeWithText(EnglishStrings.selectAll).performClick()
        waitForText("3 Selected")
    }

    /** Back left the Library from a selection and from the archive, instead of closing them first. */
    @Test
    fun `back closes the selection, then the archive, and only then leaves`() {
        topics("Appendicitis")
        topics("Old topic", archived = true)
        library()
        waitForText("Appendicitis")
        assertFalse("nothing open: Back is not the Library's", back!!.hasEnabledCallbacks())

        compose.onNodeWithText("Archived").performScrollTo().performClick()
        waitForText("Old topic")
        compose.onNodeWithText("Old topic").performTouchInput { longClick() }
        waitForText("1 Selected")
        compose.runOnUiThread { back!!.onBackPressed() }
        gone("1 Selected")
        compose.onNodeWithText("Old topic").assertExists() // still in the archive
        compose.runOnUiThread { back!!.onBackPressed() }
        waitForText("Appendicitis")
        compose.waitForIdle()
        assertFalse(back!!.hasEnabledCallbacks())
    }

    @Test
    fun `deleting one topic speaks of one topic`() {
        topics("Old topic", archived = true)
        library()
        waitForText("Archived")
        compose.onNodeWithText("Archived").performScrollTo().performClick()
        waitForText("Old topic")
        compose.onNodeWithText("Old topic").performTouchInput { longClick() }
        compose.onNodeWithContentDescription("Delete Selected").performClick()
        waitForText("Delete selected topic?")
        compose.onNodeWithText("The selected topic moves to Recently deleted. You can restore it for 30 days, after which it is removed for good.").assertExists()
    }
}
