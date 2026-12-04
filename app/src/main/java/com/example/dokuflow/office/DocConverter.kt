package com.example.dokuflow.office

import java.nio.charset.Charset
import kotlin.math.min

/**
 * Word 97-2003 (.doc) to reflowing HTML: the main text with styles, character formatting,
 * alignment, spacing, lists, tables, hyperlinks, footnotes and JPEG/PNG pictures. Headers,
 * footers, endnotes, comments and text boxes are not shown.
 */
internal class DocConverter(private val cfb: CompoundFile, private val labels: OfficeLabels) {

    private class ParaProps(
        var inTable: Boolean = false,
        var ttp: Boolean = false,
        var innerTtp: Boolean = false,
        var depth: Int = 0,
        var align: Int = 0,
        var ilfo: Int = 0,
        var ilvl: Int = 0,
        var left: Int = 0,
        var first: Int = 0,
        var before: Int = -1,
        var after: Int = -1,
        var pageBreak: Boolean = false,
        var outline: Int = 9,
    ) {
        fun copy() = ParaProps(inTable, ttp, innerTtp, depth, align, ilfo, ilvl, left, first, before, after, pageBreak, outline)
        val table get() = inTable || depth > 0
        val rowEnd get() = if (depth > 1) innerTtp else ttp
    }

    private class CharProps(
        var bold: Boolean = false,
        var italic: Boolean = false,
        var strike: Boolean = false,
        var underline: Boolean = false,
        var caps: Boolean = false,
        var hidden: Boolean = false,
        var special: Boolean = false,
        var halfPoints: Int = 20,
        var font: Int = -1,
        var color: String? = null,
        var background: String? = null,
        var position: Int = 0,
        var picture: Int = -1,
    ) {
        fun copy() = CharProps(bold, italic, strike, underline, caps, hidden, special, halfPoints, font, color, background, position, picture)
    }

    private class Style(val sti: Int, val base: Int, val papx: IntArray?, val chpx: IntArray?)

    /** Grpprl location in the WordDocument stream: start, end and (for paragraphs) the style index. */
    private class Runs(private val starts: IntArray, private val ends: IntArray, private val values: List<IntArray?>) {
        fun at(fc: Int): IntArray? {
            var lo = 0
            var hi = starts.size - 1
            while (lo <= hi) {
                val mid = (lo + hi) ushr 1
                when {
                    fc < starts[mid] -> hi = mid - 1
                    fc >= ends[mid] -> lo = mid + 1
                    else -> return values[mid]
                }
            }
            return null
        }

        companion object {
            val EMPTY = Runs(IntArray(0), IntArray(0), emptyList())
        }
    }

    private class Level(val start: Int, val nfc: Int, val text: String)

    private class Field(var instruction: Boolean, val code: StringBuilder = StringBuilder(), var link: Boolean = false)

    private val doc: ByteArray = cfb.stream("WordDocument") ?: throw OfficeException(OfficeException.Reason.DAMAGED)
    private lateinit var table: ByteArray
    private var data: ByteArray? = null
    private var fcLcbCount = 0

    private var text = CharArray(0)
    private var fcs = IntArray(0)
    private var mainLength = 0
    private var paps = Runs.EMPTY
    private var chps = Runs.EMPTY
    private val styles = HashMap<Int, Style>()
    private val styleParas = HashMap<Int, ParaProps>()
    private val styleChars = HashMap<Int, CharProps>()
    private var defaultFont = -1
    private val fonts = ArrayList<String>()
    private val lists = HashMap<Int, List<Level>>()
    private val lfoLists = ArrayList<Int>()
    private val counters = HashMap<Int, IntArray>()
    private val floating = HashMap<Int, Pair<Int, Int>>()
    private val shapePictures = HashMap<Int, Int>()
    private val blipStore = ArrayList<Pair<String, ByteArray>?>()
    private val footnoteRefs = HashMap<Int, Int>()
    private val footnoteRanges = ArrayList<IntRange>()
    private val cssCache = HashMap<String, String>()
    private lateinit var normal: CharProps

    val images = LinkedHashMap<String, ByteArray>()
    private var imageBytes = 0L

