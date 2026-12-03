package com.example.dokuflow.office

import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException
import org.xmlpull.v1.XmlPullParserFactory
import java.io.InputStream

/**
 * Short, stable prefixes for the namespaces the converters read. Documents may bind any prefix
 * to a namespace (and OOXML "strict" uses different URIs), so names are matched by namespace,
 * never by the prefix written in the file.
 */
internal object Ns {
    private val aliases = mapOf(
        "http://schemas.openxmlformats.org/wordprocessingml/2006/main" to "w",
        "http://purl.oclc.org/ooxml/wordprocessingml/main" to "w",
        "http://schemas.openxmlformats.org/officeDocument/2006/relationships" to "r",
        "http://purl.oclc.org/ooxml/officeDocument/relationships" to "r",
        "http://schemas.openxmlformats.org/drawingml/2006/main" to "a",
        "http://purl.oclc.org/ooxml/drawingml/main" to "a",
        "http://schemas.openxmlformats.org/presentationml/2006/main" to "p",
        "http://purl.oclc.org/ooxml/presentationml/main" to "p",
        // SmartArt's pre-rendered drawing uses the same shape elements as slides.
        "http://schemas.microsoft.com/office/drawing/2008/diagram" to "p",
        "http://schemas.openxmlformats.org/spreadsheetml/2006/main" to "x",
        "http://purl.oclc.org/ooxml/spreadsheetml/main" to "x",
        "http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing" to "wp",
        "http://purl.oclc.org/ooxml/drawingml/wordprocessingDrawing" to "wp",
        "http://schemas.openxmlformats.org/drawingml/2006/picture" to "pic",
        "http://purl.oclc.org/ooxml/drawingml/picture" to "pic",
        "http://schemas.openxmlformats.org/drawingml/2006/chart" to "c",
        "http://purl.oclc.org/ooxml/drawingml/chart" to "c",
        "http://schemas.openxmlformats.org/drawingml/2006/diagram" to "dgm",
        "http://schemas.openxmlformats.org/markup-compatibility/2006" to "mc",
        "http://schemas.openxmlformats.org/package/2006/relationships" to "rel",
        "http://schemas.microsoft.com/office/word/2010/wordprocessingShape" to "wps",
        "http://schemas.microsoft.com/office/word/2010/wordprocessingGroup" to "wpg",
        "urn:schemas-microsoft-com:vml" to "v",
        "http://schemas.openxmlformats.org/officeDocument/2006/math" to "m",
        "urn:oasis:names:tc:opendocument:xmlns:office:1.0" to "office",
        "urn:oasis:names:tc:opendocument:xmlns:style:1.0" to "style",
        "urn:oasis:names:tc:opendocument:xmlns:text:1.0" to "text",
        "urn:oasis:names:tc:opendocument:xmlns:table:1.0" to "table",
        "urn:oasis:names:tc:opendocument:xmlns:drawing:1.0" to "draw",
        "urn:oasis:names:tc:opendocument:xmlns:xsl-fo-compatible:1.0" to "fo",
        "urn:oasis:names:tc:opendocument:xmlns:svg-compatible:1.0" to "svg",
        "urn:oasis:names:tc:opendocument:xmlns:presentation:1.0" to "presentation",
        "http://www.w3.org/1999/xlink" to "xlink",
        "http://www.w3.org/XML/1998/namespace" to "xml",
    )

    fun qualify(namespace: String?, name: String): String {
        if (namespace.isNullOrEmpty()) return name
        val alias = aliases[namespace] ?: return name
        return "$alias:$name"
    }
}

/** A small read-only XML tree. Children are [XmlElement]s or [String] text. */
internal class XmlElement(
    val name: String,
    private val attributes: Map<String, String>,
    val children: List<Any>,
) {
    fun attr(key: String): String? = attributes[key]

    val elements: List<XmlElement> by lazy(LazyThreadSafetyMode.NONE) { children.filterIsInstance<XmlElement>() }

    fun child(name: String): XmlElement? = elements.firstOrNull { it.name == name }

    fun children(name: String): List<XmlElement> = elements.filter { it.name == name }

    fun path(vararg names: String): XmlElement? {
        var current: XmlElement = this
        for (n in names) current = current.child(n) ?: return null
        return current
    }

    /** All elements below this one, depth first, in document order. */
    fun descendants(): Sequence<XmlElement> = sequence {
        val stack = ArrayDeque<Iterator<XmlElement>>()
        stack.addLast(elements.iterator())
        while (stack.isNotEmpty()) {
            val top = stack.last()
            if (!top.hasNext()) {
                stack.removeLast()
                continue
            }
            val next = top.next()
            yield(next)
            if (next.elements.isNotEmpty()) stack.addLast(next.elements.iterator())
        }
    }

    fun descendant(name: String): XmlElement? = descendants().firstOrNull { it.name == name }

    /** Concatenated character data of the whole subtree. */
    fun text(): String = buildString {
        val stack = ArrayDeque<Any>()
        stack.addLast(this@XmlElement)
        while (stack.isNotEmpty()) {
            when (val node = stack.removeLast()) {
                is String -> append(node)
                is XmlElement -> for (i in node.children.indices.reversed()) stack.addLast(node.children[i])
            }
        }
    }
}

