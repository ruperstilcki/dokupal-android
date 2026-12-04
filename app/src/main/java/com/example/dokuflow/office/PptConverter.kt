package com.example.dokuflow.office

import kotlin.math.max
import kotlin.math.min

/**
 * PowerPoint 97-2003 (.ppt) slides to positioned HTML: shapes with solid fills and outlines, text
 * with size, weight, color, alignment and bullets, JPEG/PNG pictures, and the master's background
 * and decorations. Charts, tables, WordArt and animations are not shown.
 */
internal class PptConverter(cfb: CompoundFile, private val labels: OfficeLabels) {

    private class Rec(val offset: Int, val version: Int, val instance: Int, val type: Int, val length: Int) {
        val body get() = offset + 8
        val end get() = offset + 8 + length
    }

    private class TextBlock(val type: Int) {
        var text: String = ""
        var style: Rec? = null
    }

    private class SlideEntry(val persistRef: Int) {
        val texts = ArrayList<TextBlock>()
    }

    /** Maps a rectangle in the shape's coordinate space to slide points. */
    private data class Transform(val sx: Float, val ox: Float, val sy: Float, val oy: Float)

    private class Box(val x: Float, val y: Float, val w: Float, val h: Float)

    private class Run(val text: String, val css: String)

    private class Paragraph(
        val runs: List<Run>,
        val align: Int,
        val bullet: String?,
        val bulletColor: String?,
        val level: Int,
        val size: Float,
        val before: Float,
        val after: Float,
    )

    private class Context(val scheme: IntArray, val texts: List<TextBlock>, val master: Boolean)

    private val doc: ByteArray = cfb.stream("PowerPoint Document") ?: throw OfficeException(
        if (cfb.has("PP40") || cfb.has("Header")) OfficeException.Reason.UNSUPPORTED_VERSION else OfficeException.Reason.DAMAGED,
    )
    private val currentUser: ByteArray? = cfb.stream("Current User")
    private val pictureStream: ByteArray? = cfb.stream("Pictures")
    private val persist = HashMap<Int, Int>()
    private val blipOffsets = ArrayList<Pair<Pair<String, ByteArray>?, Int>>()
    private val blipPaths = HashMap<Int, String?>()
    private var slideWidth = 720f
    private var slideHeight = 540f
    private var imageBytes = 0L

    val images = LinkedHashMap<String, ByteArray>()

    fun convert(): ConvertedSlides {
        val document = document()
        children(document).firstOrNull { it.type == DOCUMENT_ATOM }?.let { atom ->
            slideWidth = (doc.i32(atom.body) / 8f).coerceIn(72f, 4000f)
            slideHeight = (doc.i32(atom.body + 4) / 8f).coerceIn(72f, 4000f)
        }
        children(document).firstOrNull { it.type == DRAWING_GROUP }?.let { group ->
            walk(group) { r ->
                if (r.type == OfficeArt.FBSE) blipOffsets += OfficeArt.fbse(doc, r.offset)
                r.version == 0xF
            }
        }
        val slideLists = children(document).filter { it.type == SLIDE_LIST }
        val slides = slideLists.firstOrNull { it.instance == 0 }?.let { entries(it) }.orEmpty()
        val masters = HashMap<Int, Int>()
        slideLists.firstOrNull { it.instance == 1 }?.let { list ->
            for (r in children(list)) if (r.type == SLIDE_PERSIST_ATOM) masters[doc.i32(r.body + 12)] = doc.i32(r.body)
        }

        val out = HtmlBuilder()
        var truncated = false
        out.raw("<div class=\"deck\">")
        try {
            slides.forEachIndexed { index, slide -> slide(slide, index + 1, masters, out) }
            if (slides.isEmpty()) out.raw("<div class=\"cap\">").text(labels.emptyDocument).raw("</div>")
        } catch (_: HtmlLimitReached) {
            truncated = true
        }
        out.end("</div>")
        return ConvertedSlides(out.toString(), slideWidth, slideHeight, truncated)
    }

