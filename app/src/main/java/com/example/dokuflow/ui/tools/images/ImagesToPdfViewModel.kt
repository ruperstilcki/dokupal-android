package com.example.dokuflow.ui.tools.images

import android.app.Application
import android.net.Uri
import com.example.dokuflow.R
import com.example.dokuflow.pdf.PageSizeOption
import com.example.dokuflow.pdf.PdfToolbox
import com.example.dokuflow.ui.tools.common.ToolViewModel
import com.example.dokuflow.util.outputTimestamp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** [id] keeps list keys unique even when the same image is added twice. */
data class ImageItem(val id: Long, val uri: Uri)

class ImagesToPdfViewModel(
    private val context: Application,
    private val toolbox: PdfToolbox,
) : ToolViewModel() {

    private var nextId = 0L

    private val _items = MutableStateFlow<List<ImageItem>>(emptyList())
    val items: StateFlow<List<ImageItem>> = _items.asStateFlow()

    private val _pageSize = MutableStateFlow(PageSizeOption.A4)
    val pageSize: StateFlow<PageSizeOption> = _pageSize.asStateFlow()

    fun add(uris: List<Uri>) {
        _items.update { current -> current + uris.map { ImageItem(nextId++, it) } }
    }

    fun remove(item: ImageItem) {
        _items.update { it - item }
    }

    fun move(fromKey: Any?, toKey: Any?) {
        _items.update { list ->
            val from = list.indexOfFirst { it.id == fromKey }
            val to = list.indexOfFirst { it.id == toKey }
            if (from < 0 || to < 0) list else list.toMutableList().apply { add(to, removeAt(from)) }
        }
    }

    fun setPageSize(option: PageSizeOption) {
        _pageSize.value = option
    }

    fun create() {
        val images = _items.value.map { it.uri }
        if (images.isEmpty()) return
        val name = context.getString(R.string.images_output_name, outputTimestamp())
        val size = _pageSize.value
        runTool { listOf(toolbox.imagesToPdf(images, size, name)) }
    }
}
