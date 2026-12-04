package com.example.dokuflow.ui.annotate

import android.app.Application
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.util.SizeF
import android.widget.Toast
import androidx.lifecycle.viewModelScope
import com.example.dokuflow.R
import com.example.dokuflow.data.OutputStore
import com.example.dokuflow.data.SignatureRepository
import com.example.dokuflow.pdf.PdfToolbox
import com.example.dokuflow.pdf.annotate.ImageMark
import com.example.dokuflow.pdf.annotate.InkMark
import com.example.dokuflow.pdf.annotate.Mark
import com.example.dokuflow.pdf.annotate.MarkHistory
import com.example.dokuflow.pdf.annotate.Marks
import com.example.dokuflow.pdf.annotate.PagePoint
import com.example.dokuflow.pdf.annotate.Signature
import com.example.dokuflow.pdf.annotate.SignatureMark
import com.example.dokuflow.pdf.annotate.TextMark
import com.example.dokuflow.ui.tools.common.ToolViewModel
import com.example.dokuflow.ui.tools.organize.SourceState
import com.example.dokuflow.ui.tools.organize.openThumbnails
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlin.math.max

enum class AnnotateTool { SELECT, PEN, HIGHLIGHTER, TEXT, ERASER }

data class AnnotateUiState(
    val pageCount: Int = 0,
    val page: Int = 0,
    /** Size of [page] in points as displayed; null while loading. */
    val pageSize: SizeF? = null,
    val tool: AnnotateTool = AnnotateTool.PEN,
    val penColor: Int = PEN_COLORS[0],
    val penWidth: Float = PEN_WIDTHS[1],
    val highlighterColor: Int = HIGHLIGHTER_COLORS[0],
    val textColor: Int = PEN_COLORS[0],
    val textSize: Float = TEXT_SIZES[1],
    val signatureColor: Int = PEN_COLORS[0],
    /** Pen and highlighter draw straight lines (for underlining or striking through text). */
    val straight: Boolean = false,
    /** New text is placed as a sticky note (text on a yellow card). */
    val textNote: Boolean = false,
    /** A picked picture is being prepared. */
    val loadingImage: Boolean = false,
    val selectedId: Long? = null,
)

val PEN_COLORS = listOf(0xFF111111.toInt(), 0xFF1A56DB.toInt(), 0xFFD93025.toInt(), 0xFF188038.toInt())
val HIGHLIGHTER_COLORS = listOf(0xFFFFE135.toInt(), 0xFF7CFC6A.toInt(), 0xFFFF8AC6.toInt(), 0xFF7FD8FF.toInt())
val PEN_WIDTHS = listOf(1.2f, 2.5f, 5f)
val TEXT_SIZES = listOf(10f, 14f, 20f, 28f)
const val HIGHLIGHTER_WIDTH = 14f