    // region Records

    private fun rec(at: Int, limit: Int = doc.size): Rec? {
        if (at < 0 || at + 8 > limit) return null
        val length = doc.i32(at + 4)
        if (length < 0 || at + 8L + length > limit) return null
        val head = doc.u16(at)
        return Rec(at, head and 0xF, head ushr 4, doc.u16(at + 2), length)
    }

    private fun children(parent: Rec): List<Rec> {
        if (parent.version != 0xF) return emptyList()
        val result = ArrayList<Rec>()
        var p = parent.body
        while (true) {
            val r = rec(p, parent.end) ?: break
            result += r
            p = r.end
        }
        return result
    }

    /** Depth-first over [root]'s descendants; descends where [visit] returns true. */
    private fun walk(root: Rec, depth: Int = 0, visit: (Rec) -> Boolean) {
        if (depth > 16) return
        for (r in children(root)) if (visit(r)) walk(r, depth + 1, visit)
    }

    private fun child(parent: Rec, type: Int): Rec? = children(parent).firstOrNull { it.type == type }

    /** Follows the user edits from the newest to collect the persist directory; returns the document container. */
    private fun document(): Rec {
        val user = currentUser
        var edit = if (user != null && user.size >= 24) {
            if (user.i32(12) == ENCRYPTED_TOKEN) throw OfficeException(OfficeException.Reason.PROTECTED)
            user.i32(16)
        } else {
            -1
        }
        var documentRef = -1
        var guard = 0
        while (edit > 0 && guard++ < 10_000) {
            val atom = rec(edit) ?: break
            if (atom.type != USER_EDIT_ATOM) break
            if (documentRef < 0) {
                documentRef = doc.i32(atom.body + 16)
                if (atom.length >= 32 && doc.i32(atom.body + 28) != 0) throw OfficeException(OfficeException.Reason.PROTECTED)
            }
            rec(doc.i32(atom.body + 12))?.takeIf { it.type == PERSIST_DIRECTORY }?.let { dir ->
                var p = dir.body
                while (p + 4 <= dir.end) {
                    val head = doc.i32(p)
                    val first = head and 0xFFFFF
                    val count = head ushr 20
                    for (i in 0 until count) {
                        if (p + 8 + 4 * i > dir.end) break
                        persist.putIfAbsent(first + i, doc.i32(p + 4 + 4 * i))
                    }
                    p += 4 + 4 * count
                }
            }
            edit = doc.i32(atom.body + 8)
        }
        persist[documentRef]?.let { rec(it) }?.takeIf { it.type == DOCUMENT }?.let { return it }
        // No usable edit chain: take the first document container in the stream.
        var p = 0
        while (true) {
            val r = rec(p) ?: throw OfficeException(OfficeException.Reason.DAMAGED)
            if (r.type == DOCUMENT) return r
            p = r.end
        }
    }

    private fun entries(list: Rec): List<SlideEntry> {
        val result = ArrayList<SlideEntry>()
        var block: TextBlock? = null
        for (r in children(list)) {
            val slide = result.lastOrNull()
            when (r.type) {
                SLIDE_PERSIST_ATOM -> result += SlideEntry(doc.i32(r.body))
                TEXT_HEADER -> if (slide != null) block = TextBlock(doc.i32(r.body)).also { slide.texts += it }
                TEXT_CHARS, TEXT_BYTES -> block?.text = text(r)
                STYLE_TEXT_PROP -> block?.style = r
            }
        }
        return result
    }

    private fun text(r: Rec): String =
        if (r.type == TEXT_CHARS) String(doc, r.body, r.length and 1.inv(), Charsets.UTF_16LE) else String(doc, r.body, r.length, Charsets.ISO_8859_1)

    // endregion

    // region Slides

