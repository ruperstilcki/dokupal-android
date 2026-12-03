package com.example.dokuflow.office

import java.util.Locale
import kotlin.math.max

/** OpenDocument presentations (.odp) to the same slide HTML as [PptxConverter]. */
internal class OdpConverter(private val pkg: OfficePackage, private val labels: OfficeLabels) {

    private val styles = OdfStyles()
    private val lists = OdfListCounter(styles)
    private var width = 0f
    private var height = 0f

    private class Frame(val x: Float, val y: Float, val w: Float, val h: Float, val rotation: Float)

    fun convert(): ConvertedSlides {
        pkg.element("styles.xml")?.let { root ->
            styles.addAll(root.child("office:font-face-decls"))
            styles.addAll(root.child("office:styles"))
            styles.addAll(root.child("office:automatic-styles"))
            styles.addAll(root.child("office:master-styles"))
        }
        val out = HtmlBuilder()
        var truncated = false
        var number = 0
        val pages = StringBuilder()
        try {
            pkg.stream("content.xml") { parser ->
                parser.forEachStartTag { name ->
                    when (name) {
                        "office:automatic-styles", "office:font-face-decls" -> styles.addAll(parser.readElement())
                        "draw:page" -> {
                            val page = parser.readElement()
                            if (width == 0f) pageSize(page.attr("draw:master-page-name"))
                            number++
                            page(page, number, out)
                        }
                    }
                }
            } ?: throw OfficeException(OfficeException.Reason.DAMAGED)
        } catch (_: HtmlLimitReached) {
            truncated = true
        }
        if (width == 0f) pageSize(null)
        pages.append("<div class=\"deck\">").append(out.toString()).append("</div>")
        return ConvertedSlides(pages.toString(), width, height, truncated)
    }

    private fun pageSize(masterName: String?) {
        val master = styles.masterPages[masterName] ?: styles.masterPages.values.firstOrNull()
        val layout = styles.pageLayouts[master?.attr("style:page-layout-name")]
        width = OdfLength.toPt(layout?.attr("fo:page-width"))?.coerceIn(72f, 4000f) ?: 720f
        height = OdfLength.toPt(layout?.attr("fo:page-height"))?.coerceIn(72f, 4000f) ?: 405f
    }

    private fun page(page: XmlElement, number: Int, out: HtmlBuilder) {
        val masterName = page.attr("draw:master-page-name")
        val master = styles.masterPages[masterName]
        val background = backgroundCss(page.attr("draw:style-name"))
            ?: backgroundCss(master?.attr("draw:style-name"))
            ?: "background:#FFFFFF;"
        out.raw("<div class=\"cap\">").text(labels.slide.format(number)).raw("</div>")
        out.raw("<section class=\"slide\" style=\"width:${px(width)};height:${px(height)};$background\">")
        master?.elements?.forEach { el ->
            if (el.attr("presentation:class") == null && el.name != "presentation:notes") shape(el, masterName, out, 0)
        }
        for (el in page.elements) {
            if (el.name == "presentation:notes" || el.name == "office:forms") continue
            if (el.attr("presentation:placeholder") == "true") continue
            shape(el, masterName, out, 0)
        }
        out.raw("</section>")
    }

    private fun backgroundCss(styleName: String?): String? {
        val props = styles.chain("drawing-page", styleName).firstNotNullOfOrNull { it.properties[OdfStyles.DRAWING_PAGE] } ?: return null
        return when (props.attr("draw:fill")) {
            "solid" -> hexColor(props.attr("draw:fill-color"))?.let { "background:$it;" }
            "none" -> null
            else -> hexColor(props.attr("draw:fill-color"))?.let { "background:$it;" }
        }
    }

    private fun graphic(el: XmlElement, attribute: String): String? = shapeProperty(el, OdfStyles.GRAPHIC, attribute)

    /**
     * A property of a shape: from the paragraph style its text uses, its own graphic or presentation
     * style (with ancestors), and only then the document's graphic defaults, which would otherwise
     * shadow the presentation styles.
     */
    private fun shapeProperty(el: XmlElement, properties: String, attribute: String): String? =
        el.attr("draw:text-style-name")?.let { styles.property("paragraph", it, properties, attribute, includeDefault = false) }
            ?: styles.property("graphic", el.attr("draw:style-name"), properties, attribute, includeDefault = false)
            ?: styles.property("presentation", el.attr("presentation:style-name"), properties, attribute, includeDefault = false)
            ?: styles.property("graphic", null, properties, attribute)

