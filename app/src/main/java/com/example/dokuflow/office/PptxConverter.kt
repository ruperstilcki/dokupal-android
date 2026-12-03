package com.example.dokuflow.office

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** Slides as absolutely positioned HTML, in slide points (1 CSS px = 1 pt). */
internal class ConvertedSlides(val body: String, val width: Float, val height: Float, val truncated: Boolean)

/**
 * PowerPoint (.pptx) to HTML slides. Each slide keeps its layout: shapes, text with inherited
 * placeholder styles, pictures (with cropping), tables, connectors, custom shapes and the
 * pre-rendered SmartArt drawing. Charts, media and animations are not rendered.
 */
internal class PptxConverter(private val pkg: OfficePackage, private val labels: OfficeLabels) {

    private class Master(val path: String, val root: XmlElement, val theme: Theme, val colorMap: Map<String, String>)

    private class Layout(val path: String, val root: XmlElement, val master: Master?)

    /** Affine map from shape coordinates (EMU) to slide points; groups nest these. */
    private data class Transform(val sx: Float = 1f / EMU_PER_PT, val ox: Float = 0f, val sy: Float = 1f / EMU_PER_PT, val oy: Float = 0f) {
        fun x(v: Float) = v * sx + ox
        fun y(v: Float) = v * sy + oy
    }

    private class Box(val x: Float, val y: Float, val w: Float, val h: Float, val rotation: Float, val flipH: Boolean, val flipV: Boolean)

    private class Ctx(
        val part: String,
        val colors: ColorResolver,
        val theme: Theme,
        val layout: Layout?,
        val master: Master?,
        val transform: Transform,
    ) {
        fun with(transform: Transform) = Ctx(part, colors, theme, layout, master, transform)
        fun inPart(part: String) = Ctx(part, colors, theme, layout, master, transform)
    }

    /** Where paragraph and run defaults of one text body come from, most specific first. */
    private class TextStyles(
        val own: XmlElement?,
        val inherited: List<XmlElement?>,
        val fontRefColor: Rgba?,
        val fontScale: Float,
        val lineReduction: Float,
    ) {
        fun levels(level: Int): Pair<XmlElement?, List<XmlElement>> {
            val key = "a:lvl${level}pPr"
            return own?.child(key) to inherited.mapNotNull { it?.child(key) }
        }
    }

    private val masters = HashMap<String, Master?>()
    private val layouts = HashMap<String, Layout?>()
    private var slideWidth = 960f
    private var slideHeight = 540f
    private var defaultTextStyle: XmlElement? = null

    fun convert(): ConvertedSlides {
        val presentationPath = pkg.relationshipOfType("", "officeDocument")?.target ?: "ppt/presentation.xml"
        val presentation = pkg.element(presentationPath) ?: throw OfficeException(OfficeException.Reason.DAMAGED)
        presentation.child("p:sldSz")?.let { size ->
            size.attr("cx")?.toFloatOrNull()?.let { slideWidth = (it / EMU_PER_PT).coerceIn(72f, 4000f) }
            size.attr("cy")?.toFloatOrNull()?.let { slideHeight = (it / EMU_PER_PT).coerceIn(72f, 4000f) }
        }
        defaultTextStyle = presentation.child("p:defaultTextStyle")
        val out = HtmlBuilder()
        var truncated = false
        out.raw("<div class=\"deck\">")
        try {
            val ids = presentation.child("p:sldIdLst")?.children("p:sldId").orEmpty()
            for ((index, id) in ids.withIndex()) {
                val rel = pkg.relationship(presentationPath, id.attr("r:id")) ?: continue
                slide(rel.target, index + 1, out)
            }
            if (ids.isEmpty()) out.raw("<div class=\"cap\">").text(labels.emptyDocument).raw("</div>")
        } catch (_: HtmlLimitReached) {
            truncated = true
        }
        out.end("</div>")
        return ConvertedSlides(out.toString(), slideWidth, slideHeight, truncated)
    }

    // region Parts

    private fun master(path: String): Master? = masters.getOrPut(path) {
        val root = pkg.element(path) ?: return@getOrPut null
        val theme = pkg.relationshipOfType(path, "theme")?.let { Theme.parse(pkg.element(it.target)) } ?: Theme.EMPTY
        Master(path, root, theme, colorMap(root.child("p:clrMap")) ?: ColorResolver.DEFAULT_COLOR_MAP)
    }

    private fun layout(path: String): Layout? = layouts.getOrPut(path) {
        val root = pkg.element(path) ?: return@getOrPut null
        Layout(path, root, pkg.relationshipOfType(path, "slideMaster")?.let { master(it.target) })
    }

    private fun colorMap(el: XmlElement?): Map<String, String>? {
        el ?: return null
        val keys = listOf("bg1", "tx1", "bg2", "tx2", "accent1", "accent2", "accent3", "accent4", "accent5", "accent6", "hlink", "folHlink")
        return keys.mapNotNull { k -> el.attr(k)?.let { k to it } }.toMap().ifEmpty { null }
    }

    // endregion

