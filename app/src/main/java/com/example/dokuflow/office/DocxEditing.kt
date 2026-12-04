package com.example.dokuflow.office

import java.io.File
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * Character formatting the Word editor can change, packed into one Int per character:
 * the low bits are bold/italic/underline, the rest is an index into the paragraph's other run
 * properties (font, size, color, ...), which are kept as they were.
 */
object CharFormat {
    const val BOLD = 1
    const val ITALIC = 2
    const val UNDERLINE = 4
    const val FLAGS = BOLD or ITALIC or UNDERLINE

    fun of(base: Int, flags: Int) = (base shl 3) or (flags and FLAGS)
    fun base(style: Int) = style ushr 3
    fun flags(style: Int) = style and FLAGS
    fun has(style: Int, flag: Int) = style and flag != 0
}

/** Why a paragraph is shown but can't be edited here (editing it could lose content). */
enum class ParagraphLock { NONE, CONTENT }

/** One paragraph for the Word editor; [styles] holds a [CharFormat] value per character of [text]. */
class EditableParagraph(
    val text: String,
    val styles: IntArray,
    /** Formatting for text typed into an empty paragraph. */
    val typingStyle: Int,
    val lock: ParagraphLock,
    /** 0 for body text, 1 for a title or first-level heading, 2 and 3 for lower headings. */
    val heading: Int,
    val align: String?,
    val inTable: Boolean,
    val listItem: Boolean,
) {
    val editable get() = lock == ParagraphLock.NONE
}

class EditableDocument(val paragraphs: List<EditableParagraph>, val truncated: Boolean)

/** New content of a paragraph. A "\n" in [text] starts a new paragraph with the same settings. */
class ParagraphEdit(val text: String, val styles: IntArray) {
    init {
        require(text.length == styles.size)
    }

    override fun equals(other: Any?) = other is ParagraphEdit && other.text == text && other.styles.contentEquals(styles)
    override fun hashCode() = text.hashCode() * 31 + styles.contentHashCode()
}

/**
 * Edits the text of a Word (.docx) document. Only paragraphs that hold plain runs of text can be
 * changed; their paragraph settings, fonts, sizes and colors are kept. Every other part of the
 * file (pictures, tables, headers, styles) is copied as it is, and unchanged paragraphs are not
 * touched at all.
 */
object DocxEditor {

    fun read(source: File): EditableDocument = load(source).let { (_, text) -> text.read() }

    /** Writes a copy of [source] with [edits] (keyed by paragraph index, as in [read]) to [out]. */
    fun save(source: File, edits: Map<Int, ParagraphEdit>, out: OutputStream) {
        val (documentPart, text) = load(source)
        val patched = text.patch(edits).toByteArray(Charsets.UTF_8)
        ZipFile(source).use { zip ->
            val zipOut = ZipOutputStream(out)
            for (entry in zip.entries()) {
                zipOut.putNextEntry(ZipEntry(entry.name).apply { if (entry.time >= 0) time = entry.time })
                if (entry.name == documentPart) {
                    zipOut.write(patched)
                } else {
                    zip.getInputStream(entry).use { it.copyTo(zipOut) }
                }
                zipOut.closeEntry()
            }
            zipOut.finish()
        }
    }

    private fun load(source: File): Pair<String, DocxText> = OfficePackage(source).use { pkg ->
        val document = pkg.relationshipOfType("", "officeDocument")?.target ?: "word/document.xml"
        val styles = pkg.relationshipOfType(document, "styles")?.target
        fun text(path: String) = pkg.open(path, MAX_PART_BYTES)?.use { String(it.readBytes(), Charsets.UTF_8) }
        val xml = text(document) ?: throw OfficeException(OfficeException.Reason.DAMAGED)
        document to DocxText(xml, styles?.let(::text))
    }

    /** The document is rewritten in memory as text; larger ones are refused rather than risk running out. */
    private const val MAX_PART_BYTES = 40L * 1024 * 1024
}

/** A start, end or empty-element tag found in XML text, with its position. */
internal class XmlTag(val start: Int, val end: Int, val name: String, val kind: Kind, val attrs: String) {
    enum class Kind { OPEN, CLOSE, EMPTY }
}

