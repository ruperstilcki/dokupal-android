package com.example.dokuflow.office

import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.net.URLDecoder
import java.util.zip.ZipFile

/** A relationship from an OOXML part to another part or to an external URL. */
internal data class Relationship(val id: String, val type: String, val target: String, val external: Boolean)

/**
 * Read access to the parts of a zip-based document (OOXML or OpenDocument). Every read is capped
 * so a "zip bomb" cannot exhaust memory or storage.
 */
internal class OfficePackage(file: File) : DocumentResources {
    private val zip = ZipFile(file)
    private val relationshipCache = HashMap<String, Map<String, Relationship>>()

    fun has(path: String): Boolean = zip.getEntry(path) != null

    fun open(path: String, limit: Long = MAX_PART_BYTES): InputStream? {
        val entry = zip.getEntry(path) ?: return null
        if (entry.isDirectory) return null
        return LimitedInputStream(zip.getInputStream(entry), limit)
    }

    /** Parses a whole part into a tree. Only for parts that are small by nature (styles, slides...). */
    fun element(path: String): XmlElement? = open(path)?.use { XmlParsers.parser(it).readDocument() }

    /** Streams a part through [block]; returns null if the part does not exist. */
    fun <T> stream(path: String, block: (XmlPullParser) -> T): T? = open(path)?.use { block(XmlParsers.parser(it)) }

    fun relationships(part: String): Map<String, Relationship> = relationshipCache.getOrPut(part) {
        val root = element(relationshipsPath(part)) ?: return@getOrPut emptyMap()
        root.children("rel:Relationship").mapNotNull { rel ->
            val id = rel.attr("Id") ?: return@mapNotNull null
            val target = rel.attr("Target") ?: return@mapNotNull null
            val external = rel.attr("TargetMode").equals("External", ignoreCase = true)
            Relationship(
                id = id,
                type = rel.attr("Type").orEmpty(),
                target = if (external) target else resolve(part, target),
                external = external,
            )
        }.associateBy { it.id }
    }

    fun relationship(part: String, id: String?): Relationship? = id?.let { relationships(part)[it] }

    /** First relationship of [part] whose type ends with "/[typeSuffix]". */
    fun relationshipOfType(part: String, typeSuffix: String): Relationship? =
        relationships(part).values.firstOrNull { it.type.endsWith("/$typeSuffix") }

    fun relationshipsOfType(part: String, typeSuffix: String): List<Relationship> =
        relationships(part).values.filter { it.type.endsWith("/$typeSuffix") }

    override fun openImage(path: String): InputStream? = open(path, MAX_IMAGE_BYTES)

    override fun close() = zip.close()

    companion object {
        /** Uncompressed size limit for one XML part. */
        const val MAX_PART_BYTES = 96L * 1024 * 1024

        /** Uncompressed size limit for one image served to the viewer. */
        const val MAX_IMAGE_BYTES = 40L * 1024 * 1024

        fun relationshipsPath(part: String): String {
            val slash = part.lastIndexOf('/')
            return if (slash < 0) "_rels/$part.rels" else "${part.substring(0, slash)}/_rels/${part.substring(slash + 1)}.rels"
        }

        /** Resolves a relative [target] against the folder of [part], like a URL. */
        fun resolve(part: String, target: String): String {
            val decoded = try {
                URLDecoder.decode(target.replace("+", "%2B"), "UTF-8")
            } catch (_: IllegalArgumentException) {
                target
            }
            val segments = ArrayList<String>()
            if (!decoded.startsWith("/")) {
                val slash = part.lastIndexOf('/')
                if (slash > 0) segments += part.substring(0, slash).split('/')
            }
            for (segment in decoded.split('/')) {
                when (segment) {
                    "", "." -> Unit
                    ".." -> if (segments.isNotEmpty()) segments.removeAt(segments.lastIndex)
                    else -> segments += segment
                }
            }
            return segments.joinToString("/")
        }
    }
}

private class LimitedInputStream(input: InputStream, private val limit: Long) : FilterInputStream(input) {
    private var count = 0L

    private fun advance(n: Long) {
        if (n > 0) {
            count += n
            if (count > limit) throw IOException("Part is larger than $limit bytes")
        }
    }

    override fun read(): Int = super.read().also { if (it >= 0) advance(1) }

    override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { advance(it.toLong()) }

    override fun skip(n: Long): Long = super.skip(n).also { advance(it) }

    override fun markSupported(): Boolean = false
}
