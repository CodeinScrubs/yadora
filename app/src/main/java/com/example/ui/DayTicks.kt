package com.example.ui

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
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
