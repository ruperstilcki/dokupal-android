package com.example.dokuflow.office

/** One sheet of a workbook converted to HTML. */
internal class ConvertedSheet(val name: String, val body: String, val truncated: Boolean)

internal enum class CellAlign { DEFAULT, LEFT, CENTER, RIGHT }

internal class SheetCell(val text: String, val css: String?, val align: CellAlign, val wrap: Boolean)

/**
 * The visible part of a sheet: cells keyed by position, merged areas and column sizes. Rendering
 * stops at [MAX_ROWS] x [MAX_COLS]; the converter marks the sheet truncated beyond that.
 */
internal class SheetGrid(val name: String) {
    private val cells = HashMap<Long, SheetCell>()
    var maxRow = -1
        private set
    var maxCol = -1
        private set
    private val merges = ArrayList<IntArray>()
    val columnWidths = HashMap<Int, Float>()
    val hiddenColumns = HashSet<Int>()
    val hiddenRows = HashSet<Int>()
    val rowHeights = HashMap<Int, Float>()
    var truncated = false

    val cellCount get() = cells.size

    fun put(row: Int, col: Int, cell: SheetCell) {
        if (row !in 0 until MAX_ROWS || col !in 0 until MAX_COLS) {
            truncated = true
            return
        }
        val filled = cell.css?.contains("background") == true
        if (cell.text.isEmpty() && !filled) return
        cells[key(row, col)] = cell
        run {
            if (row > maxRow) maxRow = row
            if (col > maxCol) maxCol = col
        }
    }

    fun merge(firstRow: Int, firstCol: Int, lastRow: Int, lastCol: Int) {
        if (lastRow < firstRow || lastCol < firstCol) return
        if (firstRow >= MAX_ROWS || firstCol >= MAX_COLS) return
        merges += intArrayOf(firstRow, firstCol, lastRow.coerceAtMost(MAX_ROWS - 1), lastCol.coerceAtMost(MAX_COLS - 1))
    }

    fun render(labels: OfficeLabels): String {
        val out = HtmlBuilder()
        try {
            if (maxRow < 0) {
                out.raw("<div class=\"empty\">").text(labels.emptySheet).raw("</div>")
                return out.toString()
            }
            val spans = HashMap<Long, IntArray>()
            val covered = HashSet<Long>()
            for (m in merges) {
                if (m[0] > maxRow || m[1] > maxCol) continue
                val lastRow = minOf(m[2], maxRow)
                val lastCol = minOf(m[3], maxCol)
                var rowspan = 0
                for (r in m[0]..lastRow) if (r !in hiddenRows) rowspan++
                var colspan = 0
                for (c in m[1]..lastCol) if (c !in hiddenColumns) colspan++
                spans[key(m[0], m[1])] = intArrayOf(rowspan, colspan)
                for (r in m[0]..lastRow) for (c in m[1]..lastCol) if (r != m[0] || c != m[1]) covered += key(r, c)
            }
            out.raw("<div class=\"sheetwrap\"><table class=\"sheet\"><colgroup><col style=\"width:38px\">")
            for (c in 0..maxCol) {
                if (c in hiddenColumns) continue
                out.raw("<col style=\"width:${px((columnWidths[c] ?: DEFAULT_COLUMN_PX).coerceIn(12f, 900f))}\">")
            }
            out.raw("</colgroup><thead><tr><th class=\"rh corner\"></th>")
            for (c in 0..maxCol) if (c !in hiddenColumns) out.raw("<th>").raw(columnName(c)).raw("</th>")
            out.raw("</tr></thead><tbody>")
            for (r in 0..maxRow) {
                if (r in hiddenRows) continue
                val height = rowHeights[r]
                if (height != null) out.raw("<tr style=\"height:${px(height.coerceIn(4f, 400f))}\">") else out.raw("<tr>")
                out.raw("<th class=\"rh\">${r + 1}</th>")
                for (c in 0..maxCol) {
                    if (c in hiddenColumns) continue
                    val k = key(r, c)
                    if (k in covered) continue
                    val cell = cells[k]
                    out.raw("<td")
                    spans[k]?.let { (rowspan, colspan) ->
                        if (rowspan > 1) out.raw(" rowspan=\"$rowspan\"")
                        if (colspan > 1) out.raw(" colspan=\"$colspan\"")
                    }
                    if (cell != null) {
                        val classes = listOfNotNull(
                            when (cell.align) {
                                CellAlign.RIGHT -> "n"
                                CellAlign.CENTER -> "c"
                                else -> null
                            },
                            "wr".takeIf { cell.wrap },
                        )
                        if (classes.isNotEmpty()) out.raw(" class=\"${classes.joinToString(" ")}\"")
                        cell.css?.let { out.raw(" style=\"$it\"") }
                        out.raw(">")
                        val lines = cell.text.split('\n')
                        lines.forEachIndexed { i, line ->
                            if (i > 0) out.raw("<br>")
                            out.text(line)
                        }
                        out.raw("</td>")
                    } else {
                        out.raw("></td>")
                    }
                }
                out.raw("</tr>")
            }
            out.raw("</tbody></table></div>")
        } catch (_: HtmlLimitReached) {
            truncated = true
            out.end("</tbody></table></div>")
        }
        val body = out.toString()
        return if (truncated) "<div class=\"note\">${escapeHtml(labels.truncated)}</div>$body" else body
    }

    companion object {
        const val MAX_ROWS = 5000
        const val MAX_COLS = 256
        const val DEFAULT_COLUMN_PX = 72f

        fun key(row: Int, col: Int): Long = (row.toLong() shl 20) or col.toLong()

        fun columnName(index: Int): String {
            var n = index + 1
            val sb = StringBuilder()
            while (n > 0) {
                val rem = (n - 1) % 26
                sb.append('A' + rem)
                n = (n - 1) / 26
            }
            return sb.reverse().toString()
        }

        /** "AB12" to zero-based (row, column); null if malformed. */
        fun parseReference(ref: String): Pair<Int, Int>? {
            var i = 0
            var col = 0
            val clean = ref.replace("$", "")
            while (i < clean.length && clean[i].isLetter()) {
                col = col * 26 + (clean[i].uppercaseChar() - 'A' + 1)
                if (col > 20000) return null
                i++
            }
            if (i == 0 || i == clean.length) return null
            val row = clean.substring(i).toIntOrNull() ?: return null
            if (row < 1) return null
            return (row - 1) to (col - 1)
        }
    }
}
