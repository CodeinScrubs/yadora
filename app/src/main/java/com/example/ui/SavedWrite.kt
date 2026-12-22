package com.example.ui

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * A write the learner asked for, run from a screen's view model. It goes to its end even when the screen is left at once
 * (Back ends the view model and its scope, which rolled an unfinished transaction back without a word; a production
 * review, 2026-12-22), and a failure, such as a full phone, is logged and returned instead of taking the app down.
 */
internal suspend fun <R> savedWrite(what: String, write: suspend () -> R): Result<R> =
    runCatching { withContext(NonCancellable) { write() } }
        .onFailure { android.util.Log.w("Yadora", "$what failed", it) }