internal object XmlParsers {
    /**
     * Creates namespace-aware parsers. DTD processing stays off, so entity declarations in a
     * hostile file are never expanded. Tests swap in a plain JVM parser.
     */
    @Volatile
    var factory: () -> XmlPullParser = {
        XmlPullParserFactory.newInstance().apply { isNamespaceAware = true }.newPullParser()
    }

    fun parser(input: InputStream): XmlPullParser = factory().apply { setInput(input, null) }
}

internal fun XmlPullParser.qualifiedName(): String = Ns.qualify(namespace, name)

private fun XmlPullParser.attributeMap(): Map<String, String> {
    val count = attributeCount
    if (count <= 0) return emptyMap()
    val map = HashMap<String, String>(count * 2)
    for (i in 0 until count) map[Ns.qualify(getAttributeNamespace(i), getAttributeName(i))] = getAttributeValue(i)
    return map
}

/**
 * Reads the element the parser is positioned on (a START_TAG) with its whole subtree and leaves
 * the parser on the matching END_TAG. Iterative, so deeply nested input cannot overflow the stack.
 * Markup-compatibility blocks are replaced by one of their alternatives.
 */
internal fun XmlPullParser.readElement(): XmlElement {
    if (eventType != XmlPullParser.START_TAG) throw XmlPullParserException("Expected a start tag")
    class Builder(val name: String, val attributes: Map<String, String>) {
        val children = ArrayList<Any>(2)
    }
    val stack = ArrayList<Builder>()
    stack += Builder(qualifiedName(), attributeMap())
    while (true) {
        when (next()) {
            XmlPullParser.START_TAG -> stack.add(Builder(qualifiedName(), attributeMap()))
            XmlPullParser.TEXT -> stack.last().children.add(text)
            XmlPullParser.END_TAG -> {
                val done = stack.removeAt(stack.lastIndex)
                val element = XmlElement(done.name, done.attributes, done.children)
                if (stack.isEmpty()) {
                    return if (element.name == ALTERNATE_CONTENT) {
                        XmlElement(ALTERNATE_CONTENT, emptyMap(), chosenAlternative(element))
                    } else {
                        element
                    }
                }
                val parent = stack.last()
                if (element.name == ALTERNATE_CONTENT) parent.children.addAll(chosenAlternative(element)) else parent.children.add(element)
            }
            XmlPullParser.END_DOCUMENT -> throw XmlPullParserException("Unexpected end of document")
        }
    }
}

internal const val ALTERNATE_CONTENT = "mc:AlternateContent"

/** The fallback is plain, widely supported markup; the first choice is used when there is none. */
private fun chosenAlternative(block: XmlElement): List<Any> =
    (block.child("mc:Fallback") ?: block.child("mc:Choice"))?.children ?: emptyList()

/**
 * Calls [action] for every start tag in the document. If [action] consumes the element with
 * [readElement], iteration continues after it; otherwise it descends into its children.
 */
internal inline fun XmlPullParser.forEachStartTag(action: (name: String) -> Unit) {
    var event = eventType
    while (event != XmlPullParser.END_DOCUMENT) {
        if (event == XmlPullParser.START_TAG) action(qualifiedName())
        event = next()
    }
}

/** Reads the document element of a whole (small) part. */
internal fun XmlPullParser.readDocument(): XmlElement? {
    var event = eventType
    while (event != XmlPullParser.START_TAG) {
        if (event == XmlPullParser.END_DOCUMENT) return null
        event = next()
    }
    return readElement()
}

/** OOXML on/off attributes: absent means on, "0"/"false"/"off" mean off. */
internal fun XmlElement?.isOn(valueKey: String = "w:val"): Boolean? {
    if (this == null) return null
    return when (attr(valueKey)?.lowercase()) {
        null, "1", "true", "on" -> true
        else -> false
    }
}