    fun convert(): ConvertedDocument {
        if (doc.size < 0x200 || doc.u16(0) != 0xA5EC) throw OfficeException(OfficeException.Reason.DAMAGED)
        if (doc.u16(2) < 101) throw OfficeException(OfficeException.Reason.UNSUPPORTED_VERSION) // Word 95 and older.
        val flags = doc.u16(0x0A)
        if (flags and 0x0100 != 0) throw OfficeException(OfficeException.Reason.PROTECTED)
        table = cfb.stream(if (flags and 0x0200 != 0) "1Table" else "0Table") ?: throw OfficeException(OfficeException.Reason.DAMAGED)
        data = cfb.stream("Data")
        fcLcbCount = doc.u16(0x98)

        val ccpText = doc.i32(0x4C).coerceAtLeast(0)
        val ccpFootnotes = doc.i32(0x50).coerceAtLeast(0)
        var truncated = readText(ccpText, ccpFootnotes)
        safely { readFonts() }
        safely { readStyles() }
        paps = safely { readRuns(13, paragraphs = true) } ?: paps
        chps = safely { readRuns(12, paragraphs = false) } ?: chps
        safely { readLists() }
        safely { readDrawings() }
        safely { readFootnotes(ccpText) }
        normal = styleChar(0)

        val out = HtmlBuilder()
        val pageCss = StringBuilder("font-size:${pt(normal.halfPoints / 2f)};")
        fonts.getOrNull(normal.font)?.let { cssFontFamily(it) }?.let { pageCss.append("font-family:$it;") }
        out.raw("<div class=\"page w\" style=\"$pageCss\">")
        val start = out.length
        try {
            body(0, mainLength, out)
            if (out.length == start) out.raw("<div class=\"p\">").text(labels.emptyDocument).raw("</div>")
            footnotes(out)
        } catch (_: HtmlLimitReached) {
            truncated = true
        }
        out.end("</div>")
        return ConvertedDocument(out.toString(), truncated)
    }

    /** Optional structures: a damaged one costs its formatting, not the whole document. */
    private inline fun <T> safely(block: () -> T): T? = try {
        block()
    } catch (_: IndexOutOfBoundsException) {
        null
    } catch (_: OfficeException) {
        null
    }

    private fun fc(index: Int): Int = if (index < fcLcbCount) doc.i32(0x9A + index * 8) else 0

    private fun lcb(index: Int): Int = if (index < fcLcbCount) doc.i32(0x9A + index * 8 + 4) else 0

    // region Text

    /** Reads the main text and the footnotes through the piece table; returns true if cut short. */
    private fun readText(ccpText: Int, ccpFootnotes: Int): Boolean {
        var p = fc(33)
        val end = p + lcb(33)
        var plc = -1
        var plcLength = 0
        while (p < end) {
            when (table.u8(p)) {
                1 -> p += 3 + table.u16(p + 1)
                2 -> {
                    plcLength = table.i32(p + 1)
                    plc = p + 5
                    break
                }
                else -> throw OfficeException(OfficeException.Reason.DAMAGED)
            }
        }
        if (plc < 0 || plcLength < 16) throw OfficeException(OfficeException.Reason.DAMAGED)
        val pieces = (plcLength - 4) / 12
        val wanted = ccpText.toLong() + ccpFootnotes
        val limit = min(wanted, MAX_CHARS.toLong()).toInt()
        val chars = CharArray(limit)
        val positions = IntArray(limit)
        var count = 0
        for (k in 0 until pieces) {
            val cpStart = table.i32(plc + 4 * k)
            val cpEnd = min(table.i32(plc + 4 * (k + 1)), limit)
            if (cpStart >= limit || count >= limit) break
            if (cpEnd <= cpStart) continue
            val raw = table.i32(plc + 4 * (pieces + 1) + 8 * k + 2)
            val compressed = raw and 0x40000000 != 0
            val fcValue = raw and 0x3FFFFFFF
            for (i in 0 until cpEnd - cpStart) {
                if (count >= limit) break
                if (compressed) {
                    val at = fcValue / 2 + i
                    chars[count] = CP1252[doc.u8(at)]
                    positions[count] = at
                } else {
                    val at = fcValue + 2 * i
                    chars[count] = doc.u16(at).toChar()
                    positions[count] = at
                }
                count++
            }
        }
        text = chars.copyOf(count)
        fcs = positions.copyOf(count)
        mainLength = min(ccpText, count)
        return ccpText > MAX_CHARS
    }

    // endregion

    // region Styles and properties

    private fun readFonts() {
        val off = fc(15)
        if (lcb(15) <= 0) return
        val count = table.u16(off)
        var p = off + 4
        repeat(count) {
            val cb = table.u8(p)
            val end = p + 1 + cb
            val name = StringBuilder()
            var q = p + 1 + 39
            while (q + 1 < end) {
                val c = table.u16(q)
                if (c == 0) break
                name.append(c.toChar())
                q += 2
            }
            fonts += name.toString()
            p = end
        }
    }

