package com.example.dokuflow.office

import java.io.File
import java.io.OutputStream
import java.math.BigDecimal
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** A cell as the editor shows it. [input] is what the edit field starts with. */
data class EditableCell(
    val display: String,
    val input: String,
    val isNumber: Boolean,
    val alignEnd: Boolean,
    /** The cell's own formula text (without "="); null for cells that follow a shared formula. */
    val formula: String?,
    /** The value is the saved result of a formula (its own or one shared from another cell). */
    val calculated: Boolean,
    /** The stored value (for formulas: the last saved result). */
    val value: CellValue = CellValue.Empty,
    val numberFormat: CellNumberFormat? = null,
    /** Group of a shared formula ("si"), for the master and the cells that follow it. */
    val sharedIndex: Int? = null,
    /** Array and data-table formulas: left to the spreadsheet app. */
    val opaqueFormula: Boolean = false,
)

/** A number format: built-in [id] or custom [code]. */
data class CellNumberFormat(val id: Int, val code: String?)

/** The text of a shared formula as written in its first cell. */
data class SharedFormula(val row: Int, val col: Int, val text: String)

/** Why a cell can't be edited here without breaking the workbook. */
enum class CellLock {
    /** Master of a shared or array formula that other cells depend on. */
    SHARED_FORMULA,
    /** Column name of an Excel table, which is stored separately. */
    TABLE_HEADER,
}

/** One worksheet for the editor. Cells are keyed by [SheetGrid.key]; [part] is its file in the package. */
class EditableSheet(
    val name: String,
    val part: String,
    val cells: Map<Long, EditableCell>,
    val maxRow: Int,
    val maxCol: Int,
    /** Column widths in CSS pixels, where the sheet sets them. */
    val columnWidths: Map<Int, Float>,
    val locked: Map<Long, CellLock>,
    val truncated: Boolean,
    val sharedFormulas: Map<Int, SharedFormula> = emptyMap(),
    /** Dates count from 1904 (old Mac workbooks). */
    val date1904: Boolean = false,
)

/** A change to one cell. */
sealed interface CellEdit {
    data class Text(val value: String) : CellEdit
    /** [value] is a plain decimal number such as "-12.5". */
    data class Number(val value: String) : CellEdit
    /** [expression] without the leading "=". */
    data class Formula(val expression: String) : CellEdit
    data object Clear : CellEdit

    /** What the cell shows in the editor once changed. */
    val display: String
        get() = when (this) {
            is Text -> value
            is Number -> value
            is Formula -> "=$expression"
            Clear -> ""
        }

    companion object {
        private val number = Regex("[+-]?(\\d+([.,]\\d+)?|[.,]\\d+)([eE][+-]?\\d{1,3})?")
        private val leadingZero = Regex("[+-]?0\\d.*")

        /**
         * Reads what the user typed: empty clears the cell, "=…" is a formula, a number (with a
         * decimal point or comma) is stored as a number, anything else as text.
         */
        fun parse(input: String): CellEdit {
            val trimmed = input.trim()
            return when {
                trimmed.isEmpty() -> Clear
                trimmed.length > 1 && trimmed.startsWith("=") -> Formula(FormulaText.normalize(trimmed.substring(1)))
                // "0641234567" is a phone number or a code, not 641234567.
                number.matches(trimmed) && !leadingZero.matches(trimmed) -> {
                    val plain = trimmed.replace(',', '.').removePrefix("+")
                    val value = plain.toDoubleOrNull()
                    if (value == null || value.isInfinite() || value.isNaN()) {
                        Text(input)
                    } else {
                        Number(BigDecimal(plain).stripTrailingZeros().toPlainString().let { if (it == "-0") "0" else it })
                    }
                }
                else -> Text(input.take(MAX_TEXT))
            }
        }

        /** Excel's limit for the text of one cell. */
        const val MAX_TEXT = 32_767
    }
}

/**
 * Saves edited cells into a copy of an .xlsx package. Only the changed `<c>` elements of the
 * affected sheets are rewritten; every other part is copied as is, so formatting, charts,
 * pictures and macros survive. Excel is told to recalculate formulas when it opens the copy.
 */
