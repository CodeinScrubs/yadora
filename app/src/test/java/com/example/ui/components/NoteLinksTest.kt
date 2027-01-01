package com.example.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test

class NoteLinksTest {

    private fun urls(text: String) = NoteLinks.find(text).map { it.url }

    @Test fun `web addresses in notes are found and sentence punctuation is left out`() {
        assertEquals(listOf("https://notion.so/Cardio-12ab"), urls("See https://notion.so/Cardio-12ab."))
        assertEquals(listOf("http://example.org/a?b=1&c=2"), urls("(http://example.org/a?b=1&c=2)"))
        assertEquals(listOf("https://www.youtube.com/watch?v=x"), urls("video: www.youtube.com/watch?v=x, then questions"))
        assertEquals(listOf("https://en.wikipedia.org/wiki/Heart_(disambiguation)"),
            urls("https://en.wikipedia.org/wiki/Heart_(disambiguation)"))
    }

    @Test fun `Persian text around a link and plain notes`() {
        assertEquals(listOf("https://uworld.com/q/123"), urls("سوال‌های https://uworld.com/q/123، صفحهٔ ۴۵"))
        assertEquals(emptyList<String>(), urls("Harrison ch. 12, pages 40-55"))
        assertEquals(emptyList<String>(), urls(""))
    }

    /** Persian sentence punctuation and typographic quotes after an address are not part of it (2026-10-10). */
    @Test fun `a Persian question mark, guillemets and curly quotes are left out`() {
        assertEquals(listOf("https://example.com/a"), urls("این را دیدی https://example.com/a؟"))
        assertEquals(listOf("https://example.com/b"), urls("منبع: «https://example.com/b»"))
        assertEquals(listOf("https://example.com/c", "https://example.com/e"), urls("see “https://example.com/c” and ‘https://example.com/e’"))
        assertEquals(listOf("https://example.com/d"), urls("more at https://example.com/d…"))
    }

    /** Direction marks and half-spaces that a Persian keyboard or a paste leaves beside an address (2027-01-01). */
    @Test fun `invisible marks after an address are left out`() {
        for (mark in listOf("\u200E", "\u200F", "\u202C", "\u2069", "\uFEFF", "\u00A0", "\u200C")) {
            assertEquals("U+%04X".format(mark[0].code), listOf("https://example.com/a"), urls("منبع https://example.com/a$mark را بخوان"))
        }
        // Inside a Persian address a half-space is a letter like any other.
        assertEquals(listOf("https://fa.wikipedia.org/wiki/بیماری\u200Cها"), urls("https://fa.wikipedia.org/wiki/بیماری\u200Cها."))
    }

    @Test fun `ranges point at the address inside the text`() {
        val text = "read https://a.org/x. then rest"
        val f = NoteLinks.find(text).single()
        assertEquals("https://a.org/x", text.substring(f.range.first, f.range.last + 1))
    }
}
