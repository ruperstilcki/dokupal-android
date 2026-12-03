package com.example.dokuflow.ui.tools.merge

import android.app.Application
import android.net.Uri
import androidx.lifecycle.viewModelScope
import com.example.dokuflow.R
import com.example.dokuflow.pdf.PdfToolbox
import com.example.dokuflow.ui.tools.common.ToolViewModel
import com.example.dokuflow.util.outputTimestamp
import com.example.dokuflow.util.queryUriInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class MergeItem(val uri: Uri, val name: String, val sizeBytes: Long?)

class MergeViewModel(
    private val context: Application,
    private val toolbox: PdfToolbox,
) : ToolViewModel() {

    private val _items = MutableStateFlow<List<MergeItem>>(emptyList())
    val items: StateFlow<List<MergeItem>> = _items.asStateFlow()

    fun add(uris: List<Uri>) {
        viewModelScope.launch {
            val fallback = context.getString(R.string.default_document_name)
            val added = withContext(Dispatchers.IO) {
                uris.map { uri ->
                    val info = context.contentResolver.queryUriInfo(uri)
                    MergeItem(uri, info.displayName ?: fallback, info.sizeBytes)
                }
            }
            // The same file twice is allowed (e.g. a cover page); only exact re-adds are ignored.
            _items.update { current -> current + added.filter { a -> current.none { it.uri == a.uri } } }
        }
    }

    fun remove(item: MergeItem) {
        _items.update { list -> list.filterNot { it.uri == item.uri } }
    }

    /** Moves by list key (the URI string), so non-file rows in the list don't shift indexes. */
    fun move(fromKey: Any?, toKey: Any?) {
        _items.update { list ->
            val from = list.indexOfFirst { it.uri.toString() == fromKey }
            val to = list.indexOfFirst { it.uri.toString() == toKey }
            if (from < 0 || to < 0) list else list.toMutableList().apply { add(to, removeAt(from)) }
        }
    }

    fun merge() {
        val sources = _items.value.map { it.uri }
        if (sources.size < 2) return
        val name = context.getString(R.string.merge_output_name, outputTimestamp())
        runTool { listOf(toolbox.merge(sources, name)) }
    }
}