    private fun readStyles() {
        val off = fc(1)
        if (lcb(1) <= 0) return
        val cbStshi = table.u16(off)
        val cstd = table.u16(off + 2)
        val baseSize = table.u16(off + 4)
        if (cbStshi >= 14) defaultFont = table.u16(off + 2 + 12)
        var p = off + 2 + cbStshi
        for (istd in 0 until cstd) {
            val cb = table.u16(p)
            val std = p + 2
            p = std + cb
            if (cb < baseSize) continue
            val sti = table.u16(std) and 0x0FFF
            val kind = table.u16(std + 2) and 0x0F
            val base = table.u16(std + 2) ushr 4
            val upxCount = table.u16(std + 4) and 0x0F
            var q = std + baseSize
            q += 2 + 2 * table.u16(q) + 2 // Name, with its terminating zero.
            var papx: IntArray? = null
            var chpx: IntArray? = null
            for (k in 0 until upxCount) {
                if (q + 2 > p) break
                val size = table.u16(q)
                val start = q + 2
                when {
                    kind == 1 && k == 0 -> papx = intArrayOf(start + 2, start + size)
                    kind == 1 && k == 1 || kind == 2 && k == 0 -> chpx = intArrayOf(start, start + size)
                }
                q = start + size + (size and 1)
            }
            styles[istd] = Style(sti, base, papx, chpx)
        }
    }

    /** Calls [block] with each sprm code and operand offset in [start, end). */
    private inline fun sprms(bytes: ByteArray, start: Int, end: Int, block: (Int, Int) -> Unit) {
        var p = start
        while (p + 2 <= end) {
            val sprm = bytes.u16(p)
            p += 2
            val size = when (sprm ushr 13) {
                0, 1 -> 1
                2, 4, 5 -> 2
                3 -> 4
                7 -> 3
                else -> when (sprm) {
                    0xD608, 0xD606 -> bytes.u16(p) + 1
                    0xC615 -> {
                        val removed = bytes.u8(p + 1)
                        val addAt = p + 2 + 4 * removed
                        if (bytes.u8(p) == 255) addAt + 1 + 3 * bytes.u8(addAt) - p else bytes.u8(p) + 1
                    }
                    else -> bytes.u8(p) + 1
                }
            }
            if (p + size > end) return
            block(sprm, p)
            p += size
        }
    }

    private fun applyPara(props: ParaProps, bytes: ByteArray, start: Int, end: Int) {
        sprms(bytes, start, end) { sprm, p ->
            when (sprm) {
                0x2416 -> props.inTable = bytes.u8(p) != 0
                0x2417 -> props.ttp = bytes.u8(p) != 0
                0x244C -> props.innerTtp = bytes.u8(p) != 0
                0x6649 -> props.depth = bytes.i32(p)
                0x2403, 0x2461 -> props.align = bytes.u8(p)
                0x460B -> props.ilfo = bytes.i16(p)
                0x260A -> props.ilvl = bytes.u8(p)
                0x840F, 0x845E -> props.left = bytes.i16(p)
                0x8411, 0x8460 -> props.first = bytes.i16(p)
                0xA413 -> props.before = bytes.u16(p)
                0xA414 -> props.after = bytes.u16(p)
                0x2407 -> props.pageBreak = bytes.u8(p) != 0
                0x2640 -> props.outline = bytes.u8(p)
            }
        }
    }

    /** Toggle operands: 0 off, 1 on, 0x80 "as in the style", 0x81 "opposite of the style". */
    private fun toggle(value: Int, style: Boolean) = when (value) {
        0 -> false
        1 -> true
        0x80 -> style
        0x81 -> !style
        else -> style
    }

