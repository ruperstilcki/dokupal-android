package com.example.dokuflow.ui.tools.pdf

import android.app.Application
import android.net.Uri
import android.text.format.Formatter
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Compress
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.dokuflow.R
import com.example.dokuflow.data.SavedFile
import com.example.dokuflow.pdf.CompressionLevel
import com.example.dokuflow.pdf.PdfToolbox
import com.example.dokuflow.ui.tools.common.OptionLabel
import com.example.dokuflow.ui.tools.common.RadioChoice
import com.example.dokuflow.ui.tools.common.SourceToolScaffold
import com.example.dokuflow.ui.tools.common.SourceToolViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.roundToInt

class CompressViewModel(
    context: Application,
    uri: Uri,
    documentName: String,
    private val toolbox: PdfToolbox,
) : SourceToolViewModel(context, uri, documentName) {

    private val _level = MutableStateFlow(CompressionLevel.MEDIUM)
    val level: StateFlow<CompressionLevel> = _level.asStateFlow()

    fun setLevel(level: CompressionLevel) {
        _level.value = level
    }

    fun run() {
        val level = _level.value
        runToolWithSummary {
            val result = toolbox.compress(uri, level, context.getString(R.string.compressed_output_name, baseName))
            val saved = ((1 - result.sizeAfter.toDouble() / result.sizeBefore) * 100).roundToInt().coerceIn(0, 99)
            val summary = context.getString(
                R.string.compress_summary,
                Formatter.formatShortFileSize(context, result.sizeBefore),
                Formatter.formatShortFileSize(context, result.sizeAfter),
                saved,
            )
            listOf(result.file) to summary
        }
    }
}

@Composable
fun CompressScreen(
    viewModel: CompressViewModel,
    documentName: String,
    onBack: () -> Unit,
    onOpenResult: (SavedFile) -> Unit,
) {
    val source by viewModel.source.collectAsStateWithLifecycle()
    val level by viewModel.level.collectAsStateWithLifecycle()
    val status by viewModel.status.collectAsStateWithLifecycle()

    SourceToolScaffold(
        title = stringResource(R.string.tool_compress_title),
        documentName = documentName,
        source = source,
        status = status,
        buttonText = stringResource(R.string.compress_button),
        buttonIcon = Icons.Outlined.Compress,
        buttonEnabled = source.pageCount != null,
        onRun = viewModel::run,
        onBack = onBack,
        onDismissStatus = viewModel::dismissStatus,
        onOpenResult = onOpenResult,
    ) {
        OptionLabel(stringResource(R.string.compress_level))
        RadioChoice(
            options = CompressionLevel.entries,
            selected = level,
            title = { stringResource(it.titleRes) },
            description = { stringResource(it.descriptionRes) },
            onSelect = viewModel::setLevel,
        )
        Text(
            stringResource(R.string.compress_note),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private val CompressionLevel.titleRes: Int
    get() = when (this) {
        CompressionLevel.LIGHT -> R.string.compress_light
        CompressionLevel.MEDIUM -> R.string.compress_medium
        CompressionLevel.STRONG -> R.string.compress_strong
    }

private val CompressionLevel.descriptionRes: Int
    get() = when (this) {
        CompressionLevel.LIGHT -> R.string.compress_light_desc
        CompressionLevel.MEDIUM -> R.string.compress_medium_desc
        CompressionLevel.STRONG -> R.string.compress_strong_desc
    }