    private fun slide(path: String, number: Int, out: HtmlBuilder) {
        val root = pkg.element(path) ?: return
        val layout = pkg.relationshipOfType(path, "slideLayout")?.let { layout(it.target) }
        val master = layout?.master
        val theme = master?.theme ?: Theme.EMPTY
        val map = root.path("p:clrMapOvr", "a:overrideClrMapping")?.let { colorMap(it) }
            ?: layout?.root?.path("p:clrMapOvr", "a:overrideClrMapping")?.let { colorMap(it) }
            ?: master?.colorMap ?: ColorResolver.DEFAULT_COLOR_MAP
        val colors = ColorResolver(theme, map)
        val base = Ctx(path, colors, theme, layout, master, Transform())

        out.raw("<div class=\"cap\">").text(labels.slide.format(number)).raw("</div>")
        val background = background(root, base) ?: layout?.let { background(it.root, base.inPart(it.path)) }
            ?: master?.let { background(it.root, base.inPart(it.path)) } ?: "background:#FFFFFF;"
        out.raw("<section class=\"slide\" style=\"width:${px(slideWidth)};height:${px(slideHeight)};$background\">")
        if (root.attr("showMasterSp") != "0") {
            if (master != null && layout?.root?.attr("showMasterSp") != "0") {
                master.root.path("p:cSld", "p:spTree")?.let { shapes(it, base.inPart(master.path), true, out, 0) }
            }
            layout?.root?.path("p:cSld", "p:spTree")?.let { shapes(it, base.inPart(layout.path), true, out, 0) }
        }
        root.path("p:cSld", "p:spTree")?.let { shapes(it, base, false, out, 0) }
        out.raw("</section>")
    }

    private fun background(root: XmlElement, ctx: Ctx): String? {
        val bg = root.path("p:cSld", "p:bg") ?: return null
        bg.child("p:bgPr")?.let { return fillCss(it, ctx, null) }
        bg.child("p:bgRef")?.let { ref -> ctx.colors.fill(ref)?.let { return "background:${it.css()};" } }
        return null
    }

    private fun shapes(tree: XmlElement, ctx: Ctx, decorationsOnly: Boolean, out: HtmlBuilder, depth: Int) {
        if (depth > MAX_DEPTH) return
        for (el in tree.elements) {
            if (isHidden(el)) continue
            when (el.name) {
                "p:sp" -> if (!(decorationsOnly && placeholderOf(el) != null)) shape(el, ctx, out)
                "p:pic" -> if (!(decorationsOnly && placeholderOf(el) != null)) picture(el, ctx, out, null)
                "p:grpSp" -> group(el, ctx, decorationsOnly, out, depth)
                "p:graphicFrame" -> if (!decorationsOnly) graphicFrame(el, ctx, out, depth)
                "p:cxnSp" -> connector(el, ctx, out)
                ALTERNATE_CONTENT -> shapes(el, ctx, decorationsOnly, out, depth + 1)
            }
        }
    }

    private fun isHidden(el: XmlElement): Boolean =
        el.elements.firstOrNull { it.name.startsWith("p:nv") }?.child("p:cNvPr")?.attr("hidden") in setOf("1", "true")

    private fun group(group: XmlElement, ctx: Ctx, decorationsOnly: Boolean, out: HtmlBuilder, depth: Int) {
        val xfrm = group.path("p:grpSpPr", "a:xfrm")
        val t = ctx.transform
        val transform = if (xfrm == null) {
            t
        } else {
            val off = xfrm.child("a:off")
            val ext = xfrm.child("a:ext")
            val chOff = xfrm.child("a:chOff")
            val chExt = xfrm.child("a:chExt")
            fun f(e: XmlElement?, k: String) = e?.attr(k)?.toFloatOrNull() ?: 0f
            val scaleX = f(chExt, "cx").let { if (it == 0f) 1f else f(ext, "cx") / it }
            val scaleY = f(chExt, "cy").let { if (it == 0f) 1f else f(ext, "cy") / it }
            Transform(
                sx = t.sx * scaleX,
                ox = t.x(f(off, "x") - f(chOff, "x") * scaleX),
                sy = t.sy * scaleY,
                oy = t.y(f(off, "y") - f(chOff, "y") * scaleY),
            )
        }
        shapes(group, ctx.with(transform), decorationsOnly, out, depth + 1)
    }

    // region Placeholders

    private fun placeholderOf(el: XmlElement): XmlElement? =
        el.elements.firstOrNull { it.name.startsWith("p:nv") }?.path("p:nvPr", "p:ph")

    private fun masterType(ph: XmlElement): String = when (val type = ph.attr("type") ?: "body") {
        "ctrTitle", "title" -> "title"
        "dt", "ftr", "sldNum", "hdr" -> type
        else -> "body"
    }

    private fun findPlaceholder(root: XmlElement?, ph: XmlElement, matchIndex: Boolean): XmlElement? {
        val tree = root?.path("p:cSld", "p:spTree") ?: return null
        val candidates = tree.descendants().filter { it.name == "p:sp" || it.name == "p:pic" }.toList()
        if (matchIndex) {
            ph.attr("idx")?.let { idx -> candidates.firstOrNull { placeholderOf(it)?.attr("idx") == idx }?.let { return it } }
        }
        val type = masterType(ph)
        val exactType = ph.attr("type")
        if (exactType != null) candidates.firstOrNull { placeholderOf(it)?.attr("type") == exactType }?.let { return it }
        return candidates.firstOrNull { c -> placeholderOf(c)?.let { masterType(it) } == type }
    }

    /** The layout and master shapes a placeholder inherits from (only for slide-level shapes). */
    private fun inheritance(el: XmlElement, ctx: Ctx): Pair<XmlElement?, XmlElement?> {
        val ph = placeholderOf(el) ?: return null to null
        if (ctx.layout == null) return null to null
        val layoutShape = findPlaceholder(ctx.layout.root, ph, true)
        val masterShape = findPlaceholder(ctx.master?.root, layoutShape?.let { placeholderOf(it) } ?: ph, false)
        return layoutShape to masterShape
    }

    // endregion

    // region Geometry