internal object XmlTags {
    /** All tags of [xml] in order. Comments, processing instructions and CDATA are skipped. */
    fun scan(xml: String): List<XmlTag> {
        val out = ArrayList<XmlTag>()
        var i = xml.indexOf('<')
        while (i >= 0 && i < xml.length) {
            when {
                xml.startsWith("<!--", i) -> i = skipPast(xml, "-->", i)
                xml.startsWith("<![CDATA[", i) -> i = skipPast(xml, "]]>", i)
                xml.startsWith("<?", i) -> i = skipPast(xml, "?>", i)
                xml.startsWith("<!", i) -> i = skipPast(xml, ">", i)
                else -> {
                    val closing = xml.startsWith("</", i)
                    var j = i + if (closing) 2 else 1
                    val nameStart = j
                    while (j < xml.length && !xml[j].isWhitespace() && xml[j] != '>' && xml[j] != '/') j++
                    val name = xml.substring(nameStart, j)
                    var quote = 0.toChar()
                    while (j < xml.length) {
                        val c = xml[j]
                        if (quote != 0.toChar()) {
                            if (c == quote) quote = 0.toChar()
                        } else if (c == '"' || c == '\'') {
                            quote = c
                        } else if (c == '>') {
                            break
                        }
                        j++
                    }
                    if (j >= xml.length) throw OfficeException(OfficeException.Reason.DAMAGED)
                    val empty = !closing && xml[j - 1] == '/'
                    val attrs = xml.substring(nameStart + name.length, if (empty) j - 1 else j)
                    val kind = when {
                        closing -> XmlTag.Kind.CLOSE
                        empty -> XmlTag.Kind.EMPTY
                        else -> XmlTag.Kind.OPEN
                    }
                    out += XmlTag(i, j + 1, name, kind, attrs)
                    i = j + 1
                }
            }
            if (i < 0) break
            i = xml.indexOf('<', i)
        }
        return out
    }

    private fun skipPast(xml: String, end: String, from: Int): Int {
        val at = xml.indexOf(end, from)
        if (at < 0) throw OfficeException(OfficeException.Reason.DAMAGED)
        return at + end.length
    }

    /** Index of the tag closing the element opened at [open] (or [open] itself for an empty element). */
    fun matching(tags: List<XmlTag>, open: Int): Int {
        if (tags[open].kind == XmlTag.Kind.EMPTY) return open
        val name = tags[open].name
        var depth = 0
        for (k in open until tags.size) {
            val t = tags[k]
            if (t.name != name) continue
            when (t.kind) {
                XmlTag.Kind.OPEN -> depth++
                XmlTag.Kind.CLOSE -> if (--depth == 0) return k
                XmlTag.Kind.EMPTY -> Unit
            }
        }
        throw OfficeException(OfficeException.Reason.DAMAGED)
    }

    fun attr(attrs: String, name: String): String? =
        Regex("(?:^|\\s)" + Regex.escape(name) + "\\s*=\\s*(\"([^\"]*)\"|'([^']*)')").find(attrs)?.let { m ->
            unescape(m.groups[2]?.value ?: m.groups[3]?.value ?: "")
        }

    fun unescape(text: String): String {
        if ('&' !in text) return text
        return Regex("&(#x[0-9a-fA-F]+|#[0-9]+|amp|lt|gt|quot|apos);").replace(text) { m ->
            val v = m.groupValues[1]
            when {
                v == "amp" -> "&"
                v == "lt" -> "<"
                v == "gt" -> ">"
                v == "quot" -> "\""
                v == "apos" -> "'"
                v.startsWith("#x") -> v.substring(2).toIntOrNull(16)?.let { String(Character.toChars(it)) } ?: ""
                else -> v.substring(1).toIntOrNull()?.takeIf { Character.isValidCodePoint(it) }?.let { String(Character.toChars(it)) } ?: ""
            }
        }
    }
}

/**
 * The paragraphs of one document.xml: reading them for the editor and writing changed ones
 * back. Works on the XML text directly so everything it does not change stays byte for byte.
 */
