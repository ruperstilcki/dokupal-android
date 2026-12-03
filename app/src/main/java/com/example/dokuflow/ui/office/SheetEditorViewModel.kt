package com.example.dokuflow.ui.office

import android.app.Application
import android.net.Uri
import androidx.lifecycle.viewModelScope
import com.example.dokuflow.R
import com.example.dokuflow.data.OutputStore
import com.example.dokuflow.office.CellEdit
import com.example.dokuflow.office.CellValue
import com.example.dokuflow.office.EditableSheet
import com.example.dokuflow.office.FormulaResult
import com.example.dokuflow.office.OfficeConversion
import com.example.dokuflow.office.OfficeException
import com.example.dokuflow.office.OfficeFormat
import com.example.dokuflow.office.OfficePackage
import com.example.dokuflow.office.OfficeRenderer
import com.example.dokuflow.office.WorkbookCalc
import com.example.dokuflow.office.XlsxConverter
import com.example.dokuflow.office.XlsxEditor
import com.example.dokuflow.office.formatValue
import com.example.dokuflow.pdf.ToolError
import com.example.dokuflow.pdf.ToolException
import com.example.dokuflow.ui.tools.common.ToolViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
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

sealed interface SheetEditorLoad {
    data object Loading : SheetEditorLoad
    data class Ready(val sheets: List<EditableSheet>) : SheetEditorLoad
    data class Failed(val reason: OfficeException.Reason) : SheetEditorLoad
}

/** How a changed cell looks in the grid. */
data class ShownCell(val text: String, val alignEnd: Boolean, val kind: Kind) {
    enum class Kind {
        /** Typed by the user. */
        EDITED,
        /** A formula whose result changed because of an edit. */
        RECALCULATED,
        /** A formula DokuFlow can't calculate; Excel or another app will. */
        PENDING,
    }
}

data class SheetEditorState(
    val load: SheetEditorLoad = SheetEditorLoad.Loading,
    val sheet: Int = 0,
    /** Changes per sheet index, keyed like [EditableSheet.cells]. */
    val edits: Map<Int, Map<Long, CellEdit>> = emptyMap(),
    /** The edits as they were last saved, to know whether leaving loses anything. */
    val savedEdits: Map<Int, Map<Long, CellEdit>> = emptyMap(),
    /** Edited cells and recalculated formulas, per sheet index. */
    val shown: Map<Int, Map<Long, ShownCell>> = emptyMap(),
    val canUndo: Boolean = false,
) {
    val changeCount: Int get() = edits.values.sumOf { it.size }
    val unsaved: Boolean get() = edits != savedEdits && changeCount > 0
}

/**
 * Edits cell values of an .xlsx workbook. Works on a private copy of the file; saving writes a
 * new copy to Downloads, so the original is never changed. Formulas that depend on edited cells
 * are recalculated as you type.
 */