    private fun box(xfrm: XmlElement?, t: Transform): Box? {
        xfrm ?: return null
        val off = xfrm.child("a:off") ?: return null
        val ext = xfrm.child("a:ext") ?: return null
        val x = off.attr("x")?.toFloatOrNull() ?: 0f
        val y = off.attr("y")?.toFloatOrNull() ?: 0f
        val cx = ext.attr("cx")?.toFloatOrNull() ?: 0f
        val cy = ext.attr("cy")?.toFloatOrNull() ?: 0f
        return Box(
            x = t.x(x), y = t.y(y), w = cx * t.sx, h = cy * t.sy,
            rotation = (xfrm.attr("rot")?.toFloatOrNull() ?: 0f) / 60000f,
            flipH = xfrm.attr("flipH") in setOf("1", "true"),
            flipV = xfrm.attr("flipV") in setOf("1", "true"),
        )
    }

    private fun shapeBox(el: XmlElement, ctx: Ctx, inherited: Pair<XmlElement?, XmlElement?>): Box? {
        val own = el.path("p:spPr", "a:xfrm")
        // Inherited positions are in slide coordinates; they never pass through a group transform.
        return box(own, ctx.transform)
            ?: box(inherited.first?.path("p:spPr", "a:xfrm"), Transform())
            ?: box(inherited.second?.path("p:spPr", "a:xfrm"), Transform())
    }

    private fun boxCss(box: Box, extra: String = ""): String {
        val css = StringBuilder("left:${px(box.x)};top:${px(box.y)};width:${px(max(box.w, 0f))};height:${px(max(box.h, 0f))};")
        if (box.rotation != 0f) css.append("transform:rotate(${num(box.rotation)}deg);")
        css.append(extra)
        return css.toString()
    }

    private fun geometryCss(spPr: XmlElement?, box: Box): String {
        val geom = spPr?.child("a:prstGeom") ?: return ""
        return when (geom.attr("prst")) {
            "roundRect", "flowChartAlternateProcess" -> {
                val adj = geom.path("a:avLst")?.children("a:gd")?.firstOrNull()?.attr("fmla")?.removePrefix("val ")?.toFloatOrNull() ?: 16667f
                "border-radius:${px(min(box.w, box.h) * (adj / 100000f).coerceIn(0f, 0.5f))};"
            }
            "ellipse", "flowChartConnector" -> "border-radius:50%;"
            "flowChartTerminator" -> "border-radius:${px(box.h / 2)};"
            else -> PRESET_CLIP_PATHS[geom.attr("prst")]?.let { "clip-path:polygon($it);" } ?: ""
        }
    }

    // endregion

    // region Fill and line

    private fun fillCss(container: XmlElement?, ctx: Ctx, placeholder: Rgba?): String? {
        container ?: return null
        for (el in container.elements) {
            when (el.name) {
                "a:noFill" -> return "background:transparent;"
                "a:solidFill" -> return ctx.colors.fill(el, placeholder)?.let { "background:${it.css()};" }
                "a:gradFill" -> return gradient(el, ctx, placeholder)
                "a:pattFill" -> return ctx.colors.fill(el.child("a:fgClr"), placeholder)?.let { "background:${it.css()};" }
                "a:blipFill" -> {
                    val rel = pkg.relationship(ctx.part, el.child("a:blip")?.attr("r:embed")) ?: return null
                    if (rel.external || !isDisplayableImage(rel.target)) return null
                    return "background:url('${OfficeHtml.resourceUrl(rel.target)}') center/100% 100% no-repeat;"
                }
            }
        }
        return null
    }

    private fun gradient(grad: XmlElement, ctx: Ctx, placeholder: Rgba?): String? {
        val stops = grad.child("a:gsLst")?.children("a:gs").orEmpty().mapNotNull { gs ->
            val color = ctx.colors.fill(gs, placeholder) ?: return@mapNotNull null
            ((gs.attr("pos")?.toFloatOrNull() ?: 0f) / 1000f) to color
        }.sortedBy { it.first }
        if (stops.isEmpty()) return null
        if (stops.size == 1) return "background:${stops[0].second.css()};"
        val list = stops.joinToString(",") { "${it.second.css()} ${num(it.first)}%" }
        return if (grad.child("a:path") != null) {
            "background:radial-gradient(circle,$list);"
        } else {
            val angle = (grad.child("a:lin")?.attr("ang")?.toFloatOrNull() ?: 0f) / 60000f + 90f
            "background:linear-gradient(${num(angle)}deg,$list);"
        }
    }

    /** CSS color and width of a shape outline, or null when it has none. */
    private fun line(spPr: XmlElement?, style: XmlElement?, ctx: Ctx): Pair<String, Float>? {
        val ln = spPr?.child("a:ln")
        if (ln?.child("a:noFill") != null) return null
        val color = ln?.child("a:solidFill")?.let { ctx.colors.fill(it) }
            ?: ln?.child("a:gradFill")?.let { g -> g.child("a:gsLst")?.child("a:gs")?.let { ctx.colors.fill(it) } }
            ?: style?.child("a:lnRef")?.takeIf { (it.attr("idx")?.toIntOrNull() ?: 0) > 0 }?.let { ctx.colors.fill(it) }
            ?: return null
        val width = ln?.attr("w")?.toFloatOrNull()?.let { it / EMU_PER_PT } ?: 0.75f
        return color.css() to width.coerceIn(0.5f, 40f)
    }

    // endregion

