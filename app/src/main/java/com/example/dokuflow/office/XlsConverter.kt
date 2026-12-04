package com.example.dokuflow.office

import java.util.Locale
import kotlin.math.abs

/**
 * Excel 97-2003 (.xls, BIFF8) workbooks to one HTML grid per visible sheet: values (formulas show
 * their saved results), number and date formats, fonts, fills, alignment, merged cells, column
 * widths and hidden rows/columns. Excel 95 and older (BIFF5) files are refused.
 */
internal class XlsConverter(cfb: CompoundFile, private val labels: OfficeLabels, private val locale: Locale) {

    private class Record(val type: Int, val offset: Int, val length: Int)

    private class Sheet(val position: Int, val state: Int, val kind: Int, val name: String)

    private class Font(val height: Int, val italic: Boolean, val strike: Boolean, val color: Int, val weight: Int, val script: Int, val underline: Int)

    private class Xf(val font: Int, val format: Int, val align: Int, val wrap: Boolean, val vertical: Int, val indent: Int, val pattern: Int, val fill: Int)

    private val stream: ByteArray = cfb.stream("Workbook") ?: cfb.stream("Book")?.let {
        throw OfficeException(OfficeException.Reason.UNSUPPORTED_VERSION)
    } ?: throw OfficeException(OfficeException.Reason.DAMAGED)

    private val sheets = ArrayList<Sheet>()
    private val strings = ArrayList<String>()
    private val formatCodes = HashMap<Int, String>()
    private val fonts = ArrayList<Font>()
    private val xfs = ArrayList<Xf>()
    private val palette = DEFAULT_PALETTE.copyOf()
    private var date1904 = false
    private val cssCache = HashMap<Int, String?>()
    private var totalCells = 0

    fun convert(): List<ConvertedSheet> {
        readGlobals()
        val result = ArrayList<ConvertedSheet>()
        for (sheet in sheets) {
            if (sheet.state != 0) continue
            if (sheet.kind != 0) {
                result += ConvertedSheet(sheet.name, "<div class=\"empty\">${escapeHtml(labels.chart)}</div>", false)
                continue
            }
            val grid = SheetGrid(sheet.name)
            if (totalCells < MAX_TOTAL_CELLS) readSheet(sheet.position, grid) else grid.truncated = true
            totalCells += grid.cellCount
            result += ConvertedSheet(sheet.name, grid.render(labels), grid.truncated)
        }
        return result
    }

    // region Records

    private fun record(at: Int): Record? {
        if (at + 4 > stream.size) return null
        val length = stream.u16(at + 2)
        if (at + 4 + length > stream.size) return null
        return Record(stream.u16(at), at + 4, length)
    }

    /** Visits records from the BOF at [start] to its EOF, skipping embedded substreams (charts). */
    private inline fun substream(start: Int, visit: (Record, Int) -> Unit) {
        var p = start
        var depth = 0
        while (true) {
            val r = record(p) ?: return
            p = r.offset + r.length
            when (r.type) {
                BOF -> depth++
                EOF -> if (--depth <= 0) return
                else -> if (depth == 1) visit(r, p)
            }
        }
    }

    // endregion

    // region Workbook globals

    private fun readGlobals() {
        val bof = record(0)
        if (bof == null || bof.type != BOF) throw OfficeException(OfficeException.Reason.DAMAGED)
        if (stream.u16(bof.offset) != 0x0600) throw OfficeException(OfficeException.Reason.UNSUPPORTED_VERSION)
        substream(0) { r, next ->
            val o = r.offset
            when (r.type) {
                FILEPASS -> throw OfficeException(OfficeException.Reason.PROTECTED)
                BOUNDSHEET -> sheets += Sheet(
                    position = stream.i32(o),
                    state = stream.u8(o + 4) and 3,
                    kind = stream.u8(o + 5),
                    name = shortString(o + 6),
                )
                DATEMODE -> date1904 = stream.u16(o) == 1
                FORMAT -> formatCodes[stream.u16(o)] = unicodeString(o + 2).first
                FONT -> {
                    fonts += Font(
                        height = stream.u16(o),
                        italic = stream.u16(o + 2) and 0x02 != 0,
                        strike = stream.u16(o + 2) and 0x08 != 0,
                        color = stream.u16(o + 4),
                        weight = stream.u16(o + 6),
                        script = stream.u16(o + 8),
                        underline = stream.u8(o + 10),
                    )
                    // The font with index 4 does not exist in BIFF: XF font indexes skip it.
                    if (fonts.size == 4) fonts += fonts[3]
                }
                XF -> {
                    val alignment = stream.u8(o + 6)
                    xfs += Xf(
                        font = stream.u16(o),
                        format = stream.u16(o + 2),
                        align = alignment and 7,
                        wrap = alignment and 8 != 0,
                        vertical = (alignment shr 4) and 7,
                        indent = stream.u8(o + 8) and 0x0F,
                        pattern = (stream.i32(o + 14) ushr 26) and 0x3F,
                        fill = stream.u16(o + 18) and 0x7F,
                    )
                }
                PALETTE -> {
                    val count = stream.u16(o).coerceAtMost(56)
                    for (i in 0 until count) {
                        val c = o + 2 + 4 * i
                        palette[8 + i] = (stream.u8(c) shl 16) or (stream.u8(c + 1) shl 8) or stream.u8(c + 2)
                    }
                }
                SST -> readStrings(r, next)
            }
        }
    }