    private fun frameOf(el: XmlElement): Frame? {
        val w = OdfLength.toPt(el.attr("svg:width")) ?: return null
        val h = OdfLength.toPt(el.attr("svg:height")) ?: 0f
        var x = OdfLength.toPt(el.attr("svg:x")) ?: 0f
        var y = OdfLength.toPt(el.attr("svg:y")) ?: 0f
        var rotation = 0f
        el.attr("draw:transform")?.let { transform ->
            ROTATE.find(transform)?.groupValues?.get(1)?.toFloatOrNull()?.let { rotation = -Math.toDegrees(it.toDouble()).toFloat() }
            TRANSLATE.find(transform)?.let { m ->
                x = OdfLength.toPt(m.groupValues[1]) ?: x
                y = OdfLength.toPt(m.groupValues[2]) ?: y
            }
        }
        return Frame(x, y, w, h, rotation)
    }

    private fun boxCss(f: Frame, extra: String = ""): String {
        val css = StringBuilder("left:${px(f.x)};top:${px(f.y)};width:${px(max(f.w, 0f))};height:${px(max(f.h, 0f))};")
        if (f.rotation != 0f) css.append("transform-origin:0 0;transform:rotate(${num(f.rotation)}deg);")
        return css.append(extra).toString()
    }

    private fun shape(el: XmlElement, masterName: String?, out: HtmlBuilder, depth: Int) {
        if (depth > MAX_DEPTH) return
        when (el.name) {
            "draw:frame" -> frame(el, masterName, out)
            "draw:custom-shape", "draw:rect", "draw:ellipse", "draw:circle" -> genericShape(el, masterName, out)
            "draw:line", "draw:connector" -> line(el, out)
            "draw:g", "draw:a" -> el.elements.forEach { shape(it, masterName, out, depth + 1) }
            "draw:polygon", "draw:polyline", "draw:path" -> path(el, out)
        }
    }

    private fun fillAndStroke(el: XmlElement): String {
        val css = StringBuilder()
        when (graphic(el, "draw:fill")) {
            "none", null -> Unit
            else -> hexColor(graphic(el, "draw:fill-color"))?.let { css.append("background:$it;") }
        }
        val stroke = graphic(el, "draw:stroke")
        if (stroke != null && stroke != "none") {
            val color = hexColor(graphic(el, "svg:stroke-color")) ?: "#000000"
            val w = (OdfLength.toPt(graphic(el, "svg:stroke-width")) ?: 0.75f).coerceIn(0.5f, 30f)
            css.append("border:${px(w)} ${if (stroke == "dash") "dashed" else "solid"} $color;")
        }
        return css.toString()
    }

    private fun frame(el: XmlElement, masterName: String?, out: HtmlBuilder) {
        val f = frameOf(el) ?: return
        val image = el.children("draw:image").firstOrNull { img ->
            img.attr("xlink:href")?.let { OfficePackage.resolve("content.xml", it) }?.let { isDisplayableImage(it) && pkg.has(it) } == true
        }
        val objectEl = el.child("draw:object") ?: el.child("draw:object-ole")
        val textBox = el.child("draw:text-box")
        val table = el.child("table:table")
        when {
            image != null && objectEl == null -> {
                val path = OfficePackage.resolve("content.xml", image.attr("xlink:href")!!)
                out.raw("<div class=\"sp\" style=\"${boxCss(f, "overflow:hidden;")}\"><img alt=\"\" src=\"").text(OfficeHtml.resourceUrl(path))
                    .raw("\" style=\"left:0;top:0;width:100%;height:100%\"></div>")
            }
            textBox != null -> {
                out.raw("<div class=\"sp\" style=\"${boxCss(f, fillAndStroke(el))}\">")
                text(textBox, el, masterName, out)
                out.raw("</div>")
            }
            table != null -> table(table, f, out)
            objectEl != null || el.child("draw:image") != null ->
                out.raw("<div class=\"ph\" style=\"${boxCss(f)}\">").text(if (objectEl != null) labels.embeddedObject else labels.image).raw("</div>")
        }
    }

