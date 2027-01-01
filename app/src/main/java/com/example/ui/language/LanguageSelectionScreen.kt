package com.example.ui.language

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

@Composable
fun LanguageSelectionScreen(onLanguageSelected: (String) -> Unit) {
    // Saveable: a rotation went back to English, and Continue then stored English (a production review, 2026-10-10).
    var selectedLang by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(firstLanguage()) }

    // First-run screens sit outside the app's Scaffolds, so this one paints its own background. The XML
    // window theme is dark: without this, a phone in light mode showed light cards on a dark window.
    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
    // Centred as before, and scrolling when the screen is too short for it (a phone in landscape), where Continue was cut
    // off (a production review, 2026-10-10).
    BoxWithConstraints(modifier = Modifier.fillMaxSize().systemBarsPadding()) {
    val screenHeight = maxHeight
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(androidx.compose.foundation.rememberScrollState())
            .heightIn(min = screenHeight)
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        val brand = MaterialTheme.colorScheme.primary

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            Icon(
                imageVector = Icons.Default.Translate,
                contentDescription = null, // the title beside it says it
                tint = brand,
                modifier = Modifier.size(28.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                "Language",
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
                color = brand
            )
        }
        Spacer(modifier = Modifier.height(32.dp))

        listOf("en" to "English", "fa" to "فارسی (Persian)", "de" to "Deutsch (German)").forEachIndexed { i, (code, name) ->
            if (i > 0) Spacer(modifier = Modifier.height(16.dp))
            LanguageCard(name, selected = selectedLang == code) { selectedLang = code }
        }

        Spacer(modifier = Modifier.height(32.dp))

        Button(
            onClick = { onLanguageSelected(selectedLang) },
            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)
        ) {
            val strings = com.example.ui.i18n.LocalStrings.current
            Text(strings.continueBtn)
        }
    }
    }
    }
}

/** One language to choose: the chosen one is filled and bold, and announced as chosen. */
@Composable
private fun LanguageCard(name: String, selected: Boolean, onClick: () -> Unit) {
    OutlinedCard(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().semantics {
            this.selected = selected
            role = Role.RadioButton
        },
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.outlinedCardColors(
            containerColor = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface
        )
    ) {
        Text(
            name,
            modifier = Modifier.padding(16.dp),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal
        )
    }
}

/** What the first run offers first: the phone's own language when Yadora speaks it, English otherwise. */
internal fun firstLanguage(phone: java.util.Locale = java.util.Locale.getDefault()): String =
    phone.language.takeIf { it == "fa" || it == "de" } ?: "en"