    private fun shortString(at: Int): String {
        val count = stream.u8(at)
        return chars(at + 2, count, stream.u8(at + 1) and 1 != 0)
    }

    /** XLUnicodeString: the text and the offset after it. */
    private fun unicodeString(at: Int): Pair<String, Int> {
        val count = stream.u16(at)
        val high = stream.u8(at + 2) and 1 != 0
        return chars(at + 3, count, high) to at + 3 + count * (if (high) 2 else 1)
    }

    private fun chars(at: Int, count: Int, high: Boolean): String =
        if (high) String(stream, at, count * 2, Charsets.UTF_16LE) else String(stream, at, count, Charsets.ISO_8859_1)

    /** The shared string table, which continues over CONTINUE records that may split a string. */
    private fun readStrings(sst: Record, afterSst: Int) {
        val segments = arrayListOf(sst.offset + 8 to sst.offset + sst.length)
        var p = afterSst
        while (true) {
            val r = record(p) ?: break
            if (r.type != CONTINUE) break
            segments += r.offset to r.offset + r.length
            p = r.offset + r.length
        }
        val unique = stream.i32(sst.offset + 4).coerceIn(0, MAX_STRINGS)
        val reader = SegmentReader(segments)
        try {
            repeat(unique) {
                val count = reader.u16()
                val flags = reader.u8()
                val runs = if (flags and 0x08 != 0) reader.u16() else 0
                val extended = if (flags and 0x04 != 0) reader.i32() else 0
                strings += reader.chars(count, flags and 1 != 0)
                reader.skip(4 * runs + extended.coerceAtLeast(0))
            }
        } catch (_: IndexOutOfBoundsException) {
            // Keep what was read.
        }
    }

    private inner class SegmentReader(private val segments: List<Pair<Int, Int>>) {
        private var index = 0
        private var pos = segments[0].first

        private fun ensure() {
            while (pos >= segments[index].second) {
                if (++index >= segments.size) throw IndexOutOfBoundsException()
                pos = segments[index].first
            }
        }

        fun u8(): Int {
            ensure()
            return stream.u8(pos++)
        }

        fun u16(): Int = u8() or (u8() shl 8)

        fun i32(): Int = u16() or (u16() shl 16)

        fun skip(n: Int) {
            var rest = n
            while (rest > 0) {
                ensure()
                val step = minOf(rest, segments[index].second - pos)
                pos += step
                rest -= step
            }
        }

        /** Characters; a CONTINUE boundary inside them starts with a new "high byte" flag. */
        fun chars(count: Int, highStart: Boolean): String {
            val sb = StringBuilder(count)
            var high = highStart
            while (sb.length < count) {
                if (pos >= segments[index].second) {
                    if (++index >= segments.size) throw IndexOutOfBoundsException()
                    pos = segments[index].first
                    high = stream.u8(pos++) and 1 != 0
                }
                if (high) {
                    sb.append(stream.u16(pos).toChar())
                    pos += 2
                } else {
                    sb.append((stream.u8(pos)).toChar())
                    pos++
                }
            }
            return sb.toString()
        }
    }

    // endregion

    // region Sheets

