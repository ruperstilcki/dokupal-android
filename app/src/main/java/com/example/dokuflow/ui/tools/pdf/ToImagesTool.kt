package com.example.dokuflow.ui.tools.pdf

import android.app.Application
import android.net.Uri
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Collections
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.dokuflow.R
import com.example.dokuflow.data.SavedFile
import com.example.dokuflow.pdf.ImageFormat
import com.example.dokuflow.pdf.PageRanges
import com.example.dokuflow.pdf.PdfToolbox
import com.example.dokuflow.ui.tools.common.OptionLabel
import com.example.dokuflow.ui.tools.common.RadioChoice
import com.example.dokuflow.ui.tools.common.SegmentedChoice
import com.example.dokuflow.ui.tools.common.SourceInfo
import com.example.dokuflow.ui.tools.common.SourceToolScaffold
import com.example.dokuflow.ui.tools.common.SourceToolViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class ImageResolution(val dpi: Int, val labelRes: Int) {
    SCREEN(96, R.string.resolution_screen),
    STANDARD(150, R.string.resolution_standard),
    PRINT(300, R.string.resolution_print),
}

data class ToImagesState(
    val allPages: Boolean = true,
    val rangesText: String = "",
    val format: ImageFormat = ImageFormat.JPEG,
    val resolution: ImageResolution = ImageResolution.STANDARD,
)

/** The chosen zero-based pages, or the parse error to show. */
private fun ToImagesState.selection(pageCount: Int?): Pair<List<Int>?, PageRanges.Result.Error?> {
    val count = pageCount ?: return null to null
    if (allPages) return (0 until count).toList() to null
    return when (val result = PageRanges.parse(rangesText, count)) {
        is PageRanges.Result.Ok -> result.ranges.flatMap { it.toList() }.distinct() to null
        is PageRanges.Result.Error -> null to result
    }
}

class ToImagesViewModel(
    context: Application,
    uri: Uri,
    documentName: String,
    private val toolbox: PdfToolbox,
) : SourceToolViewModel(context, uri, documentName) {

    private val _state = MutableStateFlow(ToImagesState())
    val state: StateFlow<ToImagesState> = _state.asStateFlow()

    fun update(transform: (ToImagesState) -> ToImagesState) = _state.update(transform)

    fun run() {
        val s = _state.value
        val pages = s.selection(source.value.pageCount).first ?: return
        runTool {
            toolbox.toImages(uri, pages, s.resolution.dpi, s.format) { page ->
                context.getString(R.string.page_output_name, baseName, page + 1)
            }
        }
    }
}

@Composable
fun ToImagesScreen(
    viewModel: ToImagesViewModel,
    documentName: String,
    onBack: () -> Unit,
    onOpenResult: (SavedFile) -> Unit,
) {
    val source: SourceInfo by viewModel.source.collectAsStateWithLifecycle()
    val state by viewModel.state.collectAsStateWithLifecycle()
    val status by viewModel.status.collectAsStateWithLifecycle()
    val (pages, error) = state.selection(source.pageCount)
    val count = pages?.size ?: 0

    SourceToolScaffold(
        title = stringResource(R.string.tool_to_images_title),
        documentName = documentName,
        source = source,
        status = status,
        buttonText = pluralStringResource(R.plurals.to_images_button, count, count),
        buttonIcon = Icons.Outlined.Collections,
        buttonEnabled = count > 0,
        onRun = viewModel::run,
        onBack = onBack,
        onDismissStatus = viewModel::dismissStatus,
        onOpenResult = onOpenResult,
    ) {
        OptionLabel(stringResource(R.string.split_pages_label))
        RadioChoice(
            options = listOf(true, false),
            selected = state.allPages,
            title = { stringResource(if (it) R.string.to_images_all_pages else R.string.to_images_some_pages) },
            onSelect = { all -> viewModel.update { it.copy(allPages = all) } },
        )
        if (!state.allPages) {
            OutlinedTextField(
                value = state.rangesText,
                onValueChange = { text -> viewModel.update { it.copy(rangesText = text) } },
                label = { Text(stringResource(R.string.split_pages_label)) },
                placeholder = { Text(stringResource(R.string.split_pages_hint)) },
                singleLine = true,
                isError = error != null && error.reason != PageRanges.Reason.EMPTY,
                supportingText = {
                    val pageCount = source.pageCount ?: 0
                    Text(
                        when (error?.reason) {
                            null -> ""
                            PageRanges.Reason.EMPTY -> stringResource(R.string.split_needs_input)
                            PageRanges.Reason.SYNTAX -> stringResource(R.string.split_error_syntax, error.token)
                            PageRanges.Reason.OUT_OF_BOUNDS -> stringResource(R.string.split_error_bounds, error.token, pageCount)
                            PageRanges.Reason.REVERSED -> stringResource(R.string.split_error_reversed, error.token)
                        },
                    )
                },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth(),
            )
        }

        OptionLabel(stringResource(R.string.to_images_format))
        SegmentedChoice(ImageFormat.entries, state.format, {
            stringResource(if (it == ImageFormat.JPEG) R.string.format_jpg else R.string.format_png)
        }) { format -> viewModel.update { it.copy(format = format) } }

        OptionLabel(stringResource(R.string.to_images_resolution))
        RadioChoice(
            options = ImageResolution.entries,
            selected = state.resolution,
            title = { stringResource(it.labelRes, it.dpi) },
            onSelect = { resolution -> viewModel.update { it.copy(resolution = resolution) } },
        )
        Text(
            stringResource(R.string.to_images_note),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