    private fun slide(entry: SlideEntry, number: Int, masters: Map<Int, Int>, out: HtmlBuilder) {
        val container = persist[entry.persistRef]?.let { rec(it) }?.takeIf { it.type == SLIDE } ?: return
        val atom = child(container, SLIDE_ATOM)
        val flags = atom?.let { doc.u16(it.body + 20) } ?: 0
        val master = atom?.let { masters[doc.i32(it.body + 12)] }?.let { persist[it] }?.let { rec(it) }
            ?.takeIf { it.type == MAIN_MASTER || it.type == SLIDE }
        val masterScheme = master?.let { scheme(it) } ?: DEFAULT_SCHEME
        val scheme = if (flags and 2 != 0) masterScheme else scheme(container) ?: masterScheme
        val context = Context(scheme, entry.texts, master = false)

        out.raw("<div class=\"cap\">").text(labels.slide.format(number)).raw("</div>")
        val drawing = child(container, PP_DRAWING)?.let { child(it, 0xF002) }
        val masterDrawing = master?.let { child(it, PP_DRAWING) }?.let { child(it, 0xF002) }
        val backgroundShape = (if (flags and 4 != 0) null else drawing?.let { backgroundShape(it) })
            ?: masterDrawing?.let { backgroundShape(it) }
        val backgroundScheme = if (backgroundShape != null && drawing != null && backgroundShape.offset in drawing.offset..drawing.end) scheme else masterScheme
        val background = backgroundShape?.let { options(it) }
        val backgroundColor = background?.let { fillColor(it, backgroundScheme, background = true) } ?: color(scheme[0])
        out.raw("<section class=\"slide\" style=\"width:${px(slideWidth)};height:${px(slideHeight)};background:$backgroundColor\">")
        background?.takeIf { (it[FILL_TYPE] ?: 0) in 2..3 }?.get(FILL_BLIP)?.let { picturePath(it) }?.let { path ->
            out.raw("<div class=\"sp\" style=\"left:0;top:0;width:100%;height:100%\"><img alt=\"\" src=\"").text(OfficeHtml.resourceUrl(path))
                .raw("\" style=\"left:0;top:0;width:100%;height:100%\"></div>")
        }
        val top = Transform(1f / 8f, 0f, 1f / 8f, 0f)
        if (flags and 1 != 0 && masterDrawing != null) {
            child(masterDrawing, 0xF003)?.let { shapes(it, top, Context(masterScheme, emptyList(), master = true), out, 0) }
        }
        drawing?.let { child(it, 0xF003) }?.let { shapes(it, top, context, out, 0) }
        out.raw("</section>")
    }

    private fun scheme(container: Rec): IntArray? {
        val atom = children(container).firstOrNull { it.type == COLOR_SCHEME && it.instance == 1 } ?: return null
        return IntArray(8) { i ->
            val c = atom.body + 4 * i
            (doc.u8(c) shl 16) or (doc.u8(c + 1) shl 8) or doc.u8(c + 2)
        }
    }

    private fun backgroundShape(drawing: Rec): Rec? = children(drawing).firstOrNull { sp ->
        sp.type == 0xF004 && child(sp, 0xF00A)?.let { doc.i32(it.body + 4) and 0x400 != 0 } == true
    }

    private fun shapes(group: Rec, transform: Transform, context: Context, out: HtmlBuilder, depth: Int) {
        if (depth > 8) return
        var first = true
        for (r in children(group)) {
            if (first) {
                first = false // The group's own shape record.
                if (r.type == 0xF004) continue
            }
            when (r.type) {
                0xF004 -> shape(r, transform, context, out)
                0xF003 -> {
                    val own = children(r).firstOrNull { it.type == 0xF004 } ?: continue
                    val box = anchor(own, transform) ?: continue
                    val frame = child(own, 0xF009) ?: continue
                    val l = doc.i32(frame.body).toFloat()
                    val t = doc.i32(frame.body + 4).toFloat()
                    val w = (doc.i32(frame.body + 8) - l).takeIf { it != 0f } ?: continue
                    val h = (doc.i32(frame.body + 12) - t).takeIf { it != 0f } ?: continue
                    val sx = box.w / w
                    val sy = box.h / h
                    shapes(r, Transform(sx, box.x - l * sx, sy, box.y - t * sy), context, out, depth + 1)
                }
            }
        }
    }