    private fun applyChar(props: CharProps, style: CharProps, bytes: ByteArray, start: Int, end: Int) {
        sprms(bytes, start, end) { sprm, p ->
            when (sprm) {
                0x0835 -> props.bold = toggle(bytes.u8(p), style.bold)
                0x0836 -> props.italic = toggle(bytes.u8(p), style.italic)
                0x0837, 0x2A53 -> props.strike = toggle(bytes.u8(p), style.strike)
                0x083C -> props.hidden = toggle(bytes.u8(p), style.hidden)
                0x083B -> props.caps = toggle(bytes.u8(p), style.caps)
                0x0855 -> props.special = bytes.u8(p) != 0
                0x2A3E -> props.underline = bytes.u8(p) != 0
                0x4A43 -> props.halfPoints = bytes.u16(p)
                0x4A4F -> props.font = bytes.u16(p)
                0x2A42 -> props.color = ICO.getOrNull(bytes.u8(p))
                0x6870 -> props.color = colorRef(bytes, p)
                0x2A0C -> props.background = ICO.getOrNull(bytes.u8(p))
                0x4866 -> {
                    val shd = bytes.u16(p)
                    val pattern = shd ushr 10
                    props.background = when (pattern) {
                        0 -> ICO.getOrNull((shd shr 5) and 0x1F)
                        1 -> ICO.getOrNull(shd and 0x1F)
                        else -> props.background
                    }
                }
                0xCA71 -> {
                    val pattern = bytes.u16(p + 9)
                    props.background = when (pattern) {
                        0 -> colorRef(bytes, p + 5)
                        1 -> colorRef(bytes, p + 1)
                        else -> props.background
                    }
                }
                0x2A48 -> props.position = bytes.u8(p)
                0x6A03 -> props.picture = bytes.i32(p)
                0x4A30 -> styles[bytes.u16(p)]?.chpx?.let { (s, e) -> applyChar(props, style, table, s, e) }
            }
        }
    }

    /** COLORREF: red, green, blue, then 0xFF for "automatic". */
    private fun colorRef(bytes: ByteArray, p: Int): String? =
        if (bytes.u8(p + 3) == 0xFF) null else "#%02X%02X%02X".format(bytes.u8(p), bytes.u8(p + 1), bytes.u8(p + 2))

    private fun styleChar(istd: Int, depth: Int = 0): CharProps = styleChars.getOrPut(istd) {
        val style = styles[istd]
        val base = if (style == null || style.base == ISTD_NIL || style.base == istd || depth > 10) {
            CharProps(font = defaultFont)
        } else {
            styleChar(style.base, depth + 1)
        }
        val props = base.copy()
        style?.chpx?.let { (s, e) -> applyChar(props, base, table, s, e) }
        props.special = false
        props.picture = -1
        props
    }

    private fun stylePara(istd: Int, depth: Int = 0): ParaProps = styleParas.getOrPut(istd) {
        val style = styles[istd]
        val base = if (style == null || style.base == ISTD_NIL || style.base == istd || depth > 10) ParaProps() else stylePara(style.base, depth + 1)
        val props = base.copy()
        style?.papx?.let { (s, e) -> applyPara(props, table, s, e) }
        props.inTable = false
        props.ttp = false
        props.innerTtp = false
        props.depth = 0
        props
    }

    private fun readRuns(index: Int, paragraphs: Boolean): Runs {
        val off = fc(index)
        val length = lcb(index)
        if (length < 12) return Runs.EMPTY
        val n = (length - 4) / 8
        val starts = ArrayList<Int>()
        val ends = ArrayList<Int>()
        val values = ArrayList<IntArray?>()
        for (i in 0 until n) {
            val fkp = (table.i32(off + 4 * (n + 1) + 4 * i) and 0x3FFFFF) * 512
            if (fkp + 512 > doc.size) continue
            val crun = doc.u8(fkp + 511)
            for (j in 0 until crun) {
                starts += doc.i32(fkp + 4 * j)
                ends += doc.i32(fkp + 4 * (j + 1))
                values += if (paragraphs) {
                    val bOffset = doc.u8(fkp + 4 * (crun + 1) + 13 * j) * 2
                    if (bOffset == 0) {
                        null
                    } else {
                        val at = fkp + bOffset
                        val cb = doc.u8(at)
                        val (start, size) = if (cb != 0) (at + 1) to (2 * cb - 1) else (at + 2) to (2 * doc.u8(at + 1))
                        intArrayOf(start + 2, start + size, doc.u16(start))
                    }
                } else {
                    val bOffset = doc.u8(fkp + 4 * (crun + 1) + j) * 2
                    if (bOffset == 0) null else (fkp + bOffset).let { intArrayOf(it + 1, it + 1 + doc.u8(it)) }
                }
            }
        }
        val order = starts.indices.sortedBy { starts[it] }
        return Runs(IntArray(order.size) { starts[order[it]] }, IntArray(order.size) { ends[order[it]] }, order.map { values[it] })
    }

    private fun paraAt(fc: Int): Pair<Int, ParaProps> {
        val run = paps.at(fc) ?: return 0 to stylePara(0)
        val istd = run[2]
        val props = stylePara(istd).copy()
        applyPara(props, doc, run[0], run[1])
        if (props.inTable && props.depth == 0) props.depth = 1
        return istd to props
    }

