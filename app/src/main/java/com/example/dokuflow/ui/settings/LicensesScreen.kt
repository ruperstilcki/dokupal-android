package com.example.dokuflow.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.dokuflow.R

private data class Component(val name: String, val license: String, val textRes: Int?)

private val APACHE = R.raw.license_apache_2_0

private val COMPONENTS = listOf(
    Component("AndroidX, Jetpack Compose, Material Components", "Apache License 2.0", APACHE),
    Component("AndroidX PDF viewer", "Apache License 2.0", APACHE),
    Component("Kotlin, kotlinx.coroutines, kotlinx.serialization", "Apache License 2.0", APACHE),
    Component("PdfBox-Android (Apache PDFBox port)", "Apache License 2.0", APACHE),
    Component("Reorderable (Calvin Liang)", "Apache License 2.0", APACHE),
    Component("Bouncy Castle", "MIT-style Bouncy Castle License", R.raw.license_bouncy_castle),
    Component("Noto Sans font", "SIL Open Font License 1.1", R.raw.license_noto_sans),
    Component("Google ML Kit Document Scanner", "ML Kit Terms of Service", null),
)

/** Third-party components shipped in the app and their licenses (required for distribution). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LicensesScreen(onBack: () -> Unit) {
    var open by rememberSaveable { mutableStateOf<Int?>(null) }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.settings_licenses)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.action_back))
                    }
                },
            )
        },
    ) { padding ->
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = padding.calculateTopPadding(), bottom = padding.calculateBottomPadding())) {
            items(COMPONENTS) { component ->
                ListItem(
                    modifier = if (component.textRes != null) Modifier.clickable { open = COMPONENTS.indexOf(component) } else Modifier,
                    headlineContent = { Text(component.name) },
                    supportingContent = { Text(component.license) },
                )
            }
        }
    }

    open?.let { index ->
        val component = COMPONENTS[index]
        val resources = LocalResources.current
        val text = remember(component) {
            component.textRes?.let { res -> reflow(resources.openRawResource(res).bufferedReader().use { it.readText() }) }.orEmpty()
        }
        AlertDialog(
            onDismissRequest = { open = null },
            title = { Text(component.license) },
            text = {
                Text(
                    text,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier
                        .verticalScroll(rememberScrollState())
                        .padding(bottom = 4.dp),
                )
            },
            confirmButton = { TextButton(onClick = { open = null }) { Text(stringResource(R.string.tool_ok)) } },
        )
    }
}

/** License files are hard-wrapped at ~80 columns; join lines into paragraphs so they wrap to the screen. */
private fun reflow(text: String): String =
    text.replace("\r\n", "\n")
        .split(Regex("\n\\s*\n"))
        .map { paragraph ->
            paragraph.lines()
                .map(String::trim)
                .filter { it.isNotEmpty() && !it.all { c -> c == '-' } }
                .joinToString(" ")
        }
        .filter(String::isNotEmpty)
        .joinToString("\n\n")