    private fun anchor(sp: Rec, t: Transform): Box? {
        for (r in children(sp)) {
            when (r.type) {
                0xF010 -> return if (r.length >= 16) {
                    box(t, doc.i32(r.body + 4), doc.i32(r.body), doc.i32(r.body + 8), doc.i32(r.body + 12))
                } else if (r.length >= 8) {
                    box(t, doc.i16(r.body + 2), doc.i16(r.body), doc.i16(r.body + 4), doc.i16(r.body + 6))
                } else {
                    null
                }
                0xF00F -> if (r.length >= 16) return box(t, doc.i32(r.body), doc.i32(r.body + 4), doc.i32(r.body + 8), doc.i32(r.body + 12))
            }
        }
        return null
    }

    private fun box(t: Transform, left: Int, top: Int, right: Int, bottom: Int): Box {
        val x1 = left * t.sx + t.ox
        val x2 = right * t.sx + t.ox
        val y1 = top * t.sy + t.oy
        val y2 = bottom * t.sy + t.oy
        return Box(min(x1, x2), min(y1, y2), kotlin.math.abs(x2 - x1), kotlin.math.abs(y2 - y1))
    }

    /** The shape's OfficeArt properties (complex values left out), by property id. */
    private fun options(sp: Rec): Map<Int, Int> {
        val result = HashMap<Int, Int>()
        for (r in children(sp)) {
            if (r.type != 0xF00B && r.type != 0xF121 && r.type != 0xF122) continue
            for (i in 0 until r.instance) {
                val at = r.body + 6 * i
                if (at + 6 > r.end) break
                result.putIfAbsent(doc.u16(at) and 0x3FFF, doc.i32(at + 2))
            }
        }
        return result
    }

    private fun shape(sp: Rec, transform: Transform, context: Context, out: HtmlBuilder) {
        val fsp = child(sp, 0xF00A) ?: return
        val shapeFlags = doc.i32(fsp.body + 4)
        if (shapeFlags and 0x400 != 0 || shapeFlags and 0x08 != 0) return // Background or deleted.
        val clientData = child(sp, 0xF011)
        val placeholder = clientData?.let { cd -> children(cd).any { it.type == PLACEHOLDER_ATOM } } == true
        if (context.master && placeholder) return
        val box = anchor(sp, transform) ?: return
        val type = fsp.instance
        val props = options(sp)
        val rotation = (props[0x0004] ?: 0) / 65536f
        val rotate = if (rotation != 0f) "transform:rotate(${num(rotation)}deg);" else ""

        val lineBools = props[0x01FF]
        val lineOn = when {
            lineBools != null && lineBools and (1 shl 19) != 0 -> lineBools and (1 shl 3) != 0
            else -> type == LINE_SHAPE || type == CONNECTOR_SHAPE
        }
        val lineColor = if (lineOn) officeColor(props[0x01C0] ?: 0, context.scheme) ?: "#000000" else null
        val lineWidth = ((props[0x01CB] ?: 9525) / 12700f).coerceIn(0.25f, 40f)

        if (type == LINE_SHAPE || type == CONNECTOR_SHAPE) {
            val color = lineColor ?: return
            val flipH = shapeFlags and 0x40 != 0
            val flipV = shapeFlags and 0x80 != 0
            val w = max(box.w, 1f)
            val h = max(box.h, 1f)
            out.raw("<div class=\"sp\" style=\"left:${px(box.x)};top:${px(box.y)};width:${px(w)};height:${px(h)};$rotate\">")
                .raw("<svg viewBox=\"0 0 ${num(w)} ${num(h)}\" preserveAspectRatio=\"none\"><line x1=\"${if (flipH) num(w) else "0"}\" y1=\"${if (flipV) num(h) else "0"}\" ")
                .raw("x2=\"${if (flipH) "0" else num(w)}\" y2=\"${if (flipV) "0" else num(h)}\" stroke=\"$color\" stroke-width=\"${num(lineWidth)}\"/></svg></div>")
            return
        }

        val css = StringBuilder("left:${px(box.x)};top:${px(box.y)};width:${px(box.w)};height:${px(box.h)};$rotate")
        fillColor(props, context.scheme, background = false)?.let { css.append("background:$it;") }
        lineColor?.let { css.append("border:${px(lineWidth)} solid $it;") }
        when (type) {
            ELLIPSE_SHAPE -> css.append("border-radius:50%;")
            ROUND_RECT_SHAPE -> css.append("border-radius:${px(min(box.w, box.h) * 0.1667f)};")
        }
        val pib = props[0x0104]
        val picture = pib?.let { picturePath(it) }
        if (pib != null && picture == null && box.w > 4 && box.h > 4) {
            out.raw("<div class=\"ph\" style=\"left:${px(box.x)};top:${px(box.y)};width:${px(box.w)};height:${px(box.h)}\">").text(labels.image).raw("</div>")
            return
        }
        out.raw("<div class=\"sp\" style=\"$css\">")
        picture?.let { path ->
            out.raw("<img alt=\"\" src=\"").text(OfficeHtml.resourceUrl(path)).raw("\" style=\"left:0;top:0;width:100%;height:100%\">")
        }
        textBox(sp, context)?.let { block -> text(block, props, context, out) }
        out.raw("</div>")
    }