    private fun genericShape(el: XmlElement, masterName: String?, out: HtmlBuilder) {
        val f = frameOf(el) ?: return
        val type = when (el.name) {
            "draw:ellipse", "draw:circle" -> "ellipse"
            "draw:rect" -> "rectangle"
            else -> el.child("draw:enhanced-geometry")?.attr("draw:type") ?: "rectangle"
        }.removePrefix("ooxml-")
        val shapeCss = when (type) {
            "ellipse", "circle", "flowchart-connector" -> "border-radius:50%;"
            "round-rectangle", "roundRect", "flowchart-alternate-process" -> "border-radius:${px(minOf(f.w, f.h) * 0.15f)};"
            else -> (ODF_SHAPES[type] ?: type).let { PRESET_CLIP_PATHS[it] }?.let { "clip-path:polygon($it);" } ?: ""
        }
        out.raw("<div class=\"sp\" style=\"${boxCss(f, fillAndStroke(el) + shapeCss)}\">")
        if (el.elements.any { it.name == "text:p" || it.name == "text:list" }) text(el, el, masterName, out)
        out.raw("</div>")
    }

    private fun line(el: XmlElement, out: HtmlBuilder) {
        val x1 = OdfLength.toPt(el.attr("svg:x1")) ?: return
        val y1 = OdfLength.toPt(el.attr("svg:y1")) ?: return
        val x2 = OdfLength.toPt(el.attr("svg:x2")) ?: return
        val y2 = OdfLength.toPt(el.attr("svg:y2")) ?: return
        val stroke = graphic(el, "draw:stroke")
        if (stroke == "none") return
        val color = hexColor(graphic(el, "svg:stroke-color")) ?: "#000000"
        val w = (OdfLength.toPt(graphic(el, "svg:stroke-width")) ?: 0.75f).coerceIn(0.5f, 30f)
        out.raw("<div class=\"sp\" style=\"left:0;top:0;width:${px(width)};height:${px(height)}\"><svg>")
            .raw("<line x1=\"${num(x1)}\" y1=\"${num(y1)}\" x2=\"${num(x2)}\" y2=\"${num(y2)}\" stroke=\"$color\" stroke-width=\"${num(w)}\"/></svg></div>")
    }

    private fun path(el: XmlElement, out: HtmlBuilder) {
        val f = frameOf(el) ?: return
        val viewBox = el.attr("svg:viewBox")?.split(' ', ',')?.mapNotNull { it.toFloatOrNull() }?.takeIf { it.size == 4 } ?: return
        val data = when (el.name) {
            "draw:path" -> el.attr("svg:d")?.takeIf { SAFE_PATH.matches(it) } ?: return
            else -> {
                val points = el.attr("draw:points")?.trim()?.takeIf { SAFE_POINTS.matches(it) } ?: return
                "M" + points.replace(" ", " L") + if (el.name == "draw:polygon") "Z" else ""
            }
        }
        val fill = if (el.name == "draw:polyline" || graphic(el, "draw:fill") == "none") "none" else hexColor(graphic(el, "draw:fill-color")) ?: "none"
        val stroke = if (graphic(el, "draw:stroke") == "none") "none" else hexColor(graphic(el, "svg:stroke-color")) ?: "#000000"
        out.raw("<div class=\"sp\" style=\"${boxCss(f)}\"><svg viewBox=\"${viewBox.joinToString(" ") { num(it) }}\" preserveAspectRatio=\"none\">")
            .raw("<path d=\"$data\" fill=\"$fill\" stroke=\"$stroke\" vector-effect=\"non-scaling-stroke\"/></svg></div>")
    }

    private fun table(table: XmlElement, f: Frame, out: HtmlBuilder) {
        out.raw("<div class=\"sp\" style=\"${boxCss(f, "height:auto;")}\"><table style=\"height:auto\">")
        val rows = ArrayList<XmlElement>()
        fun collect(container: XmlElement) {
            for (el in container.elements) when (el.name) {
                "table:table-row" -> rows += el
                "table:table-header-rows", "table:table-rows", "table:table-row-group" -> collect(el)
            }
        }
        collect(table)
        for (row in rows) {
            out.raw("<tr>")
            for (cell in row.elements) {
                if (cell.name != "table:table-cell") continue
                val css = StringBuilder("border:1px solid #9a9a9a;font-size:18px;")
                hexColor(styles.property("table-cell", cell.attr("table:style-name"), OdfStyles.CELL, "fo:background-color"))
                    ?.let { css.append("background:$it;") }
                styles.property("table-cell", cell.attr("table:style-name"), OdfStyles.GRAPHIC, "draw:fill-color")
                    ?.let { hexColor(it) }?.let { css.append("background:$it;") }
                out.raw("<td")
                cell.attr("table:number-columns-spanned")?.toIntOrNull()?.takeIf { it > 1 }?.let { out.raw(" colspan=\"$it\"") }
                cell.attr("table:number-rows-spanned")?.toIntOrNull()?.takeIf { it > 1 }?.let { out.raw(" rowspan=\"$it\"") }
                out.raw(" style=\"$css\">")
                for (p in cell.elements) if (p.name == "text:p") paragraph(p, 18f, null, null, out)
                out.raw("</td>")
            }
            out.raw("</tr>")
        }
        out.raw("</table></div>")
    }