    private fun readSheet(position: Int, grid: SheetGrid) {
        val bof = record(position)
        if (bof == null || bof.type != BOF) return
        var pendingString: IntArray? = null
        substream(position) { r, _ ->
            val o = r.offset
            if (grid.cellCount + totalCells > MAX_TOTAL_CELLS) {
                grid.truncated = true
                return@substream
            }
            when (r.type) {
                LABELSST -> put(grid, o, strings.getOrNull(stream.i32(o + 6)).orEmpty(), CellAlign.LEFT)
                LABEL, RSTRING -> put(grid, o, unicodeString(o + 6).first, CellAlign.LEFT)
                NUMBER -> number(grid, o, stream.f64(o + 6))
                RK -> number(grid, o, rk(stream.i32(o + 6)))
                MULRK -> {
                    val row = stream.u16(o)
                    val first = stream.u16(o + 2)
                    val count = (r.length - 6) / 6
                    for (i in 0 until count) {
                        val at = o + 4 + 6 * i
                        number(grid, row, first + i, stream.u16(at), rk(stream.i32(at + 2)))
                    }
                }
                BOOLERR -> {
                    val value = stream.u8(o + 6)
                    put(grid, o, if (stream.u8(o + 7) != 0) errorText(value) else if (value != 0) "TRUE" else "FALSE", CellAlign.CENTER)
                }
                FORMULA -> {
                    pendingString = null
                    if (stream.u16(o + 12) == 0xFFFF) {
                        when (stream.u8(o + 6)) {
                            0 -> pendingString = intArrayOf(stream.u16(o), stream.u16(o + 2), stream.u16(o + 4))
                            1 -> put(grid, o, if (stream.u8(o + 8) != 0) "TRUE" else "FALSE", CellAlign.CENTER)
                            2 -> put(grid, o, errorText(stream.u8(o + 8)), CellAlign.CENTER)
                        }
                    } else {
                        number(grid, o, stream.f64(o + 6))
                    }
                }
                STRING -> pendingString?.let { (row, col, xf) ->
                    put(grid, row, col, xf, unicodeString(o).first, CellAlign.LEFT)
                    pendingString = null
                }
                BLANK -> put(grid, o, "", CellAlign.LEFT)
                MULBLANK -> {
                    val row = stream.u16(o)
                    val first = stream.u16(o + 2)
                    for (i in 0 until (r.length - 6) / 2) put(grid, row, first + i, stream.u16(o + 4 + 2 * i), "", CellAlign.LEFT)
                }
                MERGECELLS -> {
                    val count = stream.u16(o)
                    for (i in 0 until count) {
                        val m = o + 2 + 8 * i
                        if (m + 8 > o + r.length) break
                        grid.merge(stream.u16(m), stream.u16(m + 4), stream.u16(m + 2), stream.u16(m + 6))
                    }
                }
                COLINFO -> {
                    val first = stream.u16(o)
                    val last = stream.u16(o + 2).coerceAtMost(SheetGrid.MAX_COLS - 1)
                    val width = stream.u16(o + 4) / 256f * 7f + 5f
                    val hidden = stream.u16(o + 8) and 1 != 0
                    for (c in first..last) {
                        grid.columnWidths[c] = width
                        if (hidden) grid.hiddenColumns += c
                    }
                }
                ROW -> {
                    val row = stream.u16(o)
                    val flags = stream.i32(o + 12)
                    if (flags and 0x20 != 0) grid.hiddenRows += row
                    if (flags and 0x40 != 0) grid.rowHeights[row] = (stream.u16(o + 6) and 0x7FFF) / 20f * 4f / 3f
                }
            }
        }
    }

    private fun rk(value: Int): Double {
        val number = if (value and 2 != 0) {
            (value shr 2).toDouble()
        } else {
            java.lang.Double.longBitsToDouble((value and 0xFFFFFFFC.toInt()).toLong() shl 32)
        }
        return if (value and 1 != 0) number / 100 else number
    }

    private fun errorText(code: Int) = when (code) {
        0x00 -> "#NULL!"
        0x07 -> "#DIV/0!"
        0x0F -> "#VALUE!"
        0x17 -> "#REF!"
        0x1D -> "#NAME?"
        0x24 -> "#NUM!"
        0x2A -> "#N/A"
        else -> "#ERR"
    }

    private fun number(grid: SheetGrid, at: Int, value: Double) =
        number(grid, stream.u16(at), stream.u16(at + 2), stream.u16(at + 4), value)

    private fun number(grid: SheetGrid, row: Int, col: Int, xfIndex: Int, value: Double) {
        val xf = xfs.getOrNull(xfIndex)
        val formatId = xf?.format ?: 0
        val text = NumberFormats.format(value, formatId, formatCodes[formatId], date1904, locale)
        put(grid, row, col, xfIndex, text, CellAlign.RIGHT)
    }

    private fun put(grid: SheetGrid, at: Int, text: String, align: CellAlign) =
        put(grid, stream.u16(at), stream.u16(at + 2), stream.u16(at + 4), text, align)