    private fun shape(sp: XmlElement, ctx: Ctx, out: HtmlBuilder) {
        val inherited = inheritance(sp, ctx)
        val box = shapeBox(sp, ctx, inherited) ?: return
        val spPr = sp.child("p:spPr")
        val style = sp.child("p:style")
        val preset = spPr?.child("a:prstGeom")?.attr("prst")
        if (preset == "line" || preset?.contains("Connector") == true) {
            lineShape(box, line(spPr, style, ctx), out)
            return
        }
        val placeholderFill = style?.child("a:fillRef")?.takeIf { (it.attr("idx")?.toIntOrNull() ?: 0) > 0 }?.let { ctx.colors.fill(it) }
        val custom = spPr?.child("a:custGeom")
        val fill = fillCss(spPr, ctx, placeholderFill)
            ?: fillCss(inherited.first?.child("p:spPr"), ctx, null)
            ?: placeholderFill?.let { "background:${it.css()};" }
        val outline = line(spPr, style, ctx)
        val css = StringBuilder()
        if (custom == null) {
            fill?.let { css.append(it) }
            outline?.let { (color, width) -> css.append("border:${px(width)} solid $color;") }
            css.append(geometryCss(spPr, box))
        }
        out.raw("<div class=\"sp\" style=\"${boxCss(box, css.toString())}\">")
        if (custom != null) customGeometry(custom, fill, outline, out)
        sp.child("p:txBody")?.let { body ->
            textBody(body, textStyles(sp, body, inherited, ctx, style), bodyProperties(body, inherited), ctx, out, if (custom == null) outline?.second ?: 0f else 0f)
        }
        out.raw("</div>")
    }

    private fun lineShape(box: Box, outline: Pair<String, Float>?, out: HtmlBuilder) {
        val (color, width) = outline ?: ("#000000" to 0.75f)
        val x1 = if (box.flipH) box.w else 0f
        val x2 = if (box.flipH) 0f else box.w
        val y1 = if (box.flipV) box.h else 0f
        val y2 = if (box.flipV) 0f else box.h
        // A zero-height (horizontal) or zero-width line box would disable SVG rendering entirely.
        val size = "width:${px(maxOf(box.w, 1f))};height:${px(maxOf(box.h, 1f))}"
        out.raw("<div class=\"sp\" style=\"${boxCss(box)}\"><svg style=\"$size\"><line x1=\"${num(x1)}\" y1=\"${num(y1)}\" x2=\"${num(x2)}\" y2=\"${num(y2)}\" stroke=\"$color\" stroke-width=\"${num(width)}\"/></svg></div>")
    }

    private fun connector(cxn: XmlElement, ctx: Ctx, out: HtmlBuilder) {
        val box = box(cxn.path("p:spPr", "a:xfrm"), ctx.transform) ?: return
        lineShape(box, line(cxn.child("p:spPr"), cxn.child("p:style"), ctx), out)
    }

    /** Freeform shapes as SVG paths in their own coordinate space, stretched to the shape box. */
    private fun customGeometry(geometry: XmlElement, fill: String?, outline: Pair<String, Float>?, out: HtmlBuilder) {
        val fillColor = fill?.let { FILL_COLOR.find(it)?.groupValues?.get(1) } ?: "none"
        for (path in geometry.child("a:pathLst")?.children("a:path").orEmpty()) {
            val w = path.attr("w")?.toFloatOrNull()?.takeIf { it > 0 } ?: continue
            val h = path.attr("h")?.toFloatOrNull()?.takeIf { it > 0 } ?: continue
            val d = StringBuilder()
            var cx = 0f
            var cy = 0f
            var valid = true
            for (cmd in path.elements) {
                val points = cmd.children("a:pt").map { pt ->
                    val x = pt.attr("x")?.toFloatOrNull()
                    val y = pt.attr("y")?.toFloatOrNull()
                    if (x == null || y == null) valid = false
                    (x ?: 0f) to (y ?: 0f)
                }
                if (!valid) break
                when (cmd.name) {
                    "a:moveTo" -> points.firstOrNull()?.let { d.append("M${num(it.first)} ${num(it.second)}"); cx = it.first; cy = it.second }
                    "a:lnTo" -> points.firstOrNull()?.let { d.append("L${num(it.first)} ${num(it.second)}"); cx = it.first; cy = it.second }
                    "a:cubicBezTo" -> if (points.size == 3) {
                        d.append("C").append(points.joinToString(" ") { "${num(it.first)} ${num(it.second)}" })
                        cx = points[2].first
                        cy = points[2].second
                    }
                    "a:quadBezTo" -> if (points.size == 2) {
                        d.append("Q").append(points.joinToString(" ") { "${num(it.first)} ${num(it.second)}" })
                        cx = points[1].first
                        cy = points[1].second
                    }
                    "a:arcTo" -> {
                        val wr = cmd.attr("wR")?.toFloatOrNull() ?: 0f
                        val hr = cmd.attr("hR")?.toFloatOrNull() ?: 0f
                        val start = Math.toRadians((cmd.attr("stAng")?.toDoubleOrNull() ?: 0.0) / 60000.0)
                        val sweep = Math.toRadians((cmd.attr("swAng")?.toDoubleOrNull() ?: 0.0) / 60000.0)
                        val centerX = cx - wr * cos(start).toFloat()
                        val centerY = cy - hr * sin(start).toFloat()
                        val ex = centerX + wr * cos(start + sweep).toFloat()
                        val ey = centerY + hr * sin(start + sweep).toFloat()
                        val large = if (abs(sweep) > Math.PI) 1 else 0
                        val dir = if (sweep > 0) 1 else 0
                        d.append("A${num(wr)} ${num(hr)} 0 $large $dir ${num(ex)} ${num(ey)}")
                        cx = ex
                        cy = ey
                    }
                    "a:close" -> d.append("Z")
                }
            }
            if (!valid || d.isEmpty()) continue
            val pathFill = if (path.attr("fill") == "none") "none" else fillColor
            val stroke = if (path.attr("stroke") in setOf("0", "false") || outline == null) "none" else outline.first
            out.raw("<svg viewBox=\"0 0 ${num(w)} ${num(h)}\" preserveAspectRatio=\"none\"><path d=\"$d\" fill=\"$pathFill\" stroke=\"$stroke\"")
            outline?.let { out.raw(" stroke-width=\"${num(it.second)}\" vector-effect=\"non-scaling-stroke\"") }
            out.raw("/></svg>")
        }
    }