object XlsxEditor {

    /**
     * [edits] maps a sheet part (as in [EditableSheet.part]) to its changed cells; [results] to new
     * results of formula cells (see [WorkbookCalc]).
     */
    fun save(
        source: File,
        edits: Map<String, Map<Long, CellEdit>>,
        out: OutputStream,
        results: Map<String, Map<Long, FormulaResult>> = emptyMap(),
    ) {
        val (workbookPath, calcChain) = OfficePackage(source).use { pkg ->
            val workbook = pkg.relationshipOfType("", "officeDocument")?.target ?: "xl/workbook.xml"
            workbook to pkg.relationshipOfType(workbook, "calcChain")?.target
        }
        val workbookRels = OfficePackage.relationshipsPath(workbookPath)
        ZipFile(source).use { zip ->
            val zipOut = ZipOutputStream(out)
            for (entry in zip.entries()) {
                val name = entry.name
                // The calculation chain lists formula cells; a stale one makes Excel "repair" the file.
                if (name == calcChain) continue
                val replacement: String? = when {
                    edits[name].orEmpty().isNotEmpty() || results[name].orEmpty().isNotEmpty() ->
                        SheetXmlPatcher.patch(readText(zip, entry), edits[name].orEmpty(), results[name].orEmpty())
                    name == workbookPath -> WorkbookXml.forceFullCalculation(readText(zip, entry))
                    calcChain != null && name == workbookRels -> WorkbookXml.removeCalcChainRelationship(readText(zip, entry))
                    calcChain != null && name == "[Content_Types].xml" -> WorkbookXml.removeOverride(readText(zip, entry), "/$calcChain")
                    else -> null
                }
                zipOut.putNextEntry(ZipEntry(name).apply { if (entry.time >= 0) time = entry.time })
                if (replacement != null) {
                    zipOut.write(replacement.toByteArray(Charsets.UTF_8))
                } else {
                    zip.getInputStream(entry).use { it.copyTo(zipOut) }
                }
                zipOut.closeEntry()
            }
            zipOut.finish()
        }
    }

    private fun readText(zip: ZipFile, entry: ZipEntry): String {
        if (entry.size > MAX_PART_BYTES) throw OfficeException(OfficeException.Reason.TOO_LARGE)
        val bytes = zip.getInputStream(entry).use { input ->
            val buffer = java.io.ByteArrayOutputStream()
            val chunk = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(chunk)
                if (n < 0) break
                buffer.write(chunk, 0, n)
                if (buffer.size() > MAX_PART_BYTES) throw OfficeException(OfficeException.Reason.TOO_LARGE)
            }
            buffer.toByteArray()
        }
        return String(bytes, Charsets.UTF_8)
    }

    /** Sheets are rewritten in memory as text; larger ones are refused rather than risk running out. */
    private const val MAX_PART_BYTES = 40L * 1024 * 1024
}

/** Text-level edits of a worksheet part that keep everything but the touched cells byte for byte. */
internal object SheetXmlPatcher {

    /** A cell to rewrite: the user's [edit], and/or a formula's new [result]. */
    private class Change(val edit: CellEdit?, val result: FormulaResult?)

    fun patch(xml: String, edits: Map<Long, CellEdit>, results: Map<Long, FormulaResult> = emptyMap()): String {
        if (edits.isEmpty() && results.isEmpty()) return xml
        val open = Regex("<((?:[A-Za-z_][\\w.-]*:)?)sheetData\\b[^>]*?(/?)>").find(xml)
            ?: throw OfficeException(OfficeException.Reason.DAMAGED)
        val p = open.groupValues[1]
        val head: String
        val body: String
        val tail: String
        if (open.groupValues[2] == "/") {
            head = xml.substring(0, open.range.first) + "<${p}sheetData>"
            body = ""
            tail = "</${p}sheetData>" + xml.substring(open.range.last + 1)
        } else {
            val close = xml.indexOf("</${p}sheetData>", open.range.last + 1)
            if (close < 0) throw OfficeException(OfficeException.Reason.DAMAGED)
            head = xml.substring(0, open.range.last + 1)
            body = xml.substring(open.range.last + 1, close)
            tail = xml.substring(close)
        }
        val byRow = (edits.keys + results.keys)
            .groupBy({ (it shr 20).toInt() }, { (it and 0xFFFFF).toInt() to Change(edits[it], results[it]) })
            .mapValues { (_, cells) -> cells.toMap().toSortedMap() }
            .toSortedMap()
        val newHead = if (edits.isEmpty()) head else updateDimension(head, p, edits.keys)
        return newHead + patchRows(body, p, byRow) + tail
    }