class AnnotateViewModel(
    private val context: Application,
    private val uri: Uri,
    documentName: String,
    initialPage: Int,
    private val toolbox: PdfToolbox,
    private val signatureRepository: SignatureRepository,
    private val applicationScope: CoroutineScope,
) : ToolViewModel() {

    private val baseName = OutputStore.baseName(documentName)
    private var nextId = 1L

    private val _source = MutableStateFlow<SourceState>(SourceState.Loading)
    val source: StateFlow<SourceState> = _source.asStateFlow()

    private val _state = MutableStateFlow(AnnotateUiState(page = initialPage.coerceAtLeast(0)))
    val state: StateFlow<AnnotateUiState> = _state.asStateFlow()

    private val _history = MutableStateFlow(MarkHistory())
    val history: StateFlow<MarkHistory> = _history.asStateFlow()

    /** Marks as last saved, to tell whether leaving would lose work. */
    private val saved = MutableStateFlow<List<Mark>>(emptyList())
    val hasChanges: StateFlow<Boolean> = combine(_history, saved) { h, s -> h.marks != s }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    val signatures: StateFlow<List<Signature>> = signatureRepository.signatures
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    init {
        viewModelScope.launch {
            val source = openThumbnails(context, uri)
            if (source is SourceState.Ready) {
                val count = source.thumbnails.pageCount
                _state.update { it.copy(pageCount = count, page = it.page.coerceIn(0, count - 1)) }
            }
            _source.value = source
            loadPageSize()
        }
    }

    private val marks get() = _history.value.marks
    private fun push(newMarks: List<Mark>) = _history.update { it.push(newMarks) }

    fun goToPage(page: Int) {
        val count = _state.value.pageCount
        if (page !in 0 until count || page == _state.value.page) return
        _state.update { it.copy(page = page, pageSize = null, selectedId = null) }
        loadPageSize()
    }

    private fun loadPageSize() {
        val thumbnails = (_source.value as? SourceState.Ready)?.thumbnails ?: return
        val page = _state.value.page
        viewModelScope.launch {
            val size = thumbnails.pageSize(page) ?: return@launch
            _state.update { if (it.page == page) it.copy(pageSize = size) else it }
        }
    }

    fun setTool(tool: AnnotateTool) = _state.update {
        it.copy(tool = tool, selectedId = if (tool == AnnotateTool.SELECT) it.selectedId else null)
    }

    fun setPenColor(color: Int) = _state.update { it.copy(penColor = color) }
    fun setPenWidth(width: Float) = _state.update { it.copy(penWidth = width) }
    fun setHighlighterColor(color: Int) = _state.update { it.copy(highlighterColor = color) }
    fun setSignatureColor(color: Int) = _state.update { it.copy(signatureColor = color) }
    fun setStraight(straight: Boolean) = _state.update { it.copy(straight = straight) }

    fun select(id: Long?) = _state.update { it.copy(selectedId = id) }

    fun addInk(points: List<PagePoint>) {
        if (points.isEmpty()) return
        val s = _state.value
        val highlighter = s.tool == AnnotateTool.HIGHLIGHTER
        val width = if (highlighter) HIGHLIGHTER_WIDTH else s.penWidth
        push(
            marks + InkMark(
                id = nextId++,
                page = s.page,
                points = Marks.simplify(points, minDistance = width / 6),
                color = if (highlighter) s.highlighterColor else s.penColor,
                width = width,
                highlighter = highlighter,
            ),
        )
    }

    fun addText(at: PagePoint, text: String, size: Float, color: Int, width: Float, height: Float, note: Boolean) {
        if (text.isBlank()) return
        val s = _state.value
        val mark = TextMark(nextId++, s.page, at.x, at.y, text.trimEnd(), size, color, width, height, note)
        push(marks + keepOnPage(mark))
        _state.update { it.copy(textColor = color, textSize = size, textNote = note) }
    }

    fun updateText(id: Long, text: String, size: Float, color: Int, width: Float, height: Float, note: Boolean) {
        if (text.isBlank()) {
            delete(id)
            return
        }
        push(
            marks.map {
                if (it.id == id && it is TextMark) {
                    keepOnPage(it.copy(text = text.trimEnd(), size = size, color = color, width = width, height = height, note = note))
                } else {
                    it
                }
            },
        )
        _state.update { it.copy(textColor = color, textSize = size, textNote = note) }
    }

    /**
     * Copies the picture at [image] (scaled down, upright) into private storage and places it in
     * the middle of the current page, selected so it can be moved and resized.
     */
    fun placeImage(image: Uri) {
        val s = _state.value
        val page = s.pageSize ?: return
        if (s.loadingImage) return
        _state.update { it.copy(loadingImage = true) }
        viewModelScope.launch {
            val copy = withContext(Dispatchers.IO) { runCatching { copyImage(image) }.getOrNull() }
            _state.update { it.copy(loadingImage = false) }
            if (copy == null) {
                Toast.makeText(context, R.string.annotate_image_failed, Toast.LENGTH_SHORT).show()
                return@launch
            }
            val (path, aspect) = copy
            val box = Marks.centeredBox(aspect, page.width, page.height, maxWidthShare = 0.6f, maxHeightShare = 0.5f)
            val mark = ImageMark(nextId++, s.page, box.left, box.top, box.width, box.height, path)
            push(marks + mark)
            _state.update { it.copy(tool = AnnotateTool.SELECT, selectedId = mark.id) }
        }
    }

    /** This editor's own folder, so another editor's cleanup never touches its pictures. */
    private val imageDir = File(File(context.cacheDir, "annotate-images"), UUID.randomUUID().toString())

    /** Returns the copy's path and aspect ratio. Pictures with transparency stay PNG. */
    private fun copyImage(uri: Uri): Pair<String, Float> {
        val source = ImageDecoder.createSource(context.contentResolver, uri)
        // ImageDecoder applies EXIF rotation, so phone photos come out upright.
        val bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            val longSide = max(info.size.width, info.size.height)
            if (longSide > MAX_IMAGE_SIDE) {
                val scale = MAX_IMAGE_SIDE.toFloat() / longSide
                decoder.setTargetSize((info.size.width * scale).toInt().coerceAtLeast(1), (info.size.height * scale).toInt().coerceAtLeast(1))
            }
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
        try {
            val png = bitmap.hasAlpha()
            imageDir.mkdirs()
            val file = File(imageDir, "${UUID.randomUUID()}.${if (png) "png" else "jpg"}")
            file.outputStream().use { out ->
                val format = if (png) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
                if (!bitmap.compress(format, JPEG_QUALITY, out)) throw IOException("Could not encode picture")
            }
            return file.absolutePath to bitmap.width.toFloat() / bitmap.height.coerceAtLeast(1)
        } finally {
            bitmap.recycle()
        }
    }

    /** Places [signature] in the middle of the current page and selects it for moving. */
    fun placeSignature(signature: Signature) {
        val s = _state.value
        val page = s.pageSize ?: return
        var width = page.width * 0.4f
        var height = width / signature.aspectRatio
        val maxHeight = page.height * 0.2f
        if (height > maxHeight) {
            height = maxHeight
            width = height * signature.aspectRatio
        }
        val mark = SignatureMark(
            id = nextId++,
            page = s.page,
            x = (page.width - width) / 2,
            y = (page.height - height) / 2,
            width = width,
            height = height,
            strokes = signature.strokes,
            color = s.signatureColor,
        )
        push(marks + mark)
        _state.update { it.copy(tool = AnnotateTool.SELECT, selectedId = mark.id) }
    }

    /** Turns pad strokes into a signature, optionally remembers it, and places it. */
    fun createSignature(strokes: List<List<PagePoint>>, remember: Boolean) {
        val signature = Marks.normalizeSignature(System.currentTimeMillis(), strokes) ?: return
        if (remember) applicationScope.launch { signatureRepository.add(signature) }
        placeSignature(signature)
    }

    fun forgetSignature(id: Long) {
        applicationScope.launch { signatureRepository.remove(id) }
    }

    fun move(id: Long, dx: Float, dy: Float) {
        if (dx == 0f && dy == 0f) return
        push(marks.map { if (it.id == id) keepOnPage(Marks.moveBy(it, dx, dy)) else it })
    }

    fun scaleSelected(factor: Float) {
        val id = _state.value.selectedId ?: return
        val page = _state.value.pageSize ?: return
        push(marks.map { if (it.id == id && Marks.isScalable(it)) keepOnPage(Marks.scale(it, factor, minWidth = 24f, maxWidth = page.width)) else it })
    }

    fun deleteSelected() {
        _state.value.selectedId?.let(::delete)
    }

    private fun delete(id: Long) {
        push(marks.filterNot { it.id == id })
        _state.update { if (it.selectedId == id) it.copy(selectedId = null) else it }
    }

    /**
     * Removes whatever the eraser touches between [from] and [to] on the current page. All marks
     * erased during one gesture ([gestureStart] marks its first call) are undone together.
     */
    fun erase(from: PagePoint, to: PagePoint, slop: Float, gestureStart: Boolean) {
        if (gestureStart) erasedInGesture = false
        val hit = Marks.sweep(marks, _state.value.page, from, to, slop)
        if (hit.isEmpty()) return
        val remaining = marks.filterNot { mark -> hit.any { it.id == mark.id } }
        _history.update { if (erasedInGesture) it.amend(remaining) else it.push(remaining) }
        erasedInGesture = true
        dropStaleSelection()
    }

    private var erasedInGesture = false

    fun undo() {
        _history.update { it.undo() }
        dropStaleSelection()
    }

    fun redo() {
        _history.update { it.redo() }
        dropStaleSelection()
    }

    private fun dropStaleSelection() {
        val id = _state.value.selectedId ?: return
        if (marks.none { it.id == id }) _state.update { it.copy(selectedId = null) }
    }

    /** Keeps boxes from being dragged completely off the page, where they could not be grabbed. */
    private fun keepOnPage(mark: Mark): Mark {
        val page = _state.value.pageSize ?: return mark
        val b = Marks.bounds(mark)
        val margin = 12f
        val dx = when {
            b.right < margin -> margin - b.right
            b.left > page.width - margin -> page.width - margin - b.left
            else -> 0f
        }
        val dy = when {
            b.bottom < margin -> margin - b.bottom
            b.top > page.height - margin -> page.height - margin - b.top
            else -> 0f
        }
        return if (dx == 0f && dy == 0f) mark else Marks.moveBy(mark, dx, dy)
    }

    fun save() {
        val current = marks
        if (current.isEmpty()) return
        val name = context.getString(R.string.annotate_output_name, baseName)
        runTool {
            listOf(toolbox.annotate(uri, current, name)).also { saved.value = current }
        }
    }

    override fun onCleared() {
        val state = _source.value
        if (state is SourceState.Ready) applicationScope.launch { state.thumbnails.close() }
        // Picture copies are only needed while editing (a save runs in viewModelScope and is
        // cancelled together with it).
        val dir = imageDir
        applicationScope.launch(Dispatchers.IO) { dir.deleteRecursively() }
    }

    private companion object {
        const val MAX_IMAGE_SIDE = 2000
        const val JPEG_QUALITY = 88
    }
}
