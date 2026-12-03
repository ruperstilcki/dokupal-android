package com.example.dokuflow.office

import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

internal data class Rgba(val r: Int, val g: Int, val b: Int, val a: Float = 1f) {
    fun css(): String = if (a >= 0.995f) "#%02X%02X%02X".format(Locale.ROOT, r, g, b) else "rgba($r,$g,$b,${num(a)})"

    fun withAlpha(alpha: Float) = copy(a = alpha.coerceIn(0f, 1f))

    /** Moves lightness: [mod] multiplies it, [off] is added (both as 0..1 fractions). */
    fun adjustLightness(mod: Float = 1f, off: Float = 0f): Rgba {
        val (h, s, l) = toHsl()
        return fromHsl(h, s, (l * mod + off).coerceIn(0f, 1f), a)
    }

    /** Excel's tint: negative darkens, positive lightens towards white. */
    fun excelTint(tint: Float): Rgba {
        val (h, s, l) = toHsl()
        val nl = if (tint < 0) l * (1 + tint) else l + (1 - l) * tint
        return fromHsl(h, s, nl.coerceIn(0f, 1f), a)
    }

    fun mix(other: Rgba, amount: Float): Rgba = Rgba(
        (r + (other.r - r) * amount).roundToInt().coerceIn(0, 255),
        (g + (other.g - g) * amount).roundToInt().coerceIn(0, 255),
        (b + (other.b - b) * amount).roundToInt().coerceIn(0, 255),
        a,
    )

    private fun toHsl(): Triple<Float, Float, Float> {
        val rf = r / 255f
        val gf = g / 255f
        val bf = b / 255f
        val mx = max(rf, max(gf, bf))
        val mn = min(rf, min(gf, bf))
        val l = (mx + mn) / 2
        if (mx == mn) return Triple(0f, 0f, l)
        val d = mx - mn
        val s = if (l > 0.5f) d / (2 - mx - mn) else d / (mx + mn)
        val h = when (mx) {
            rf -> (gf - bf) / d + (if (gf < bf) 6 else 0)
            gf -> (bf - rf) / d + 2
            else -> (rf - gf) / d + 4
        } / 6
        return Triple(h, s, l)
    }

    companion object {
        val BLACK = Rgba(0, 0, 0)
        val WHITE = Rgba(255, 255, 255)

        fun parse(hex: String?): Rgba? {
            val color = hexColor(hex) ?: return null
            val v = color.substring(1).toInt(16)
            return Rgba(v shr 16 and 0xFF, v shr 8 and 0xFF, v and 0xFF)
        }

        fun fromHsl(h: Float, s: Float, l: Float, a: Float = 1f): Rgba {
            if (s == 0f) {
                val v = (l * 255).roundToInt()
                return Rgba(v, v, v, a)
            }
            val q = if (l < 0.5f) l * (1 + s) else l + s - l * s
            val p = 2 * l - q
            fun hue(tIn: Float): Int {
                var t = tIn
                if (t < 0) t += 1
                if (t > 1) t -= 1
                val v = when {
                    t < 1f / 6 -> p + (q - p) * 6 * t
                    t < 1f / 2 -> q
                    t < 2f / 3 -> p + (q - p) * (2f / 3 - t) * 6
                    else -> p
                }
                return (v * 255).roundToInt().coerceIn(0, 255)
            }
            return Rgba(hue(h + 1f / 3), hue(h), hue(h - 1f / 3), a)
        }
    }
}

/** The color scheme (and fonts) of a DrawingML theme part. */
internal class Theme(val colors: Map<String, Rgba>, val majorFont: String?, val minorFont: String?) {
    companion object {
        val EMPTY = Theme(emptyMap(), null, null)

        fun parse(root: XmlElement?): Theme {
            val elements = root?.child("a:themeElements") ?: return EMPTY
            val colors = HashMap<String, Rgba>()
            elements.child("a:clrScheme")?.elements?.forEach { slot ->
                val name = slot.name.removePrefix("a:")
                val value = slot.child("a:srgbClr")?.attr("val") ?: slot.child("a:sysClr")?.attr("lastClr")
                Rgba.parse(value)?.let { colors[name] = it }
            }
            val fonts = elements.child("a:fontScheme")
            return Theme(
                colors = colors,
                majorFont = fonts?.path("a:majorFont", "a:latin")?.attr("typeface"),
                minorFont = fonts?.path("a:minorFont", "a:latin")?.attr("typeface"),
            )
        }
    }
}

/** Resolves DrawingML color elements (sRGB, scheme, system, preset) including their modifiers. */
internal class ColorResolver(private val theme: Theme, private val colorMap: Map<String, String> = DEFAULT_COLOR_MAP) {

    fun withColorMap(map: Map<String, String>) = ColorResolver(theme, map)

    /** Color of a fill-like container such as a:solidFill or a:fgClr (its first color child). */
    fun fill(container: XmlElement?, placeholder: Rgba? = null): Rgba? =
        container?.elements?.firstNotNullOfOrNull { color(it, placeholder) }

