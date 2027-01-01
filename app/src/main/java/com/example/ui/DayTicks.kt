package com.example.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import java.time.LocalDate
import java.time.ZoneId

/**
 * Emits once at the start, and again whenever the local date or the phone's time zone changes, checked each minute.
 *
 * Room flows emit only when the database changes: a screen left open across midnight kept yesterday's lists, and its
 * charts ended on yesterday. By the minute, not timed to the next midnight, because a trip with the app open moves
 * midnight. Combined into every flow that depends on the date (Today's lists, the Library's "Due", Progress's windows; the
 * last two did not have it until an outside audit, 2026-12-27).
 */
internal fun dayTicks(): Flow<Unit> = flow {
    var shown: Pair<LocalDate, ZoneId>? = null
    while (true) {
        val zone = ZoneId.systemDefault()
        val now = LocalDate.now(zone) to zone
        if (now != shown) {
            shown = now
            emit(Unit)
        }
        delay(60_000L - System.currentTimeMillis() % 60_000L)
    }
}

/**
 * The start of today (local midnight, epoch ms) for a screen that prints or compares it: read here, the composition is
 * drawn again when the date or the time zone changes. The Calendar Plan and the exam countdown read the clock only when
 * something else redrew them, so a phone left on them overnight still called yesterday "Today" (found 2027-01-01).
 */
@Composable
internal fun rememberStartOfToday(): Long {
    val starts = remember { dayTicks().map { startOfToday() } }
    return starts.collectAsStateWithLifecycle(initialValue = remember { startOfToday() }).value
}

private fun startOfToday(): Long = ZoneId.systemDefault().let { LocalDate.now(it).atStartOfDay(it).toInstant().toEpochMilli() }