internal class DocxText(private val xml: String, stylesXml: String?) {

    private val w: String = prefixOf(xml)
    private val tags = XmlTags.scan(xml)
    private val styles = DocxStyles(stylesXml)

    /** Run properties without bold/italic/underline, and what the styles make those three. */
    private class Base(val elements: List<String>, val inherited: Int)

    private class Paragraph(
        val open: XmlTag,
        val end: Int,
        val pPr: String?,
        val bookmarkStarts: List<String>,
        val bookmarkEnds: List<String>,
        val text: String,
        val styles: IntArray,
        val bases: List<Base>,
        val typingStyle: Int,
        val lock: ParagraphLock,
        val heading: Int,
        val align: String?,
        val inTable: Boolean,
        val listItem: Boolean,
    )

    private val paragraphs: List<Paragraph> by lazy { findParagraphs() }

    fun read(): EditableDocument {
        val list = paragraphs
        val shown = list.take(MAX_PARAGRAPHS).map {
            EditableParagraph(it.text, it.styles, it.typingStyle, it.lock, it.heading, it.align, it.inTable, it.listItem)
        }
        return EditableDocument(shown, list.size > MAX_PARAGRAPHS)
    }

    fun patch(edits: Map<Int, ParagraphEdit>): String {
        val list = paragraphs
        val out = StringBuilder(xml.length + 256)
        var pos = 0
        for ((index, edit) in edits.toSortedMap()) {
            val p = list.getOrNull(index) ?: continue
            if (p.lock != ParagraphLock.NONE) continue
            if (edit.text == p.text && edit.styles.contentEquals(p.styles)) continue
            out.append(xml, pos, p.open.start)
            writeParagraph(out, p, edit)
            pos = p.end
        }
        out.append(xml, pos, xml.length)
        return out.toString()
    }

    // ---- Reading ----

    private fun findParagraphs(): List<Paragraph> {
        val body = tags.indexOfFirst { it.name == "${w}body" && it.kind == XmlTag.Kind.OPEN }
        if (body < 0) return emptyList()
        val bodyEnd = XmlTags.matching(tags, body)
        val out = ArrayList<Paragraph>()
        // Element names from the body down to the current tag.
        val stack = ArrayList<String>()
        var k = body + 1
        while (k < bodyEnd) {
            val t = tags[k]
            when (t.kind) {
                XmlTag.Kind.CLOSE -> {
                    if (stack.isNotEmpty()) stack.removeAt(stack.lastIndex)
                    k++
                }
                XmlTag.Kind.OPEN, XmlTag.Kind.EMPTY -> {
                    if (t.name == "${w}p") {
                        val close = XmlTags.matching(tags, k)
                        if (stack.all { it in containers }) out += paragraph(k, close, inTable = "${w}tc" in stack)
                        k = close + 1
                    } else if (t.kind == XmlTag.Kind.OPEN && t.name in containers) {
                        stack += t.name
                        k++
                    } else {
                        // Anything else (section settings, unknown blocks): skip it whole.
                        k = XmlTags.matching(tags, k) + 1
                    }
                }
            }
        }
        return out
    }

    private val containers = setOf("${w}tbl", "${w}tr", "${w}tc", "${w}sdt", "${w}sdtContent", "${w}customXml")