    private fun fillColor(props: Map<Int, Int>, scheme: IntArray, background: Boolean): String? {
        val bools = props[0x01BF]
        val filled = when {
            bools != null && bools and (1 shl 20) != 0 -> bools and (1 shl 4) != 0
            else -> props.containsKey(0x0181) || background
        }
        if (!filled) return null
        return officeColor(props[0x0181] ?: 0xFFFFFF, scheme)
    }

    /** OfficeArtCOLORREF: red, green, blue and flags (scheme index, system color...). */
    private fun officeColor(value: Int, scheme: IntArray): String? {
        val r = value and 0xFF
        val g = (value shr 8) and 0xFF
        val b = (value shr 16) and 0xFF
        val flags = (value ushr 24) and 0xFF
        return when {
            flags and 0x08 != 0 -> scheme.getOrNull(r)?.let { color(it) }
            flags and 0x10 != 0 -> null
            else -> color((r shl 16) or (g shl 8) or b)
        }
    }

    private fun color(rgb: Int) = "#%06X".format(rgb and 0xFFFFFF)

    private fun picturePath(pib: Int): String? = blipPaths.getOrPut(pib) {
        val (embedded, delay) = blipOffsets.getOrNull(pib - 1) ?: return@getOrPut null
        val picture = embedded ?: pictureStream?.let { OfficeArt.blip(it, delay) } ?: return@getOrPut null
        if (imageBytes + picture.second.size > MAX_IMAGE_BYTES) return@getOrPut null
        imageBytes += picture.second.size
        "pictures/${images.size + 1}.${picture.first}".also { images[it] = picture.second }
    }

    // endregion

    // region Text

    private fun textBox(sp: Rec, context: Context): TextBlock? {
        val box = child(sp, 0xF00D) ?: return null
        var block: TextBlock? = null
        for (r in children(box)) {
            when (r.type) {
                TEXT_HEADER -> block = TextBlock(doc.i32(r.body))
                TEXT_CHARS, TEXT_BYTES -> (block ?: TextBlock(TYPE_OTHER).also { block = it }).text = text(r)
                STYLE_TEXT_PROP -> block?.style = r
                OUTLINE_TEXT_REF -> return context.texts.getOrNull(doc.i32(r.body))
            }
        }
        return block?.takeIf { it.text.isNotEmpty() }
    }

