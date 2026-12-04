package com.example.dokuflow.office

import java.util.Locale

/** Texts the converters put into the generated pages (resolved from string resources by the caller). */
data class OfficeLabels(
    val image: String = "Image",
    val chart: String = "Chart",
    val embeddedObject: String = "Embedded object",
    val truncated: String = "Only the beginning of this file is shown.",
    val slide: String = "Slide %1\$d",
    val emptySheet: String = "This sheet is empty.",
    val emptyDocument: String = "This document is empty.",
)

/** Thrown when the generated page reaches [HtmlBuilder]'s size limit; converters stop and mark the page truncated. */
internal class HtmlLimitReached : RuntimeException() {
    override fun fillInStackTrace(): Throwable = this
}

/** Appends HTML with escaping helpers and a hard size limit. */
internal class HtmlBuilder(private val limit: Int = MAX_HTML_CHARS) {
    private val sb = StringBuilder(4096)

    val length get() = sb.length

    fun raw(s: String): HtmlBuilder {
        sb.append(s)
        if (sb.length > limit) throw HtmlLimitReached()
        return this
    }

    fun text(s: String): HtmlBuilder = raw(escapeHtml(s))

    /** Appends closing markup even after the limit was hit, so a truncated page stays well formed. */
    fun end(s: String): HtmlBuilder {
        sb.append(s)
        return this
    }

    override fun toString(): String = sb.toString()

    companion object {
        const val MAX_HTML_CHARS = 24 * 1024 * 1024
    }
}

internal fun escapeHtml(s: String): String {
    var plain = true
    for (c in s) if (c == '&' || c == '<' || c == '>' || c == '"' || c == '\'' || c < ' ' && c != '\n' && c != '\t') {
        plain = false
        break
    }
    if (plain) return s
    val out = StringBuilder(s.length + 16)
    for (c in s) {
        when {
            c == '&' -> out.append("&amp;")
            c == '<' -> out.append("&lt;")
            c == '>' -> out.append("&gt;")
            c == '"' -> out.append("&quot;")
            c == '\'' -> out.append("&#39;")
            c < ' ' && c != '\n' && c != '\t' -> Unit
            else -> out.append(c)
        }
    }
    return out.toString()
}

/** "#RRGGBB" for a 6 (or 8, ARGB) digit hex color, null for anything else (e.g. "auto"). */
internal fun hexColor(value: String?): String? {
    val v = value?.trim()?.removePrefix("#") ?: return null
    val rgb = when (v.length) {
        6 -> v
        8 -> v.substring(2)
        else -> return null
    }
    return if (rgb.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) "#${rgb.uppercase(Locale.ROOT)}" else null
}

/** Formats a CSS length without locale-specific separators. */
internal fun px(value: Float): String = "${"%.2f".format(Locale.ROOT, value).trimEnd('0').trimEnd('.')}px"

internal fun pt(value: Float): String = "${"%.2f".format(Locale.ROOT, value).trimEnd('0').trimEnd('.')}pt"

internal fun num(value: Float): String = "%.3f".format(Locale.ROOT, value).trimEnd('0').trimEnd('.')

/** A font name safe to put in CSS, followed by a generic family that matches its look. */
internal fun cssFontFamily(name: String?): String? {
    val clean = name?.filter { it.isLetterOrDigit() || it == ' ' || it == '-' }?.trim()
    if (clean.isNullOrEmpty()) return null
    val lower = clean.lowercase(Locale.ROOT)
    val generic = when {
        MONO_HINTS.any { it in lower } -> "monospace"
        SERIF_HINTS.any { it in lower } && "sans" !in lower -> "serif"
        else -> "sans-serif"
    }
    return "'$clean', $generic"
}

private val MONO_HINTS = listOf("mono", "courier", "consolas", "menlo", "code")
private val SERIF_HINTS = listOf("times", "serif", "georgia", "cambria", "garamond", "book", "palatino", "roman", "minion")

