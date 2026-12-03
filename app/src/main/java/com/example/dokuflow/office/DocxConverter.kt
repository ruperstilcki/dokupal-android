package com.example.dokuflow.office

import kotlin.math.min

/** Body HTML of a reflowing document and whether it had to be cut short. */
internal class ConvertedDocument(val body: String, val truncated: Boolean)

/**
 * Word (.docx) to reflowing HTML. Covers what matters for reading on a phone: headings, text
 * formatting, lists, tables (with merged cells), images, text boxes, links and footnotes.
 * Page layout (margins, columns, headers/footers, floating positions) is intentionally dropped.
 */
internal class DocxConverter(private val pkg: OfficePackage, private val labels: OfficeLabels) {

    private data class RunProps(
        val bold: Boolean? = null,
        val italic: Boolean? = null,
        val underline: Boolean? = null,
        val strike: Boolean? = null,
        val color: String? = null,
        val background: String? = null,
        val halfPoints: Int? = null,
        val vertAlign: String? = null,
        val hidden: Boolean? = null,
        val font: String? = null,
        val caps: Boolean? = null,
        val smallCaps: Boolean? = null,
    ) {
        /** These values, falling back to [base] where unset. */
        fun over(base: RunProps) = RunProps(
            bold ?: base.bold, italic ?: base.italic, underline ?: base.underline, strike ?: base.strike,
            color ?: base.color, background ?: base.background, halfPoints ?: base.halfPoints,
            vertAlign ?: base.vertAlign, hidden ?: base.hidden, font ?: base.font, caps ?: base.caps,
            smallCaps ?: base.smallCaps,
        )
    }

    private data class ParaProps(
        val align: String? = null,
        val numId: String? = null,
        val level: Int? = null,
        val outlineLevel: Int? = null,
        val indentLeft: Int? = null,
        val indentFirst: Int? = null,
        val shading: String? = null,
        val pageBreakBefore: Boolean? = null,
    ) {
        fun over(base: ParaProps) = ParaProps(
            align ?: base.align, numId ?: base.numId, level ?: base.level, outlineLevel ?: base.outlineLevel,
            indentLeft ?: base.indentLeft, indentFirst ?: base.indentFirst, shading ?: base.shading,
            pageBreakBefore ?: base.pageBreakBefore,
        )
    }

    private class Style(
        val name: String?,
        val basedOn: String?,
        val run: RunProps,
        val para: ParaProps,
        val tableBorders: Boolean?,
    )

    private class Level(val format: String, val text: String, val start: Int, val font: String?)

    private class ListDefinition(val levels: Map<Int, Level>, val startOverrides: Map<Int, Int>)

    private val styles = HashMap<String, Style>()
    private var defaultParagraphStyle: String? = null
    private var defaultRun = RunProps()
    private var baseHalfPoints = 22
    private val lists = HashMap<String, ListDefinition>()
    private val counters = HashMap<String, IntArray>()
    private var part = ""
    private var pendingPageBreak = false
    private val noteRefs = ArrayList<Pair<String, String>>()

    fun convert(): ConvertedDocument {
        val main = pkg.relationshipOfType("", "officeDocument")?.target ?: "word/document.xml"
        part = main
        pkg.relationshipOfType(main, "styles")?.let { loadStyles(it.target) }
        pkg.relationshipOfType(main, "numbering")?.let { loadNumbering(it.target) }

        val out = HtmlBuilder()
        var truncated = false
        out.raw("<div class=\"page w\">")
        val start = out.length
        try {
            pkg.stream(main) { parser ->
                var bodyDepth = -1
                parser.forEachStartTag { name ->
                    if (name == "w:body" && bodyDepth < 0) {
                        bodyDepth = parser.depth
                    } else if (bodyDepth > 0 && parser.depth == bodyDepth + 1) {
                        block(parser.readElement(), out, 0)
                    }
                }
            } ?: throw OfficeException(OfficeException.Reason.DAMAGED)
            if (out.length == start) out.raw("<div class=\"p\">").text(labels.emptyDocument).raw("</div>")
            notes(main, out)
        } catch (_: HtmlLimitReached) {
            truncated = true
        }
        out.end("</div>")
        return ConvertedDocument(out.toString(), truncated)
    }

    // region Styles and numbering