    private fun patchRows(body: String, p: String, edits: java.util.SortedMap<Int, java.util.SortedMap<Int, Change>>): String {
        val ep = Regex.escape(p)
        val rowPattern = Regex("<${ep}row\\b([^>]*?)(?:/>|>(.*?)</${ep}row>)", RegexOption.DOT_MATCHES_ALL)
        val out = StringBuilder(body.length + 256 * edits.size)
        val pending = edits.toMutableMap()
        var last = 0
        var nextIndex = 0
        for (match in rowPattern.findAll(body)) {
            val attrs = match.groupValues[1]
            val explicit = attr(attrs, "r")?.toIntOrNull()?.minus(1)
            val index = explicit ?: nextIndex
            nextIndex = index + 1
            out.append(body, last, match.range.first)
            // New rows that belong before this one.
            pending.keys.filter { it < index }.sorted().forEach { r -> out.append(newRow(p, r, pending.remove(r)!!)) }
            val rowEdits = pending.remove(index)
            if (rowEdits == null) {
                // Untouched, but give it an explicit number so inserted rows can't shift it.
                out.append(if (explicit == null) withAttr(match.value, "<${p}row", "r", (index + 1).toString()) else match.value)
            } else {
                val cleanAttrs = removeAttr(removeAttr(attrs, "spans"), "r")
                out.append("<${p}row r=\"${index + 1}\"").append(cleanAttrs).append('>')
                out.append(patchCells(match.groups[2]?.value.orEmpty(), p, index, rowEdits))
                out.append("</${p}row>")
            }
            last = match.range.last + 1
        }
        out.append(body, last, body.length)
        pending.keys.sorted().forEach { r -> out.append(newRow(p, r, pending.getValue(r))) }
        return out.toString()
    }

    private fun patchCells(content: String, p: String, row: Int, edits: java.util.SortedMap<Int, Change>): String {
        val ep = Regex.escape(p)
        val cellPattern = Regex("<${ep}c\\b([^>]*?)(?:/>|>(.*?)</${ep}c>)", RegexOption.DOT_MATCHES_ALL)
        val out = StringBuilder(content.length + 128 * edits.size)
        val pending = edits.toMutableMap()
        var last = 0
        var nextCol = 0
        for (match in cellPattern.findAll(content)) {
            val attrs = match.groupValues[1]
            val explicit = attr(attrs, "r")?.let { SheetGrid.parseReference(it)?.second }
            val col = explicit ?: nextCol
            nextCol = col + 1
            out.append(content, last, match.range.first)
            pending.keys.filter { it < col }.sorted().forEach { c -> newCell(p, row, c, pending.remove(c)!!)?.let(out::append) }
            val change = pending.remove(col)
            val cell = if (explicit == null) withAttr(match.value, "<${p}c", "r", reference(row, col)) else match.value
            when {
                change?.edit != null -> cellXml(p, row, col, attr(attrs, "s"), change.edit, change.result)?.let(out::append)
                change?.result != null -> out.append(withResult(p, row, col, attrs, match.groups[2]?.value, change.result) ?: cell)
                else -> out.append(cell)
            }
            last = match.range.last + 1
        }
        // Remaining cells go after the last cell, before anything else in the row (e.g. extLst).
        val rest = StringBuilder()
        pending.keys.sorted().forEach { c -> newCell(p, row, c, pending.getValue(c))?.let(rest::append) }
        out.append(rest)
        out.append(content, last, content.length)
        return out.toString()
    }

