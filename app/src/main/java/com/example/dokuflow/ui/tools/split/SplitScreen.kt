package com.example.dokuflow.ui.tools.split

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.CallSplit
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material3.Button
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.dokuflow.R
import com.example.dokuflow.data.SavedFile
import com.example.dokuflow.pdf.PageRanges
import com.example.dokuflow.ui.theme.PdfRed
import com.example.dokuflow.ui.tools.common.ToolStatusHost
import com.example.dokuflow.ui.tools.common.messageRes
import com.example.dokuflow.ui.tools.common.rememberWriteAccess

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SplitScreen(
    viewModel: SplitViewModel,
    documentName: String,
    onBack: () -> Unit,
    onOpenResult: (SavedFile) -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val preview by viewModel.preview.collectAsStateWithLifecycle()
    val status by viewModel.status.collectAsStateWithLifecycle()
    val writeAccess = rememberWriteAccess()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.tool_split_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.action_back))
                    }
                },
            )
        },
        bottomBar = {
            Surface(tonalElevation = 3.dp) {
                Button(
                    onClick = { writeAccess { viewModel.run() } },
                    enabled = preview is SplitPreview.Ready,
                    modifier = Modifier
                        .fillMaxWidth()
                        // Keeps the button above the keyboard while typing page ranges.
                        .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))
                        .padding(16.dp),
                ) {
                    Icon(Icons.AutoMirrored.Outlined.CallSplit, contentDescription = null)
                    Spacer(Modifier.size(8.dp))
                    Text(
                        stringResource(
                            if (state.mode == SplitMode.EXTRACT) R.string.split_button_extract else R.string.split_button_split,
                        ),
                    )
                }
            }
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
        ) {
            ElevatedCard(Modifier.fillMaxWidth()) {
                ListItem(
                    leadingContent = { Icon(Icons.Filled.PictureAsPdf, contentDescription = null, tint = PdfRed) },
                    headlineContent = { Text(documentName, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    supportingContent = {
                        val count = state.pageCount
                        when {
                            state.loadError != null -> Text(
                                stringResource(state.loadError!!.messageRes()),
                                color = MaterialTheme.colorScheme.error,
                            )
                            count != null -> Text(pluralStringResource(R.plurals.page_count, count, count))
                            else -> Text(stringResource(R.string.tool_working))
                        }
                    },
                )
            }

            Spacer(Modifier.height(16.dp))
            Column(Modifier.selectableGroup()) {
                SplitMode.entries.forEach { mode ->
                    ListItem(
                        modifier = Modifier.selectable(
                            selected = state.mode == mode,
                            onClick = { viewModel.setMode(mode) },
                            role = Role.RadioButton,
                        ),
                        leadingContent = { RadioButton(selected = state.mode == mode, onClick = null) },
                        headlineContent = { Text(stringResource(mode.titleRes)) },
                        supportingContent = { Text(stringResource(mode.descriptionRes)) },
                    )
                }
            }

            Spacer(Modifier.height(8.dp))
            val pageCount = state.pageCount ?: 0
            if (state.mode == SplitMode.EVERY_N) {
                OutlinedTextField(
                    value = state.everyText,
                    onValueChange = viewModel::setEvery,
                    label = { Text(stringResource(R.string.split_every_label)) },
                    singleLine = true,
                    isError = preview is SplitPreview.InvalidCount,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                OutlinedTextField(
                    value = state.rangesText,
                    onValueChange = viewModel::setRanges,
                    label = { Text(stringResource(R.string.split_pages_label)) },
                    placeholder = { Text(stringResource(R.string.split_pages_hint)) },
                    singleLine = true,
                    isError = preview is SplitPreview.InvalidRanges,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                val (text, isError) = previewText(preview, pageCount)
                Text(
                    text,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }

    ToolStatusHost(status = status, onDismiss = viewModel::dismissStatus, onOpen = onOpenResult)
}

@Composable
private fun previewText(preview: SplitPreview, pageCount: Int): Pair<String, Boolean> = when (preview) {
    SplitPreview.Loading -> "" to false
    SplitPreview.NeedsInput -> stringResource(R.string.split_needs_input) to false
    SplitPreview.InvalidCount -> stringResource(R.string.split_error_count, pageCount) to true
    is SplitPreview.Ready -> {
        val pages = preview.files.sumOf { it.size }
        pluralStringResource(R.plurals.split_preview_files, preview.files.size, preview.files.size) +
            " · " + pluralStringResource(R.plurals.page_count, pages, pages) to false
    }
    is SplitPreview.InvalidRanges -> when (preview.error.reason) {
        PageRanges.Reason.EMPTY -> stringResource(R.string.split_needs_input)
        PageRanges.Reason.SYNTAX -> stringResource(R.string.split_error_syntax, preview.error.token)
        PageRanges.Reason.OUT_OF_BOUNDS -> stringResource(R.string.split_error_bounds, preview.error.token, pageCount)
        PageRanges.Reason.REVERSED -> stringResource(R.string.split_error_reversed, preview.error.token)
    } to true
}

private val SplitMode.titleRes: Int
    get() = when (this) {
        SplitMode.EXTRACT -> R.string.split_mode_extract
        SplitMode.RANGES -> R.string.split_mode_ranges
        SplitMode.EVERY_N -> R.string.split_mode_every
    }

private val SplitMode.descriptionRes: Int
    get() = when (this) {
        SplitMode.EXTRACT -> R.string.split_mode_extract_desc
        SplitMode.RANGES -> R.string.split_mode_ranges_desc
        SplitMode.EVERY_N -> R.string.split_mode_every_desc
    }
