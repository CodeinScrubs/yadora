package com.example.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp

/** A press this soon after the last release, in the same spot, is the second half of a double tap. */
private const val DOUBLE_TAP_MS = 500L

private val SAME_SPOT = 48.dp

/**
 * A double tap is one tap. The first one changes what is on screen ([shown]: another screen, the next question), and the
 * second then landed on whatever had taken its place. On Done after a review that was "Undo last rating" (the bottom bar
 * comes back and pushes the fading page up), so the review just saved was taken back without a word; on Easy, Medium or
 * Hard it answered the understanding question too (both seen on an emulator, 2026-12-22, in the 1.1 on the owner's phone).
 *
 * So a press within [DOUBLE_TAP_MS] of the last release, in the same spot, once [shown] has changed, is ignored. A tap
 * somewhere else is a new decision, and a double tap on something that has not changed (a word in a text field) is left alone.
 */
@Composable
internal fun Modifier.oneTapPerStep(shown: () -> Any?): Modifier {
    // The loop below lives as long as the screen, so it must ask the newest lambda, not the one it was started with.
    val shownNow by rememberUpdatedState(shown)
    return pointerInput(Unit) {
        awaitPointerEventScope {
            var releasedAt = 0L
            var releasedWhere = Offset.Unspecified
            var shownThen: Any? = null
            var ignoring = false
            while (true) {
                // The first pass goes from the outside in, so an ignored press never reaches a button, and what is shown
                // when a finger lifts is still what that tap was meant for.
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val finger = event.changes.first()
                if (event.changes.all { it.changedToDownIgnoreConsumed() }) {
                    ignoring = releasedWhere != Offset.Unspecified && shownNow() != shownThen &&
                        finger.uptimeMillis - releasedAt < DOUBLE_TAP_MS &&
                        (finger.position - releasedWhere).getDistance() < SAME_SPOT.toPx()
                }
                if (ignoring) event.changes.forEach { it.consume() }
                if (event.changes.none { it.pressed }) {
                    releasedAt = finger.uptimeMillis
                    releasedWhere = finger.position
                    if (!ignoring) shownThen = shownNow()
                }
            }
        }
    }
}