    private fun newRow(p: String, row: Int, cells: Map<Int, Change>): String {
        val xml = cells.entries.sortedBy { it.key }.mapNotNull { (c, change) -> newCell(p, row, c, change) }.joinToString("")
        return if (xml.isEmpty()) "" else "<${p}row r=\"${row + 1}\">$xml</${p}row>"
    }

    /** A cell that is not in the sheet yet; only typed values create one. */
    private fun newCell(p: String, row: Int, col: Int, change: Change): String? =
        change.edit?.let { cellXml(p, row, col, null, it, change.result) }

    /** The new `<c>` element; null when a cell without formatting is cleared (it disappears). */
    private fun cellXml(p: String, row: Int, col: Int, style: String?, edit: CellEdit, result: FormulaResult?): String? {
        val ref = reference(row, col)
        val s = style?.let { " s=\"$it\"" }.orEmpty()
        return when (edit) {
            is CellEdit.Text -> "<${p}c r=\"$ref\"$s t=\"inlineStr\"><${p}is><${p}t xml:space=\"preserve\">${escape(edit.value)}</${p}t></${p}is></${p}c>"
            is CellEdit.Number -> "<${p}c r=\"$ref\"$s><${p}v>${edit.value}</${p}v></${p}c>"
            is CellEdit.Formula -> {
                val (type, value) = resultXml(p, result)
                "<${p}c r=\"$ref\"$s$type><${p}f>${escape(FormulaText.toFile(edit.expression))}</${p}f>$value</${p}c>"
            }
            CellEdit.Clear -> if (style != null) "<${p}c r=\"$ref\"$s/>" else null
        }
    }

    /**
     * An existing formula cell with a new saved [result]: its `<f>` stays exactly as it was, only
     * the value and its type change. Null when the cell has no formula after all.
     */
    private fun withResult(p: String, row: Int, col: Int, attrs: String, content: String?, result: FormulaResult): String? {
        if (content == null) return null
        val ep = Regex.escape(p)
        val f = Regex("<${ep}f\\b[^>]*?(?:/>|>.*?</${ep}f>)", RegexOption.DOT_MATCHES_ALL).find(content)?.value ?: return null
        val ext = Regex("<${ep}extLst\\b.*?</${ep}extLst>", RegexOption.DOT_MATCHES_ALL).find(content)?.value.orEmpty()
        val (type, value) = resultXml(p, result)
        val kept = removeAttr(removeAttr(attrs, "t"), "r").trimEnd()
        return "<${p}c r=\"${reference(row, col)}\"$kept$type>$f$value$ext</${p}c>"
    }

    /** The `t` attribute and `<v>` element for a formula result; nothing when it is unknown. */
    private fun resultXml(p: String, result: FormulaResult?): Pair<String, String> {
        val value = (result as? FormulaResult.Value)?.value ?: return "" to ""
        return when (value) {
            is CellValue.Num -> "" to "<${p}v>${FormulaEvaluator.storedNumber(value.value)}</${p}v>"
            is CellValue.Str -> " t=\"str\"" to "<${p}v>${escape(value.value)}</${p}v>"
            is CellValue.Bool -> " t=\"b\"" to "<${p}v>${if (value.value) 1 else 0}</${p}v>"
            is CellValue.Err -> " t=\"e\"" to "<${p}v>${escape(value.code)}</${p}v>"
            CellValue.Empty -> "" to ""
        }
    }

