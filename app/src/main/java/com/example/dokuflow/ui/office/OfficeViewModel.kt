package com.example.dokuflow.ui.office

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.dokuflow.R
import com.example.dokuflow.data.DocumentLibrary
import com.example.dokuflow.office.OfficeException
import com.example.dokuflow.office.OfficeFormat
import com.example.dokuflow.office.OfficeLabels
import com.example.dokuflow.office.OfficeRenderer
import com.example.dokuflow.office.RenderedDocument
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

sealed interface OfficeState {
    data object Loading : OfficeState
    data class Ready(val document: RenderedDocument) : OfficeState
    data class Failed(val reason: OfficeException.Reason) : OfficeState
}

class OfficeViewModel(
    private val context: Application,
    private val uri: Uri,
    private val name: String,
    val format: OfficeFormat,
    private val renderer: OfficeRenderer,
    private val library: DocumentLibrary,
) : ViewModel() {

    private val _state = MutableStateFlow<OfficeState>(OfficeState.Loading)
    val state: StateFlow<OfficeState> = _state.asStateFlow()

    /** Selected sheet of a workbook (always 0 for other documents). */
    private val _page = MutableStateFlow(0)
    val page: StateFlow<Int> = _page.asStateFlow()

    init {
        viewModelScope.launch { library.touch(uri.toString()) }
        load()
    }

    private fun load() {
        viewModelScope.launch {
            _state.value = OfficeState.Loading
            _state.value = try {
                OfficeState.Ready(renderer.render(uri, name, format, labels()))
            } catch (e: OfficeException) {
                OfficeState.Failed(e.reason)
            }
        }
    }

    fun selectPage(index: Int) {
        val pages = (state.value as? OfficeState.Ready)?.document?.pages ?: return
        if (index in pages.indices) _page.value = index
    }

    private fun labels() = context.officeLabels()

    override fun onCleared() {
        (_state.value as? OfficeState.Ready)?.document?.close()
    }
}

/** The translated words converters put into documents ("Chart", "Slide 3", …). */
fun Context.officeLabels() = OfficeLabels(
    image = getString(R.string.office_label_image),
    chart = getString(R.string.office_label_chart),
    embeddedObject = getString(R.string.office_label_object),
    truncated = getString(R.string.office_truncated),
    slide = getString(R.string.office_slide),
    emptySheet = getString(R.string.office_empty_sheet),
    emptyDocument = getString(R.string.office_empty_document),
)
