package com.example.dokuflow.ui.tools.pdf

import android.app.Application
import android.net.Uri
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.TextFields
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.dokuflow.R
import com.example.dokuflow.data.SavedFile
import com.example.dokuflow.pdf.OcrProgress
import com.example.dokuflow.pdf.PdfToolbox
import com.example.dokuflow.ui.tools.common.SourceToolScaffold
import com.example.dokuflow.ui.tools.common.SourceToolViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class OcrState(val skipPagesWithText: Boolean = true, val saveText: Boolean = false)

class OcrViewModel(
    context: Application,
    uri: Uri,
    documentName: String,
    private val toolbox: PdfToolbox,
) : SourceToolViewModel(context, uri, documentName) {

    private val _state = MutableStateFlow(OcrState())
    val state: StateFlow<OcrState> = _state.asStateFlow()

    fun update(transform: (OcrState) -> OcrState) = _state.update(transform)

    fun run() {
        val s = _state.value
        runToolWithSummary {
            val result = toolbox.recognizeText(
                source = uri,
                skipPagesWithText = s.skipPagesWithText,
                saveText = s.saveText,
                outputName = context.getString(R.string.ocr_output_name, baseName),
            ) { progress ->
                reportProgress(
                    when (progress) {
                        is OcrProgress.Downloading -> progress.percent
                            ?.let { context.getString(R.string.ocr_downloading_percent, it) }
                            ?: context.getString(R.string.ocr_downloading)
                        is OcrProgress.Page -> context.getString(R.string.ocr_progress_page, progress.page + 1, progress.pageCount)
                    },
                )
            }
            val res = context.resources
            val summary = buildList {
                add(res.getQuantityString(R.plurals.ocr_summary, result.recognizedPages, result.recognizedPages))
                if (result.unsupportedPages > 0) {
                    add(res.getQuantityString(R.plurals.ocr_summary_unsupported, result.unsupportedPages, result.unsupportedPages))
                }
            }.joinToString(" ")
            result.files to summary
        }
    }
}

@Composable
fun OcrScreen(
    viewModel: OcrViewModel,
    documentName: String,
    onBack: () -> Unit,
    onOpenResult: (SavedFile) -> Unit,
) {
    val source by viewModel.source.collectAsStateWithLifecycle()
    val state by viewModel.state.collectAsStateWithLifecycle()
    val status by viewModel.status.collectAsStateWithLifecycle()

    SourceToolScaffold(
        title = stringResource(R.string.tool_ocr_title),
        documentName = documentName,
        source = source,
        status = status,
        buttonText = stringResource(R.string.ocr_button),
        buttonIcon = Icons.Outlined.TextFields,
        buttonEnabled = source.pageCount != null,
        onRun = viewModel::run,
        onBack = onBack,
        onDismissStatus = viewModel::dismissStatus,
        onOpenResult = onOpenResult,
    ) {
        OptionSwitch(
            title = stringResource(R.string.ocr_skip_text_pages),
            description = stringResource(R.string.ocr_skip_text_pages_desc),
            checked = state.skipPagesWithText,
        ) { on -> viewModel.update { it.copy(skipPagesWithText = on) } }
        OptionSwitch(
            title = stringResource(R.string.ocr_save_text),
            description = stringResource(R.string.ocr_save_text_desc),
            checked = state.saveText,
        ) { on -> viewModel.update { it.copy(saveText = on) } }
        Text(
            stringResource(R.string.ocr_note),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 8.dp),
        )
    }
}

@Composable
private fun OptionSwitch(title: String, description: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    ListItem(
        modifier = Modifier.toggleable(value = checked, onValueChange = onChange, role = Role.Switch),
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        headlineContent = { Text(title) },
        supportingContent = { Text(description) },
        trailingContent = { Switch(checked = checked, onCheckedChange = null) },
    )
}
