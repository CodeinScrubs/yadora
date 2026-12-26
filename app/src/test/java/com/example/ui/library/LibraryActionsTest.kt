package com.example.ui.library

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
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
}
