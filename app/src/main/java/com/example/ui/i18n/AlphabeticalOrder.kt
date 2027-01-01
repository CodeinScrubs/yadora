package com.example.ui.i18n

import android.icu.text.Collator
import android.icu.text.RuleBasedCollator
import android.icu.util.ULocale

/**
 * [items] by [name], in the alphabetical order of the interface language. Comparing the characters' code points put the
 * Persian letters پ چ ژ ک گ ی after every other Persian letter, and Ä Ö Ü after Z (found 2027-01-01). Numbers count as
 * numbers, in Persian digits too ("Chapter 2" before "Chapter 10"); case and half-spaces do not pull equal names apart.
 */
internal fun <T> inAlphabeticalOrder(items: List<T>, languageCode: String, name: (T) -> String): List<T> {
    val collator = Collator.getInstance(ULocale.forLanguageTag(languageCode))
    (collator as? RuleBasedCollator)?.numericCollation = true
    // One key per name: comparing the names themselves would fold each of them again in every comparison.
    return items.map { it to collator.getCollationKey(name(it).trim()) }
        .sortedWith(compareBy { it.second })
        .map { it.first }
}