    private var lastRun: IntArray? = null
    private var lastStyle: CharProps? = null
    private var lastChar: CharProps? = null

    private fun charAt(fc: Int, style: CharProps): CharProps {
        val run = chps.at(fc) ?: return style
        if (run === lastRun && style === lastStyle) return lastChar!!
        val props = style.copy()
        applyChar(props, style, doc, run[0], run[1])
        lastRun = run
        lastStyle = style
        lastChar = props
        return props
    }

    /** CSS for what differs from the document's default text. */
    private fun css(p: CharProps): String {
        val key = "${p.bold}${p.italic}${p.strike}${p.underline}${p.caps}${p.halfPoints},${p.font},${p.color},${p.background},${p.position}"
        return cssCache.getOrPut(key) {
            val css = StringBuilder()
            if (p.bold) css.append("font-weight:bold;")
            if (p.italic) css.append("font-style:italic;")
            if (p.underline || p.strike) {
                css.append("text-decoration:${listOfNotNull("underline".takeIf { p.underline }, "line-through".takeIf { p.strike }).joinToString(" ")};")
            }
            if (p.caps) css.append("text-transform:uppercase;")
            if (p.halfPoints != normal.halfPoints && p.halfPoints in 2..3276) css.append("font-size:${pt(p.halfPoints / 2f)};")
            if (p.font != normal.font) fonts.getOrNull(p.font)?.let { cssFontFamily(it) }?.let { css.append("font-family:$it;") }
            p.color?.takeIf { it != "#000000" }?.let { css.append("color:$it;") }
            p.background?.let { css.append("background:$it;") }
            when (p.position) {
                1 -> css.append("vertical-align:super;font-size:.75em;")
                2 -> css.append("vertical-align:sub;font-size:.75em;")
            }
            css.toString()
        }
    }

    // endregion

    // region Lists

    private fun readLists() {
        var p = fc(73)
        if (lcb(73) <= 0) return
        val count = table.i16(p)
        p += 2
        val definitions = (0 until count).map { i ->
            val at = p + 28 * i
            table.i32(at) to (table.u8(at + 26) and 1 != 0)
        }
        p += 28 * count
        for ((lsid, simple) in definitions) {
            val levels = ArrayList<Level>()
            repeat(if (simple) 1 else 9) {
                val start = table.i32(p)
                val nfc = table.u8(p + 4)
                p += 28 + table.u8(p + 24) + table.u8(p + 25)
                val cch = table.u16(p)
                levels += Level(start, nfc, String(table, p + 2, 2 * cch, Charsets.UTF_16LE))
                p += 2 + 2 * cch
            }
            lists[lsid] = levels
        }
        val lfo = fc(74)
        if (lcb(74) <= 0) return
        val lfoCount = table.i32(lfo)
        for (i in 0 until lfoCount.coerceAtMost(10_000)) lfoLists += table.i32(lfo + 4 + 16 * i)
    }

    private fun marker(pap: ParaProps): String? {
        if (pap.ilfo <= 0) return null
        val lsid = lfoLists.getOrNull(pap.ilfo - 1) ?: return null
        val levels = lists[lsid] ?: return null
        val ilvl = pap.ilvl.coerceIn(0, levels.lastIndex)
        val level = levels[ilvl]
        val values = counters.getOrPut(lsid) { IntArray(9) { UNSET } }
        values[ilvl] = if (values[ilvl] == UNSET) level.start else values[ilvl] + 1
        for (deeper in ilvl + 1..8) values[deeper] = UNSET
        return when (level.nfc) {
            NFC_BULLET -> ListNumbers.bullet(level.text)
            NFC_NONE -> ""
            else -> buildString {
                for (c in level.text) {
                    if (c.code < 9) {
                        val l = c.code
                        val value = values.getOrNull(l)?.takeIf { it != UNSET } ?: levels.getOrNull(l)?.start ?: 1
                        append(ListNumbers.format(value, nfcName(levels.getOrNull(l)?.nfc ?: 0)))
                    } else {
                        append(c)
                    }
                }
            }
        }
    }

    private fun nfcName(nfc: Int) = when (nfc) {
        1 -> "upperRoman"
        2 -> "lowerRoman"
        3 -> "upperLetter"
        4 -> "lowerLetter"
        22 -> "decimalZero"
        else -> "decimal"
    }

    // endregion

    // region Footnotes