    private fun picture(pic: XmlElement, ctx: Ctx, out: HtmlBuilder, frameBox: Box?) {
        val inherited = inheritance(pic, ctx)
        val box = frameBox ?: shapeBox(pic, ctx, inherited) ?: return
        val blipFill = pic.child("p:blipFill")
        val rel = pkg.relationship(ctx.part, blipFill?.child("a:blip")?.attr("r:embed"))
        if (rel == null || rel.external || !isDisplayableImage(rel.target) || !pkg.has(rel.target)) {
            placeholderBox(box, labels.image, out)
            return
        }
        val crop = blipFill?.child("a:srcRect")
        fun c(k: String) = ((crop?.attr(k)?.toFloatOrNull() ?: 0f) / 100000f).coerceIn(-1f, 0.95f)
        val l = c("l")
        val t = c("t")
        val r = c("r")
        val b = c("b")
        val width = box.w / (1 - l - r).coerceAtLeast(0.05f)
        val height = box.h / (1 - t - b).coerceAtLeast(0.05f)
        val flip = listOfNotNull("scaleX(-1)".takeIf { box.flipH }, "scaleY(-1)".takeIf { box.flipV })
        val outline = line(pic.child("p:spPr"), pic.child("p:style"), ctx)
        val extra = "overflow:hidden;" + geometryCss(pic.child("p:spPr"), box) +
            (outline?.let { "box-shadow:0 0 0 ${px(it.second)} ${it.first};" } ?: "")
        out.raw("<div class=\"sp\" style=\"${boxCss(box, extra)}\"><img alt=\"\" src=\"").text(OfficeHtml.resourceUrl(rel.target))
            .raw("\" style=\"left:${px(-l * width)};top:${px(-t * height)};width:${px(width)};height:${px(height)};")
        if (flip.isNotEmpty()) out.raw("transform:${flip.joinToString(" ")};")
        out.raw("\"></div>")
    }

    private fun placeholderBox(box: Box, label: String, out: HtmlBuilder) {
        out.raw("<div class=\"ph\" style=\"${boxCss(box)}\">").text(label).raw("</div>")
    }

    private fun graphicFrame(frame: XmlElement, ctx: Ctx, out: HtmlBuilder, depth: Int) {
        val inherited = inheritance(frame, ctx)
        val box = box(frame.child("p:xfrm"), ctx.transform)
            ?: box(inherited.first?.child("p:xfrm") ?: inherited.first?.path("p:spPr", "a:xfrm"), Transform())
            ?: return
        val data = frame.path("a:graphic", "a:graphicData") ?: return
        val uri = data.attr("uri").orEmpty()
        when {
            data.child("a:tbl") != null -> table(data.child("a:tbl")!!, box, ctx, out)
            uri.endsWith("/chart") || data.child("c:chart") != null -> placeholderBox(box, labels.chart, out)
            uri.endsWith("/diagram") -> smartArt(data, box, ctx, out, depth)
            else -> {
                val fallback = data.descendants().firstOrNull { it.name == "p:pic" }
                if (fallback != null) picture(fallback, ctx, out, box) else placeholderBox(box, labels.embeddedObject, out)
            }
        }
    }

    private fun smartArt(data: XmlElement, box: Box, ctx: Ctx, out: HtmlBuilder, depth: Int) {
        val dataPath = pkg.relationship(ctx.part, data.child("dgm:relIds")?.attr("r:dm"))?.target
        val drawingPath = dataPath?.let { path ->
            val folder = path.substringBeforeLast('/', "")
            val file = path.substringAfterLast('/')
            "$folder/${file.replace("data", "drawing")}"
        }?.takeIf { pkg.has(it) }
            ?: pkg.relationshipsOfType(ctx.part, "diagramDrawing").firstOrNull()?.target
        val tree = drawingPath?.let { pkg.element(it) }?.child("p:spTree")
        if (tree == null) {
            placeholderBox(box, labels.embeddedObject, out)
            return
        }
        val transform = Transform(sx = 1f / EMU_PER_PT, ox = box.x, sy = 1f / EMU_PER_PT, oy = box.y)
        shapes(tree, Ctx(drawingPath, ctx.colors, ctx.theme, null, null, transform), false, out, depth + 1)
    }