    private fun text(block: TextBlock, props: Map<Int, Int>, context: Context, out: HtmlBuilder) {
        val paragraphs = paragraphs(block, context.scheme)
        if (paragraphs.all { p -> p.runs.all { it.text.isBlank() } }) return
        val title = block.type == TYPE_TITLE || block.type == TYPE_CENTER_TITLE
        val anchor = when (props[0x0087] ?: if (title) 1 else 0) {
            1, 4, 7 -> "center"
            2, 5, 8 -> "flex-end"
            else -> "flex-start"
        }
        fun inset(id: Int, default: Int) = px((props[id] ?: default) / 12700f)
        out.raw("<div class=\"tx\" style=\"padding:${inset(0x0082, 45720)} ${inset(0x0083, 91440)} ${inset(0x0084, 45720)} ${inset(0x0081, 91440)};justify-content:$anchor\">")
        for (p in paragraphs) {
            val css = StringBuilder()
            when (p.align) {
                1 -> css.append("text-align:center;")
                2 -> css.append("text-align:right;")
                3 -> css.append("text-align:justify;")
            }
            css.append("font-size:${px(p.size)};")
            if (p.before > 0f) css.append("margin-top:${px(p.before)};")
            if (p.after > 0f) css.append("margin-bottom:${px(p.after)};")
            if (p.bullet != null) css.append("padding-left:${px(p.level * 27f + p.size * 1.1f)};text-indent:${px(-p.size * 1.1f)};")
            else if (p.level > 0) css.append("padding-left:${px(p.level * 27f)};")
            out.raw("<p style=\"$css\">")
            p.bullet?.let {
                val color = p.bulletColor?.let { c -> "color:$c;" }.orEmpty()
                out.raw("<span class=\"bu\" style=\"width:${px(p.size * 1.1f)};$color\">").text(it).raw("</span>")
            }
            if (p.runs.all { it.text.isEmpty() }) out.raw("<br>")
            for (run in p.runs) {
                if (run.text.isEmpty()) continue
                if (run.css.isNotEmpty()) out.raw("<span style=\"${run.css}\">")
                run.text.split('\u000B').forEachIndexed { i, line ->
                    if (i > 0) out.raw("<br>")
                    out.text(line)
                }
                if (run.css.isNotEmpty()) out.raw("</span>")
            }
            out.raw("</p>")
        }
        out.raw("</div>")
    }

    private class ParagraphStyle(
        val count: Int,
        val level: Int,
        val bullet: Boolean?,
        val bulletChar: Char?,
        val bulletColor: Int?,
        val align: Int?,
        val before: Int?,
        val after: Int?,
    )

    private class CharStyle(val count: Int, val style: Int, val styleMask: Int, val size: Int?, val color: Int?)