    private fun readFootnotes(ccpText: Int) {
        val refs = fc(2)
        val refsLength = lcb(2)
        val texts = fc(3)
        val textsLength = lcb(3)
        if (refsLength < 6 || textsLength < 8) return
        val n = (refsLength - 4) / 6
        for (i in 0 until n) footnoteRefs[table.i32(refs + 4 * i)] = i
        val m = textsLength / 4 - 1
        for (i in 0 until min(n, m)) {
            val start = ccpText + table.i32(texts + 4 * i)
            val end = min(ccpText + table.i32(texts + 4 * (i + 1)), text.size)
            footnoteRanges += start until end
        }
    }

    private fun footnotes(out: HtmlBuilder) {
        if (footnoteRanges.none { !it.isEmpty() }) return
        out.raw("<div class=\"fn\">")
        footnoteRanges.forEachIndexed { index, range ->
            out.raw("<div id=\"fn${index + 1}\"><sup>${index + 1}</sup>")
            body(range.first, range.last + 1, out)
            out.raw("</div>")
        }
        out.raw("</div>")
    }

    // endregion

    // region Pictures

    /** Floating shapes (anchored at a 0x08 character) and the picture store of the drawing layer. */
    private fun readDrawings() {
        val spaOff = fc(40)
        val spaLength = lcb(40)
        if (spaLength >= 30) {
            val n = (spaLength - 4) / 30
            for (k in 0 until n) {
                val cp = table.i32(spaOff + 4 * k)
                val fspa = spaOff + 4 * (n + 1) + 26 * k
                floating[cp] = table.i32(fspa) to (table.i32(fspa + 12) - table.i32(fspa + 4))
            }
        }
        val dggOff = fc(50)
        val dggEnd = dggOff + lcb(50)
        if (lcb(50) < 8) return
        val dggLength = table.i32(dggOff + 4)
        walk(table, dggOff + 8, dggOff + 8 + dggLength) { p, type ->
            if (type == OfficeArt.FBSE) {
                val (picture, delay) = OfficeArt.fbse(table, p)
                blipStore += picture ?: OfficeArt.blip(doc, delay)
            }
            type == 0xF001
        }
        var p = dggOff + 8 + dggLength
        while (p + 9 <= dggEnd) {
            val length = table.i32(p + 1 + 4)
            val start = p + 1 + 8
            walk(table, start, start + length) { at, type ->
                if (type == 0xF004) shapePicture(at)
                type == 0xF003 || type == 0xF002
            }
            p = start + length
        }
    }

    private fun shapePicture(container: Int) {
        var spid = -1
        var pib = -1
        walk(table, container + 8, container + 8 + table.i32(container + 4)) { at, type ->
            when (type) {
                0xF00A -> spid = table.i32(at + 8)
                0xF00B -> {
                    val count = table.u16(at) ushr 4
                    for (i in 0 until count) {
                        val opid = table.u16(at + 8 + 6 * i)
                        if (opid and 0x3FFF == 0x0104) pib = table.i32(at + 8 + 6 * i + 2)
                    }
                }
            }
            false
        }
        if (spid >= 0 && pib > 0) shapePictures[spid] = pib
    }

    /** Visits OfficeArt records in [start, end); descends into a container when [visit] returns true. */
    private fun walk(bytes: ByteArray, start: Int, end: Int, depth: Int = 0, visit: (Int, Int) -> Boolean) {
        var p = start
        val limit = min(end, bytes.size)
        while (p + 8 <= limit) {
            val ver = bytes.u16(p) and 0xF
            val type = bytes.u16(p + 2)
            val length = bytes.i32(p + 4)
            if (length < 0 || p + 8L + length > limit) return
            if (visit(p, type) && ver == 0xF && depth < 12) walk(bytes, p + 8, p + 8 + length, depth + 1, visit)
            p += 8 + length
        }
    }

    private fun inlinePicture(location: Int): Pair<Pair<String, ByteArray>, Float>? {
        val d = data ?: return null
        if (location < 0 || location + 0x44 > d.size) return null
        val end = min(location + d.i32(location), d.size)
        val dxaGoal = d.i16(location + 0x1C)
        val mx = d.u16(location + 0x20).takeIf { it > 0 } ?: 1000
        var p = location + d.u16(location + 4)
        if (d.i16(location + 6) == 0x66) p += 1 + d.u8(p)
        var picture: Pair<String, ByteArray>? = null
        walk(d, p, end) { at, type ->
            if (type == OfficeArt.FBSE && picture == null) picture = OfficeArt.fbse(d, at).first
            false
        }
        return picture?.let { it to dxaGoal * mx / 1000f / 15f }
    }