    private fun paragraph(open: Int, close: Int, inTable: Boolean): Paragraph {
        var lock = ParagraphLock.NONE
        var pPr: String? = null
        var pStyle: String? = null
        var align: String? = null
        // Numbering set on the paragraph itself (numId 0 switches off the style's numbering).
        var listItem: Boolean? = null
        var markRun: List<String> = emptyList()
        val bookmarkStarts = ArrayList<String>()
        val bookmarkEnds = ArrayList<String>()
        val text = StringBuilder()
        val styleList = ArrayList<Int>()
        val bases = ArrayList<Base>()
        val baseIndex = HashMap<String, Int>()

        fun baseOf(elements: List<String>, runStyle: String?): Int {
            val key = elements.joinToString("")
            return baseIndex.getOrPut(key) {
                bases += Base(elements, styles.inherited(pStyle, runStyle))
                bases.lastIndex
            }
        }

        var k = open + 1
        while (k < close) {
            val t = tags[k]
            val end = XmlTags.matching(tags, k)
            when (t.name) {
                "${w}pPr" -> {
                    pPr = xml.substring(t.start, tags[end].end)
                    for (c in k + 1 until end) {
                        val child = tags[c]
                        when (child.name) {
                            "${w}pStyle" -> pStyle = XmlTags.attr(child.attrs, "${w}val")
                            "${w}jc" -> align = XmlTags.attr(child.attrs, "${w}val")
                            "${w}numId" -> listItem = XmlTags.attr(child.attrs, "${w}val") != "0"
                            // A tracked change of the paragraph settings.
                            "${w}pPrChange" -> lock = ParagraphLock.CONTENT
                            "${w}rPr" -> if (child.kind == XmlTag.Kind.OPEN) {
                                markRun = childElements(c, XmlTags.matching(tags, c))
                                    .filter { localName(it.first) !in markOnly }
                                    .map { it.second }
                            }
                        }
                    }
                }
                "${w}r" -> {
                    var runProps: List<Pair<String, String>> = emptyList()
                    var c = k + 1
                    var runText = StringBuilder()
                    while (c < end) {
                        val child = tags[c]
                        val childEnd = XmlTags.matching(tags, c)
                        when (child.name) {
                            "${w}rPr" -> runProps = childElements(c, childEnd)
                            "${w}t" -> if (child.kind == XmlTag.Kind.OPEN) runText.append(XmlTags.unescape(xml.substring(child.end, tags[childEnd].start)))
                            "${w}tab" -> runText.append('\t')
                            "${w}noBreakHyphen" -> runText.append('\u2011')
                            "${w}softHyphen" -> runText.append('\u00AD')
                            "${w}lastRenderedPageBreak" -> Unit
                            else -> lock = ParagraphLock.CONTENT
                        }
                        c = childEnd + 1
                    }
                    if (runProps.any { localName(it.first) in lockingRunProps }) lock = ParagraphLock.CONTENT
                    val runStyle = runProps.firstOrNull { it.first == "${w}rStyle" }?.second?.let { tagAttr(it, "${w}val") }
                    val base = baseOf(runProps.filter { localName(it.first) !in toggles }.map { it.second }, runStyle)
                    var flags = bases[base].inherited
                    for ((name, element) in runProps) {
                        val flag = when (name) {
                            "${w}b" -> CharFormat.BOLD
                            "${w}i" -> CharFormat.ITALIC
                            "${w}u" -> CharFormat.UNDERLINE
                            else -> 0
                        }
                        if (flag == 0) continue
                        val on = if (flag == CharFormat.UNDERLINE) tagAttr(element, "${w}val") != "none" else isOn(tagAttr(element, "${w}val"))
                        flags = if (on) flags or flag else flags and flag.inv()
                    }
                    val style = CharFormat.of(base, flags)
                    repeat(runText.length) { styleList += style }
                    text.append(runText)
                    runText = StringBuilder()
                }
                "${w}bookmarkStart" -> bookmarkStarts += xml.substring(t.start, tags[end].end)
                "${w}bookmarkEnd" -> bookmarkEnds += xml.substring(t.start, tags[end].end)
                "${w}proofErr" -> Unit
                else -> lock = ParagraphLock.CONTENT
            }
            k = end + 1
        }

        val markBase = baseOf(markRun.filter { localName(nameOf(it)) !in toggles }, null)
        val typingStyle = styleList.firstOrNull() ?: CharFormat.of(markBase, bases[markBase].inherited)
        val shownText = if (lock == ParagraphLock.NONE) text.toString() else visibleText(open, close)
        return Paragraph(
            open = tags[open],
            end = tags[close].end,
            pPr = pPr,
            bookmarkStarts = bookmarkStarts,
            bookmarkEnds = bookmarkEnds,
            text = shownText,
            styles = if (lock == ParagraphLock.NONE) styleList.toIntArray() else IntArray(shownText.length) { typingStyle },
            bases = bases,
            typingStyle = typingStyle,
            lock = lock,
            heading = styles.heading(pStyle),
            align = align,
            inTable = inTable,
            listItem = listItem ?: styles.isList(pStyle),
        )
    }