    private fun put(grid: SheetGrid, row: Int, col: Int, xfIndex: Int, text: String, valueAlign: CellAlign) {
        val xf = xfs.getOrNull(xfIndex)
        val align = when (xf?.align) {
            1 -> CellAlign.LEFT
            2, 6 -> CellAlign.CENTER
            3 -> CellAlign.RIGHT
            else -> valueAlign
        }
        grid.put(row, col, SheetCell(text, css(xfIndex), align, xf?.wrap == true))
    }

    private fun css(xfIndex: Int): String? = cssCache.getOrPut(xfIndex) {
        val xf = xfs.getOrNull(xfIndex) ?: return@getOrPut null
        val css = StringBuilder()
        val base = fonts.firstOrNull()
        fonts.getOrNull(xf.font)?.let { font ->
            if (font.weight >= 600) css.append("font-weight:bold;")
            if (font.italic) css.append("font-style:italic;")
            val underline = font.underline != 0
            if (underline || font.strike) {
                css.append("text-decoration:${listOfNotNull("underline".takeIf { underline }, "line-through".takeIf { font.strike }).joinToString(" ")};")
            }
            color(font.color)?.takeIf { it != "#000000" }?.let { css.append("color:$it;") }
            if (base != null && base.height > 0 && abs(font.height - base.height) > 8) {
                css.append("font-size:${num((font.height.toFloat() / base.height).coerceIn(0.5f, 3f))}em;")
            }
            when (font.script) {
                1 -> css.append("vertical-align:super;")
                2 -> css.append("vertical-align:sub;")
            }
        }
        if (xf.pattern != 0) color(xf.fill)?.let { css.append("background:$it;") }
        when (xf.vertical) {
            0 -> css.append("vertical-align:top;")
            1 -> css.append("vertical-align:middle;")
        }
        if (xf.indent > 0) css.append("padding-left:${xf.indent * 9 + 5}px;")
        css.toString().ifEmpty { null }
    }

    private fun color(index: Int): String? {
        val rgb = when (index) {
            in 0..63 -> palette[index]
            64 -> 0x000000
            else -> return null
        }
        return "#%06X".format(Locale.ROOT, rgb)
    }

    // endregion

    private companion object {
        const val BOF = 0x0809
        const val EOF = 0x000A
        const val FILEPASS = 0x002F
        const val BOUNDSHEET = 0x0085
        const val DATEMODE = 0x0022
        const val FORMAT = 0x041E
        const val FONT = 0x0031
        const val XF = 0x00E0
        const val PALETTE = 0x0092
        const val SST = 0x00FC
        const val CONTINUE = 0x003C
        const val LABELSST = 0x00FD
        const val LABEL = 0x0204
        const val RSTRING = 0x00D6
        const val NUMBER = 0x0203
        const val RK = 0x027E
        const val MULRK = 0x00BD
        const val BOOLERR = 0x0205
        const val FORMULA = 0x0006
        const val STRING = 0x0207
        const val BLANK = 0x0201
        const val MULBLANK = 0x00BE
        const val MERGECELLS = 0x00E5
        const val COLINFO = 0x007D
        const val ROW = 0x0208
        const val MAX_STRINGS = 2_000_000
        const val MAX_TOTAL_CELLS = 400_000

        /** Excel 97 default colors; indexes 0-7 repeat 8-15. */
        val DEFAULT_PALETTE: IntArray = intArrayOf(
            0x000000, 0xFFFFFF, 0xFF0000, 0x00FF00, 0x0000FF, 0xFFFF00, 0xFF00FF, 0x00FFFF,
            0x000000, 0xFFFFFF, 0xFF0000, 0x00FF00, 0x0000FF, 0xFFFF00, 0xFF00FF, 0x00FFFF,
            0x800000, 0x008000, 0x000080, 0x808000, 0x800080, 0x008080, 0xC0C0C0, 0x808080,
            0x9999FF, 0x993366, 0xFFFFCC, 0xCCFFFF, 0x660066, 0xFF8080, 0x0066CC, 0xCCCCFF,
            0x000080, 0xFF00FF, 0xFFFF00, 0x00FFFF, 0x800080, 0x800000, 0x008080, 0x0000FF,
            0x00CCFF, 0xCCFFFF, 0xCCFFCC, 0xFFFF99, 0x99CCFF, 0xFF99CC, 0xCC99FF, 0xFFCC99,
            0x3366FF, 0x33CCCC, 0x99CC00, 0xFFCC00, 0xFF9900, 0xFF6600, 0x666699, 0x969696,
            0x003366, 0x339966, 0x003300, 0x333300, 0x993300, 0x993366, 0x333399, 0x333333,
        )
    }
}