    private fun image(picture: Pair<String, ByteArray>, widthPx: Float, out: HtmlBuilder) {
        val (extension, bytes) = picture
        if (imageBytes + bytes.size > MAX_IMAGE_BYTES) {
            out.raw("<span class=\"ph\">").text(labels.image).raw("</span>")
            return
        }
        imageBytes += bytes.size
        val path = "pictures/${images.size + 1}.$extension"
        images[path] = bytes
        out.raw("<img alt=\"\" src=\"").text(OfficeHtml.resourceUrl(path)).raw("\"")
        if (widthPx in 4f..4000f) out.raw(" style=\"width:${px(widthPx)}\"")
        out.raw(">")
    }

    // endregion

    // region Layout

    private fun body(from: Int, to: Int, out: HtmlBuilder) {
        var tableOpen = false
        var rowOpen = false
        var cellOpen = false
        fun closeTable() {
            if (!tableOpen) return
            if (cellOpen) out.raw("</td>")
            if (rowOpen) out.raw("</tr>")
            out.raw("</table></div>")
            tableOpen = false
            rowOpen = false
            cellOpen = false
        }
        var start = from
        for (i in from until to) {
            val c = text[i]
            if (c != '\r' && c != '\u0007' && c != '\u000C') continue
            val (istd, pap) = paraAt(fcs[i])
            if (pap.table) {
                if (pap.rowEnd) {
                    if (pap.depth <= 1 && rowOpen) {
                        if (cellOpen) out.raw("</td>")
                        out.raw("</tr>")
                        rowOpen = false
                        cellOpen = false
                    }
                    start = i + 1
                    continue
                }
                if (!tableOpen) {
                    out.raw("<div class=\"tw\"><table class=\"b\">")
                    tableOpen = true
                }
                if (!rowOpen) {
                    out.raw("<tr>")
                    rowOpen = true
                }
                if (!cellOpen) {
                    out.raw("<td>")
                    cellOpen = true
                }
                paragraph(start, i, istd, pap, out)
                if (c == '\u0007' && pap.depth <= 1) {
                    out.raw("</td>")
                    cellOpen = false
                }
            } else {
                closeTable()
                paragraph(start, i, istd, pap, out)
                if (c == '\u000C') out.raw("<div class=\"pb\"></div>")
            }
            start = i + 1
        }
        if (start < to) paragraph(start, to, 0, stylePara(0), out)
        closeTable()
    }