    fun color(element: XmlElement, placeholder: Rgba? = null): Rgba? {
        var base = when (element.name) {
            "a:srgbClr" -> Rgba.parse(element.attr("val"))
            "a:sysClr" -> Rgba.parse(element.attr("lastClr")) ?: systemColor(element.attr("val"))
            "a:schemeClr" -> scheme(element.attr("val"), placeholder)
            "a:prstClr" -> PRESET_COLORS[element.attr("val")]?.let { Rgba.parse(it) }
            "a:scrgbClr" -> {
                fun channel(key: String) = ((element.attr(key)?.toFloatOrNull() ?: 0f) / 100000f * 255).roundToInt().coerceIn(0, 255)
                Rgba(channel("r"), channel("g"), channel("b"))
            }
            "a:hslClr" -> {
                val h = (element.attr("hue")?.toFloatOrNull() ?: 0f) / 60000f / 360f
                val s = (element.attr("sat")?.toFloatOrNull() ?: 0f) / 100000f
                val l = (element.attr("lum")?.toFloatOrNull() ?: 0f) / 100000f
                Rgba.fromHsl(h, s, l)
            }
            else -> null
        } ?: return null
        var lumMod = 1f
        var lumOff = 0f
        for (mod in element.elements) {
            val v = (mod.attr("val")?.toFloatOrNull() ?: continue) / 100000f
            when (mod.name) {
                "a:lumMod" -> lumMod = v
                "a:lumOff" -> lumOff = v
                "a:tint" -> base = base.mix(Rgba.WHITE, 1 - v)
                "a:shade" -> base = base.mix(Rgba.BLACK, 1 - v)
                "a:alpha" -> base = base.withAlpha(v)
            }
        }
        if (lumMod != 1f || lumOff != 0f) base = base.adjustLightness(lumMod, lumOff)
        return base
    }

    fun scheme(name: String?, placeholder: Rgba? = null): Rgba? {
        if (name == null) return null
        if (name == "phClr") return placeholder
        val mapped = colorMap[name] ?: name
        return theme.colors[mapped]
    }

    /** SpreadsheetML colors: rgb, theme index (+ tint) or legacy palette index. */
    fun spreadsheet(element: XmlElement?): Rgba? {
        if (element == null || element.attr("auto") == "1") return null
        val tint = element.attr("tint")?.toFloatOrNull() ?: 0f
        val base = Rgba.parse(element.attr("rgb"))
            ?: element.attr("theme")?.toIntOrNull()?.let { EXCEL_THEME_ORDER.getOrNull(it) }?.let { theme.colors[it] }
            ?: element.attr("indexed")?.toIntOrNull()?.let { INDEXED_COLORS.getOrNull(it) }?.let { Rgba.parse(it) }
            ?: return null
        return if (tint != 0f) base.excelTint(tint) else base
    }

    private fun systemColor(name: String?): Rgba? = when (name) {
        "windowText", "menuText", "btnText", "captionText" -> Rgba.BLACK
        "window", "menu", "btnFace", "btnHighlight" -> Rgba.WHITE
        else -> null
    }

    companion object {
        val DEFAULT_COLOR_MAP = mapOf(
            "bg1" to "lt1", "tx1" to "dk1", "bg2" to "lt2", "tx2" to "dk2",
        )

        /** Excel numbers theme colors with light/dark swapped compared to the scheme order. */
        private val EXCEL_THEME_ORDER = listOf(
            "lt1", "dk1", "lt2", "dk2", "accent1", "accent2", "accent3", "accent4", "accent5", "accent6", "hlink", "folHlink",
        )

        private val BASE_PALETTE = listOf(
            "000000", "FFFFFF", "FF0000", "00FF00", "0000FF", "FFFF00", "FF00FF", "00FFFF",
        )

        /** The legacy 64-entry palette referenced by "indexed" colors. */
        val INDEXED_COLORS: List<String> = BASE_PALETTE + BASE_PALETTE + listOf(
            "800000", "008000", "000080", "808000", "800080", "008080", "C0C0C0", "808080",
            "9999FF", "993366", "FFFFCC", "CCFFFF", "660066", "FF8080", "0066CC", "CCCCFF",
            "000080", "FF00FF", "FFFF00", "00FFFF", "800080", "800000", "008080", "0000FF",
            "00CCFF", "CCFFFF", "CCFFCC", "FFFF99", "99CCFF", "FF99CC", "CC99FF", "FFCC99",
            "3366FF", "33CCCC", "99CC00", "FFCC00", "FF9900", "FF6600", "666699", "969696",
            "003366", "339966", "003300", "333300", "993300", "993366", "333399", "333333",
        )

        private val PRESET_COLORS = mapOf(
            "black" to "000000", "white" to "FFFFFF", "red" to "FF0000", "green" to "008000", "blue" to "0000FF",
            "yellow" to "FFFF00", "gray" to "808080", "grey" to "808080", "darkGray" to "A9A9A9", "lightGray" to "D3D3D3",
            "orange" to "FFA500", "purple" to "800080", "navy" to "000080", "cyan" to "00FFFF", "magenta" to "FF00FF",
            "darkBlue" to "00008B", "darkRed" to "8B0000", "darkGreen" to "006400", "silver" to "C0C0C0",
        )

        /** Word's highlight names. */
        val HIGHLIGHT_COLORS = mapOf(
            "yellow" to "#FFFF00", "green" to "#00FF00", "cyan" to "#00FFFF", "magenta" to "#FF00FF",
            "blue" to "#0000FF", "red" to "#FF0000", "darkBlue" to "#000080", "darkCyan" to "#008080",
            "darkGreen" to "#008000", "darkMagenta" to "#800080", "darkRed" to "#800000", "darkYellow" to "#808000",
            "darkGray" to "#808080", "lightGray" to "#C0C0C0", "black" to "#000000", "white" to "#FFFFFF",
        )
    }
}
