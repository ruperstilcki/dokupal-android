package com.example.dokuflow.ui.tools.split

import android.app.Application
import android.net.Uri
import androidx.lifecycle.viewModelScope
import com.example.dokuflow.R
import com.example.dokuflow.data.OutputStore
import com.example.dokuflow.pdf.PageRanges
import com.example.dokuflow.pdf.PdfToolbox
import com.example.dokuflow.pdf.SplitPlan
import com.example.dokuflow.pdf.ToolError
import com.example.dokuflow.ui.tools.common.ToolViewModel
import com.example.dokuflow.ui.tools.common.pagesOutputName
import com.example.dokuflow.ui.tools.organize.SourceState
import com.example.dokuflow.ui.tools.organize.openThumbnails
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class SplitMode { EXTRACT, RANGES, EVERY_N }

data class SplitUiState(
    val pageCount: Int? = null,
    val loadError: ToolError? = null,
    val mode: SplitMode = SplitMode.EXTRACT,
    val rangesText: String = "",
    val everyText: String = "1",
)

sealed interface SplitPreview {
    data object Loading : SplitPreview
    data object NeedsInput : SplitPreview
    data class Ready(val files: List<List<Int>>) : SplitPreview
    data class InvalidRanges(val error: PageRanges.Result.Error) : SplitPreview
    data object InvalidCount : SplitPreview
}

/** What the current inputs would produce (pure, so the screen can preview it live). */
fun SplitUiState.preview(): SplitPreview {
    val count = pageCount ?: return SplitPreview.Loading
    return when (mode) {
        SplitMode.EVERY_N -> {
            val n = everyText.toIntOrNull()
            if (n == null || n < 1 || n > count) SplitPreview.InvalidCount
            else SplitPreview.Ready(SplitPlan.everyNPages(count, n))
        }
        SplitMode.EXTRACT, SplitMode.RANGES -> when (val result = PageRanges.parse(rangesText, count)) {
            is PageRanges.Result.Error ->
                if (result.reason == PageRanges.Reason.EMPTY) SplitPreview.NeedsInput else SplitPreview.InvalidRanges(result)
            is PageRanges.Result.Ok ->
                SplitPreview.Ready(
                    if (mode == SplitMode.EXTRACT) SplitPlan.extractIntoOne(result.ranges)
                    else SplitPlan.onePerRange(result.ranges),
                )
        }
    }
}

class SplitViewModel(
    private val context: Application,
    private val uri: Uri,
    documentName: String,
    private val toolbox: PdfToolbox,
) : ToolViewModel() {

    private val baseName = OutputStore.baseName(documentName)

    private val _state = MutableStateFlow(SplitUiState())
    val state: StateFlow<SplitUiState> = _state.asStateFlow()
    val preview: StateFlow<SplitPreview> = _state.map { it.preview() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, SplitPreview.Loading)

    init {
        viewModelScope.launch {
            when (val source = openThumbnails(context, uri)) {
                is SourceState.Ready -> {
                    val count = source.thumbnails.pageCount
                    source.thumbnails.close()
                    _state.update { it.copy(pageCount = count) }
                }
                is SourceState.Failed -> _state.update { it.copy(loadError = source.error) }
                SourceState.Loading -> Unit
            }
        }
    }

    fun setMode(mode: SplitMode) = _state.update { it.copy(mode = mode) }
    fun setRanges(text: String) = _state.update { it.copy(rangesText = text) }
    fun setEvery(text: String) = _state.update { it.copy(everyText = text.filter(Char::isDigit).take(5)) }

    fun run() {
        val plan = (preview.value as? SplitPreview.Ready)?.files ?: return
        val mode = _state.value.mode
        runTool {
            toolbox.split(uri, plan) { index, pages ->
                if (mode == SplitMode.EVERY_N) {
                    context.getString(R.string.part_output_name, baseName, index + 1)
                } else {
                    context.pagesOutputName(baseName, pages)
                }
            }
        }
    }
}