    private fun loadStyles(path: String) {
        val root = pkg.element(path) ?: return
        root.path("w:docDefaults", "w:rPrDefault", "w:rPr")?.let { defaultRun = runProps(it) }
        defaultRun.halfPoints?.let { baseHalfPoints = it.coerceIn(8, 96) }
        for (s in root.children("w:style")) {
            val id = s.attr("w:styleId") ?: continue
            val type = s.attr("w:type")
            if (type == "paragraph" && s.attr("w:default") in setOf("1", "true", "on")) defaultParagraphStyle = id
            val borders = if (type == "table") visibleBorders(s.path("w:tblPr", "w:tblBorders")) else null
            styles[id] = Style(
                name = s.child("w:name")?.attr("w:val"),
                basedOn = s.child("w:basedOn")?.attr("w:val"),
                run = runProps(s.child("w:rPr")),
                para = paraProps(s.child("w:pPr")),
                tableBorders = borders,
            )
        }
    }

    private fun loadNumbering(path: String) {
        val root = pkg.element(path) ?: return
        val abstracts = HashMap<String, Map<Int, Level>>()
        for (a in root.children("w:abstractNum")) {
            val id = a.attr("w:abstractNumId") ?: continue
            abstracts[id] = levels(a.children("w:lvl"))
        }
        for (num in root.children("w:num")) {
            val numId = num.attr("w:numId") ?: continue
            val abstractId = num.child("w:abstractNumId")?.attr("w:val")
            val levels = HashMap(abstracts[abstractId].orEmpty())
            val overrides = HashMap<Int, Int>()
            for (o in num.children("w:lvlOverride")) {
                val ilvl = o.attr("w:ilvl")?.toIntOrNull() ?: continue
                o.child("w:startOverride")?.attr("w:val")?.toIntOrNull()?.let { overrides[ilvl] = it }
                o.child("w:lvl")?.let { levels.putAll(levels(listOf(it))) }
            }
            lists[numId] = ListDefinition(levels, overrides)
        }
    }

    private fun levels(elements: List<XmlElement>): Map<Int, Level> = elements.mapNotNull { lvl ->
        val ilvl = lvl.attr("w:ilvl")?.toIntOrNull() ?: return@mapNotNull null
        ilvl to Level(
            format = lvl.child("w:numFmt")?.attr("w:val") ?: "decimal",
            text = lvl.child("w:lvlText")?.attr("w:val").orEmpty(),
            start = lvl.child("w:start")?.attr("w:val")?.toIntOrNull() ?: 1,
            font = lvl.path("w:rPr", "w:rFonts")?.attr("w:ascii"),
        )
    }.toMap()

    private fun chain(id: String?): List<Style> {
        val result = ArrayList<Style>()
        var current = id
        while (current != null && result.size < 20) {
            val style = styles[current] ?: break
            result += style
            current = style.basedOn
        }
        return result
    }

    private fun styleRun(id: String?): RunProps = chain(id).fold(RunProps()) { acc, s -> acc.over(s.run) }

    private fun stylePara(id: String?): ParaProps = chain(id).fold(ParaProps()) { acc, s -> acc.over(s.para) }

    private fun headingFromName(id: String?): Int? {
        for (style in chain(id)) {
            val name = style.name?.lowercase() ?: continue
            if (name == "title") return 1
            name.removePrefix("heading").trim().toIntOrNull()?.let { if (name.startsWith("heading")) return it }
        }
        return null
    }

    private fun runProps(rPr: XmlElement?): RunProps {
        if (rPr == null) return RunProps()
        val underline = rPr.child("w:u")?.attr("w:val")?.let { it != "none" } ?: rPr.child("w:u")?.let { true }
        val highlight = rPr.child("w:highlight")?.attr("w:val")?.let { ColorResolver.HIGHLIGHT_COLORS[it] }
        val shading = hexColor(rPr.child("w:shd")?.attr("w:fill"))
        return RunProps(
            bold = rPr.child("w:b").isOn(),
            italic = rPr.child("w:i").isOn(),
            underline = underline,
            strike = rPr.child("w:strike").isOn() ?: rPr.child("w:dstrike").isOn(),
            color = hexColor(rPr.child("w:color")?.attr("w:val")),
            background = highlight ?: shading,
            halfPoints = rPr.child("w:sz")?.attr("w:val")?.toIntOrNull(),
            vertAlign = rPr.child("w:vertAlign")?.attr("w:val"),
            hidden = rPr.child("w:vanish").isOn(),
            font = rPr.child("w:rFonts")?.let { it.attr("w:ascii") ?: it.attr("w:hAnsi") },
            caps = rPr.child("w:caps").isOn(),
            smallCaps = rPr.child("w:smallCaps").isOn(),
        )
    }

