package com.example.dokuflow.ui.viewer

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.dokuflow.data.DocumentLibrary
import androidx.core.net.toUri
import com.example.dokuflow.data.SettingsRepository
import com.example.dokuflow.pdf.OutlineEntry
import com.example.dokuflow.pdf.PdfToolbox
import com.example.dokuflow.pdf.ToolException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.FileNotFoundException

enum class ViewerError { PERMISSION_LOST, NOT_FOUND, UNREADABLE }

data class ViewerUiState(
    val pageCount: Int = 0,
    /** Zero-based first visible page. */
    val currentPage: Int = 0,
    /** Saved reading position; null until loaded from storage. */
    val initialPage: Int? = null,
    val nightReading: Boolean = false,
    val error: ViewerError? = null,
    /** Zero-based bookmarked pages, ascending. */
    val bookmarks: List<Int> = emptyList(),
    val favorite: Boolean = false,
)

sealed interface OutlineState {
    data object Idle : OutlineState
    data object Loading : OutlineState
    data class Loaded(val entries: List<OutlineEntry>) : OutlineState
    data object Unavailable : OutlineState
}

class ViewerViewModel(
    context: Context,
    private val uri: String,
    private val library: DocumentLibrary,
    private val settings: SettingsRepository,
    private val toolbox: PdfToolbox,
    private val applicationScope: CoroutineScope,
) : ViewModel() {

    private val state = MutableStateFlow(ViewerUiState())

    val uiState: StateFlow<ViewerUiState> = combine(state, settings.nightReading, library.file(uri)) { s, night, file ->
        s.copy(nightReading = night, bookmarks = file?.bookmarks.orEmpty(), favorite = file?.favorite == true)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, ViewerUiState())

    private val _outline = MutableStateFlow<OutlineState>(OutlineState.Idle)
    val outline: StateFlow<OutlineState> = _outline.asStateFlow()

    private val _readAloudAvailability = MutableStateFlow(ReadAloudAvailability.CHECKING)
    val readAloudAvailability: StateFlow<ReadAloudAvailability> = _readAloudAvailability.asStateFlow()

    private var readAloudChecked = false

    val readAloud = ReadAloudController(context, viewModelScope) { toolbox.openTextReader(uri.toUri()) }

    init {
        viewModelScope.launch {
            val file = library.touch(uri)
            state.update { it.copy(initialPage = file?.lastPage ?: 0) }
        }
        observeReadingPosition()
    }

    @OptIn(FlowPreview::class)
    private fun observeReadingPosition() {
        viewModelScope.launch {
            state.map { it.currentPage }
                .distinctUntilChanged()
                .drop(1)
                .debounce(1_000)
                .collect { saveProgress() }
        }
    }

    fun onDocumentLoaded(pageCount: Int) {
        state.update { it.copy(pageCount = pageCount, error = null) }
        checkReadAloud()
    }

    /** Samples the text once: read aloud is offered for Latin-script text only. */
    private fun checkReadAloud() {
        if (readAloudChecked) return
        readAloudChecked = true
        viewModelScope.launch {
            _readAloudAvailability.value = try {
                val sample = toolbox.sampleText(uri.toUri())
                when {
                    sample.isCyrillic -> ReadAloudAvailability.HIDDEN
                    sample.hasText -> ReadAloudAvailability.AVAILABLE
                    else -> ReadAloudAvailability.NO_TEXT
                }
            } catch (_: ToolException) {
                ReadAloudAvailability.HIDDEN
            }
        }
    }

    fun onDocumentError(error: Throwable) {
        state.update { it.copy(error = error.toViewerError()) }
    }

    fun onPageChanged(page: Int) {
        state.update { it.copy(currentPage = page) }
    }

    fun toggleFavorite() {
        applicationScope.launch { library.toggleFavorite(uri) }
    }

    fun toggleBookmark(page: Int = state.value.currentPage) {
        applicationScope.launch { library.toggleBookmark(uri, page) }
    }

    /** Loads the document's own table of contents once, the first time it is asked for. */
    fun loadOutline() {
        if (_outline.value != OutlineState.Idle) return
        _outline.value = OutlineState.Loading
        viewModelScope.launch {
            _outline.value = try {
                OutlineState.Loaded(toolbox.readOutline(uri.toUri()))
            } catch (_: ToolException) {
                OutlineState.Unavailable
            }
        }
    }

    fun setNightReading(enabled: Boolean) {
        viewModelScope.launch { settings.setNightReading(enabled) }
    }

    /** Removes the document from the recent list (it stays on the device). */
    fun forget() {
        applicationScope.launch { library.forget(uri) }
    }

    override fun onCleared() {
        readAloud.release()
        // viewModelScope is already cancelled here; flush the last position on the app scope.
        applicationScope.launch { saveProgress() }
    }

    private suspend fun saveProgress() {
        val s = state.value
        if (s.pageCount > 0 && s.error == null) library.saveProgress(uri, s.currentPage, s.pageCount)
    }
}

private fun Throwable.toViewerError(): ViewerError =
    generateSequence(this) { it.cause }
        .firstNotNullOfOrNull {
            when (it) {
                is SecurityException -> ViewerError.PERMISSION_LOST
                is FileNotFoundException -> ViewerError.NOT_FOUND
                else -> null
            }
        } ?: ViewerError.UNREADABLE
