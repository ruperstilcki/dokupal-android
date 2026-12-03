package com.example.dokuflow.office

import org.xmlpull.v1.XmlPullParser

/**
 * OpenDocument spreadsheets (.ods). Cells already carry their display text, so no number
 * formatting is needed; repeated empty rows/columns (which can claim a million rows) are skipped.
 */
internal class OdsConverter(private val pkg: OfficePackage, private val labels: OfficeLabels) {

    private val styles = OdfStyles()
    private var totalCells = 0
    private var defaultSizePt = 10f

    /** Cell style of each column, used by cells and rows that name none. */
    private val columnCellStyles = HashMap<Int, String>()

    fun convert(): List<ConvertedSheet> {
        pkg.element("styles.xml")?.let { root ->
            styles.addAll(root.child("office:styles"))
            styles.addAll(root.child("office:automatic-styles"))
        }
        val result = ArrayList<ConvertedSheet>()
        var stylesRead = false
        pkg.stream("content.xml") { parser ->
            var grid: SheetGrid? = null
            var tableDepth = -1
            var row = 0
            var column = 0
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG) {
                    val name = parser.qualifiedName()
                    when {
                        name == "office:automatic-styles" -> styles.addAll(parser.readElement())
                        name == "table:table" && grid == null -> {
                            if (!stylesRead) {
                                stylesRead = true
                                defaultSizePt = styles.fontSizePt("table-cell", "Default", 10f) ?: 10f
                            }
                            columnCellStyles.clear()
                            val styleName = parser.getAttributeValue(TABLE_NS, "style-name")
                            if (styles.property("table", styleName, OdfStyles.TABLE, "table:display") == "false") {
                                skipElement(parser)
                            } else {
                                grid = SheetGrid(parser.getAttributeValue(TABLE_NS, "name") ?: "Sheet${result.size + 1}")
                                tableDepth = parser.depth
                                row = 0
                                column = 0
                            }
                        }
                        grid != null && name == "table:table-column" -> {
                            val el = parser.readElement()
                            val repeat = (el.attr("table:number-columns-repeated")?.toIntOrNull() ?: 1).coerceIn(1, SheetGrid.MAX_COLS)
                            val width = OdfLength.toPx(styles.property("table-column", el.attr("table:style-name"), OdfStyles.COLUMN, "style:column-width"))
                            val hidden = el.attr("table:visibility") == "collapse"
                            val cellStyle = el.attr("table:default-cell-style-name")
                            repeat(repeat) {
                                if (column < SheetGrid.MAX_COLS) {
                                    width?.let { w -> grid.columnWidths[column] = w }
                                    if (hidden) grid.hiddenColumns += column
                                    cellStyle?.let { columnCellStyles[column] = it }
                                }
                                column++
                            }
                        }
                        grid != null && name == "table:table-row" -> {
                            val el = parser.readElement()
                            val repeat = el.attr("table:number-rows-repeated")?.toIntOrNull()?.coerceAtLeast(1) ?: 1
                            if (el.elements.none { hasContent(it) }) {
                                row += repeat
                            } else {
                                repeat(repeat.coerceAtMost(SheetGrid.MAX_ROWS)) {
                                    if (row >= SheetGrid.MAX_ROWS || totalCells + grid.cellCount > MAX_TOTAL_CELLS) {
                                        grid.truncated = true
                                    } else {
                                        if (el.attr("table:visibility") == "collapse") grid.hiddenRows += row
                                        readRow(el, row, grid)
                                    }
                                    row++
                                }
                            }
                        }
                    }
                } else if (event == XmlPullParser.END_TAG && grid != null && parser.depth == tableDepth) {
                    result += finish(grid)
                    grid = null
                }
                event = parser.next()
            }
        } ?: throw OfficeException(OfficeException.Reason.DAMAGED)
        return result
    }

    private fun finish(grid: SheetGrid): ConvertedSheet {
        totalCells += grid.cellCount
        return ConvertedSheet(grid.name, grid.render(labels), grid.truncated)
    }

    private fun hasContent(cell: XmlElement): Boolean =
        cell.name == "table:table-cell" && (cell.attr("office:value-type") != null || cell.elements.isNotEmpty() ||
            cell.attr("table:number-columns-spanned") != null)

    private fun readRow(row: XmlElement, rowIndex: Int, grid: SheetGrid) {
        var col = 0
        for (cell in row.elements) {
            val repeat = cell.attr("table:number-columns-repeated")?.toIntOrNull()?.coerceAtLeast(1) ?: 1
            if (cell.name == "table:covered-table-cell") {
                col += repeat
                continue
            }
            if (cell.name != "table:table-cell") continue
            if (!hasContent(cell)) {
                col += repeat
                continue
            }
            val text = cell.elements.filter { it.name == "text:p" || it.name == "text:h" }.joinToString("\n") { paragraphText(it) }
            val styleName = cell.attr("table:style-name") ?: row.attr("table:default-cell-style-name") ?: columnCellStyles[col]
            val valueType = cell.attr("office:value-type")
            val explicit = styles.property("table-cell", styleName, OdfStyles.PARAGRAPH, "fo:text-align")
            val align = when (explicit) {
                "center" -> CellAlign.CENTER
                "end", "right" -> CellAlign.RIGHT
                "start", "left" -> CellAlign.LEFT
                else -> when (valueType) {
                    "float", "percentage", "currency", "date", "time" -> CellAlign.RIGHT
                    "boolean" -> CellAlign.CENTER
                    else -> CellAlign.LEFT
                }
            }
            val css = StringBuilder(styles.textCss("table-cell", styleName, defaultSizePt).replace(FONT_SIZE_FAMILY, ""))
            styles.fontSizePt("table-cell", styleName, defaultSizePt)?.let { size ->
                if (kotlin.math.abs(size - defaultSizePt) > 0.4f) css.append("font-size:${num((size / defaultSizePt).coerceIn(0.5f, 3f))}em;")
            }
            hexColor(styles.property("table-cell", styleName, OdfStyles.CELL, "fo:background-color"))?.let { css.append("background:$it;") }
            val wrap = styles.property("table-cell", styleName, OdfStyles.CELL, "fo:wrap-option") == "wrap"
            repeat(repeat.coerceAtMost(SheetGrid.MAX_COLS)) {
                grid.put(rowIndex, col, SheetCell(text, css.toString().ifEmpty { null }, align, wrap || '\n' in text))
                val rows = cell.attr("table:number-rows-spanned")?.toIntOrNull() ?: 1
                val cols = cell.attr("table:number-columns-spanned")?.toIntOrNull() ?: 1
                if (rows > 1 || cols > 1) grid.merge(rowIndex, col, rowIndex + rows - 1, col + cols - 1)
                col++
            }
            if (col >= SheetGrid.MAX_COLS) break
        }
    }

    private fun paragraphText(p: XmlElement): String = buildString {
        fun walk(nodes: List<Any>) {
            for (node in nodes) {
                when (node) {
                    is String -> append(node)
                    is XmlElement -> when (node.name) {
                        "text:s" -> append(" ".repeat((node.attr("text:c")?.toIntOrNull() ?: 1).coerceIn(1, 100)))
                        "text:tab" -> append('\t')
                        "text:line-break" -> append('\n')
                        "office:annotation" -> Unit
                        else -> walk(node.children)
                    }
                }
            }
        }
        walk(p.children)
    }

    private fun skipElement(parser: XmlPullParser) {
        var depth = 1
        while (depth > 0) {
            when (parser.next()) {
                XmlPullParser.START_TAG -> depth++
                XmlPullParser.END_TAG -> depth--
                XmlPullParser.END_DOCUMENT -> return
            }
        }
    }

    private companion object {
        const val TABLE_NS = "urn:oasis:names:tc:opendocument:xmlns:table:1.0"
        const val MAX_TOTAL_CELLS = 400_000
        val FONT_SIZE_FAMILY = Regex("font-size:[^;]*;|font-family:[^;]*;")
    }
}
