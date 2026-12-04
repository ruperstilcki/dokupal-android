package com.example.dokuflow.ui.office

import android.app.Application
import android.net.Uri
import androidx.lifecycle.viewModelScope
import com.example.dokuflow.R
import com.example.dokuflow.data.OutputStore
import com.example.dokuflow.office.DocxEditor
import com.example.dokuflow.office.EditableDocument
import com.example.dokuflow.office.OfficeConversion
import com.example.dokuflow.office.OfficeException
import com.example.dokuflow.office.OfficeFormat
import com.example.dokuflow.office.OfficeRenderer
import com.example.dokuflow.office.ParagraphEdit
import com.example.dokuflow.office.StyledText
import com.example.dokuflow.pdf.ToolError
import com.example.dokuflow.pdf.ToolException
import com.example.dokuflow.ui.tools.common.ToolViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.zip.ZipException

sealed interface DocEditorLoad {
    data object Loading : DocEditorLoad
    data class Ready(val document: EditableDocument) : DocEditorLoad
    data class Failed(val reason: OfficeException.Reason) : DocEditorLoad
}

data class DocEditorState(
    val load: DocEditorLoad = DocEditorLoad.Loading,
    /** Current content of paragraphs the user changed, by paragraph index. */
    val edits: Map<Int, ParagraphEdit> = emptyMap(),
    val savedEdits: Map<Int, ParagraphEdit> = emptyMap(),
) {
    val unsaved: Boolean get() = edits != savedEdits && edits.isNotEmpty()
}

/**
 * Edits the text of a Word document: typing, and bold / italic / underline. Works on a private
 * copy; saving writes a new .docx to Downloads, so the original is never changed.
 */
class DocEditorViewModel(
    private val context: Application,
    private val uri: Uri,
    private val documentName: String,
    private val renderer: OfficeRenderer,
    private val output: OutputStore,
) : ToolViewModel() {

    private val _state = MutableStateFlow(DocEditorState())
    val state: StateFlow<DocEditorState> = _state.asStateFlow()

    private var copy: File? = null

    init {
        viewModelScope.launch {
            val load = try {
                DocEditorLoad.Ready(load())
            } catch (e: OfficeException) {
                DocEditorLoad.Failed(e.reason)
            }
            _state.update { it.copy(load = load) }
        }
    }

    private suspend fun load(): EditableDocument {
        val file = renderer.copyToCache(uri).also { copy = it }
        return withContext(Dispatchers.IO) {
            try {
                if (OfficeConversion.sniff(file, OfficeFormat.DOCX) != OfficeFormat.DOCX) {
                    throw OfficeException(OfficeException.Reason.DAMAGED)
                }
                DocxEditor.read(file)
            } catch (e: OfficeException) {
                throw e
            } catch (e: ZipException) {
                throw OfficeException(OfficeException.Reason.DAMAGED, e)
            } catch (e: IOException) {
                throw OfficeException(OfficeException.Reason.DAMAGED, e)
            } catch (e: RuntimeException) {
                throw OfficeException(OfficeException.Reason.DAMAGED, e)
            } catch (_: OutOfMemoryError) {
                throw OfficeException(OfficeException.Reason.TOO_LARGE)
            }
        }
    }

    private val document: EditableDocument?
        get() = (_state.value.load as? DocEditorLoad.Ready)?.document

    /** Text and styles of paragraph [index] as currently edited. */
    fun content(index: Int): ParagraphEdit? {
        _state.value.edits[index]?.let { return it }
        val p = document?.paragraphs?.getOrNull(index) ?: return null
        return ParagraphEdit(p.text, p.styles)
    }

    /** The user typed in paragraph [index]; [typing] is a pending style for the new characters. */
    fun changeText(index: Int, text: String, typing: Int?) {
        val p = document?.paragraphs?.getOrNull(index) ?: return
        if (!p.editable) return
        val current = content(index) ?: return
        if (current.text == text) return
        val styles = StyledText.afterChange(current.text, current.styles, text, typing, p.typingStyle)
        set(index, ParagraphEdit(text, styles))
    }

    /** Turns [flag] on or off for characters [start]..[end] of paragraph [index]. */
    fun toggle(index: Int, start: Int, end: Int, flag: Int) {
        val p = document?.paragraphs?.getOrNull(index) ?: return
        if (!p.editable) return
        val current = content(index) ?: return
        val from = start.coerceIn(0, current.text.length)
        val to = end.coerceIn(from, current.text.length)
        set(index, ParagraphEdit(current.text, StyledText.toggle(current.styles, from, to, flag)))
    }

    private fun set(index: Int, edit: ParagraphEdit) {
        val p = document?.paragraphs?.getOrNull(index) ?: return
        val original = edit.text == p.text && edit.styles.contentEquals(p.styles)
        _state.update { it.copy(edits = if (original) it.edits - index else it.edits + (index to edit)) }
    }

    /** Writes the document with all changes to Downloads/DokuFlow as a new file. */
    fun save() {
        val s = _state.value
        val source = copy ?: return
        if (s.edits.isEmpty()) return
        val dot = documentName.lastIndexOf('.')
        val extension = documentName.substring(dot + 1).lowercase(Locale.ROOT)
            .takeIf { dot > 0 && it in EXTENSIONS } ?: "docx"
        val baseName = (if (dot > 0) documentName.substring(0, dot) else documentName).ifBlank { "Document" }
        runTool {
            val saved = try {
                output.saveFile(context.getString(R.string.sheet_edit_output_name, baseName), extension, mimeType(extension)) { out ->
                    DocxEditor.save(source, s.edits, out)
                }
            } catch (e: OfficeException) {
                throw ToolException(if (e.reason == OfficeException.Reason.TOO_LARGE) ToolError.TOO_LARGE else ToolError.UNREADABLE, e)
            } catch (e: IOException) {
                throw ToolException(ToolError.WRITE_FAILED, e)
            }
            _state.update { it.copy(savedEdits = s.edits) }
            listOf(saved)
        }
    }

    override fun onCleared() {
        copy?.delete()
    }

    private companion object {
        val EXTENSIONS = setOf("docx", "docm", "dotx", "dotm")

        /** Keeps macro-enabled documents and templates recognizable to Word. */
        fun mimeType(extension: String): String = when (extension) {
            "docm" -> "application/vnd.ms-word.document.macroenabled.12"
            "dotx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.template"
            "dotm" -> "application/vnd.ms-word.template.macroenabled.12"
            else -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        }
    }
}