    /** Splits the text into paragraphs and applies the StyleTextPropAtom runs, with defaults per text type. */
    private fun paragraphs(block: TextBlock, scheme: IntArray): List<Paragraph> {
        val text = block.text.replace("\r\n", "\r")
        val (paraStyles, charStyles) = block.style?.let { styleRuns(it, text.length + 1) } ?: (emptyList<ParagraphStyle>() to emptyList())
        val title = block.type == TYPE_TITLE || block.type == TYPE_CENTER_TITLE
        val bodyBullets = block.type == TYPE_BODY || block.type == TYPE_HALF_BODY || block.type == TYPE_QUARTER_BODY
        val defaultColor = scheme.getOrElse(if (title) 3 else 1) { 0 }

        fun paragraphAt(pos: Int): ParagraphStyle? {
            var start = 0
            for (s in paraStyles) {
                if (pos < start + s.count) return s
                start += s.count
            }
            return paraStyles.lastOrNull()
        }
        fun charAt(pos: Int): CharStyle? {
            var start = 0
            for (s in charStyles) {
                if (pos < start + s.count) return s
                start += s.count
            }
            return charStyles.lastOrNull()
        }

        val result = ArrayList<Paragraph>()
        var start = 0
        for (line in text.split('\r')) {
            val ps = paragraphAt(start)
            val level = (ps?.level ?: 0).coerceIn(0, 4)
            val defaultSize = when {
                title -> 40f
                block.type == TYPE_OTHER || block.type == TYPE_NOTES -> 18f
                else -> max(16f, 28f - 4f * level)
            }
            val runs = ArrayList<Run>()
            var size = defaultSize
            var i = 0
            while (i < line.length) {
                val cs = charAt(start + i)
                var j = i + 1
                while (j < line.length && charAt(start + j) === cs) j++
                val runSize = cs?.size?.toFloat() ?: defaultSize
                if (i == 0) size = runSize
                val css = StringBuilder()
                if (cs != null) {
                    if (cs.styleMask and 1 != 0 && cs.style and 1 != 0) css.append("font-weight:bold;")
                    if (cs.styleMask and 2 != 0 && cs.style and 2 != 0) css.append("font-style:italic;")
                    if (cs.styleMask and 4 != 0 && cs.style and 4 != 0) css.append("text-decoration:underline;")
                }
                if (runSize != size) css.append("font-size:${px(runSize)};")
                val rgb = cs?.color?.let { indexedColor(it, scheme) } ?: defaultColor
                css.append("color:${color(rgb)};")
                runs += Run(line.substring(i, j), css.toString())
                i = j
            }
            if (line.isEmpty()) charAt(start)?.size?.let { size = it.toFloat() }
            val bulletOn = ps?.bullet ?: bodyBullets
            val bullet = if (bulletOn && line.isNotBlank()) ListNumbers.bullet(ps?.bulletChar?.toString()) else null
            val align = ps?.align ?: when (block.type) {
                TYPE_CENTER_TITLE, TYPE_CENTER_BODY, TYPE_TITLE -> 1
                else -> 0
            }
            size = size.coerceIn(4f, 400f)
            fun spacing(value: Int?) = when {
                value == null -> 0f
                value >= 0 -> size * 1.2f * value / 100f
                else -> -value / 8f
            }.coerceIn(0f, 200f)
            val bulletColor = ps?.bulletColor?.let { indexedColor(it, scheme) }?.let { color(it) }
            result += Paragraph(runs, align, bullet, bulletColor, level, size, spacing(ps?.before), spacing(ps?.after))
            start += line.length + 1
        }
        return result
    }

    /** ColorIndexStruct: red, green, blue and a scheme index (0xFE for "use the RGB value"). */
    private fun indexedColor(c: Int, scheme: IntArray): Int? {
        val index = (c ushr 24) and 0xFF
        return when {
            index == 0xFE -> ((c and 0xFF) shl 16) or (c and 0xFF00) or ((c shr 16) and 0xFF)
            index < 8 -> scheme.getOrNull(index)
            else -> null
        }
    }