    // region Text

    /** Paragraphs and lists inside a shape; [owner] carries the presentation class and styles. */
    private fun text(container: XmlElement, owner: XmlElement, masterName: String?, out: HtmlBuilder) {
        val cls = owner.attr("presentation:class")
        val align = when (graphic(owner, "draw:textarea-vertical-align")) {
            "middle" -> "center"
            "bottom" -> "flex-end"
            else -> "flex-start"
        }
        val pad = OdfLength.toPt(graphic(owner, "fo:padding-left")) ?: 7f
        val padTop = OdfLength.toPt(graphic(owner, "fo:padding-top")) ?: 3.6f
        out.raw("<div class=\"tx\" style=\"padding:${px(padTop)} ${px(pad)};justify-content:$align\">")
        val baseColor = textProperty(owner, "fo:color")?.let { hexColor(it) }
        val ownerCss = ownerTextCss(owner)
        for (el in container.elements) {
            when (el.name) {
                "text:p", "text:h" -> paragraph(el, baseSize(owner, cls, masterName, 1), null, baseColor, out, ownerCss)
                "text:list" -> list(el, owner, cls, masterName, 0, null, baseColor, ownerCss, out)
            }
        }
        out.raw("</div>")
    }

    private fun textProperty(owner: XmlElement, attribute: String): String? = shapeProperty(owner, OdfStyles.TEXT, attribute)

    private fun ownerTextCss(owner: XmlElement): String {
        val css = StringBuilder()
        val weight = textProperty(owner, "fo:font-weight")
        if (weight == "bold" || (weight?.toIntOrNull() ?: 400) >= 600) css.append("font-weight:bold;")
        if (textProperty(owner, "fo:font-style") == "italic") css.append("font-style:italic;")
        cssFontFamily(styles.fontFamily(textProperty(owner, "style:font-name")))?.let { css.append("font-family:$it;") }
        OdfStyles.alignCss(shapeProperty(owner, OdfStyles.PARAGRAPH, "fo:text-align"))?.let { css.append(it) }
        return css.toString()
    }

    private fun baseSize(owner: XmlElement, cls: String?, masterName: String?, level: Int): Float {
        if (cls == "outline") {
            styles.fontSizePt("presentation", "$masterName-outline$level", 18f)?.let { return it }
        }
        textProperty(owner, "fo:font-size")?.let { size -> OdfLength.toPt(size)?.let { return it } }
        return when (cls) {
            "title" -> styles.fontSizePt("presentation", "$masterName-title", 44f) ?: 44f
            "subtitle" -> styles.fontSizePt("presentation", "$masterName-subtitle", 32f) ?: 32f
            "outline" -> (32f - 4f * (level - 1)).coerceAtLeast(16f)
            else -> 18f
        }
    }

    private fun list(
        listEl: XmlElement, owner: XmlElement, cls: String?, masterName: String?, level: Int, inherited: String?,
        color: String?, ownerCss: String, out: HtmlBuilder,
    ) {
        if (level > 9) return
        val styleName = listEl.attr("text:style-name") ?: inherited
        if (level == 0) lists.reset(styleName)
        for (item in listEl.elements) {
            if (item.name != "text:list-item" && item.name != "text:list-header") continue
            var first = true
            for (child in item.elements) {
                when (child.name) {
                    "text:p", "text:h" -> {
                        val marker = if (first && item.name == "text:list-item" && child.children.isNotEmpty()) lists.next(styleName, level) else null
                        paragraph(child, baseSize(owner, cls, masterName, level + 1), marker, color, out, ownerCss, level)
                    }
                    "text:list" -> list(child, owner, cls, masterName, level + 1, styleName, color, ownerCss, out)
                }
                first = false
            }
        }
    }