    private fun table(tbl: XmlElement, box: Box, ctx: Ctx, out: HtmlBuilder) {
        val widths = tbl.child("a:tblGrid")?.children("a:gridCol").orEmpty().map { (it.attr("w")?.toFloatOrNull() ?: 0f) / EMU_PER_PT }
        val props = tbl.child("a:tblPr")
        val firstRow = props?.attr("firstRow") in setOf("1", "true")
        val banded = props?.attr("bandRow") in setOf("1", "true")
        val defaultStyle = props?.child("a:tableStyleId")?.text()?.trim() == MEDIUM_STYLE_2_ACCENT_1
        val accent = ctx.colors.scheme("accent1") ?: Rgba(0x44, 0x72, 0xC4)
        out.raw("<div class=\"sp\" style=\"${boxCss(box, "height:auto;")}\"><table style=\"height:auto\"><colgroup>")
        widths.forEach { out.raw("<col style=\"width:${px(it)}\">") }
        out.raw("</colgroup>")
        val styles = TextStyles(null, listOf(defaultTextStyle), null, 1f, 0f)
        for ((r, tr) in tbl.children("a:tr").withIndex()) {
            val height = (tr.attr("h")?.toFloatOrNull() ?: 0f) / EMU_PER_PT
            out.raw("<tr style=\"height:${px(height)}\">")
            for (tc in tr.children("a:tc")) {
                if (tc.attr("hMerge") in setOf("1", "true") || tc.attr("vMerge") in setOf("1", "true")) continue
                val tcPr = tc.child("a:tcPr")
                val header = firstRow && r == 0
                val css = StringBuilder()
                val fill = fillCss(tcPr, ctx, null) ?: if (defaultStyle) {
                    when {
                        header -> "background:${accent.css()};"
                        banded && (if (firstRow) r % 2 == 1 else r % 2 == 0) -> "background:${accent.mix(Rgba.WHITE, 0.6f).css()};"
                        else -> "background:${accent.mix(Rgba.WHITE, 0.8f).css()};"
                    }
                } else {
                    null
                }
                fill?.let { css.append(it) }
                if (!defaultStyle) css.append("border:1px solid #9a9a9a;")
                listOf("L" to "left", "R" to "right", "T" to "top", "B" to "bottom").forEach { (key, side) ->
                    val ln = tcPr?.child("a:ln$key") ?: return@forEach
                    if (ln.child("a:noFill") != null) {
                        css.append("border-$side:none;")
                    } else {
                        ln.child("a:solidFill")?.let { ctx.colors.fill(it) }?.let { color ->
                            val w = ((ln.attr("w")?.toFloatOrNull() ?: 12700f) / EMU_PER_PT).coerceIn(0.5f, 12f)
                            css.append("border-$side:${px(w)} solid ${color.css()};")
                        }
                    }
                }
                when (tcPr?.attr("anchor")) {
                    "ctr" -> css.append("vertical-align:middle;")
                    "b" -> css.append("vertical-align:bottom;")
                }
                if (header) css.append("font-weight:bold;")
                if (defaultStyle && header) css.append("color:#FFFFFF;")
                out.raw("<td")
                tc.attr("gridSpan")?.toIntOrNull()?.takeIf { it > 1 }?.let { out.raw(" colspan=\"$it\"") }
                tc.attr("rowSpan")?.toIntOrNull()?.takeIf { it > 1 }?.let { out.raw(" rowspan=\"$it\"") }
                out.raw(" style=\"$css\">")
                tc.child("a:txBody")?.let { body ->
                    val counters = HashMap<Int, Pair<String, Int>>()
                    body.children("a:p").forEach { paragraph(it, styles, ctx, counters, out) }
                }
                out.raw("</td>")
            }
            out.raw("</tr>")
        }
        out.raw("</table></div>")
    }

    // region Text

    private fun textStyles(sp: XmlElement, body: XmlElement, inherited: Pair<XmlElement?, XmlElement?>, ctx: Ctx, style: XmlElement?): TextStyles {
        val ph = placeholderOf(sp)
        val master = ctx.master?.root?.child("p:txStyles")
        val masterStyle = when {
            ph == null -> null
            masterType(ph) == "title" -> master?.child("p:titleStyle")
            masterType(ph) == "body" -> master?.child("p:bodyStyle")
            else -> master?.child("p:otherStyle")
        }
        val autofit = body.path("a:bodyPr", "a:normAutofit")
        return TextStyles(
            own = body.child("a:lstStyle"),
            inherited = listOf(
                inherited.first?.path("p:txBody", "a:lstStyle"),
                inherited.second?.path("p:txBody", "a:lstStyle"),
                masterStyle,
                defaultTextStyle,
            ),
            fontRefColor = style?.child("a:fontRef")?.let { ctx.colors.fill(it) },
            fontScale = (autofit?.attr("fontScale")?.toFloatOrNull() ?: 100000f) / 100000f,
            lineReduction = (autofit?.attr("lnSpcReduction")?.toFloatOrNull() ?: 0f) / 100000f,
        )
    }

    private fun bodyProperties(body: XmlElement, inherited: Pair<XmlElement?, XmlElement?>): List<XmlElement> = listOfNotNull(
        body.child("a:bodyPr"),
        inherited.first?.path("p:txBody", "a:bodyPr"),
        inherited.second?.path("p:txBody", "a:bodyPr"),
    )

    private fun textBody(body: XmlElement, styles: TextStyles, bodyPr: List<XmlElement>, ctx: Ctx, out: HtmlBuilder, border: Float) {
        fun inset(key: String, default: Float) = (bodyPr.firstNotNullOfOrNull { it.attr(key)?.toFloatOrNull() } ?: default) / EMU_PER_PT
        val anchor = when (bodyPr.firstNotNullOfOrNull { it.attr("anchor") }) {
            "ctr" -> "center"
            "b" -> "flex-end"
            else -> "flex-start"
        }
        val paragraphs = body.children("a:p")
        if (paragraphs.none { p -> p.elements.any { it.name == "a:r" || it.name == "a:fld" } }) return
        out.raw(
            "<div class=\"tx\" style=\"padding:${px(inset("tIns", 45720f) - border)} ${px(inset("rIns", 91440f) - border)} " +
                "${px(inset("bIns", 45720f) - border)} ${px(inset("lIns", 91440f) - border)};justify-content:$anchor\">",
        )
        val counters = HashMap<Int, Pair<String, Int>>()
        paragraphs.forEach { paragraph(it, styles, ctx, counters, out) }
        out.raw("</div>")
    }

