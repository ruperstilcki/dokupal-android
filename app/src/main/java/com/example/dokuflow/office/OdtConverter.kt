package com.example.dokuflow.office

import kotlin.math.min

/** OpenDocument Text (.odt) to reflowing HTML, with the same coverage as [DocxConverter]. */
internal class OdtConverter(private val pkg: OfficePackage, private val labels: OfficeLabels) {

    private val styles = OdfStyles()
    private val lists = OdfListCounter(styles)
    private var basePt = 12f
    private val notes = ArrayList<XmlElement>()

    fun convert(): ConvertedDocument {
        pkg.element("styles.xml")?.let { root ->
            styles.addAll(root.child("office:font-face-decls"))
            styles.addAll(root.child("office:styles"))
            styles.addAll(root.child("office:automatic-styles"))
        }
        val out = HtmlBuilder()
        var truncated = false
        out.raw("<div class=\"page o\">")
        val start = out.length
        try {
            pkg.stream("content.xml") { parser ->
                var textDepth = -1
                parser.forEachStartTag { name ->
                    when {
                        name == "office:font-face-decls" || name == "office:automatic-styles" -> styles.addAll(parser.readElement())
                        name == "office:text" && textDepth < 0 -> {
                            textDepth = parser.depth
                            basePt = styles.fontSizePt("paragraph", "Standard", 12f)?.coerceIn(6f, 48f) ?: 12f
                        }
                        textDepth > 0 && parser.depth == textDepth + 1 -> block(parser.readElement(), out, 0)
                    }
                }
            } ?: throw OfficeException(OfficeException.Reason.DAMAGED)
            if (out.length == start) out.raw("<div class=\"p\">").text(labels.emptyDocument).raw("</div>")
            renderNotes(out)
        } catch (_: HtmlLimitReached) {
            truncated = true
        }
        out.end("</div>")
        return ConvertedDocument(out.toString(), truncated)
    }

    private fun block(el: XmlElement, out: HtmlBuilder, depth: Int) {
        if (depth > MAX_DEPTH) return
        when (el.name) {
            "text:p" -> paragraph(el, out, null, null, null, depth)
            "text:h" -> paragraph(el, out, el.attr("text:outline-level")?.toIntOrNull() ?: 1, null, null, depth)
            "text:list" -> list(el, out, 0, null, depth)
            "table:table" -> table(el, out, depth)
            "text:section", "text:index-body", "text:index-title" -> el.elements.forEach { block(it, out, depth + 1) }
            "text:table-of-content", "text:alphabetical-index", "text:illustration-index", "text:table-index",
            "text:object-index", "text:user-index", "text:bibliography" ->
                el.child("text:index-body")?.elements?.forEach { block(it, out, depth + 1) }
            "draw:frame", "draw:a", "draw:custom-shape", "draw:rect", "draw:ellipse" -> frame(el, out, depth)
        }
    }

    private fun paragraph(p: XmlElement, out: HtmlBuilder, heading: Int?, marker: String?, listLevel: Int?, depth: Int) {
        val styleName = p.attr("text:style-name")
        if (styles.breaksBefore("paragraph", styleName)) out.raw("<div class=\"pb\"></div>")
        val tag = heading?.let { "h${min(it.coerceAtLeast(1), 6)}" } ?: "div"
        val css = StringBuilder()
        css.append(styles.textCss("paragraph", styleName, basePt))
        if (listLevel != null) {
            css.append("padding-left:${num(1.6f + listLevel.coerceIn(0, 9) * 1.4f)}em;")
            css.append(styles.paragraphCss("paragraph", styleName).replace(INDENT, ""))
        } else {
            css.append(styles.paragraphCss("paragraph", styleName))
        }
        val paragraphPt = styles.fontSizePt("paragraph", styleName, basePt) ?: basePt
        if (heading != null && styles.fontSizePt("paragraph", styleName, basePt) == null) {
            css.append("font-size:${HEADING_SIZES[(heading - 1).coerceIn(0, HEADING_SIZES.lastIndex)]}em;font-weight:bold;")
        }
        out.raw("<$tag class=\"p\"")
        if (css.isNotEmpty()) out.raw(" style=\"$css\"")
        out.raw(">")
        marker?.let { out.raw("<span class=\"mk\">").text(it).raw("</span>") }
        val before = out.length
        inline(p.children, out, paragraphPt, depth)
        if (out.length == before && marker == null) out.raw("<br>")
        out.raw("</$tag>")
    }