    /** Widens `<dimension ref="A1:D10"/>` to include the edited cells. */
    private fun updateDimension(head: String, p: String, keys: Set<Long>): String {
        val ep = Regex.escape(p)
        val match = Regex("<${ep}dimension\\b[^>]*?\\bref=\"([^\"]*)\"").find(head) ?: return head
        val ref = match.groupValues[1]
        val a = SheetGrid.parseReference(ref.substringBefore(':')) ?: return head
        val b = SheetGrid.parseReference(ref.substringAfter(':', ref)) ?: return head
        var minRow = minOf(a.first, b.first)
        var minCol = minOf(a.second, b.second)
        var maxRow = maxOf(a.first, b.first)
        var maxCol = maxOf(a.second, b.second)
        for (key in keys) {
            val r = (key shr 20).toInt()
            val c = (key and 0xFFFFF).toInt()
            minRow = minOf(minRow, r)
            minCol = minOf(minCol, c)
            maxRow = maxOf(maxRow, r)
            maxCol = maxOf(maxCol, c)
        }
        val newRef = if (minRow == maxRow && minCol == maxCol) reference(minRow, minCol) else "${reference(minRow, minCol)}:${reference(maxRow, maxCol)}"
        val range = match.groups[1]!!.range
        return head.substring(0, range.first) + newRef + head.substring(range.last + 1)
    }

    fun reference(row: Int, col: Int) = SheetGrid.columnName(col) + (row + 1)

    private fun attr(attrs: String, name: String): String? =
        Regex("(?:^|\\s)$name=\"([^\"]*)\"").find(attrs)?.groupValues?.get(1)

    private fun removeAttr(attrs: String, name: String): String = attrs.replace(Regex("\\s+$name=\"[^\"]*\""), "")

    private fun withAttr(element: String, start: String, name: String, value: String): String =
        start + " $name=\"$value\"" + element.substring(start.length)

    /** XML text: escapes markup and drops characters XML 1.0 does not allow. */
    fun escape(text: String): String = buildString(text.length) {
        for (ch in text) {
            when {
                ch == '&' -> append("&amp;")
                ch == '<' -> append("&lt;")
                ch == '>' -> append("&gt;")
                ch == '\t' || ch == '\n' || ch == '\r' -> append(ch)
                ch < ' ' || ch == '\uFFFE' || ch == '\uFFFF' -> Unit
                else -> append(ch)
            }
        }
    }
}

/** Turns a formula as typed into the form the file format stores. */
internal object FormulaText {

    /**
     * Tidies a typed formula: function names and cell references in upper case, and ";" between
     * arguments (common outside English Excel) becomes ",". Text in quotes and quoted sheet names
     * are left alone.
     */
    fun normalize(expression: String): String = mapCode(expression.trim()) { code ->
        var out = code.replace(';', ',')
        out = function.replace(out) { m -> m.groupValues[1].uppercase(Locale.ROOT) + m.groupValues[2] }
        out = cell.replace(out) { m -> m.value.uppercase(Locale.ROOT) }
        out = columns.replace(out) { m -> m.value.uppercase(Locale.ROOT) }
        logical.replace(out) { m -> m.value.uppercase(Locale.ROOT) }
    }

    /** Functions added after Excel 2007 carry an "_xlfn." prefix in the file; without it Excel shows #NAME?. */
    fun toFile(expression: String): String = mapCode(normalize(expression)) { code ->
        function.replace(code) { m ->
            val name = m.groupValues[1]
            (if (name.uppercase(Locale.ROOT) in newer) "_xlfn.$name" else name) + m.groupValues[2]
        }
    }

    /** Applies [transform] to the parts of a formula outside "text" and 'sheet names'. */
    private fun mapCode(formula: String, transform: (String) -> String): String {
        val out = StringBuilder(formula.length + 8)
        val code = StringBuilder()
        var i = 0
        while (i < formula.length) {
            val ch = formula[i]
            if (ch == '"' || ch == '\'') {
                out.append(transform(code.toString()))
                code.setLength(0)
                // Copy the quoted part; a doubled quote stays inside it.
                var j = i + 1
                while (j < formula.length) {
                    if (formula[j] == ch) {
                        if (j + 1 < formula.length && formula[j + 1] == ch) j += 2 else break
                    } else {
                        j++
                    }
                }
                val stop = minOf(j + 1, formula.length)
                out.append(formula, i, stop)
                i = stop
            } else {
                code.append(ch)
                i++
            }
        }
        out.append(transform(code.toString()))
        return out.toString()
    }