    private fun paragraph(p: XmlElement, styles: TextStyles, ctx: Ctx, counters: HashMap<Int, Pair<String, Int>>, out: HtmlBuilder) {
        val pPr = p.child("a:pPr")
        val level = (pPr?.attr("lvl")?.toIntOrNull() ?: 0).coerceIn(0, 8)
        val (own, chain) = styles.levels(level + 1)
        val all = listOfNotNull(pPr, own) + chain
        fun attr(key: String) = all.firstNotNullOfOrNull { it.attr(key) }

        val runs = p.elements.filter { it.name == "a:r" || it.name == "a:fld" || it.name == "a:br" }
        val hasText = runs.any { it.child("a:t")?.text()?.isNotEmpty() == true }
        val bulletEl = all.firstNotNullOfOrNull { e -> e.elements.firstOrNull { it.name in BULLETS } }
        for (deeper in counters.keys.filter { it > level }) counters.remove(deeper)
        val firstRun = runs.firstOrNull { it.name != "a:br" }
        val firstSize = runSize(firstRun?.child("a:rPr") ?: p.child("a:endParaRPr"), own, chain, styles)
        val bullet = if (!hasText) {
            null
        } else {
            when (bulletEl?.name) {
                "a:buChar" -> ListNumbers.bullet(bulletEl.attr("char"), all.firstNotNullOfOrNull { it.child("a:buFont")?.attr("typeface") })
                "a:buAutoNum" -> {
                    val type = bulletEl.attr("type") ?: "arabicPeriod"
                    val previous = counters[level]
                    val value = if (previous != null && previous.first == type) previous.second + 1 else bulletEl.attr("startAt")?.toIntOrNull() ?: 1
                    counters[level] = type to value
                    autoNumber(type, value)
                }
                "a:buBlip" -> "•"
                else -> null
            }
        }
        if (bulletEl?.name != "a:buAutoNum" && hasText) counters.remove(level)

        val css = StringBuilder()
        when (attr("algn")) {
            "ctr" -> css.append("text-align:center;")
            "r" -> css.append("text-align:right;")
            "just", "dist" -> css.append("text-align:justify;")
        }
        val marL = (attr("marL")?.toFloatOrNull() ?: 0f) / EMU_PER_PT
        val indent = (attr("indent")?.toFloatOrNull() ?: 0f) / EMU_PER_PT
        if (marL != 0f) css.append("padding-left:${px(marL)};")
        if (bullet != null && indent != 0f) css.append("text-indent:${px(indent)};")
        val lineSpacing = all.firstNotNullOfOrNull { it.path("a:lnSpc", "a:spcPct")?.attr("val")?.toFloatOrNull() }
        val lineHeight = ((lineSpacing ?: 100000f) / 100000f * 1.2f * (1 - styles.lineReduction)).coerceIn(0.5f, 4f)
        if (abs(lineHeight - 1.2f) > 0.01f) css.append("line-height:${num(lineHeight)};")
        all.firstNotNullOfOrNull { it.path("a:spcBef", "a:spcPts")?.attr("val")?.toFloatOrNull() }?.let {
            if (it > 0) css.append("margin-top:${px(it / 100f * styles.fontScale)};")
        }
        all.firstNotNullOfOrNull { it.path("a:spcBef", "a:spcPct")?.attr("val")?.toFloatOrNull() }?.let {
            if (it > 0) css.append("margin-top:${px(it / 100000f * firstSize)};")
        }
        css.append("font-size:${px(firstSize)};")
        out.raw("<p style=\"$css\">")
        if (bullet != null) {
            val color = all.firstNotNullOfOrNull { it.child("a:buClr") }?.let { ctx.colors.fill(it) }
            val sizePct = all.firstNotNullOfOrNull { it.path("a:buSzPct")?.attr("val")?.toFloatOrNull() }?.let { it / 100000f }
            out.raw("<span class=\"bu\" style=\"min-width:${px(if (indent < 0) -indent else firstSize * 0.6f)};")
            color?.let { out.raw("color:${it.css()};") }
            sizePct?.let { out.raw("font-size:${num(it.coerceIn(0.25f, 4f))}em;") }
            out.raw("\">").text(bullet).raw("</span>")
        }
        if (!hasText) {
            out.raw("<br>")
        } else {
            for (run in runs) {
                if (run.name == "a:br") out.raw("<br>") else run(run, own, chain, styles, ctx, out)
            }
        }
        out.raw("</p>")
    }

    private fun runSize(rPr: XmlElement?, own: XmlElement?, chain: List<XmlElement>, styles: TextStyles): Float {
        val hundredths = rPr?.attr("sz")?.toFloatOrNull()
            ?: own?.child("a:defRPr")?.attr("sz")?.toFloatOrNull()
            ?: chain.firstNotNullOfOrNull { it.child("a:defRPr")?.attr("sz")?.toFloatOrNull() }
            ?: 1800f
        return (hundredths / 100f * styles.fontScale).coerceIn(1f, 400f)
    }