class SheetEditorViewModel(
    private val context: Application,
    private val uri: Uri,
    private val documentName: String,
    private val renderer: OfficeRenderer,
    private val output: OutputStore,
) : ToolViewModel() {

    private val _state = MutableStateFlow(SheetEditorState())
    val state: StateFlow<SheetEditorState> = _state.asStateFlow()

    private val locale: Locale = Locale.getDefault(Locale.Category.FORMAT)
    private var copy: File? = null
    private var calc: WorkbookCalc? = null
    private var recalcJob: Job? = null

    /** Undo history: which cell changed and what it held before. */
    private val history = ArrayDeque<Triple<Int, Long, CellEdit?>>()

    init {
        viewModelScope.launch {
            _state.update {
                it.copy(
                    load = try {
                        SheetEditorLoad.Ready(load())
                    } catch (e: OfficeException) {
                        SheetEditorLoad.Failed(e.reason)
                    },
                )
            }
        }
    }

    private suspend fun load(): List<EditableSheet> {
        val file = renderer.copyToCache(uri).also { copy = it }
        return withContext(Dispatchers.IO) {
            try {
                if (OfficeConversion.sniff(file, OfficeFormat.XLSX) != OfficeFormat.XLSX) {
                    throw OfficeException(OfficeException.Reason.DAMAGED)
                }
                val sheets = OfficePackage(file).use { pkg ->
                    XlsxConverter(pkg, context.officeLabels(), locale).readForEditing()
                }
                calc = WorkbookCalc(sheets)
                sheets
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

    private val sheets: List<EditableSheet>?
        get() = (_state.value.load as? SheetEditorLoad.Ready)?.sheets

    fun selectSheet(index: Int) = _state.update { it.copy(sheet = index) }

    /**
     * Applies what the user typed into cell [key] of the current sheet. Returns false when it is a
     * formula with a mistake Excel would reject, so the user can fix it.
     */
    fun edit(key: Long, input: String): Boolean {
        val s = _state.value
        val sheet = sheets?.getOrNull(s.sheet) ?: return true
        if (key in sheet.locked) return true
        val edit = CellEdit.parse(input)
        if (edit is CellEdit.Formula && calc?.isValid(edit.expression, s.sheet) == false) return false
        val sheetEdits = s.edits[s.sheet].orEmpty()
        val previous = sheetEdits[key]
        val original = sheet.cells[key]
        // Typing back the original content drops the change instead of rewriting the cell.
        val unchanged = when {
            edit == CellEdit.Clear -> original == null
            original == null -> false
            edit is CellEdit.Formula -> original.formula != null && edit == CellEdit.parse(original.input)
            else -> input.trim() == original.input.trim()
        }
        val updated = if (unchanged) sheetEdits - key else sheetEdits + (key to edit)
        if (updated[key] == previous) return true
        history.addLast(Triple(s.sheet, key, previous))
        if (history.size > MAX_HISTORY) history.removeFirst()
        _state.update { it.copy(edits = it.edits + (it.sheet to updated), canUndo = true) }
        recalculate()
        return true
    }

    fun undo() {
        val (sheet, key, previous) = history.removeLastOrNull() ?: return
        _state.update { s ->
            val sheetEdits = s.edits[sheet].orEmpty()
            val restored = if (previous == null) sheetEdits - key else sheetEdits + (key to previous)
            s.copy(edits = s.edits + (sheet to restored), sheet = sheet, canUndo = history.isNotEmpty())
        }
        recalculate()
    }

    /** Updates edited cells and the formulas that depend on them; the newest edit wins. */
    private fun recalculate() {
        val sheets = sheets ?: return
        val calc = calc ?: return
        val edits = _state.value.edits
        recalcJob?.cancel()
        recalcJob = viewModelScope.launch {
            val shown = withContext(Dispatchers.Default) { shownCells(sheets, edits, calc.recalculate(edits)) }
            _state.update { if (it.edits == edits) it.copy(shown = shown) else it }
        }
    }

    private fun shownCells(
        sheets: List<EditableSheet>,
        edits: Map<Int, Map<Long, CellEdit>>,
        results: Map<Int, Map<Long, FormulaResult>>,
    ): Map<Int, Map<Long, ShownCell>> {
        val out = HashMap<Int, HashMap<Long, ShownCell>>()
        for ((si, sheetEdits) in edits) {
            val sheet = sheets[si]
            for ((key, edit) in sheetEdits) {
                val format = sheet.cells[key]?.numberFormat
                out.getOrPut(si) { HashMap() }[key] = when (edit) {
                    is CellEdit.Text -> ShownCell(edit.value, false, ShownCell.Kind.EDITED)
                    is CellEdit.Number -> ShownCell(sheet.formatValue(CellValue.Num(edit.value.toDouble()), format, locale), true, ShownCell.Kind.EDITED)
                    CellEdit.Clear -> ShownCell("", false, ShownCell.Kind.EDITED)
                    is CellEdit.Formula -> when (val r = results[si]?.get(key)) {
                        is FormulaResult.Value -> ShownCell(sheet.formatValue(r.value, format, locale), r.value is CellValue.Num, ShownCell.Kind.EDITED)
                        else -> ShownCell(edit.display, false, ShownCell.Kind.EDITED)
                    }
                }
            }
        }
        for ((si, sheetResults) in results) {
            val sheet = sheets[si]
            for ((key, result) in sheetResults) {
                if (edits[si]?.containsKey(key) == true) continue
                val cell = sheet.cells[key] ?: continue
                out.getOrPut(si) { HashMap() }[key] = when (result) {
                    is FormulaResult.Value -> ShownCell(
                        sheet.formatValue(result.value, cell.numberFormat, locale),
                        result.value is CellValue.Num,
                        ShownCell.Kind.RECALCULATED,
                    )
                    FormulaResult.Unknown -> ShownCell(cell.display, cell.alignEnd, ShownCell.Kind.PENDING)
                }
            }
        }
        return out
    }

    /** Writes the workbook with all changes to Downloads/DokuFlow as a new file. */
    fun save() {
        val s = _state.value
        val sheets = sheets ?: return
        val calc = calc ?: return
        val source = copy ?: return
        val edits = s.edits.filterValues { it.isNotEmpty() }
        if (edits.isEmpty()) return
        val dot = documentName.lastIndexOf('.')
        val extension = documentName.substring(dot + 1).lowercase(Locale.ROOT)
            .takeIf { dot > 0 && it in OfficeFormat.XLSX.extensions } ?: "xlsx"
        val baseName = (if (dot > 0) documentName.substring(0, dot) else documentName).ifBlank { "Workbook" }
        runTool {
            val results = withContext(Dispatchers.Default) { calc.recalculate(edits) }
            val saved = try {
                output.saveFile(context.getString(R.string.sheet_edit_output_name, baseName), extension, mimeType(extension)) { out ->
                    XlsxEditor.save(
                        source,
                        edits.mapKeys { (index, _) -> sheets[index].part },
                        out,
                        results.mapKeys { (index, _) -> sheets[index].part },
                    )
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
        const val MAX_HISTORY = 200

        /** Keeps macro-enabled workbooks and templates recognizable to Excel. */
        fun mimeType(extension: String): String = when (extension) {
            "xlsm" -> "application/vnd.ms-excel.sheet.macroenabled.12"
            "xltx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.template"
            "xltm" -> "application/vnd.ms-excel.template.macroenabled.12"
            else -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
        }
    }
}