    private fun paraProps(pPr: XmlElement?): ParaProps {
        if (pPr == null) return ParaProps()
        val numPr = pPr.child("w:numPr")
        val ind = pPr.child("w:ind")
        val first = ind?.attr("w:firstLine")?.toIntOrNull() ?: ind?.attr("w:hanging")?.toIntOrNull()?.let { -it }
        return ParaProps(
            align = pPr.child("w:jc")?.attr("w:val"),
            numId = numPr?.child("w:numId")?.attr("w:val"),
            level = numPr?.child("w:ilvl")?.attr("w:val")?.toIntOrNull(),
            outlineLevel = pPr.child("w:outlineLvl")?.attr("w:val")?.toIntOrNull(),
            indentLeft = (ind?.attr("w:left") ?: ind?.attr("w:start"))?.toIntOrNull(),
            indentFirst = first,
            shading = hexColor(pPr.child("w:shd")?.attr("w:fill")),
            pageBreakBefore = pPr.child("w:pageBreakBefore").isOn(),
        )
    }

    private fun nextMarker(numId: String, ilvl: Int): String? {
        val definition = lists[numId] ?: return null
        val lvl = ilvl.coerceIn(0, 8)
        val level = definition.levels[lvl] ?: return null
        val values = counters.getOrPut(numId) { IntArray(9) { UNSET } }
        values[lvl] = if (values[lvl] == UNSET) definition.startOverrides[lvl] ?: level.start else values[lvl] + 1
        for (deeper in lvl + 1..8) values[deeper] = UNSET
        return when (level.format) {
            "bullet" -> ListNumbers.bullet(level.text, level.font)
            "none" -> level.text.takeIf { '%' !in it }.orEmpty()
            else -> PLACEHOLDER.replace(level.text) { m ->
                val i = m.groupValues[1].toInt() - 1
                val l = definition.levels[i]
                val v = values[i].takeIf { it != UNSET } ?: definition.startOverrides[i] ?: l?.start ?: 1
                ListNumbers.format(v, l?.format ?: "decimal")
            }
        }
    }

    // endregion

    // region Blocks

    private fun block(el: XmlElement, out: HtmlBuilder, depth: Int) {
        if (depth > MAX_DEPTH) return
        when (el.name) {
            "w:p" -> paragraph(el, out, depth, null)
            "w:tbl" -> table(el, out, depth)
            "w:sdt" -> el.child("w:sdtContent")?.elements?.forEach { block(it, out, depth + 1) }
            "w:customXml", "w:ins", "w:moveTo", ALTERNATE_CONTENT -> el.elements.forEach { block(it, out, depth + 1) }
            "w:bookmarkStart" -> anchor(el, out)
        }
    }

    private fun paragraph(p: XmlElement, out: HtmlBuilder, depth: Int, prefix: String?) {
        val pPr = p.child("w:pPr")
        val styleId = pPr?.child("w:pStyle")?.attr("w:val") ?: defaultParagraphStyle
        val para = paraProps(pPr).over(stylePara(styleId))
        val runBase = styleRun(styleId).over(defaultRun)
        if (para.pageBreakBefore == true) out.raw("<div class=\"pb\"></div>")

        val heading = para.outlineLevel?.takeIf { it in 0..8 }?.plus(1) ?: headingFromName(styleId)
        val tag = if (heading != null) "h${min(heading, 6)}" else "div"
        val numId = para.numId?.takeIf { it != "0" }
        // Advances the counters even when the level shows no label (outline numbering of headings).
        val marker = numId?.let { nextMarker(it, para.level ?: 0) }?.takeIf { it.isNotBlank() }

        val css = StringBuilder()
        when (para.align) {
            "center" -> css.append("text-align:center;")
            "right", "end" -> css.append("text-align:right;")
            "both", "distribute" -> css.append("text-align:justify;")
        }
        if (marker != null) {
            css.append("padding-left:${num(1.6f + (para.level ?: 0).coerceIn(0, 8) * 1.4f)}em;")
        } else {
            para.indentLeft?.takeIf { it > 0 }?.let { css.append("margin-left:min(${pt(it / 20f)},40%);") }
            para.indentFirst?.takeIf { it != 0 }?.let { css.append("text-indent:${pt(it / 20f)};") }
        }
        para.shading?.let { css.append("background:$it;") }
        if (heading != null && runBase.halfPoints == null) {
            css.append("font-size:${HEADING_SIZES[(heading - 1).coerceIn(0, HEADING_SIZES.lastIndex)]}em;font-weight:bold;")
        }

        out.raw("<$tag class=\"p\"")
        if (css.isNotEmpty()) out.raw(" style=\"$css\"")
        out.raw(">")
        prefix?.let { out.raw("<sup>").text(it).raw("</sup> ") }
        marker?.let { out.raw("<span class=\"mk\">").text(it).raw("</span>") }
        val before = out.length
        inline(p.elements, runBase, out, depth)
        if (out.length == before && marker == null && prefix == null) out.raw("<br>")
        out.raw("</$tag>")
        if (pendingPageBreak) {
            pendingPageBreak = false
            out.raw("<div class=\"pb\"></div>")
        }
    }

