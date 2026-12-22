package com.example.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.example.MedReviewApplication
import com.example.data.local.entity.StudyUnitEntity
import com.example.domain.model.MemoryRating
import com.example.domain.model.UnderstandingRating
import com.example.ui.i18n.EnglishStrings
import com.example.ui.i18n.LocalStrings
import com.example.ui.review.ReviewViewModel
import com.example.ui.review.ReviewViewModelFactory
import com.example.ui.theme.MyApplicationTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Fingers are faster than a cross-fade. A screen that is on its way out still takes taps, so a double tap on Back or Done
 * asked to leave twice, and the second time closed the screen underneath: from Settings or a saved review that was Today,
 * the last one, and the app was left with nothing on it. And a tap on an answer followed at once by Back must still save
 * the review: the answer was given (a production review, 2026-12-22).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class QuickTapsTest {

    @get:Rule val compose = createComposeRule()

    private val app get() = ApplicationProvider.getApplicationContext<MedReviewApplication>()
    private val strings = EnglishStrings

    private fun topic(title: String): Long = runBlocking {
        val now = System.currentTimeMillis()
        app.repository.insertUnit(
            StudyUnitEntity(
                title = title, studyType = "Topic", stability = 3.0, difficulty = 5.0, retrievability = 0.9, state = "Building",
                studiedAt = now - 20 * 86_400_000L, lastReviewedAt = now - 5 * 86_400_000L, nextReviewAt = now - 86_400_000L,
                modelDueAt = now - 86_400_000L, currentIntervalDays = 3.0, reviewCount = 2, memoryModel = "FSRS-6",
            )
        )
    }

    private fun shown(text: String) = compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()

    private fun todayIsShown() = compose.onAllNodesWithContentDescription(strings.addNewTopic).fetchSemanticsNodes().isNotEmpty()

    private fun open(topic: OpenTopic? = null) {
        val tap = mutableStateOf(topic)
        compose.setContent {
            MyApplicationTheme(languageCode = "en") {
                CompositionLocalProvider(LocalStrings provides strings) { MedReviewApp(app.repository, openTopic = tap.value) }
            }
        }
    }

    /** Two taps before the next frame, as a quick double tap lands them on a screen that is fading out. */
    private fun SemanticsNodeInteraction.doubleTap() {
        compose.mainClock.autoAdvance = false
        performClick()
        performClick()
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
    }

    @Test
    fun `a double tap on Back in Settings leaves Today on screen`() {
        open()
        compose.waitUntil(10_000) { todayIsShown() }
        compose.onNodeWithContentDescription(strings.settings).performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithContentDescription("Back").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Back").doubleTap()
        assertTrue("Today must be under it", todayIsShown())
    }

    @Test
    fun `a double tap on Done after a review leaves Today on screen`() {
        open(OpenTopic(topic("Nephrotic syndrome"), 1))
        compose.waitUntil(10_000) { shown(strings.ratingGoodMeaning) }
        compose.onNodeWithText(strings.ratingGoodMeaning).performScrollTo().performClick()
        compose.waitUntil(10_000) { shown(strings.understandingNowQuestion) }
        compose.onNode(hasText(strings.urClear, substring = true)).performScrollTo().performClick()
        compose.waitUntil(10_000) { shown("Undo last rating") }
        compose.onNodeWithText(strings.done).doubleTap()
        assertTrue("Today must be under it", todayIsShown())
    }

    @Test
    fun `Save followed at once by Back saves the topic and leaves only the form`() {
        open()
        compose.waitUntil(10_000) { todayIsShown() }
        compose.onNodeWithContentDescription(strings.addNewTopic).performClick()
        compose.waitUntil(10_000) { shown(strings.topicTitleLabel) }
        compose.onAllNodes(hasSetTextAction())[0].performTextInput("Hyponatremia")
        compose.mainClock.autoAdvance = false
        compose.onNodeWithText(strings.save).performClick()
        compose.onNodeWithContentDescription(strings.cancel).performClick()
        compose.mainClock.autoAdvance = true
        compose.waitUntil(10_000) { runBlocking { app.database.studyUnitDao().getAllActiveOnce().size } == 1 }
        compose.waitForIdle()
        assertTrue("Today must be under it", todayIsShown())
    }

    /** The title is in the archive, and the learner wants a new topic all the same: one tap or two, one topic. */
    @Test
    fun `a double tap on Create new adds the topic once`() {
        val archived = topic("Hyponatremia")
        runBlocking { app.repository.archiveUnit(archived) }
        open()
        compose.waitUntil(10_000) { todayIsShown() }
        compose.onNodeWithContentDescription(strings.addNewTopic).performClick()
        compose.waitUntil(10_000) { shown(strings.topicTitleLabel) }
        compose.onAllNodes(hasSetTextAction())[0].performTextInput("Hyponatremia")
        compose.onNodeWithText(strings.save).performClick()
        compose.waitUntil(10_000) { shown("Create new") }
        compose.onNodeWithText("Create new").doubleTap()
        fun active() = runBlocking { app.database.studyUnitDao().getAllActiveOnce().size }
        compose.waitUntil(10_000) { active() >= 1 && todayIsShown() }
        assertEquals(1, active())
    }

    private fun logs(id: Long) = runBlocking { app.database.reviewLogDao().getLogsForUnitOnce(id) }

    private fun centre(text: String) =
        compose.onNode(hasText(text, substring = true)).performScrollTo().fetchSemanticsNode().boundsInRoot.center

    private fun tapAt(spot: Offset) = compose.onRoot().performTouchInput { down(spot); up() }

    /** One finger, twice on the same spot of the glass, whatever is there the second time. */
    private fun doubleTapAt(spot: Offset, gapMs: Long) {
        compose.mainClock.autoAdvance = false
        tapAt(spot)
        compose.mainClock.advanceTimeBy(gapMs)
        tapAt(spot)
        compose.mainClock.advanceTimeBy(gapMs)
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
    }

    private fun stillThere(id: Long) {
        // An Undo or a second answer is written off the main thread: give it time to happen before saying it did not.
        repeat(20) { Thread.sleep(25); compose.waitForIdle() }
        assertEquals("the review stays saved", 1, logs(id).size)
    }

    /**
     * The bottom bar comes back when the review is left and pushes the fading page up, so the second tap used to land on
     * "Undo last rating" and took the review back without a word (seen on an emulator with the 1.1 on the owner's phone).
     */
    @Test
    @Config(qualifiers = "w320dp-h640dp")
    fun `a double tap on Done never undoes the review`() {
        val id = topic("Nephrotic syndrome")
        open(OpenTopic(id, 1))
        compose.waitUntil(10_000) { shown(strings.ratingGoodMeaning) }
        tapAt(centre(strings.ratingGoodMeaning))
        compose.waitUntil(10_000) { shown(strings.understandingNowQuestion) }
        compose.mainClock.advanceTimeBy(1_000)
        tapAt(centre(strings.urClear))
        compose.waitUntil(10_000) { shown("Undo last rating") }
        compose.mainClock.advanceTimeBy(1_000)
        doubleTapAt(compose.onNodeWithText(strings.done).fetchSemanticsNode().boundsInRoot.center, gapMs = 120)
        stillThere(id)
        assertTrue(todayIsShown())
    }

    /** Medium's place is taken by an understanding answer at once: the second tap used to give that answer too. */
    @Test
    @Config(qualifiers = "w320dp-h640dp")
    fun `a double tap on an answer does not answer the next question`() {
        val id = runBlocking {
            val now = System.currentTimeMillis()
            app.repository.insertUnit(
                StudyUnitEntity(
                    title = "Asthma", studyType = "Topic", stability = 2.3, difficulty = 5.0, retrievability = 1.0, state = "New",
                    studiedAt = now, nextReviewAt = now, modelDueAt = now, currentIntervalDays = 0.0, reviewCount = 0, memoryModel = "FSRS-6",
                )
            )
        }
        open(OpenTopic(id, 1))
        compose.waitUntil(10_000) { shown("Medium") }
        val spot = centre("Medium")
        doubleTapAt(spot, gapMs = 120)
        repeat(20) { Thread.sleep(25); compose.waitForIdle() }
        assertEquals("one tap, one answer", 0, logs(id).size)
        assertTrue("the understanding question is still open", shown(strings.understandingNowQuestion))

        // A tap that is not the second half of a double tap counts, wherever it lands.
        compose.mainClock.advanceTimeBy(600)
        tapAt(centre(strings.urPartial))
        compose.waitUntil(10_000) { logs(id).size == 1 }
        assertEquals("Partial", logs(id).single().understandingRating)
    }

    /** Leaving the screen ends its view model; the answer given just before must be saved all the same. */
    @Test
    fun `leaving the screen the moment an answer is tapped still saves the review`() {
        val id = topic("Heart failure")
        val store = ViewModelStore()
        val vm = ViewModelProvider(store, ReviewViewModelFactory(app, app.repository))[ReviewViewModel::class.java]
        fun waitFor(what: String, done: () -> Boolean) {
            val end = System.currentTimeMillis() + 10_000
            while (!done()) {
                shadowOf(android.os.Looper.getMainLooper()).idle()
                if (System.currentTimeMillis() > end) throw AssertionError("timed out waiting for $what")
                Thread.sleep(5)
            }
        }
        vm.startSessionOnce(unitId = id)
        waitFor("the topic on screen") { vm.currentUnit.value?.id == id }

        vm.rateCurrentUnit(MemoryRating.Good, UnderstandingRating.Clear)
        store.clear() // Back
        waitFor("the review to be saved") { logs(id).isNotEmpty() }

        assertEquals("Good", logs(id).single().memoryRating)
        assertEquals("the topic moved with it", 3, runBlocking { app.repository.getUnitById(id)!! }.reviewCount)
    }
}
