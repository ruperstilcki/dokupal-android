package com.example.dokuflow.ui.tools.organize

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.lifecycle.viewModelScope
import com.example.dokuflow.R
import com.example.dokuflow.data.OutputStore
import com.example.dokuflow.pdf.PageEdits
import com.example.dokuflow.pdf.PageItem
import com.example.dokuflow.pdf.PdfThumbnails
import com.example.dokuflow.pdf.PdfToolbox
import com.example.dokuflow.pdf.ToolError
import com.example.dokuflow.ui.tools.common.ToolViewModel
import com.example.dokuflow.ui.tools.common.pagesOutputName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.IOException

sealed interface SourceState {
    data object Loading : SourceState
    data class Ready(val thumbnails: PdfThumbnails) : SourceState
    data class Failed(val error: ToolError) : SourceState
}

/** Opens a PDF (also used by the split tool), mapping failures to user-facing errors. */
suspend fun openThumbnails(context: Context, uri: Uri): SourceState = try {
    SourceState.Ready(PdfThumbnails.open(context, uri))
} catch (_: SecurityException) {
    // PdfRenderer reports password-protected documents this way.
    SourceState.Failed(ToolError.PASSWORD_PROTECTED)
} catch (_: IOException) {
    SourceState.Failed(ToolError.UNREADABLE)
} catch (_: IllegalArgumentException) {
    SourceState.Failed(ToolError.UNREADABLE)
}

class OrganizeViewModel(
    private val context: Application,
    private val uri: Uri,
    documentName: String,
    private val toolbox: PdfToolbox,
    private val applicationScope: CoroutineScope,
) : ToolViewModel() {

    private val baseName = OutputStore.baseName(documentName)

    private val _source = MutableStateFlow<SourceState>(SourceState.Loading)
    val source: StateFlow<SourceState> = _source.asStateFlow()

    private val _pages = MutableStateFlow<List<PageItem>>(emptyList())
    val pages: StateFlow<List<PageItem>> = _pages.asStateFlow()

    /** Source page indexes of the selected pages. */
    private val _selected = MutableStateFlow<Set<Int>>(emptySet())
    val selected: StateFlow<Set<Int>> = _selected.asStateFlow()

    /** The arrangement last saved (or the original), to detect unsaved changes. */
    private val baseline = MutableStateFlow<List<PageItem>>(emptyList())
    val hasChanges: StateFlow<Boolean> = combine(_pages, baseline) { pages, saved -> pages != saved }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    init {
        viewModelScope.launch {
            val state = openThumbnails(context, uri)
            if (state is SourceState.Ready) {
                val initial = PageEdits.initial(state.thumbnails.pageCount)
                _pages.value = initial
                baseline.value = initial
            }
            _source.value = state
        }
    }

    fun toggle(sourceIndex: Int) {
        _selected.update { if (sourceIndex in it) it - sourceIndex else it + sourceIndex }
    }

    fun selectAll() {
        _selected.value = _pages.value.map { it.sourceIndex }.toSet()
    }

    fun clearSelection() {
        _selected.value = emptySet()
    }

    fun rotateSelected(degrees: Int) {
        _pages.update { PageEdits.rotate(it, _selected.value, degrees) }
    }

    /** Deletes the selection; at least one page always remains. */
    fun deleteSelected() {
        val selected = _selected.value
        if (selected.isEmpty() || selected.size >= _pages.value.size) return
        _pages.update { PageEdits.delete(it, selected) }
        _selected.value = emptySet()
    }

    fun move(fromKey: Any?, toKey: Any?) {
        _pages.update { list ->
            val from = list.indexOfFirst { it.sourceIndex == fromKey }
            val to = list.indexOfFirst { it.sourceIndex == toKey }
            if (from < 0 || to < 0) list else PageEdits.move(list, from, to)
        }
    }

    fun saveAll() {
        val pages = _pages.value
        if (pages.isEmpty()) return
        val name = context.getString(R.string.organize_output_name, baseName)
        runTool {
            listOf(toolbox.rebuild(uri, pages, name)).also { baseline.value = pages }
        }
    }

    fun extractSelected() {
        val pages = PageEdits.selectedInOrder(_pages.value, _selected.value)
        if (pages.isEmpty()) return
        val name = context.pagesOutputName(baseName, pages.map { it.sourceIndex })
        runTool { listOf(toolbox.rebuild(uri, pages, name)) }
    }

    override fun onCleared() {
        val state = _source.value
        if (state is SourceState.Ready) applicationScope.launch { state.thumbnails.close() }
    }
}