    private fun table(tbl: XmlElement, out: HtmlBuilder, depth: Int) {
        class Cell(val tc: XmlElement, val col: Int, val span: Int, val merge: String?)

        val rows = unwrap(tbl, "w:tr").map { tr ->
            var col = tr.path("w:trPr", "w:gridBefore")?.attr("w:val")?.toIntOrNull() ?: 0
            unwrap(tr, "w:tc").map { tc ->
                val tcPr = tc.child("w:tcPr")
                val span = tcPr?.child("w:gridSpan")?.attr("w:val")?.toIntOrNull()?.coerceIn(1, 1000) ?: 1
                val merge = tcPr?.child("w:vMerge")?.let { it.attr("w:val") ?: "continue" }
                Cell(tc, col, span, merge).also { col += span }
            }
        }
        val tblPr = tbl.child("w:tblPr")
        val styleId = tblPr?.child("w:tblStyle")?.attr("w:val")
        val bordered = visibleBorders(tblPr?.child("w:tblBorders"))
            ?: rows.flatten().any { visibleBorders(it.tc.path("w:tcPr", "w:tcBorders")) == true }.takeIf { it }
            ?: chain(styleId).firstNotNullOfOrNull { it.tableBorders }
            ?: (styleId != null && styleId.contains("Grid", ignoreCase = true))

        out.raw(if (bordered) "<div class=\"tw\"><table class=\"b\">" else "<div class=\"tw\"><table>")
        for ((r, cells) in rows.withIndex()) {
            out.raw("<tr>")
            for (cell in cells) {
                if (cell.merge == "continue") continue
                var rowspan = 1
                if (cell.merge == "restart") {
                    var next = r + 1
                    while (next < rows.size && rows[next].any { it.col == cell.col && it.merge == "continue" }) {
                        rowspan++
                        next++
                    }
                }
                out.raw("<td")
                if (cell.span > 1) out.raw(" colspan=\"${cell.span}\"")
                if (rowspan > 1) out.raw(" rowspan=\"$rowspan\"")
                hexColor(cell.tc.path("w:tcPr", "w:shd")?.attr("w:fill"))?.let { out.raw(" style=\"background:$it\"") }
                out.raw(">")
                cell.tc.elements.forEach { block(it, out, depth + 1) }
                out.raw("</td>")
            }
            out.raw("</tr>")
        }
        out.raw("</table></div>")
    }

    /** Rows or cells, also when wrapped in content controls or custom XML. */
    private fun unwrap(parent: XmlElement, name: String): List<XmlElement> = parent.elements.flatMap { el ->
        when (el.name) {
            name -> listOf(el)
            "w:sdt" -> el.child("w:sdtContent")?.children(name).orEmpty()
            "w:customXml" -> el.children(name)
            else -> emptyList()
        }
    }

    /** true if any edge of a border set is drawn, false if all are off, null if not specified. */
    private fun visibleBorders(borders: XmlElement?): Boolean? {
        if (borders == null || borders.elements.isEmpty()) return null
        return borders.elements.any { it.attr("w:val") !in setOf("nil", "none", null) }
    }

    // endregion

    // region Inline content

