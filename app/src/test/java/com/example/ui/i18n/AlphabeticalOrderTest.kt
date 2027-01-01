package com.example.ui.i18n

import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Names are listed in the alphabet of the interface language. By code point, the Library's "Title" order and the subject
 * menu put the Persian letters پ چ ژ ک گ ی after every other letter, and German umlauts after Z (found 2027-01-01).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AlphabeticalOrderTest {

    private fun assertOrder(languageCode: String, vararg expected: String) {
        // Every rotation of the list: an order that only keeps what it was given would pass one of them.
        for (shift in expected.indices) {
            val given = expected.drop(shift) + expected.take(shift)
            assertEquals(expected.toList(), inAlphabeticalOrder(given, languageCode) { it })
            assertEquals(expected.toList(), inAlphabeticalOrder(given.reversed(), languageCode) { it })
        }
    }

    @Test
    fun `Persian titles follow the Persian alphabet`() = assertOrder(
        "fa",
        "آسم", "اوریون", "برونشیت", "پنومونی", "تیروئیدیت", "جنین‌شناسی", "چاقی", "خون‌شناسی", "زردی", "ژنتیک", "سل", "قلب", "کبد",
        "گواتر", "لوپوس", "مننژیت", "نقرس", "وبا", "هپاتیت", "یرقان",
    )

    @Test
    fun `numbers count as numbers, in either digits`() {
        assertOrder("fa", "فصل ۱", "فصل ۲", "فصل 3", "فصل ۱۰", "فصل 11")
        assertOrder("en", "Chapter 1", "Chapter 2", "Chapter 10", "Chapter 10 B")
    }

    @Test
    fun `umlauts stand beside their vowels and case does not matter`() {
        assertOrder("de", "Ärztliche Ethik", "Asthma", "Ohr", "Öl", "Pankreas", "Übelkeit", "Vene")
        assertOrder("en", "asthma", "Bronchitis", "colon", "Dermatitis")
    }

    @Test
    fun `equal names keep the order they came in`() {
        val items = listOf("پیشگیری" to 1, "پیش‌گیری" to 2, "آسم" to 3, " آسم" to 4)
        assertEquals(listOf(3, 4, 1, 2), inAlphabeticalOrder(items, "fa") { it.first }.map { it.second })
        assertEquals(listOf(4, 3, 2, 1), inAlphabeticalOrder(items.reversed(), "fa") { it.first }.map { it.second })
    }
}
