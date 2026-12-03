package com.example.dokuflow.office

import java.util.Locale

/** Lengths as written in OpenDocument attributes ("2.54cm", "12pt", "0.5in"...). */
internal object OdfLength {
    private val PATTERN = Regex("^\\s*(-?[0-9]*\\.?[0-9]+(?:[eE][-+]?[0-9]+)?)\\s*(cm|mm|in|inch|pt|pc|px)?\\s*$")

    fun toPt(value: String?): Float? {
        val m = PATTERN.find(value ?: return null) ?: return null
        val n = m.groupValues[1].toFloatOrNull() ?: return null
        return when (m.groupValues[2].lowercase(Locale.ROOT)) {
            "cm" -> n * 72f / 2.54f
            "mm" -> n * 72f / 25.4f
            "in", "inch" -> n * 72f
            "pc" -> n * 12f
            "px" -> n * 0.75f
            else -> n
        }
    }

    /** CSS pixels (96 per inch) for reflowing documents. */
    fun toPx(value: String?): Float? = toPt(value)?.let { it * 4f / 3f }

    /** Whether an fo:border value such as "0.5pt solid #000000" draws a line ("none" and zero widths do not). */
    fun isVisibleBorder(value: String?): Boolean {
        val parts = value?.trim()?.lowercase(Locale.ROOT)?.split(Regex("\\s+"))?.filter { it.isNotEmpty() } ?: return false
        if (parts.isEmpty() || "none" in parts || "hidden" in parts) return false
        val width = parts.firstNotNullOfOrNull { toPt(it) }
        return width == null || width > 0f
    }
}

/**
 * The style sheets of an OpenDocument file (styles.xml plus the automatic styles of content.xml).
 * Properties are looked up along the parent chain and end at the family's default style.
 */
internal class OdfStyles {
    class Style(
        val parent: String?,
        val properties: Map<String, XmlElement>,
        val defaultOutlineLevel: Int?,
        val listStyle: String?,
        val masterPage: String?,
    )

    private val styles = HashMap<String, Style>()
    private val defaults = HashMap<String, Style>()
    val listStyles = HashMap<String, XmlElement>()
    val pageLayouts = HashMap<String, XmlElement>()
    val masterPages = HashMap<String, XmlElement>()
    private val fonts = HashMap<String, String>()

    /** Registers every style definition found directly inside [container]. */
    fun addAll(container: XmlElement?) {
        container ?: return
        for (el in container.elements) {
            when (el.name) {
                "style:style" -> {
                    val name = el.attr("style:name") ?: continue
                    styles["${el.attr("style:family")}/$name"] = parse(el)
                }
                "style:default-style" -> defaults[el.attr("style:family").orEmpty()] = parse(el)
                "text:list-style" -> el.attr("style:name")?.let { listStyles[it] = el }
                "style:page-layout" -> el.attr("style:name")?.let { name ->
                    el.child("style:page-layout-properties")?.let { pageLayouts[name] = it }
                }
                "style:master-page" -> el.attr("style:name")?.let { masterPages[it] = el }
                "style:font-face" -> {
                    val name = el.attr("style:name") ?: continue
                    el.attr("svg:font-family")?.trim('\'', '"', ' ')?.let { fonts[name] = it }
                }
            }
        }
    }

    private fun parse(el: XmlElement) = Style(
        parent = el.attr("style:parent-style-name"),
        properties = el.elements.filter { it.name.endsWith("-properties") }.associateBy { it.name },
        defaultOutlineLevel = el.attr("style:default-outline-level")?.toIntOrNull(),
        listStyle = el.attr("style:list-style-name"),
        masterPage = el.attr("style:master-page-name"),
    )

    fun style(family: String, name: String?): Style? = name?.let { styles["$family/$it"] }