    private fun inline(nodes: List<XmlElement>, base: RunProps, out: HtmlBuilder, depth: Int) {
        if (depth > MAX_DEPTH) return
        for (el in nodes) {
            when (el.name) {
                "w:r" -> run(el, base, out, depth)
                "w:hyperlink" -> {
                    val target = pkg.relationship(part, el.attr("r:id"))?.takeIf { it.external }?.target
                        ?: el.attr("w:anchor")?.let { "#$it" }
                    val href = safeLink(target)
                    if (href != null) out.raw("<a href=\"").text(href).raw("\">")
                    inline(el.elements, base, out, depth + 1)
                    if (href != null) out.raw("</a>")
                }
                "w:ins", "w:moveTo", "w:smartTag", "w:customXml", "w:fldSimple", "w:dir", "w:bdo", ALTERNATE_CONTENT ->
                    inline(el.elements, base, out, depth + 1)
                "w:sdt" -> el.child("w:sdtContent")?.let { inline(it.elements, base, out, depth + 1) }
                "w:bookmarkStart" -> anchor(el, out)
                "m:oMath", "m:oMathPara" -> {
                    val math = el.descendants().filter { it.name == "m:t" }.joinToString("") { it.text() }
                    out.raw("<i>").text(math).raw("</i>")
                }
            }
        }
    }

    private fun run(r: XmlElement, base: RunProps, out: HtmlBuilder, depth: Int) {
        val rPr = r.child("w:rPr")
        val charStyle = rPr?.child("w:rStyle")?.attr("w:val")
        val props = runProps(rPr).over(styleRun(charStyle)).over(base)
        if (props.hidden == true) return
        val close = openSpan(props, out)
        runContent(r.elements, out, depth)
        out.raw(close)
    }

    private fun runContent(nodes: List<XmlElement>, out: HtmlBuilder, depth: Int) {
        for (c in nodes) {
            when (c.name) {
                "w:t" -> out.text(c.text())
                "w:tab", "w:ptab" -> out.raw("<span class=\"t\"></span>")
                "w:br" -> if (c.attr("w:type") == "page") pendingPageBreak = true else out.raw("<br>")
                "w:cr" -> out.raw("<br>")
                "w:noBreakHyphen" -> out.raw("&#8209;")
                "w:softHyphen" -> out.raw("&shy;")
                "w:sym" -> out.text(symbol(c.attr("w:char")))
                "w:drawing" -> drawing(c, out, depth)
                "w:pict", "w:object" -> vml(c, out, depth)
                "w:footnoteReference" -> noteReference("footnotes", c, out)
                "w:endnoteReference" -> noteReference("endnotes", c, out)
                ALTERNATE_CONTENT -> runContent(c.elements, out, depth + 1)
            }
        }
    }

    /** Opens a span for the run's formatting and returns the markup that closes it. */
    private fun openSpan(props: RunProps, out: HtmlBuilder): String {
        val css = StringBuilder()
        props.bold?.let { css.append(if (it) "font-weight:bold;" else "font-weight:normal;") }
        if (props.italic == true) css.append("font-style:italic;")
        val decorations = listOfNotNull("underline".takeIf { props.underline == true }, "line-through".takeIf { props.strike == true })
        if (decorations.isNotEmpty()) css.append("text-decoration:${decorations.joinToString(" ")};")
        props.color?.let { css.append("color:$it;") }
        props.background?.let { css.append("background-color:$it;") }
        props.halfPoints?.let { size ->
            val em = size.toFloat() / baseHalfPoints
            if (em < 0.99f || em > 1.01f) css.append("font-size:${num(em.coerceIn(0.4f, 6f))}em;")
        }
        cssFontFamily(props.font)?.let { css.append("font-family:$it;") }
        if (props.caps == true) css.append("text-transform:uppercase;")
        if (props.smallCaps == true) css.append("font-variant:small-caps;")
        val sup = when (props.vertAlign) {
            "superscript" -> "sup"
            "subscript" -> "sub"
            else -> null
        }
        var close = ""
        if (css.isNotEmpty()) {
            out.raw("<span style=\"$css\">")
            close = "</span>"
        }
        if (sup != null) {
            out.raw("<$sup>")
            close = "</$sup>$close"
        }
        return close
    }

    private fun symbol(code: String?): String {
        val c = code?.toIntOrNull(16) ?: return "•"
        return when (c) {
            0xF0FC -> "✓"
            0xF0FB -> "✗"
            0xF0FE -> "☑"
            0xF0A8, 0xF06F -> "☐"
            0xF0E0, 0xF0E8 -> "➔"
            0xF0D8 -> "➢"
            0xF0B7 -> "•"
            else -> if (c in 0xF000..0xF0FF) "•" else String(Character.toChars(c.coerceIn(0x20, 0x10FFFF)))
        }
    }

