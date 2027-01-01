package com.example.ui.i18n

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Dates speak the interface's language whatever the calendar, and a list of days names the weekday (2027-01-01): a German
 * or Persian screen used to read "Mar 05, 2027", and a Jalali day came without its weekday.
 */
class AppDateTest {

    private fun at(y: Int, m: Int, d: Int, h: Int = 9, min: Int = 5) =
        LocalDateTime.of(y, m, d, h, min).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    /** Without the invisible marks that keep a right-to-left phrase together. */
    private fun plain(s: String) = s.filterNot { it == '\u2067' || it == '\u2069' }

    private val friday = at(2027, 1, 1)
    private val march = at(2027, 3, 5, 14, 30)

    @Test
    fun `a Gregorian date in each language`() {
        assertEquals("Mar 05, 2027", AppDate.date(false, march, "en"))
        assertEquals("5. März 2027", AppDate.date(false, march, "de"))
        assertEquals("۵ مارس ۲۰۲۷", plain(AppDate.date(false, march, "fa")))
        assertEquals("Mar 05, 2027 14:30", AppDate.dateTime(false, march, "en"))
        assertEquals("5. März 2027, 14:30", AppDate.dateTime(false, march, "de"))
        assertEquals("۵ مارس ۲۰۲۷ ساعت ۱۴:۳۰", plain(AppDate.dateTime(false, march, "fa")))
        assertEquals("Fri, Jan 1", AppDate.weekdayDate(false, friday, "en"))
        assertEquals("Fr., 1. Jan.", AppDate.weekdayDate(false, friday, "de"))
        assertEquals("جمعه ۱ ژانویه", plain(AppDate.weekdayDate(false, friday, "fa")))
    }

    @Test
    fun `a Jalali date keeps its months, its digits follow the language, and a day names its weekday`() {
        assertEquals("۱۱ دی ۱۴۰۵", plain(AppDate.date(true, friday, "fa")))
        assertEquals("11 دی 1405", plain(AppDate.date(true, friday, "en")))
        assertEquals("جمعه ۱۱ دی ۱۴۰۵", plain(AppDate.weekdayDate(true, friday, "fa")))
        assertEquals("Fri, 11 دی 1405", plain(AppDate.weekdayDate(true, friday, "en")))
        assertEquals("Fr., 11 دی 1405", plain(AppDate.weekdayDate(true, friday, "de")))
        assertEquals("۱۱ دی ۱۴۰۵ ساعت ۰۹:۰۵", plain(AppDate.dateTime(true, friday, "fa")))
    }

    /** Every day of a year names the right weekday in every language, and no English word is left in the other two. */
    @Test
    fun `every weekday and month`() {
        val en = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")
        val de = listOf("Mo.", "Di.", "Mi.", "Do.", "Fr.", "Sa.", "So.")
        val fa = listOf("دوشنبه", "سه‌شنبه", "چهارشنبه", "پنجشنبه", "جمعه", "شنبه", "یکشنبه")
        for (i in 0 until 365) {
            val day = LocalDateTime.of(2027, 1, 1, 12, 0).plusDays(i.toLong())
            val millis = day.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
            val w = day.dayOfWeek.value - 1
            for (jalali in listOf(true, false)) {
                assertTrue(AppDate.weekdayDate(jalali, millis, "en").startsWith(en[w] + ","))
                assertTrue(AppDate.weekdayDate(jalali, millis, "de").startsWith(de[w] + ","))
                assertEquals(fa[w], plain(AppDate.weekdayDate(jalali, millis, "fa")).substringBefore(' '))
                assertTrue("only Persian in the Persian interface", AppDate.date(jalali, millis, "fa").none { it in 'A'..'z' || it in '0'..'9' })
            }
            assertTrue(AppDate.date(false, millis, "de").startsWith("${day.dayOfMonth}. ") && AppDate.date(false, millis, "de").endsWith(" 2027"))
        }
    }
}
