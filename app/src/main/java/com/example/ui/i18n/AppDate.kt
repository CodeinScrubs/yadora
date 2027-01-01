package com.example.ui.i18n

import androidx.compose.runtime.compositionLocalOf

/**
 * Whether dates should render in the Jalali (Solar Hijri / شمسی) calendar. Set independently of the
 * UI language, so a user can keep the English interface but still see Jalali dates (or vice-versa).
 * Provided from the "calendar_format" preference in MainActivity; defaults to Gregorian.
 */
val LocalUseJalali = compositionLocalOf { false }

/**
 * Central date formatting so the calendar preference is honored consistently everywhere. The CALENDAR is the learner's
 * setting; the WORDS and DIGITS follow the interface language ("fa" / "de" / "en"), which every caller passes:
 *  - Jalali: "۱۴ تیر ۱۴۰۳" in Persian, "14 تیر 1403" in the other two (its months have no other common spelling);
 *  - Gregorian: "Jul 14, 2026", "14. Juli 2026", "۱۴ ژوئیه ۲۰۲۶".
 *
 * Until 2027-01-01 a Gregorian date read English in every language ("Mar 05, 2027" in a German or Persian screen). The
 * names are written out here, not taken from the phone: its own locale must not leak a fourth format into the app, and
 * Android versions spell some of them differently.
 */
object AppDate {
    private val DE_MONTHS = arrayOf("Jan.", "Feb.", "März", "Apr.", "Mai", "Juni", "Juli", "Aug.", "Sept.", "Okt.", "Nov.", "Dez.")
    private val FA_MONTHS = arrayOf("ژانویه", "فوریه", "مارس", "آوریل", "مه", "ژوئن", "ژوئیه", "اوت", "سپتامبر", "اکتبر", "نوامبر", "دسامبر")

    // Monday first, as java.time numbers them.
    private val EN_DAYS = arrayOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")
    private val DE_DAYS = arrayOf("Mo.", "Di.", "Mi.", "Do.", "Fr.", "Sa.", "So.")
    private val FA_DAYS = arrayOf("دوشنبه", "سه‌شنبه", "چهارشنبه", "پنجشنبه", "جمعه", "شنبه", "یکشنبه")

    private fun local(millis: Long) = java.time.Instant.ofEpochMilli(millis).atZone(java.time.ZoneId.systemDefault())
    private fun english(pattern: String, millis: Long) =
        java.text.SimpleDateFormat(pattern, java.util.Locale.ENGLISH).format(java.util.Date(millis))
    private fun clock(t: java.time.ZonedDateTime) = "%02d:%02d".format(java.util.Locale.ROOT, t.hour, t.minute)

    fun date(useJalali: Boolean, millis: Long, languageCode: String): String {
        val t = local(millis)
        return when {
            useJalali -> PersianDate.formatDate(millis).let { if (languageCode == "fa") PersianDate.faDigits(it) else it }
            languageCode == "fa" -> persian("${t.dayOfMonth} ${FA_MONTHS[t.monthValue - 1]} ${t.year}")
            languageCode == "de" -> "${t.dayOfMonth}. ${DE_MONTHS[t.monthValue - 1]} ${t.year}"
            else -> english("MMM dd, yyyy", millis)
        }
    }

    fun dateTime(useJalali: Boolean, millis: Long, languageCode: String): String {
        val t = local(millis)
        return when {
            useJalali -> PersianDate.formatDateTime(millis).let { if (languageCode == "fa") PersianDate.faDigits(it) else it }
            languageCode == "fa" -> persian("${t.dayOfMonth} ${FA_MONTHS[t.monthValue - 1]} ${t.year} ساعت ${clock(t)}")
            languageCode == "de" -> "${t.dayOfMonth}. ${DE_MONTHS[t.monthValue - 1]} ${t.year}, ${clock(t)}"
            else -> english("MMM dd, yyyy HH:mm", millis)
        }
    }

    /** A right-to-left phrase with Persian digits that keeps its order wherever it is put ([PersianDate.rtlIsolate]). */
    private fun persian(text: String) = PersianDate.rtlIsolate(PersianDate.faDigits(text))

    /**
     * The value Material's DatePicker expects for "select this LOCAL day": UTC midnight of that date.
     * Handing it local epoch millis selected the UTC date instead, which is the previous day for any
     * zone east of UTC in its first hours after midnight — a German user adding a topic at 00:30 saw
     * yesterday preselected, and confirming it back-dated the study by a day.
     */
    fun pickerSelection(localMillis: Long): Long {
        val local = java.time.Instant.ofEpochMilli(localMillis).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
        return local.atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli()
    }

    /**
     * The weekday and the date, for lists of days: "Fri, Jan 1", "Fr., 1. Jan.", "جمعه ۱ ژانویه". A Jalali date used to
     * come without its weekday ("۱۱ دی ۱۴۰۵"), the one thing such a list is read for.
     */
    fun weekdayDate(useJalali: Boolean, millis: Long, languageCode: String): String {
        val t = local(millis)
        val day = t.dayOfWeek.value - 1
        return when {
            useJalali && languageCode == "fa" -> persian("${FA_DAYS[day]} ${PersianDate.formatDate(millis)}")
            useJalali -> "${if (languageCode == "de") DE_DAYS[day] else EN_DAYS[day]}, ${PersianDate.formatDate(millis)}"
            languageCode == "fa" -> persian("${FA_DAYS[day]} ${t.dayOfMonth} ${FA_MONTHS[t.monthValue - 1]}")
            languageCode == "de" -> "${DE_DAYS[day]}, ${t.dayOfMonth}. ${DE_MONTHS[t.monthValue - 1]}"
            else -> english("EEE, MMM d", millis)
        }
    }
}