    private fun drawing(d: XmlElement, out: HtmlBuilder, depth: Int) {
        val container = d.child("wp:inline") ?: d.child("wp:anchor") ?: return
        val width = container.child("wp:extent")?.attr("cx")?.toLongOrNull()?.let { it / EMU_PER_PX }
        val blips = container.descendants().filter { it.name == "a:blip" }.toList()
        when {
            blips.isNotEmpty() -> blips.forEach { image(it.attr("r:embed"), if (blips.size == 1) width else null, out) }
            container.descendant("c:chart") != null -> placeholder(labels.chart, width, out)
            else -> container.descendant("w:txbxContent")?.let { textBox(it, out, depth) }
        }
    }

    private fun vml(pict: XmlElement, out: HtmlBuilder, depth: Int) {
        val imageData = pict.descendant("v:imagedata")
        if (imageData != null) {
            val style = pict.descendants().firstOrNull { it.name == "v:shape" }?.attr("style").orEmpty()
            val width = WIDTH_PT.find(style)?.groupValues?.get(1)?.toFloatOrNull()?.let { it * 4f / 3f }
            image(imageData.attr("r:id"), width, out)
        } else {
            pict.descendant("w:txbxContent")?.let { textBox(it, out, depth) }
        }
    }

    private fun textBox(content: XmlElement, out: HtmlBuilder, depth: Int) {
        out.raw("<div class=\"tb\">")
        content.elements.forEach { block(it, out, depth + 1) }
        out.raw("</div>")
    }

    private fun image(relationshipId: String?, widthPx: Float?, out: HtmlBuilder) {
        val rel = pkg.relationship(part, relationshipId)
        if (rel == null || rel.external || !isDisplayableImage(rel.target) || !pkg.has(rel.target)) {
            placeholder(labels.image, widthPx, out)
            return
        }
        out.raw("<img alt=\"\" src=\"").text(OfficeHtml.resourceUrl(rel.target)).raw("\"")
        widthPx?.takeIf { it > 0 }?.let { out.raw(" style=\"width:${px(it)}\"") }
        out.raw(">")
    }

    private fun placeholder(label: String, widthPx: Float?, out: HtmlBuilder) {
        out.raw("<span class=\"ph\"")
        widthPx?.takeIf { it > 0 }?.let { out.raw(" style=\"width:min(${px(it)},100%)\"") }
        out.raw(">").text(label).raw("</span>")
    }

    private fun anchor(el: XmlElement, out: HtmlBuilder) {
        val name = el.attr("w:name")?.takeIf { it != "_GoBack" } ?: return
        out.raw("<a id=\"").text(name).raw("\"></a>")
    }

    private fun noteReference(kind: String, el: XmlElement, out: HtmlBuilder) {
        val id = el.attr("w:id") ?: return
        noteRefs += kind to id
        val n = noteRefs.size
        out.raw("<sup><a href=\"#fn$n\">$n</a></sup>")
    }

    private fun notes(main: String, out: HtmlBuilder) {
        if (noteRefs.isEmpty()) return
        val parts = HashMap<String, Pair<String, Map<String, XmlElement>>>()
        for (kind in listOf("footnotes", "endnotes")) {
            val path = pkg.relationshipOfType(main, kind)?.target ?: continue
            val root = pkg.element(path) ?: continue
            val element = if (kind == "footnotes") "w:footnote" else "w:endnote"
            parts[kind] = path to root.children(element).associateBy { it.attr("w:id").orEmpty() }
        }
        out.raw("<div class=\"fn\">")
        for ((index, ref) in noteRefs.withIndex()) {
            val (path, notes) = parts[ref.first] ?: continue
            val note = notes[ref.second] ?: continue
            part = path
            out.raw("<div id=\"fn${index + 1}\">")
            var first = true
            for (el in note.elements) {
                if (el.name == "w:p") {
                    paragraph(el, out, 1, if (first) "${index + 1}" else null)
                    first = false
                } else {
                    block(el, out, 1)
                }
            }
            out.raw("</div>")
        }
        out.raw("</div>")
        part = main
    }

    // endregion

    private companion object {
        const val UNSET = Int.MIN_VALUE
        const val MAX_DEPTH = 48
        const val EMU_PER_PX = 9525f
        val PLACEHOLDER = Regex("%([1-9])")
        val WIDTH_PT = Regex("width:\\s*([0-9.]+)pt")
        val HEADING_SIZES = listOf(1.6f, 1.35f, 1.2f, 1.1f, 1f, 1f)
    }
}
