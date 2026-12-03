package com.example.dokuflow.office

import org.kxml2.io.KXmlParser
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Android's own parser (kXML2), namespace-aware like the app's factory. */
internal fun useJvmXmlParser() {
    XmlParsers.factory = { KXmlParser().apply { setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true) } }
}

/** Writes a zip with the given text entries (in order) to a temp file. */
internal fun zipOf(vararg entries: Pair<String, String>): File {
    val file = File.createTempFile("office-test", ".zip")
    file.deleteOnExit()
    ZipOutputStream(file.outputStream()).use { zip ->
        for ((name, content) in entries) {
            zip.putNextEntry(ZipEntry(name))
            zip.write(content.toByteArray(Charsets.UTF_8))
            zip.closeEntry()
        }
    }
    return file
}

internal const val REL_NS = "http://schemas.openxmlformats.org/package/2006/relationships"
internal const val OFFICE_DOC_REL = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"

internal fun relationships(vararg rels: Triple<String, String, String>, external: Set<String> = emptySet()): String =
    buildString {
        append("<?xml version=\"1.0\" encoding=\"UTF-8\"?><Relationships xmlns=\"$REL_NS\">")
        for ((id, type, target) in rels) {
            val mode = if (id in external) " TargetMode=\"External\"" else ""
            append("<Relationship Id=\"$id\" Type=\"$OFFICE_DOC_REL/$type\" Target=\"$target\"$mode/>")
        }
        append("</Relationships>")
    }

/** Visible text of an HTML fragment, tags removed and entities for <, >, & decoded. */
internal fun String.visibleText(): String =
    replace(Regex("<style[^>]*>.*?</style>", RegexOption.DOT_MATCHES_ALL), "")
        .replace(Regex("<[^>]+>"), " ")
        .replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'").replace("&amp;", "&")
        .replace(Regex("\\s+"), " ")
        .trim()