    /** The paragraph's text for display only (links, fields and other content included). */
    private fun visibleText(open: Int, close: Int): String = buildString {
        var k = open + 1
        while (k < close) {
            val t = tags[k]
            when {
                t.name == "${w}t" && t.kind == XmlTag.Kind.OPEN -> {
                    val end = XmlTags.matching(tags, k)
                    append(XmlTags.unescape(xml.substring(t.end, tags[end].start)))
                    k = end
                }
                // Deleted text and field codes are not part of what the reader sees.
                (t.name == "${w}del" || t.name == "${w}instrText") && t.kind == XmlTag.Kind.OPEN -> k = XmlTags.matching(tags, k)
                t.name == "${w}tab" -> append('\t')
                t.name == "${w}br" || t.name == "${w}cr" -> append(' ')
            }
            k++
        }
    }

    /** (name, raw XML) of each child element of the element at [open]..[close]. */
    private fun childElements(open: Int, close: Int): List<Pair<String, String>> {
        val out = ArrayList<Pair<String, String>>()
        var c = open + 1
        while (c < close) {
            val end = XmlTags.matching(tags, c)
            out += tags[c].name to xml.substring(tags[c].start, tags[end].end)
            c = end + 1
        }
        return out
    }

    private fun localName(name: String) = if (name.startsWith(w)) name.substring(w.length) else "\u0000$name"

    private fun nameOf(element: String): String =
        element.substring(1).takeWhile { !it.isWhitespace() && it != '/' && it != '>' }

    private fun tagAttr(element: String, name: String): String? {
        val headEnd = element.indexOf('>')
        return XmlTags.attr(element.substring(0, headEnd.coerceAtLeast(0)), name)
    }

    // ---- Writing ----

    private fun writeParagraph(out: StringBuilder, p: Paragraph, edit: ParagraphEdit) {
        val parts = edit.text.split('\n')
        var offset = 0
        parts.forEachIndexed { i, part ->
            val first = i == 0
            val last = i == parts.lastIndex
            val attrs = if (first) p.open.attrs else p.open.attrs.replace(paraIds, "")
            out.append('<').append(w).append('p').append(attrs).append('>')
            p.pPr?.let { out.append(if (last) it else it.replace(sectionSettings(), "")) }
            if (first) p.bookmarkStarts.forEach(out::append)
            writeRuns(out, p, part, edit.styles, offset)
            if (last) p.bookmarkEnds.forEach(out::append)
            out.append("</").append(w).append("p>")
            offset += part.length + 1
        }
    }

    private fun writeRuns(out: StringBuilder, p: Paragraph, text: String, styles: IntArray, offset: Int) {
        var i = 0
        while (i < text.length) {
            val style = styles[offset + i]
            var j = i + 1
            while (j < text.length && styles[offset + j] == style) j++
            val base = p.bases.getOrNull(CharFormat.base(style)) ?: p.bases.getOrNull(CharFormat.base(p.typingStyle))
            out.append('<').append(w).append("r>")
            val props = runProperties(base, CharFormat.flags(style))
            if (props.isNotEmpty()) {
                out.append('<').append(w).append("rPr>")
                props.forEach(out::append)
                out.append("</").append(w).append("rPr>")
            }
            writeText(out, text.substring(i, j))
            out.append("</").append(w).append("r>")
            i = j
        }
    }

    /** The base properties plus explicit bold/italic/underline where they differ from the styles. */
    private fun runProperties(base: Base?, flags: Int): List<String> {
        val inherited = base?.inherited ?: 0
        val elements = ArrayList(base?.elements.orEmpty())
        fun set(flag: Int, on: String, off: String) {
            val want = flags and flag != 0
            if (want != (inherited and flag != 0)) elements += if (want) on else off
        }
        set(CharFormat.BOLD, "<${w}b/>", "<${w}b ${w}val=\"0\"/>")
        set(CharFormat.ITALIC, "<${w}i/>", "<${w}i ${w}val=\"0\"/>")
        set(CharFormat.UNDERLINE, "<${w}u ${w}val=\"single\"/>", "<${w}u ${w}val=\"none\"/>")
        // Word expects run properties in schema order.
        return elements.sortedBy { order[localName(nameOf(it))] ?: order.size }
    }