/** Links in documents only ever open in other apps; anything but these schemes is dropped. */
internal fun safeLink(url: String?): String? {
    val u = url?.trim() ?: return null
    if (u.startsWith("#")) return u
    val scheme = u.substringBefore(':', "").lowercase(Locale.ROOT)
    return if (scheme in setOf("http", "https", "mailto", "tel")) u else null
}

/** Images the WebView can show. EMF/WMF/TIFF (common in old Office files) are not among them. */
internal fun isDisplayableImage(path: String): Boolean =
    path.substringAfterLast('.', "").lowercase(Locale.ROOT) in setOf("png", "jpg", "jpeg", "gif", "bmp", "webp", "svg")

internal object OfficeHtml {
    /** Made-up host for parts of the open document; ".invalid" can never resolve on a network. */
    const val RESOURCE_HOST = "doc.dokuflow.invalid"
    const val BASE_URL = "https://$RESOURCE_HOST/"

    fun resourceUrl(path: String): String =
        BASE_URL + path.split('/').joinToString("/") { segment ->
            java.net.URLEncoder.encode(segment, "UTF-8").replace("+", "%20")
        }

    fun mimeType(path: String): String = when (path.substringAfterLast('.', "").lowercase(Locale.ROOT)) {
        "png" -> "image/png"
        "jpg", "jpeg" -> "image/jpeg"
        "gif" -> "image/gif"
        "bmp" -> "image/bmp"
        "webp" -> "image/webp"
        "svg" -> "image/svg+xml"
        else -> "application/octet-stream"
    }

    private const val COMMON_CSS = """
*{box-sizing:border-box}
html{-webkit-text-size-adjust:100%}
body{margin:0;background:var(--surround);color:#1b1b1f;font-family:sans-serif}
a{color:#1a56db}
img{max-width:100%;height:auto}
.note{font:13px sans-serif;color:#555;background:#fff8d6;border:1px solid #eadc9a;border-radius:6px;padding:8px 10px;margin:10px auto;max-width:820px}
.ph{display:inline-block;border:1px dashed #aaa;color:#777;font:12px sans-serif;padding:8px;background:#fafafa}
@media print{body{background:#fff}.note{display:none}}
"""

    private const val DOCUMENT_CSS = """
.page{background:#fff;max-width:820px;margin:10px auto;padding:22px 18px 28px;box-shadow:0 1px 3px rgba(0,0,0,.25);border-radius:2px;line-height:1.35;font-size:16px;overflow-wrap:break-word}
.p{margin:0 0 .45em;min-height:1em}
.w .p{white-space:pre-wrap;tab-size:4}
h1,h2,h3,h4,h5,h6{font-size:1em;font-weight:normal;margin:.7em 0 .35em;line-height:1.25}
.t{display:inline-block;width:2em}
.mk{display:inline-block;min-width:1.6em;margin-left:-1.6em;padding-right:.3em;text-align:right;white-space:nowrap}
.tw{overflow-x:auto;margin:.5em 0}
table{border-collapse:collapse}
td{vertical-align:top;padding:3px 6px;min-width:1.5em}
table.b td{border:1px solid #9a9a9a}
td>.p:last-child{margin-bottom:0}
.tb{border:1px solid #c8c8c8;padding:6px 8px;margin:.3em 0;background:#fcfcfc}
.pb{border-top:1px dashed #c4c4c4;margin:18px -18px}
.fn{font-size:.85em;border-top:1px solid #ccc;margin-top:1.5em;padding-top:.5em}
pre{white-space:pre-wrap;overflow-wrap:anywhere;font:14px/1.45 monospace;margin:0}
@media print{.page{box-shadow:none;margin:0;max-width:none;padding:0}.pb{border:0;margin:0;break-after:page}}
"""

    private const val SHEET_CSS = """
.sheetwrap{padding:0;background:#fff;min-height:100vh}
table.sheet{border-collapse:separate;border-spacing:0;font:13px/1.3 sans-serif;background:#fff}
.sheet td,.sheet th{border-right:1px solid #dadce0;border-bottom:1px solid #dadce0;padding:2px 5px;height:21px;white-space:nowrap;overflow:hidden;text-overflow:clip;max-width:480px}
.sheet td.wr{white-space:pre-wrap;overflow-wrap:break-word}
.sheet th{background:#f1f3f4;color:#5f6368;font-weight:normal;text-align:center;position:sticky;top:0;z-index:2}
.sheet th.rh{position:sticky;left:0;z-index:1;min-width:34px;padding:2px 4px}
.sheet th.corner{z-index:3;left:0}
.n{text-align:right}
.c{text-align:center}
.empty{font:14px sans-serif;color:#666;padding:24px}
@media print{.sheet th{position:static}}
"""

