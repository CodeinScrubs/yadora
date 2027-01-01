package com.example.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.example.ui.components.JalaliDatePickerDialog
import com.example.ui.i18n.EnglishStrings
import com.example.ui.i18n.GermanStrings
import com.example.ui.i18n.LocalStrings
import com.example.ui.i18n.PersianDate
import com.example.ui.language.LanguageSelectionScreen
import com.example.ui.language.firstLanguage
import com.example.ui.theme.MyApplicationTheme
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Calendar
import java.util.Locale

/** What is chosen is told to a screen reader, not only shown by a colour (found 2027-01-01). */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = RobolectricDeviceQualifiers.Pixel8, sdk = [36])
class ChosenIsAnnouncedTest {

    @get:Rule val compose = createComposeRule()

    @Test
    fun `the first run offers the phone's language when Yadora speaks it`() {
        assertEquals("fa", firstLanguage(Locale.forLanguageTag("fa-IR")))
        assertEquals("de", firstLanguage(Locale.forLanguageTag("de-AT")))
        for (other in listOf("en-GB", "ar-SA", "tr-TR", "fr")) assertEquals(other, "en", firstLanguage(Locale.forLanguageTag(other)))
    }

    @Test
    fun `the chosen language is announced and continues with that language`() {
        val before = Locale.getDefault()
        var chosen: String? = null
        try {
            Locale.setDefault(Locale.forLanguageTag("de-DE"))
            compose.setContent {
                MyApplicationTheme(languageCode = "en") {
                    CompositionLocalProvider(LocalStrings provides EnglishStrings) { LanguageSelectionScreen { chosen = it } }
                }
            }
            val radio = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)
            fun card(name: String) = compose.onNode(hasText(name) and isSelectable() and radio)
            card("Deutsch (German)").assertIsSelected()
            card("English").assertIsNotSelected()
            card("فارسی (Persian)").performClick().assertIsSelected()
            card("Deutsch (German)").assertIsNotSelected()
            compose.onNodeWithText(EnglishStrings.continueBtn).performClick()
            assertEquals("fa", chosen)
        } finally {
            Locale.setDefault(before)
        }
    }

    @Test
    fun `the Jalali picker announces the chosen day and the days it does not allow`() {
        val (y, m, d) = PersianDate.jalaliToGregorian(1405, 10, 11) // 1 January 2027
        val open = Calendar.getInstance().apply { clear(); set(y, m - 1, d, 9, 0) }.timeInMillis
        compose.setContent {
            MyApplicationTheme(languageCode = "de") {
                CompositionLocalProvider(LocalStrings provides GermanStrings) {
                    JalaliDatePickerDialog(initialMillis = open, latestMillis = open, onDismiss = {}, onConfirm = {})
                }
            }
        }
        fun day(n: Int) = compose.onNode(hasText(n.toString()) and isSelectable())
        day(11).assertIsSelected()
        day(12).assertIsNotEnabled()
        day(9).performClick().assertIsSelected()
        day(11).assertIsNotSelected()
    }
}