    private val function = Regex("(?<![\\w.!'\$])([A-Za-z][A-Za-z0-9.]*)(\\s*\\()")
    private val cell = Regex("(?<![\\w.\$])\\$?[A-Za-z]{1,3}\\$?\\d+(?![\\w.(!])")
    private val columns = Regex("(?<![\\w.\$])\\$?[A-Za-z]{1,3}:\\$?[A-Za-z]{1,3}(?![\\w.(!])")
    private val logical = Regex("(?i)(?<![\\w.\$])(true|false)(?![\\w.(!])")

    private val newer = setOf(
        "AGGREGATE", "ARABIC", "BASE", "BITAND", "BITLSHIFT", "BITOR", "BITRSHIFT", "BITXOR",
        "CEILING.MATH", "CEILING.PRECISE", "CONCAT", "COT", "COTH", "CSC", "CSCH", "DAYS", "DECIMAL",
        "FLOOR.MATH", "FLOOR.PRECISE", "FORMULATEXT", "IFNA", "IFS", "ISFORMULA", "ISOWEEKNUM",
        "MAXIFS", "MINIFS", "MODE.MULT", "MODE.SNGL", "NETWORKDAYS.INTL", "NORM.DIST", "NORM.INV",
        "NORM.S.DIST", "NORM.S.INV", "NUMBERVALUE", "PERCENTILE.EXC", "PERCENTILE.INC",
        "PERCENTRANK.EXC", "PERCENTRANK.INC", "QUARTILE.EXC", "QUARTILE.INC", "RANK.AVG", "RANK.EQ",
        "SEC", "SECH", "SHEET", "SHEETS", "STDEV.P", "STDEV.S", "SWITCH", "TEXTJOIN", "UNICHAR",
        "UNICODE", "VAR.P", "VAR.S", "WORKDAY.INTL", "XLOOKUP", "XMATCH", "XOR",
    )
}

/** Small edits of the workbook parts around the sheets. */
internal object WorkbookXml {

    /** Makes Excel and LibreOffice recalculate every formula when the file is opened. */
    fun forceFullCalculation(xml: String): String {
        val root = Regex("<((?:[A-Za-z_][\\w.-]*:)?)workbook\\b").find(xml) ?: return xml
        val p = root.groupValues[1]
        val ep = Regex.escape(p)
        val calcPr = Regex("<${ep}calcPr\\b([^>]*?)(/?)>").find(xml)
        if (calcPr != null) {
            val attrs = calcPr.groupValues[1].replace(Regex("\\s+fullCalcOnLoad=\"[^\"]*\""), "")
            val replaced = "<${p}calcPr$attrs fullCalcOnLoad=\"1\"${calcPr.groupValues[2]}>"
            return xml.substring(0, calcPr.range.first) + replaced + xml.substring(calcPr.range.last + 1)
        }
        // calcPr must come before these elements (schema order of CT_Workbook).
        val following = listOf(
            "oleSize", "customWorkbookViews", "pivotCaches", "smartTagPr", "smartTagTypes",
            "webPublishing", "fileRecoveryPr", "webPublishObjects", "extLst",
        )
        val insertAt = following.mapNotNull { name -> Regex("<${ep}$name\\b").find(xml)?.range?.first }.minOrNull()
            ?: xml.lastIndexOf("</${p}workbook>").takeIf { it >= 0 }
            ?: return xml
        return xml.substring(0, insertAt) + "<${p}calcPr fullCalcOnLoad=\"1\"/>" + xml.substring(insertAt)
    }

    fun removeCalcChainRelationship(xml: String): String =
        xml.replace(Regex("<(?:[A-Za-z_][\\w.-]*:)?Relationship\\b[^>]*?Type=\"[^\"]*/calcChain\"[^>]*?/>"), "")

    fun removeOverride(xml: String, partName: String): String =
        xml.replace(Regex("<(?:[A-Za-z_][\\w.-]*:)?Override\\b[^>]*?PartName=\"${Regex.escape(partName)}\"[^>]*?/>"), "")
}