    private fun writeText(out: StringBuilder, text: String) {
        val chunk = StringBuilder()
        fun flush() {
            if (chunk.isEmpty()) return
            out.append('<').append(w).append("t xml:space=\"preserve\">").append(chunk).append("</").append(w).append("t>")
            chunk.setLength(0)
        }
        for (c in text) {
            when {
                c == '\t' -> {
                    flush()
                    out.append('<').append(w).append("tab/>")
                }
                c == '&' -> chunk.append("&amp;")
                c == '<' -> chunk.append("&lt;")
                c == '>' -> chunk.append("&gt;")
                // Characters XML 1.0 cannot hold.
                c < ' ' || c == '\uFFFE' || c == '\uFFFF' -> Unit
                else -> chunk.append(c)
            }
        }
        flush()
    }

    private val paraIds = Regex("\\s+[\\w.-]+:(paraId|textId)\\s*=\\s*(\"[^\"]*\"|'[^']*')")

    private fun sectionSettings() = Regex(
        "<${Regex.escape(w)}sectPr(\\s[^>]*)?/>|<${Regex.escape(w)}sectPr(\\s[^>]*)?>.*?</${Regex.escape(w)}sectPr>",
        RegexOption.DOT_MATCHES_ALL,
    )

    companion object {
        const val MAX_PARAGRAPHS = 5000

        private val toggles = setOf("b", "i", "u")

        /** Hidden text and tracked formatting changes would be lost or shown wrongly. */
        private val lockingRunProps = setOf("vanish", "specVanish", "rPrChange", "webHidden")

        /** Paragraph mark settings that make no sense on text runs. */
        private val markOnly = setOf("ins", "del", "moveFrom", "moveTo", "rPrChange")

        private val order = listOf(
            "rStyle", "rFonts", "b", "bCs", "i", "iCs", "caps", "smallCaps", "strike", "dstrike", "outline",
            "shadow", "emboss", "imprint", "noProof", "snapToGrid", "vanish", "webHidden", "color", "spacing",
            "w", "kern", "position", "sz", "szCs", "highlight", "u", "effect", "bdr", "shd", "fitText",
            "vertAlign", "rtl", "cs", "em", "lang", "eastAsianLayout", "specVanish", "oMath",
        ).withIndex().associate { (i, name) -> name to i }

        private val mainNamespaces = listOf(
            "http://schemas.openxmlformats.org/wordprocessingml/2006/main",
            "http://purl.oclc.org/ooxml/wordprocessingml/main",
        )

        /** "w:" or whatever prefix the file binds to the WordprocessingML namespace ("" if default). */
        fun prefixOf(xml: String): String {
            for (ns in mainNamespaces) {
                val m = Regex("xmlns(?::([\\w.-]+))?\\s*=\\s*[\"']" + Regex.escape(ns) + "[\"']").find(xml) ?: continue
                return m.groups[1]?.value?.let { "$it:" } ?: ""
            }
            return "w:"
        }

        fun isOn(value: String?) = value == null || value == "1" || value == "true" || value == "on"
    }
}

/** What paragraph and character styles say about bold, italic and underline, and headings. */
internal class DocxStyles(xml: String?) {
    private class Style(val type: String?, val name: String?, val basedOn: String?, val flags: Map<Int, Boolean>, val outline: Int?, val numbered: Boolean)

    private val styles = HashMap<String, Style>()
    private var defaultParagraph: String? = null
    private var defaults: Map<Int, Boolean> = emptyMap()

    init {
        if (xml != null) parse(xml)
    }