    private fun paragraph(p: XmlElement, basePt: Float, marker: String?, color: String?, out: HtmlBuilder, ownerCss: String = "", level: Int = 0) {
        val styleName = p.attr("text:style-name")
        val size = styles.fontSizePt("paragraph", styleName, basePt) ?: basePt
        val css = StringBuilder(ownerCss)
        css.append(styles.textCss("paragraph", styleName, basePt).replace(SIZE, ""))
        OdfStyles.alignCss(styles.property("paragraph", styleName, OdfStyles.PARAGRAPH, "fo:text-align"))?.let { css.append(it) }
        css.append("font-size:${px(size)};")
        if (color != null && "color:" !in css) css.append("color:$color;")
        if (marker != null) css.append("padding-left:${px(size * (0.9f + level * 1.2f))};text-indent:${px(-size * 0.9f)};")
        out.raw("<p style=\"$css\">")
        marker?.let { out.raw("<span class=\"bu\" style=\"min-width:${px(size * 0.9f)}\">").text(it).raw("</span>") }
        val before = out.length
        inline(p.children, size, out)
        if (out.length == before && marker == null) out.raw("<br>")
        out.raw("</p>")
    }

    private fun inline(nodes: List<Any>, parentPt: Float, out: HtmlBuilder) {
        for (node in nodes) {
            if (node is String) {
                out.text(node.replace('\n', ' ').replace('\r', ' ').replace('\t', ' '))
                continue
            }
            val el = node as XmlElement
            when (el.name) {
                "text:span" -> {
                    val styleName = el.attr("text:style-name")
                    val size = styles.fontSizePt("text", styleName, parentPt)
                    val css = styles.textCss("text", styleName, parentPt).replace(SIZE, "") + (size?.let { "font-size:${px(it)};" } ?: "")
                    if (css.isNotEmpty()) out.raw("<span style=\"$css\">")
                    inline(el.children, size ?: parentPt, out)
                    if (css.isNotEmpty()) out.raw("</span>")
                }
                "text:a" -> {
                    val href = safeLink(el.attr("xlink:href"))
                    if (href != null) out.raw("<a href=\"").text(href).raw("\">")
                    inline(el.children, parentPt, out)
                    if (href != null) out.raw("</a>")
                }
                "text:s" -> out.raw("&#160;".repeat((el.attr("text:c")?.toIntOrNull() ?: 1).coerceIn(1, 100)))
                "text:tab" -> out.raw("&#160;&#160;&#160;&#160;")
                "text:line-break" -> out.raw("<br>")
                "office:annotation", "text:note" -> Unit
                else -> inline(el.children, parentPt, out)
            }
        }
    }

    // endregion

    private companion object {
        const val MAX_DEPTH = 32
        val ROTATE = Regex("rotate\\s*\\(\\s*([-0-9.eE]+)\\s*\\)")
        val TRANSLATE = Regex("translate\\s*\\(\\s*([-0-9.a-z]+)\\s*[ ,]\\s*([-0-9.a-z]+)\\s*\\)")
        val SIZE = Regex("font-size:[^;]*;")
        val SAFE_PATH = Regex("^[MmLlHhVvCcSsQqTtAaZz0-9eE.,+\\- ]+$")
        val SAFE_POINTS = Regex("^[0-9eE.,+\\- ]+$")

        /** OpenDocument enhanced-geometry types mapped to the DrawingML preset names. */
        val ODF_SHAPES = mapOf(
            "isosceles-triangle" to "triangle", "right-triangle" to "rtTriangle", "diamond" to "diamond",
            "flowchart-decision" to "diamond", "parallelogram" to "parallelogram", "trapezoid" to "trapezoid",
            "pentagon" to "pentagon", "hexagon" to "hexagon", "octagon" to "octagon", "right-arrow" to "rightArrow",
            "left-arrow" to "leftArrow", "up-arrow" to "upArrow", "down-arrow" to "downArrow", "star5" to "star5",
            "cross" to "plus", "chevron" to "chevron", "pentagon-right" to "homePlate",
        ).mapKeys { it.key.lowercase(Locale.ROOT) }
    }
}
