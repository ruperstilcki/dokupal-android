package com.example.dokuflow.office

import java.util.Locale

/** Excel (.xlsx) workbooks to one HTML grid per visible sheet. Formulas show their saved results. */
internal class XlsxConverter(
    private val pkg: OfficePackage,
    private val labels: OfficeLabels,
    private val locale: Locale,
) {
    private class CellFormat(val numFmtId: Int, val formatCode: String?, val css: String?, val align: CellAlign?, val wrap: Boolean)

    private val sharedStrings = ArrayList<String>()
    private val formats = ArrayList<CellFormat>()
    private var date1904 = false
    private var colors = ColorResolver(Theme.EMPTY)
    private var totalCells = 0

    /** Reads the workbook part and what every sheet needs; returns its path and sheet entries. */
    private fun loadWorkbook(): Pair<String, List<XmlElement>> {
        val workbookPath = pkg.relationshipOfType("", "officeDocument")?.target ?: "xl/workbook.xml"
        val workbook = pkg.element(workbookPath) ?: throw OfficeException(OfficeException.Reason.DAMAGED)
        date1904 = workbook.child("x:workbookPr")?.attr("date1904") in setOf("1", "true")
        pkg.relationshipOfType(workbookPath, "theme")?.let { colors = ColorResolver(Theme.parse(pkg.element(it.target))) }
        pkg.relationshipOfType(workbookPath, "sharedStrings")?.let { loadSharedStrings(it.target) }
        pkg.relationshipOfType(workbookPath, "styles")?.let { loadStyles(it.target) }
        return workbookPath to workbook.child("x:sheets")?.children("x:sheet").orEmpty()
    }

    fun convert(): List<ConvertedSheet> {
        val (workbookPath, sheets) = loadWorkbook()
        val result = ArrayList<ConvertedSheet>()
        for (sheet in sheets) {
            if (sheet.attr("state") == "hidden" || sheet.attr("state") == "veryHidden") continue
            val name = sheet.attr("name") ?: "Sheet${result.size + 1}"
            val rel = pkg.relationship(workbookPath, sheet.attr("r:id")) ?: continue
            val grid = SheetGrid(name)
            if (rel.type.endsWith("/worksheet") && totalCells < MAX_TOTAL_CELLS) {
                readSheet(rel.target, grid)
            } else if (!rel.type.endsWith("/worksheet")) {
                result += ConvertedSheet(name, "<div class=\"empty\">${escapeHtml(labels.chart)}</div>", false)
                continue
            } else {
                grid.truncated = true
            }
            totalCells += grid.cellCount
            result += ConvertedSheet(name, grid.render(labels), grid.truncated)
        }
        return result
    }

    private fun loadSharedStrings(path: String) {
        pkg.stream(path) { parser ->
            parser.forEachStartTag { name ->
                if (name == "x:si") sharedStrings += richText(parser.readElement())
            }
        }
    }

    /** Text of a string item, without phonetic guides. */
    private fun richText(item: XmlElement): String = buildString {
        for (el in item.elements) {
            when (el.name) {
                "x:t" -> append(el.text())
                "x:r" -> el.child("x:t")?.let { append(it.text()) }
            }
        }
    }

    private fun loadStyles(path: String) {
        val root = pkg.element(path) ?: return
        val customFormats = root.child("x:numFmts")?.children("x:numFmt").orEmpty()
            .mapNotNull { f -> f.attr("numFmtId")?.toIntOrNull()?.let { it to f.attr("formatCode").orEmpty() } }
            .toMap()
        val fonts = root.child("x:fonts")?.children("x:font").orEmpty()
        val defaultSize = fonts.firstOrNull()?.child("x:sz")?.attr("val")?.toFloatOrNull() ?: 11f
        val fontCss = fonts.map { font ->
            val css = StringBuilder()
            if (font.child("x:b").isOn("val") == true) css.append("font-weight:bold;")
            if (font.child("x:i").isOn("val") == true) css.append("font-style:italic;")
            val underline = font.child("x:u")?.let { it.attr("val") != "none" } == true
            val strike = font.child("x:strike").isOn("val") == true
            if (underline || strike) {
                css.append("text-decoration:${listOfNotNull("underline".takeIf { underline }, "line-through".takeIf { strike }).joinToString(" ")};")
            }
            colors.spreadsheet(font.child("x:color"))?.takeIf { it != Rgba.BLACK }?.let { css.append("color:${it.css()};") }
            font.child("x:sz")?.attr("val")?.toFloatOrNull()?.let { size ->
                if (kotlin.math.abs(size - defaultSize) > 0.4f) css.append("font-size:${num((size / defaultSize).coerceIn(0.5f, 3f))}em;")
            }
            css.toString()
        }
        val fills = root.child("x:fills")?.children("x:fill").orEmpty().map { fill ->
            val pattern = fill.child("x:patternFill")
            val type = pattern?.attr("patternType")
            if (pattern == null || type == null || type == "none") null else colors.spreadsheet(pattern.child("x:fgColor"))?.css()
        }
        for (xf in root.child("x:cellXfs")?.children("x:xf").orEmpty()) {
            val numFmtId = xf.attr("numFmtId")?.toIntOrNull() ?: 0
            val css = StringBuilder()
            xf.attr("fontId")?.toIntOrNull()?.let { fontCss.getOrNull(it) }?.let { css.append(it) }
            xf.attr("fillId")?.toIntOrNull()?.let { fills.getOrNull(it) }?.let { css.append("background:$it;") }
            val alignment = xf.child("x:alignment")
            val align = when (alignment?.attr("horizontal")) {
                "left" -> CellAlign.LEFT
                "center", "centerContinuous" -> CellAlign.CENTER
                "right" -> CellAlign.RIGHT
                else -> null
            }
            when (alignment?.attr("vertical")) {
                "center" -> css.append("vertical-align:middle;")
                "top" -> css.append("vertical-align:top;")
            }
            alignment?.attr("indent")?.toIntOrNull()?.takeIf { it > 0 }?.let { css.append("padding-left:${it.coerceAtMost(15) * 9 + 5}px;") }
            formats += CellFormat(
                numFmtId = numFmtId,
                formatCode = customFormats[numFmtId],
                css = css.toString().ifEmpty { null },
                align = align,
                wrap = alignment?.attr("wrapText") in setOf("1", "true"),
            )
        }
    }

    private fun readSheet(path: String, grid: SheetGrid) {
        try {
            pkg.stream(path) { parser ->
                var nextRow = 0
                parser.forEachStartTag { name ->
                    when (name) {
                        "x:col" -> column(parser.readElement(), grid)
                        "x:row" -> {
                            val row = parser.readElement()
                            val index = row.attr("r")?.toIntOrNull()?.minus(1) ?: nextRow
                            nextRow = index + 1
                            if (index >= SheetGrid.MAX_ROWS || totalCells + grid.cellCount > MAX_TOTAL_CELLS) {
                                grid.truncated = true
                                throw StopReading()
                            }
                            row(row, index, grid)
                        }
                        "x:mergeCell" -> parser.readElement().attr("ref")?.let { ref ->
                            val a = SheetGrid.parseReference(ref.substringBefore(':'))
                            val b = SheetGrid.parseReference(ref.substringAfter(':', ref))
                            if (a != null && b != null) grid.merge(a.first, a.second, b.first, b.second)
                        }
                    }
                }
            }
        } catch (_: StopReading) {
            // Enough rows for a preview.
        }
    }

    private fun column(col: XmlElement, grid: SheetGrid) {
        val min = (col.attr("min")?.toIntOrNull() ?: return) - 1
        val max = ((col.attr("max")?.toIntOrNull() ?: return) - 1).coerceAtMost(SheetGrid.MAX_COLS - 1)
        val width = col.attr("width")?.toFloatOrNull()
        val hidden = col.attr("hidden") in setOf("1", "true")
        for (c in min.coerceAtLeast(0)..max) {
            if (hidden) grid.hiddenColumns += c
            width?.let { grid.columnWidths[c] = it * 7f + 5f }
        }
    }

    private fun row(row: XmlElement, index: Int, grid: SheetGrid) {
        if (row.attr("hidden") in setOf("1", "true")) grid.hiddenRows += index
        if (row.attr("customHeight") in setOf("1", "true")) row.attr("ht")?.toFloatOrNull()?.let { grid.rowHeights[index] = it * 4f / 3f }
        var nextCol = 0
        for (c in row.children("x:c")) {
            val col = c.attr("r")?.let { SheetGrid.parseReference(it)?.second } ?: nextCol
            nextCol = col + 1
            val format = c.attr("s")?.toIntOrNull()?.let { formats.getOrNull(it) }
            val value = decode(c, format)
            grid.put(index, col, SheetCell(value.text, format?.css, format?.align ?: value.align, format?.wrap == true))
        }
    }

    /** A cell's shown text plus what an editor needs: its plain value and formula. */
    private class DecodedCell(
        val text: String,
        val align: CellAlign,
        /** What the user edits: the formula with "=", or the plain stored value. */
        val input: String,
        val isNumber: Boolean,
        val formula: String?,
        /** Master of a shared or array formula, which other cells depend on. */
        val formulaGroup: Boolean,
        /** The value comes from a formula (possibly one shared from another cell). */
        val calculated: Boolean,
        val value: CellValue,
        val sharedIndex: Int?,
        val opaqueFormula: Boolean,
    )

    private fun decode(c: XmlElement, format: CellFormat?): DecodedCell {
        val type = c.attr("t") ?: "n"
        val raw = c.child("x:v")?.text()
        var align = CellAlign.LEFT
        var isNumber = false
        val text = when (type) {
            "s" -> raw?.trim()?.toIntOrNull()?.let { sharedStrings.getOrNull(it) }.orEmpty()
            "inlineStr" -> c.child("x:is")?.let { richText(it) }.orEmpty()
            "str" -> raw.orEmpty()
            "b" -> {
                align = CellAlign.CENTER
                if (raw?.trim() == "1") "TRUE" else "FALSE"
            }
            "e" -> {
                align = CellAlign.CENTER
                raw.orEmpty()
            }
            "d" -> raw.orEmpty()
            else -> {
                val number = raw?.trim()?.toDoubleOrNull()
                if (number != null) {
                    align = CellAlign.RIGHT
                    isNumber = true
                    NumberFormats.format(number, format?.numFmtId ?: 0, format?.formatCode, date1904, locale)
                } else {
                    raw.orEmpty()
                }
            }
        }
        val f = c.child("x:f")
        val formula = f?.text()?.trim()?.takeIf { it.isNotEmpty() }
        val groupType = f?.attr("t")
        // A formula without a saved result (written by DokuFlow or a script): show the formula.
        val shown = if (text.isEmpty() && raw == null && formula != null && type != "inlineStr") "=$formula" else text
        val input = when {
            formula != null -> "=$formula"
            isNumber -> raw.orEmpty().trim()
            else -> text
        }
        val value: CellValue = when {
            type == "b" -> CellValue.Bool(raw?.trim() == "1")
            type == "e" -> CellValue.Err(raw.orEmpty().trim())
            isNumber -> CellValue.Num(raw!!.trim().toDouble())
            type == "s" || type == "inlineStr" || type == "str" || type == "d" -> if (raw == null && type != "s" && type != "inlineStr") CellValue.Empty else CellValue.Str(text)
            text.isEmpty() -> CellValue.Empty
            else -> CellValue.Str(text)
        }
        return DecodedCell(
            text = shown,
            align = align,
            input = input,
            isNumber = isNumber,
            formula = formula,
            formulaGroup = (groupType == "shared" || groupType == "array") && f.attr("ref") != null,
            calculated = f != null,
            value = value,
            sharedIndex = if (groupType == "shared") f.attr("si")?.toIntOrNull() else null,
            opaqueFormula = groupType == "array" || groupType == "dataTable",
        )
    }

    /**
     * Reads the visible worksheets for the cell editor: values, formulas and which cells must not
     * be changed. Like the preview, it stops at [SheetGrid.MAX_ROWS] x [SheetGrid.MAX_COLS].
     */
    fun readForEditing(): List<EditableSheet> {
        val (workbookPath, sheets) = loadWorkbook()
        val result = ArrayList<EditableSheet>()
        for (sheet in sheets) {
            if (sheet.attr("state") == "hidden" || sheet.attr("state") == "veryHidden") continue
            val rel = pkg.relationship(workbookPath, sheet.attr("r:id")) ?: continue
            if (!rel.type.endsWith("/worksheet")) continue
            val name = sheet.attr("name") ?: "Sheet${result.size + 1}"
            result += readEditableSheet(name, rel.target)
        }
        return result
    }

    private fun readEditableSheet(name: String, path: String): EditableSheet {
        val cells = HashMap<Long, EditableCell>()
        val widths = HashMap<Int, Float>()
        val locked = HashMap<Long, CellLock>()
        val shared = HashMap<Int, SharedFormula>()
        var truncated = false
        var maxRow = -1
        var maxCol = -1
        try {
            pkg.stream(path) { parser ->
                var nextRow = 0
                parser.forEachStartTag { tag ->
                    when (tag) {
                        "x:col" -> {
                            val col = parser.readElement()
                            val min = (col.attr("min")?.toIntOrNull() ?: 0) - 1
                            val max = ((col.attr("max")?.toIntOrNull() ?: 0) - 1).coerceAtMost(SheetGrid.MAX_COLS - 1)
                            col.attr("width")?.toFloatOrNull()?.let { w -> for (c in min.coerceAtLeast(0)..max) widths[c] = w * 7f + 5f }
                        }
                        "x:row" -> {
                            val row = parser.readElement()
                            val index = row.attr("r")?.toIntOrNull()?.minus(1) ?: nextRow
                            nextRow = index + 1
                            if (index >= SheetGrid.MAX_ROWS || cells.size >= MAX_TOTAL_CELLS) {
                                truncated = true
                                throw StopReading()
                            }
                            var nextCol = 0
                            for (c in row.children("x:c")) {
                                val col = c.attr("r")?.let { SheetGrid.parseReference(it)?.second } ?: nextCol
                                nextCol = col + 1
                                if (col >= SheetGrid.MAX_COLS) {
                                    truncated = true
                                    continue
                                }
                                val format = c.attr("s")?.toIntOrNull()?.let { formats.getOrNull(it) }
                                val value = decode(c, format)
                                val key = SheetGrid.key(index, col)
                                if (value.formulaGroup) locked[key] = CellLock.SHARED_FORMULA
                                if (value.formulaGroup && value.sharedIndex != null && value.formula != null) {
                                    shared[value.sharedIndex] = SharedFormula(index, col, value.formula)
                                }
                                if (value.text.isEmpty() && !value.calculated) continue
                                cells[key] = EditableCell(
                                    display = value.text,
                                    input = value.input,
                                    isNumber = value.isNumber,
                                    alignEnd = (format?.align ?: value.align) == CellAlign.RIGHT,
                                    formula = value.formula,
                                    calculated = value.calculated,
                                    value = value.value,
                                    numberFormat = format?.let { CellNumberFormat(it.numFmtId, it.formatCode) },
                                    sharedIndex = value.sharedIndex,
                                    opaqueFormula = value.opaqueFormula,
                                )
                                if (index > maxRow) maxRow = index
                                if (col > maxCol) maxCol = col
                            }
                        }
                    }
                }
            }
        } catch (_: StopReading) {
            // The editor shows the same part of the sheet as the preview.
        }
        // Excel tables keep their column names in a separate part; a renamed header would not match.
        for (table in pkg.relationshipsOfType(path, "table")) {
            val root = pkg.element(table.target) ?: continue
            val ref = root.attr("ref") ?: continue
            if (root.attr("headerRowCount") == "0") continue
            val first = SheetGrid.parseReference(ref.substringBefore(':')) ?: continue
            val last = SheetGrid.parseReference(ref.substringAfter(':', ref)) ?: continue
            for (col in first.second..last.second.coerceAtMost(SheetGrid.MAX_COLS - 1)) {
                locked.putIfAbsent(SheetGrid.key(first.first, col), CellLock.TABLE_HEADER)
            }
        }
        return EditableSheet(name, path, cells, maxRow, maxCol, widths, locked, truncated, shared, date1904)
    }

    private class StopReading : RuntimeException() {
        override fun fillInStackTrace(): Throwable = this
    }

    private companion object {
        const val MAX_TOTAL_CELLS = 400_000
    }
}