    private fun inline(nodes: List<Any>, out: HtmlBuilder, parentPt: Float, depth: Int) {
        if (depth > MAX_DEPTH) return
        for (node in nodes) {
            if (node is String) {
                out.text(node.replace('\n', ' ').replace('\r', ' ').replace('\t', ' '))
                continue
            }
            val el = node as XmlElement
            when (el.name) {
                "text:span" -> {
                    val styleName = el.attr("text:style-name")
                    val css = styles.textCss("text", styleName, parentPt)
                    val pt = styles.fontSizePt("text", styleName, parentPt) ?: parentPt
                    if (css.isNotEmpty()) out.raw("<span style=\"$css\">")
                    inline(el.children, out, pt, depth + 1)
                    if (css.isNotEmpty()) out.raw("</span>")
                }
                "text:a" -> {
                    val href = safeLink(el.attr("xlink:href"))
                    if (href != null) out.raw("<a href=\"").text(href).raw("\">")
                    inline(el.children, out, parentPt, depth + 1)
                    if (href != null) out.raw("</a>")
                }
                "text:s" -> out.raw("&#160;".repeat((el.attr("text:c")?.toIntOrNull() ?: 1).coerceIn(1, 200)))
                "text:tab" -> out.raw("<span class=\"t\"></span>")
                "text:line-break" -> out.raw("<br>")
                "text:note" -> {
                    el.child("text:note-body")?.let { notes += it }
                    val n = notes.size
                    out.raw("<sup><a href=\"#fn$n\">$n</a></sup>")
                }
                "text:bookmark", "text:bookmark-start" -> el.attr("text:name")?.let { out.raw("<a id=\"").text(it).raw("\"></a>") }
                "draw:frame", "draw:a", "draw:custom-shape", "draw:rect", "draw:ellipse" -> frame(el, out, depth + 1)
                "text:ruby" -> el.child("text:ruby-base")?.let { inline(it.children, out, parentPt, depth + 1) }
                "office:annotation", "office:annotation-end", "text:bookmark-end", "text:soft-page-break",
                "text:change", "text:change-start", "text:change-end", "text:reference-mark-start",
                "text:reference-mark-end", "text:note-citation", "text:sequence-ref" -> Unit
                else -> inline(el.children, out, parentPt, depth + 1)
            }
        }
    }

    private fun list(listEl: XmlElement, out: HtmlBuilder, level: Int, inherited: String?, depth: Int) {
        if (depth > MAX_DEPTH) return
        val styleName = listEl.attr("text:style-name") ?: inherited
        if (level == 0 && listEl.attr("text:continue-numbering") != "true" && listEl.attr("text:continue-list") == null) {
            lists.reset(styleName)
        }
        for (item in listEl.elements) {
            if (item.name != "text:list-item" && item.name != "text:list-header") continue
            val header = item.name == "text:list-header"
            item.attr("text:start-value")?.toIntOrNull()?.let { lists.setNext(styleName, level, it) }
            var first = true
            for (child in item.elements) {
                when (child.name) {
                    "text:p", "text:h" -> {
                        val marker = if (first && !header) lists.next(styleName, level) else null
                        val heading = if (child.name == "text:h") child.attr("text:outline-level")?.toIntOrNull() ?: 1 else null
                        paragraph(child, out, heading, marker, level, depth + 1)
                    }
                    "text:list" -> list(child, out, level + 1, styleName, depth + 1)
                    else -> block(child, out, depth + 1)
                }
                first = false
            }
        }
    }

    private fun table(table: XmlElement, out: HtmlBuilder, depth: Int) {
        val rows = ArrayList<XmlElement>()
        fun collect(container: XmlElement) {
            for (el in container.elements) {
                when (el.name) {
                    "table:table-row" -> rows += el
                    "table:table-header-rows", "table:table-rows", "table:table-row-group" -> collect(el)
                }
            }
        }
        collect(table)
        val bordered = rows.any { row ->
            row.elements.any { cell -> hasBorder(cell.attr("table:style-name")) }
        }
        out.raw(if (bordered) "<div class=\"tw\"><table class=\"b\">" else "<div class=\"tw\"><table>")
        for (row in rows) {
            val repeat = (row.attr("table:number-rows-repeated")?.toIntOrNull() ?: 1).coerceIn(1, 50)
            repeat(repeat) {
                out.raw("<tr>")
                for (cell in row.elements) {
                    if (cell.name != "table:table-cell") continue
                    val cols = (cell.attr("table:number-columns-repeated")?.toIntOrNull() ?: 1).coerceIn(1, 50)
                    repeat(cols) {
                        out.raw("<td")
                        cell.attr("table:number-columns-spanned")?.toIntOrNull()?.takeIf { it > 1 }?.let { out.raw(" colspan=\"${it.coerceAtMost(1000)}\"") }
                        cell.attr("table:number-rows-spanned")?.toIntOrNull()?.takeIf { it > 1 }?.let { out.raw(" rowspan=\"${it.coerceAtMost(1000)}\"") }
                        hexColor(styles.property("table-cell", cell.attr("table:style-name"), OdfStyles.CELL, "fo:background-color"))
                            ?.let { out.raw(" style=\"background:$it\"") }
                        out.raw(">")
                        cell.elements.forEach { block(it, out, depth + 1) }
                        out.raw("</td>")
                    }
                }
                out.raw("</tr>")
            }
        }
        out.raw("</table></div>")
    }