    /** The style and its ancestors, then (if [includeDefault]) the family default. */
    fun chain(family: String, name: String?, includeDefault: Boolean = true): List<Style> {
        val result = ArrayList<Style>()
        var current = name
        while (current != null && result.size < 20) {
            val style = styles["$family/$current"] ?: break
            result += style
            current = style.parent
        }
        if (includeDefault) defaults[family]?.let { result += it }
        return result
    }

    /** First value of [attribute] in the [properties] element (e.g. "style:text-properties") along the chain. */
    fun property(family: String, name: String?, properties: String, attribute: String, includeDefault: Boolean = true): String? =
        chain(family, name, includeDefault).firstNotNullOfOrNull { it.properties[properties]?.attr(attribute) }

    fun fontFamily(fontName: String?): String? = fontName?.let { fonts[it] ?: it }

    /**
     * CSS for the text properties of a style chain. Sizes are em relative to [basePt] (the
     * document's normal text size); percentages are relative to the inherited size.
     */
    fun textCss(family: String, name: String?, basePt: Float, includeInherited: Boolean = true): String {
        val chain = chain(family, name).let { if (includeInherited) it else it.take(1) }
        fun value(attribute: String) = chain.firstNotNullOfOrNull { it.properties[TEXT]?.attr(attribute) }
        val css = StringBuilder()
        value("fo:font-weight")?.let { w ->
            val bold = w == "bold" || (w.toIntOrNull() ?: 400) >= 600
            css.append(if (bold) "font-weight:bold;" else "font-weight:normal;")
        }
        value("fo:font-style")?.let { css.append(if (it == "italic" || it == "oblique") "font-style:italic;" else "font-style:normal;") }
        val underline = value("style:text-underline-style")?.let { it != "none" }
        val strike = value("style:text-line-through-style")?.let { it != "none" }
        val decorations = listOfNotNull("underline".takeIf { underline == true }, "line-through".takeIf { strike == true })
        if (decorations.isNotEmpty()) css.append("text-decoration:${decorations.joinToString(" ")};")
        hexColor(value("fo:color"))?.let { css.append("color:$it;") }
        hexColor(value("fo:background-color"))?.let { css.append("background-color:$it;") }
        fontSizeEm(chain, basePt)?.let { css.append("font-size:${num(it)}em;") }
        cssFontFamily(fontFamily(value("style:font-name")))?.let { css.append("font-family:$it;") }
        when (value("fo:text-transform")) {
            "uppercase" -> css.append("text-transform:uppercase;")
            "lowercase" -> css.append("text-transform:lowercase;")
        }
        if (value("fo:font-variant") == "small-caps") css.append("font-variant:small-caps;")
        value("style:text-position")?.let { position ->
            val first = position.substringBefore(' ')
            when {
                first == "super" || first.trimEnd('%').toFloatOrNull()?.let { it > 0 } == true -> css.append("vertical-align:super;font-size:.7em;")
                first == "sub" || first.trimEnd('%').toFloatOrNull()?.let { it < 0 } == true -> css.append("vertical-align:sub;font-size:.7em;")
            }
        }
        return css.toString()
    }

    /** Font size of the chain in points, resolving percentages against ancestors and [basePt]. */
    fun fontSizePt(family: String, name: String?, basePt: Float): Float? {
        val chain = chain(family, name)
        var factor = 1f
        for (style in chain) {
            val size = style.properties[TEXT]?.attr("fo:font-size") ?: continue
            if (size.endsWith("%")) {
                factor *= (size.trimEnd('%').toFloatOrNull() ?: 100f) / 100f
            } else {
                return OdfLength.toPt(size)?.let { it * factor }
            }
        }
        return if (factor != 1f) basePt * factor else null
    }

    private fun fontSizeEm(chain: List<Style>, basePt: Float): Float? {
        val size = chain.firstNotNullOfOrNull { it.properties[TEXT]?.attr("fo:font-size") } ?: return null
        val em = if (size.endsWith("%")) {
            (size.trimEnd('%').toFloatOrNull() ?: return null) / 100f
        } else {
            (OdfLength.toPt(size) ?: return null) / basePt
        }
        return em.takeIf { it < 0.99f || it > 1.01f }?.coerceIn(0.3f, 6f)
    }