    private const val SLIDES_CSS = """
.deck{padding:8px 0 16px}
.cap{font:12px sans-serif;color:var(--caption);margin:14px auto 4px;width:var(--slide-w)}
.slide{position:relative;overflow:hidden;background:#fff;margin:0 auto;box-shadow:0 1px 4px rgba(0,0,0,.3);font-family:sans-serif;color:#000}
.sp{position:absolute;overflow:visible}
.tx{position:absolute;left:0;top:0;right:0;bottom:0;display:flex;flex-direction:column;overflow:visible}
.tx p{margin:0;white-space:pre-wrap;overflow-wrap:break-word;line-height:1.2}
.bu{display:inline-block;text-indent:0}
.sp img{position:absolute;display:block;max-width:none}
.sp svg{position:absolute;left:0;top:0;width:100%;height:100%;overflow:visible}
.sp table{border-collapse:collapse;width:100%;height:100%;table-layout:fixed}
.sp td{vertical-align:top;padding:4px 7px;border:1px solid #fff}
.slide .ph{position:absolute;display:flex;align-items:center;justify-content:center}
@media print{@page{margin:0}.deck{padding:0}.cap{display:none}.slide{box-shadow:none;break-after:page;margin:0}}
"""

    /** A reflowing document (Word / Writer / plain text) on a white "paper" card. */
    fun document(body: String, title: String): String =
        page(title, "width=device-width, initial-scale=1, minimum-scale=0.5, maximum-scale=6", DOCUMENT_CSS, body)

    fun sheet(body: String, title: String): String =
        page(title, "width=device-width, initial-scale=1, minimum-scale=0.2, maximum-scale=6", SHEET_CSS, body)

    /** Slides keep their layout; the viewport is the slide width so the WebView scales it to the screen. */
    fun slides(body: String, title: String, slideWidth: Float, slideHeight: Float): String {
        val margin = 24f
        val viewport = "width=${(slideWidth + margin).toInt()}, minimum-scale=0.1, maximum-scale=8"
        val vars = ":root{--slide-w:${px(slideWidth)}}@media print{@page{size:${px(slideWidth)} ${px(slideHeight)}}}"
        return page(title, viewport, SLIDES_CSS + vars, body)
    }

    /** One slide filling a black screen: the viewport is wide enough for the slide's height to fit too. */
    fun presentation(slide: String, slideWidth: Float, slideHeight: Float, viewAspect: Float): String {
        val aspect = viewAspect.coerceIn(0.2f, 5f)
        val width = maxOf(slideWidth, slideHeight * aspect).toInt()
        val height = (width / aspect).toInt()
        val viewport = "width=$width, user-scalable=no"
        // An explicit height: "100vh" is not reliable before the WebView has applied the viewport.
        val css = ".slide{box-shadow:none;margin:0;flex:none}html,body{background:#000;height:${height}px;overflow:hidden}" +
            "body{display:flex;align-items:center;justify-content:center}"
        return page("", viewport, SLIDES_CSS + css, slide)
    }

    /** Sets the colors around the pages to match the app theme (the pages themselves stay white). */
    fun themed(html: String, surround: String, caption: String): String =
        html.replaceFirst("</head>", "<style>:root{--surround:$surround;--caption:$caption}</style></head>")

    private fun page(title: String, viewport: String, css: String, body: String): String =
        """<!DOCTYPE html><html><head><meta charset="utf-8"><meta name="viewport" content="$viewport">""" +
            "<title>${escapeHtml(title)}</title><style>:root{--surround:#e8e8ec;--caption:#555}$COMMON_CSS$css</style></head>" +
            "<body>$body</body></html>"
}