    private fun paragraph(start: Int, end: Int, istd: Int, pap: ParaProps, out: HtmlBuilder) {
        if (pap.pageBreak && !pap.table) out.raw("<div class=\"pb\"></div>")
        val sti = styles[istd]?.sti ?: -1
        val heading = when {
            sti in 1..9 -> sti
            sti == STI_TITLE -> 1
            pap.outline in 0..8 -> pap.outline + 1
            else -> null
        }
        val tag = if (heading != null) "h${min(heading, 6)}" else "div"
        val marker = marker(pap)?.takeIf { it.isNotBlank() }
        val css = StringBuilder()
        when (pap.align) {
            1 -> css.append("text-align:center;")
            2 -> css.append("text-align:right;")
            3, 4, 5 -> css.append("text-align:justify;")
        }
        if (marker != null) {
            css.append("padding-left:${num(1.6f + pap.ilvl.coerceIn(0, 8) * 1.4f)}em;")
        } else {
            if (pap.left > 0) css.append("margin-left:min(${pt(pap.left / 20f)},40%);")
            if (pap.first != 0) css.append("text-indent:${pt(pap.first / 20f)};")
        }
        if (pap.before >= 0) css.append("margin-top:${pt(min(pap.before, 1440) / 20f)};")
        if (pap.after >= 0) css.append("margin-bottom:${pt(min(pap.after, 1440) / 20f)};")
        if (heading != null && styles.isEmpty()) {
            css.append("font-size:${HEADING_SIZES[(heading - 1).coerceIn(0, HEADING_SIZES.lastIndex)]}em;font-weight:bold;")
        }

        out.raw("<$tag class=\"p\"")
        if (css.isNotEmpty()) out.raw(" style=\"$css\"")
        out.raw(">")
        val styleProps = styleChar(istd)
        marker?.let { out.raw("<span class=\"mk\"").raw(css(styleProps).let { s -> if (s.isEmpty()) "" else " style=\"$s\"" }).raw(">").text(it).raw("</span>") }
        val before = out.length
        var pageBreak = false
        var openCss: String? = null
        val pending = StringBuilder()
        val fields = ArrayList<Field>()
        fun flush() {
            if (pending.isNotEmpty()) {
                out.text(pending.toString())
                pending.setLength(0)
            }
        }
        fun closeSpan() {
            flush()
            if (openCss != null) {
                out.raw("</span>")
                openCss = null
            }
        }
        fun style(css: String) {
            if (css == (openCss ?: "")) return
            closeSpan()
            if (css.isNotEmpty()) {
                out.raw("<span style=\"$css\">")
                openCss = css
            }
        }
        for (i in start until end) {
            val c = text[i]
            when (c) {
                '\u0013' -> {
                    fields += Field(instruction = true)
                    continue
                }
                '\u0014' -> {
                    val field = fields.lastOrNull() ?: continue
                    field.instruction = false
                    hyperlink(field.code.toString())?.let { href ->
                        closeSpan()
                        out.raw("<a href=\"").text(href).raw("\">")
                        field.link = true
                    }
                    continue
                }
                '\u0015' -> {
                    val field = fields.removeLastOrNull() ?: continue
                    if (field.link) {
                        closeSpan()
                        out.raw("</a>")
                    }
                    continue
                }
            }
            if (fields.any { it.instruction }) {
                fields.last { it.instruction }.code.append(c)
                continue
            }
            val chp = charAt(fcs[i], styleProps)
            if (chp.hidden) continue
            when {
                c == '\u0001' && chp.special -> {
                    val picture = inlinePicture(chp.picture)
                    if (picture != null) {
                        closeSpan()
                        image(picture.first, picture.second, out)
                    }
                }
                c == '\u0008' && chp.special -> {
                    val (spid, width) = floating[i] ?: continue
                    val picture = shapePictures[spid]?.let { blipStore.getOrNull(it - 1) } ?: continue
                    closeSpan()
                    image(picture, width / 15f, out)
                }
                c == '\u0002' && chp.special -> {
                    val note = footnoteRefs[i] ?: continue
                    closeSpan()
                    if (i < mainLength) out.raw("<sup><a href=\"#fn${note + 1}\">${note + 1}</a></sup>")
                }
                c == '\t' -> {
                    closeSpan()
                    out.raw("<span class=\"t\"></span>")
                }
                c == '\u000B' -> {
                    closeSpan()
                    out.raw("<br>")
                }
                c == '\u000C' || c == '\u000E' -> pageBreak = true
                c == '\u001E' -> {
                    style(css(chp))
                    pending.append('‑')
                }
                c.code < 0x20 || c == '\u001F' -> Unit
                else -> {
                    style(css(chp))
                    pending.append(c)
                }
            }
        }
        closeSpan()
        for (field in fields) if (field.link) out.raw("</a>")
        if (out.length == before && marker == null) out.raw("<br>")
        out.raw("</$tag>")
        if (pageBreak) out.raw("<div class=\"pb\"></div>")
    }

    /** The target of a HYPERLINK field, if it is a link the viewer may open. */
    private fun hyperlink(code: String): String? {
        val trimmed = code.trim()
        if (!trimmed.startsWith("HYPERLINK", ignoreCase = true)) return null
        val target = Regex("HYPERLINK\\s+\"([^\"]*)\"", RegexOption.IGNORE_CASE).find(trimmed)?.groupValues?.get(1)
        return safeLink(target)?.takeIf { !it.startsWith("#") }
    }

    // endregion

    private companion object {
        const val MAX_CHARS = 4_000_000
        const val MAX_IMAGE_BYTES = 60L * 1024 * 1024
        const val UNSET = Int.MIN_VALUE
        const val NFC_BULLET = 23
        const val NFC_NONE = 255
        const val STI_TITLE = 62
        const val ISTD_NIL = 0x0FFF

        val HEADING_SIZES = listOf(1.6f, 1.35f, 1.2f, 1.1f, 1f, 1f)

        val CP1252: CharArray = String(ByteArray(256) { it.toByte() }, Charset.forName("windows-1252")).toCharArray()

        val ICO = listOf(
            null, "#000000", "#0000FF", "#00FFFF", "#00FF00", "#FF00FF", "#FF0000", "#FFFF00", "#FFFFFF",
            "#000080", "#008080", "#008000", "#800080", "#800000", "#808000", "#808080", "#C0C0C0",
        )
    }
}