    /** CSS for paragraph properties (alignment, indentation, background). */
    fun paragraphCss(family: String, name: String?): String {
        val chain = chain(family, name)
        fun value(attribute: String) = chain.firstNotNullOfOrNull { it.properties[PARAGRAPH]?.attr(attribute) }
        val css = StringBuilder()
        alignCss(value("fo:text-align"))?.let { css.append(it) }
        OdfLength.toPt(value("fo:margin-left"))?.takeIf { it > 0.5f }?.let { css.append("margin-left:min(${pt(it)},40%);") }
        OdfLength.toPt(value("fo:text-indent"))?.takeIf { it != 0f }?.let { css.append("text-indent:${pt(it)};") }
        hexColor(value("fo:background-color"))?.let { css.append("background:$it;") }
        return css.toString()
    }

    fun breaksBefore(family: String, name: String?): Boolean =
        property(family, name, PARAGRAPH, "fo:break-before") == "page"

    companion object {
        const val TEXT = "style:text-properties"
        const val PARAGRAPH = "style:paragraph-properties"
        const val CELL = "style:table-cell-properties"
        const val GRAPHIC = "style:graphic-properties"
        const val COLUMN = "style:table-column-properties"
        const val TABLE = "style:table-properties"
        const val DRAWING_PAGE = "style:drawing-page-properties"

        fun alignCss(align: String?): String? = when (align) {
            "center" -> "text-align:center;"
            "end", "right" -> "text-align:right;"
            "justify" -> "text-align:justify;"
            "start", "left" -> "text-align:left;"
            else -> null
        }
    }
}

/** List markers of OpenDocument list styles, with counters that span the paragraphs of a list. */
internal class OdfListCounter(private val styles: OdfStyles) {
    private val counters = HashMap<String, IntArray>()

    fun reset(styleName: String?) {
        counters.remove(styleName ?: DEFAULT)
    }

    fun setNext(styleName: String?, level: Int, value: Int) {
        val values = counters.getOrPut(styleName ?: DEFAULT) { IntArray(LEVELS) { UNSET } }
        values[level.coerceIn(0, LEVELS - 1)] = value - 1
    }

    /** Advances the counter of [level] (0-based) and returns the marker text. */
    fun next(styleName: String?, level: Int, defaultBullet: String = "•"): String {
        val lvl = level.coerceIn(0, LEVELS - 1)
        val levelStyle = styles.listStyles[styleName]?.elements?.firstOrNull { it.attr("text:level")?.toIntOrNull() == lvl + 1 }
        val values = counters.getOrPut(styleName ?: DEFAULT) { IntArray(LEVELS) { UNSET } }
        val start = levelStyle?.attr("text:start-value")?.toIntOrNull() ?: 1
        values[lvl] = if (values[lvl] == UNSET) start else values[lvl] + 1
        for (deeper in lvl + 1 until LEVELS) values[deeper] = UNSET
        return when (levelStyle?.name) {
            "text:list-level-style-number" -> {
                val format = levelStyle.attr("style:num-format").orEmpty()
                if (format.isEmpty()) return ""
                val shown = (levelStyle.attr("text:display-levels")?.toIntOrNull() ?: 1).coerceIn(1, lvl + 1)
                val numbers = (lvl - shown + 1..lvl).joinToString(".") { i ->
                    ListNumbers.format(values[i].takeIf { it != UNSET } ?: 1, format)
                }
                levelStyle.attr("style:num-prefix").orEmpty() + numbers + levelStyle.attr("style:num-suffix").orEmpty()
            }
            "text:list-level-style-bullet" -> ListNumbers.bullet(levelStyle.attr("text:bullet-char"))
            else -> defaultBullet
        }
    }

    private companion object {
        const val DEFAULT = "#default"
        const val LEVELS = 10
        const val UNSET = Int.MIN_VALUE
    }
}