    private fun hasBorder(cellStyle: String?): Boolean {
        val props = styles.style("table-cell", cellStyle)?.properties?.get(OdfStyles.CELL) ?: return false
        return listOf("fo:border", "fo:border-top", "fo:border-bottom", "fo:border-left", "fo:border-right")
            .any { key -> OdfLength.isVisibleBorder(props.attr(key)) }
    }

    private fun frame(el: XmlElement, out: HtmlBuilder, depth: Int) {
        if (depth > MAX_DEPTH) return
        when (el.name) {
            "draw:a" -> {
                val href = safeLink(el.attr("xlink:href"))
                if (href != null) out.raw("<a href=\"").text(href).raw("\">")
                el.elements.forEach { frame(it, out, depth + 1) }
                if (href != null) out.raw("</a>")
                return
            }
            "draw:custom-shape", "draw:rect", "draw:ellipse" -> {
                if (el.elements.any { it.name == "text:p" || it.name == "text:list" }) textBox(el, out, depth)
                return
            }
        }
        val width = OdfLength.toPx(el.attr("svg:width"))
        val images = el.children("draw:image")
        val shown = images.firstOrNull { image ->
            val path = image.attr("xlink:href")?.let { OfficePackage.resolve("content.xml", it) }
            path != null && isDisplayableImage(path) && pkg.has(path)
        }
        val textBox = el.child("draw:text-box")
        val objectEl = el.child("draw:object") ?: el.child("draw:object-ole")
        when {
            shown != null && objectEl == null -> {
                val path = OfficePackage.resolve("content.xml", shown.attr("xlink:href")!!)
                out.raw("<img alt=\"\" src=\"").text(OfficeHtml.resourceUrl(path)).raw("\"")
                width?.takeIf { it > 0 }?.let { out.raw(" style=\"width:${px(it)}\"") }
                out.raw(">")
            }
            textBox != null -> textBox(textBox, out, depth)
            objectEl != null -> placeholder(if (isChart(objectEl.attr("xlink:href"))) labels.chart else labels.embeddedObject, width, out)
            images.isNotEmpty() -> placeholder(labels.image, width, out)
        }
    }

    private fun isChart(href: String?): Boolean {
        val folder = href?.let { OfficePackage.resolve("content.xml", it) } ?: return false
        return pkg.stream("$folder/content.xml") { parser ->
            var chart = false
            parser.forEachStartTag { name -> if (name == "office:chart") chart = true }
            chart
        } == true
    }

    private fun textBox(container: XmlElement, out: HtmlBuilder, depth: Int) {
        out.raw("<div class=\"tb\">")
        container.elements.forEach { block(it, out, depth + 1) }
        out.raw("</div>")
    }

    private fun placeholder(label: String, widthPx: Float?, out: HtmlBuilder) {
        out.raw("<span class=\"ph\"")
        widthPx?.takeIf { it > 0 }?.let { out.raw(" style=\"width:min(${px(it)},100%)\"") }
        out.raw(">").text(label).raw("</span>")
    }

    private fun renderNotes(out: HtmlBuilder) {
        if (notes.isEmpty()) return
        out.raw("<div class=\"fn\">")
        for ((index, body) in notes.withIndex()) {
            out.raw("<div id=\"fn${index + 1}\"><sup>${index + 1}</sup>")
            body.elements.forEach { block(it, out, 1) }
            out.raw("</div>")
        }
        out.raw("</div>")
    }

    private companion object {
        const val MAX_DEPTH = 48
        val INDENT = Regex("margin-left:[^;]*;|text-indent:[^;]*;")
        val HEADING_SIZES = listOf(1.6f, 1.35f, 1.2f, 1.1f, 1f, 1f)
    }
}