    private fun styleRuns(style: Rec, total: Int): Pair<List<ParagraphStyle>, List<CharStyle>> {
        val paragraphs = ArrayList<ParagraphStyle>()
        val chars = ArrayList<CharStyle>()
        var p = style.body
        val end = style.end
        try {
            var covered = 0
            while (covered < total && p + 10 <= end) {
                val count = doc.i32(p)
                val level = doc.u16(p + 4)
                val masks = doc.i32(p + 6)
                p += 10
                var bullet: Boolean? = null
                var bulletChar: Char? = null
                var align: Int? = null
                var bulletColor: Int? = null
                var before: Int? = null
                var after: Int? = null
                if (masks and 0xF != 0) {
                    if (masks and 1 != 0) bullet = doc.u16(p) and 1 != 0
                    p += 2
                }
                if (masks and (1 shl 7) != 0) {
                    bulletChar = doc.u16(p).toChar()
                    p += 2
                }
                if (masks and (1 shl 4) != 0) p += 2
                if (masks and (1 shl 6) != 0) p += 2
                if (masks and (1 shl 5) != 0) {
                    bulletColor = doc.i32(p)
                    p += 4
                }
                if (masks and (1 shl 11) != 0) {
                    align = doc.u16(p)
                    p += 2
                }
                if (masks and (1 shl 12) != 0) p += 2
                if (masks and (1 shl 13) != 0) {
                    before = doc.i16(p)
                    p += 2
                }
                if (masks and (1 shl 14) != 0) {
                    after = doc.i16(p)
                    p += 2
                }
                for (bit in intArrayOf(8, 10, 15)) if (masks and (1 shl bit) != 0) p += 2
                if (masks and (1 shl 20) != 0) p += 2 + 4 * doc.u16(p)
                if (masks and (1 shl 16) != 0) p += 2
                if (masks and 0xE0000 != 0) p += 2
                if (masks and (1 shl 21) != 0) p += 2
                if (count <= 0) break
                paragraphs += ParagraphStyle(count, level, bullet, bulletChar, bulletColor, align, before, after)
                covered += count
            }
            covered = 0
            while (covered < total && p + 8 <= end) {
                val count = doc.i32(p)
                val masks = doc.i32(p + 4)
                p += 8
                var fontStyle = 0
                var size: Int? = null
                var color: Int? = null
                if (masks and 0x3EB7 != 0) {
                    fontStyle = doc.u16(p)
                    p += 2
                }
                for (bit in intArrayOf(16, 21, 22, 23)) if (masks and (1 shl bit) != 0) p += 2
                if (masks and (1 shl 17) != 0) {
                    size = doc.u16(p)
                    p += 2
                }
                if (masks and (1 shl 18) != 0) {
                    color = doc.i32(p)
                    p += 4
                }
                if (masks and (1 shl 19) != 0) p += 2
                if (masks and (1 shl 20) != 0) p += 4
                if (masks and (1 shl 24) != 0) p += 2
                if (masks and (1 shl 25) != 0) p += 2
                if (masks and (1 shl 26) != 0) p += 4
                if (count <= 0) break
                chars += CharStyle(count, fontStyle, masks and 7, size?.takeIf { it in 1..4000 }, color)
                covered += count
            }
        } catch (_: IndexOutOfBoundsException) {
            // Use what was read.
        }
        return paragraphs to chars
    }

    // endregion

    private companion object {
        const val DOCUMENT = 0x03E8
        const val DOCUMENT_ATOM = 0x03E9
        const val SLIDE = 0x03EE
        const val SLIDE_ATOM = 0x03EF
        const val MAIN_MASTER = 0x03F8
        const val SLIDE_PERSIST_ATOM = 0x03F3
        const val PP_DRAWING = 0x040C
        const val DRAWING_GROUP = 0x040B
        const val COLOR_SCHEME = 0x07F0
        const val SLIDE_LIST = 0x0FF0
        const val USER_EDIT_ATOM = 0x0FF5
        const val PERSIST_DIRECTORY = 0x1772
        const val TEXT_HEADER = 0x0F9F
        const val TEXT_CHARS = 0x0FA0
        const val TEXT_BYTES = 0x0FA8
        const val STYLE_TEXT_PROP = 0x0FA1
        const val OUTLINE_TEXT_REF = 0x0F9E
        const val PLACEHOLDER_ATOM = 0x0BC3
        const val ENCRYPTED_TOKEN = 0xF3D1C4DF.toInt()

        const val FILL_TYPE = 0x0180
        const val FILL_BLIP = 0x0186

        const val TYPE_TITLE = 0
        const val TYPE_BODY = 1
        const val TYPE_NOTES = 2
        const val TYPE_OTHER = 4
        const val TYPE_CENTER_BODY = 5
        const val TYPE_CENTER_TITLE = 6
        const val TYPE_HALF_BODY = 7
        const val TYPE_QUARTER_BODY = 8

        const val ROUND_RECT_SHAPE = 2
        const val ELLIPSE_SHAPE = 3
        const val LINE_SHAPE = 20
        const val CONNECTOR_SHAPE = 32
        const val MAX_IMAGE_BYTES = 60L * 1024 * 1024

        /** White background, black text, gray shadows, black titles, then accents. */
        val DEFAULT_SCHEME = intArrayOf(0xFFFFFF, 0x000000, 0x808080, 0x000000, 0xBBE0E3, 0x333399, 0x009999, 0x99CC00)
    }
}
