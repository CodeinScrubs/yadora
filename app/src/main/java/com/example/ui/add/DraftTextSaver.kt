package com.example.ui.add

import android.content.Context
import androidx.compose.runtime.saveable.Saver
import java.io.File
import java.security.MessageDigest

/**
 * Keeps a half-written text across a rotation and process death, however long it is.
 *
 * Android ends an app whose saved screen state passes about a megabyte, at the moment it goes to the background, and a
 * topic's texts may be 1.5 MB together: with a long note open, Home or a phone call would have taken the app down and the
 * unsaved note with it (an outside audit, 2026-12-27). A text past [INLINE_CHARS] goes to a private file instead, and only
 * the file's name is saved.
 */
internal class DraftTextSaver(private val dir: File) {
    val saver: Saver<String, String> = Saver(save = { store(it) }, restore = { load(it) })

    fun store(text: String): String = if (text.length <= INLINE_CHARS) INLINE + text else runCatching {
        dir.mkdirs()
        // Named by its content: turning the phone twice writes it once.
        val name = MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
        val file = File(dir, name)
        if (!file.exists()) {
            forgetOld()
            val writing = File(dir, "$name.tmp")
            writing.writeText(text)
            check(writing.renameTo(file))
        }
        STORED + name
    }.getOrElse {
        // No room to write it: the part that fits is worth more than the app going down with all of it.
        android.util.Log.w("Yadora", "a long draft could not be kept whole", it)
        INLINE + text.take(INLINE_CHARS)
    }

    /** Null (the field starts out as if nothing had been saved) when the file is gone. */
    fun load(saved: String): String? =
        if (saved.startsWith(STORED)) runCatching { File(dir, saved.removePrefix(STORED)).readText() }.getOrNull()
        else saved.removePrefix(INLINE)

    private fun forgetOld() {
        val before = System.currentTimeMillis() - KEEP_MS
        dir.listFiles()?.filter { it.lastModified() < before }?.forEach { it.delete() }
    }

    companion object {
        /** Five fields of this many characters stay far below the limit. */
        const val INLINE_CHARS = 20_000
        private const val KEEP_MS = 7L * 24 * 60 * 60 * 1000
        private const val INLINE = "t:"
        private const val STORED = "f:"

        fun dir(context: Context): File = File(context.cacheDir, "drafts")
    }
}