    private fun run(r: XmlElement, own: XmlElement?, chain: List<XmlElement>, styles: TextStyles, ctx: Ctx, out: HtmlBuilder) {
        val text = r.child("a:t")?.text() ?: return
        val rPr = r.child("a:rPr")
        val defaults = listOfNotNull(own?.child("a:defRPr")) + chain.mapNotNull { it.child("a:defRPr") }
        fun attr(key: String) = rPr?.attr(key) ?: defaults.firstNotNullOfOrNull { it.attr(key) }
        fun colorOf(el: XmlElement?) = el?.child("a:solidFill")?.let { ctx.colors.fill(it) }
            ?: el?.child("a:gradFill")?.child("a:gsLst")?.child("a:gs")?.let { ctx.colors.fill(it) }

        val link = rPr?.child("a:hlinkClick")?.attr("r:id")?.let { pkg.relationship(ctx.part, it) }
            ?.takeIf { it.external }?.let { safeLink(it.target) }
        val color = colorOf(rPr)
            ?: colorOf(own?.child("a:defRPr"))
            ?: (if (link != null) ctx.colors.scheme("hlink") else null)
            ?: styles.fontRefColor
            ?: chain.firstNotNullOfOrNull { colorOf(it.child("a:defRPr")) }
            ?: ctx.colors.scheme("tx1")
        val css = StringBuilder()
        val size = runSize(rPr, own, chain, styles)
        css.append("font-size:${px(size)};")
        color?.let { css.append("color:${it.css()};") }
        if (attr("b") in setOf("1", "true")) css.append("font-weight:bold;")
        if (attr("i") in setOf("1", "true")) css.append("font-style:italic;")
        val underline = link != null || attr("u")?.let { it != "none" } == true
        val strike = attr("strike")?.let { it != "noStrike" } == true
        if (underline || strike) {
            css.append("text-decoration:${listOfNotNull("underline".takeIf { underline }, "line-through".takeIf { strike }).joinToString(" ")};")
        }
        if (attr("cap") == "all") css.append("text-transform:uppercase;")
        if (attr("cap") == "small") css.append("font-variant:small-caps;")
        val baseline = rPr?.attr("baseline")?.toIntOrNull() ?: 0
        if (baseline > 0) css.append("vertical-align:super;font-size:${px(size * 0.7f)};")
        if (baseline < 0) css.append("vertical-align:sub;font-size:${px(size * 0.7f)};")
        val typeface = rPr?.child("a:latin")?.attr("typeface") ?: defaults.firstNotNullOfOrNull { it.child("a:latin")?.attr("typeface") }
        val font = when (typeface) {
            "+mj-lt" -> ctx.theme.majorFont
            "+mn-lt" -> ctx.theme.minorFont
            else -> typeface
        }
        cssFontFamily(font)?.let { css.append("font-family:$it;") }
        if (link != null) out.raw("<a href=\"").text(link).raw("\">")
        out.raw("<span style=\"$css\">").text(text).raw("</span>")
        if (link != null) out.raw("</a>")
    }

    private fun autoNumber(type: String, value: Int): String {
        val number = when {
            type.startsWith("alphaLc") -> ListNumbers.format(value, "lowerLetter")
            type.startsWith("alphaUc") -> ListNumbers.format(value, "upperLetter")
            type.startsWith("romanLc") -> ListNumbers.format(value, "lowerRoman")
            type.startsWith("romanUc") -> ListNumbers.format(value, "upperRoman")
            else -> value.toString()
        }
        return when {
            type.endsWith("ParenBoth") -> "($number)"
            type.endsWith("ParenR") -> "$number)"
            type.endsWith("Period") -> "$number."
            type.endsWith("Minus") -> "- $number -"
            else -> number
        }
    }

    // endregion

    private companion object {
        const val EMU_PER_PT = 12700f
        const val MAX_DEPTH = 32
        const val MEDIUM_STYLE_2_ACCENT_1 = "{5C22544A-7EE6-4342-B048-85BDC9FD1C3A}"
        val BULLETS = setOf("a:buNone", "a:buChar", "a:buAutoNum", "a:buBlip")
        val FILL_COLOR = Regex("background:(#[0-9A-F]{6}|rgba\\([^)]*\\));")
    }
}

/** CSS clip-path polygons for common preset shapes (names as in DrawingML). */
internal val PRESET_CLIP_PATHS = mapOf(
    "triangle" to "50% 0,100% 100%,0 100%",
    "rtTriangle" to "0 0,100% 100%,0 100%",
    "diamond" to "50% 0,100% 50%,50% 100%,0 50%",
    "flowChartDecision" to "50% 0,100% 50%,50% 100%,0 50%",
    "parallelogram" to "25% 0,100% 0,75% 100%,0 100%",
    "flowChartInputOutput" to "20% 0,100% 0,80% 100%,0 100%",
    "trapezoid" to "25% 0,75% 0,100% 100%,0 100%",
    "pentagon" to "50% 0,100% 38%,82% 100%,18% 100%,0 38%",
    "homePlate" to "0 0,80% 0,100% 50%,80% 100%,0 100%",
    "chevron" to "0 0,80% 0,100% 50%,80% 100%,0 100%,20% 50%",
    "hexagon" to "25% 0,75% 0,100% 50%,75% 100%,25% 100%,0 50%",
    "octagon" to "29% 0,71% 0,100% 29%,100% 71%,71% 100%,29% 100%,0 71%,0 29%",
    "rightArrow" to "0 25%,60% 25%,60% 0,100% 50%,60% 100%,60% 75%,0 75%",
    "leftArrow" to "100% 25%,40% 25%,40% 0,0 50%,40% 100%,40% 75%,100% 75%",
    "upArrow" to "25% 100%,25% 40%,0 40%,50% 0,100% 40%,75% 40%,75% 100%",
    "downArrow" to "25% 0,75% 0,75% 60%,100% 60%,50% 100%,0 60%,25% 60%",
    "star5" to "50% 0,61% 35%,98% 35%,68% 57%,79% 91%,50% 70%,21% 91%,32% 57%,2% 35%,39% 35%",
    "plus" to "35% 0,65% 0,65% 35%,100% 35%,100% 65%,65% 65%,65% 100%,35% 100%,35% 65%,0 65%,0 35%,35% 35%",
)