    private fun parse(xml: String) {
        val w = DocxText.prefixOf(xml)
        val tags = XmlTags.scan(xml)
        var k = 0
        while (k < tags.size) {
            val t = tags[k]
            if (t.kind == XmlTag.Kind.CLOSE) {
                k++
                continue
            }
            when (t.name) {
                "${w}rPrDefault" -> {
                    val end = XmlTags.matching(tags, k)
                    defaults = flags(tags.subList(k, end), w)
                    k = end
                }
                "${w}style" -> {
                    val end = XmlTags.matching(tags, k)
                    val id = XmlTags.attr(t.attrs, "${w}styleId")
                    val type = XmlTags.attr(t.attrs, "${w}type")
                    val inner = tags.subList(k, end)
                    val name = inner.firstOrNull { it.name == "${w}name" }?.let { XmlTags.attr(it.attrs, "${w}val") }
                    val basedOn = inner.firstOrNull { it.name == "${w}basedOn" }?.let { XmlTags.attr(it.attrs, "${w}val") }
                    val outline = inner.firstOrNull { it.name == "${w}outlineLvl" }?.let { XmlTags.attr(it.attrs, "${w}val")?.toIntOrNull() }
                    val numbered = inner.any { it.name == "${w}numId" && XmlTags.attr(it.attrs, "${w}val") != "0" }
                    if (id != null) {
                        styles[id] = Style(type, name, basedOn, flags(inner, w), outline, numbered)
                        val isDefault = XmlTags.attr(t.attrs, "${w}default")?.let(DocxText::isOn) == true
                        if (type == "paragraph" && isDefault) defaultParagraph = id
                    }
                    k = end
                }
            }
            k++
        }
    }

    /** Bold/italic/underline set in the run properties among [tags]. */
    private fun flags(tags: List<XmlTag>, w: String): Map<Int, Boolean> {
        val out = HashMap<Int, Boolean>()
        var inRun = false
        for (t in tags) {
            if (t.name == "${w}rPr") {
                inRun = t.kind == XmlTag.Kind.OPEN
                continue
            }
            if (!inRun || t.kind == XmlTag.Kind.CLOSE) continue
            when (t.name) {
                "${w}b" -> out[CharFormat.BOLD] = DocxText.isOn(XmlTags.attr(t.attrs, "${w}val"))
                "${w}i" -> out[CharFormat.ITALIC] = DocxText.isOn(XmlTags.attr(t.attrs, "${w}val"))
                "${w}u" -> out[CharFormat.UNDERLINE] = XmlTags.attr(t.attrs, "${w}val") != "none"
            }
        }
        return out
    }

    private fun resolve(id: String?, flag: Int): Boolean? {
        var current = id
        var guard = 0
        while (current != null && guard++ < 20) {
            val style = styles[current] ?: return null
            style.flags[flag]?.let { return it }
            current = style.basedOn
        }
        return null
    }

    /** Flags the styles give a run with character style [runStyle] in a paragraph of [paragraphStyle]. */
    fun inherited(paragraphStyle: String?, runStyle: String?): Int {
        var flags = 0
        for (flag in listOf(CharFormat.BOLD, CharFormat.ITALIC, CharFormat.UNDERLINE)) {
            val fromParagraph = resolve(paragraphStyle ?: defaultParagraph, flag) ?: defaults[flag] ?: false
            val fromRun = runStyle?.let { resolve(it, flag) }
            val on = when {
                fromRun == null -> fromParagraph
                // Bold and italic are toggles: a bold character style in a bold paragraph is not bold.
                flag != CharFormat.UNDERLINE -> fromParagraph xor fromRun
                else -> fromRun
            }
            if (on) flags = flags or flag
        }
        return flags
    }

    fun heading(paragraphStyle: String?): Int {
        val id = paragraphStyle ?: return 0
        val style = styles[id]
        val name = (style?.name ?: id).lowercase()
        if (name == "title") return 1
        if (name == "subtitle") return 3
        Regex("heading\\s*(\\d)").find(name)?.let { return it.groupValues[1].toInt().coerceIn(1, 3) }
        var current: String? = id
        var guard = 0
        while (current != null && guard++ < 20) {
            val s = styles[current] ?: break
            s.outline?.let { return (it + 1).coerceIn(1, 3) }
            current = s.basedOn
        }
        return 0
    }

    fun isList(paragraphStyle: String?): Boolean = paragraphStyle?.let { styles[it]?.numbered } ?: false
}
