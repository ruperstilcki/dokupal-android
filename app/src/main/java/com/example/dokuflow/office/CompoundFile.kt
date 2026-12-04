package com.example.dokuflow.office

import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.util.Locale

/**
 * Reader for the OLE2 "compound file" container of legacy Office files (.doc, .xls, .ppt) and of
 * password protected OOXML files. Only top-level streams are exposed; that is all the converters
 * need. Corrupt structures surface as [OfficeException] (DAMAGED) or index errors, which the
 * caller maps to DAMAGED as well.
 */
internal class CompoundFile private constructor(private val data: ByteArray) {

    private class Entry(val name: String, val type: Int, val left: Int, val right: Int, val child: Int, val start: Int, val size: Int)

    private val sectorSize: Int
    private val fat: IntArray
    private val miniFat: IntArray
    private val miniCutoff: Int
    private val entries: List<Entry>
    private val miniStream: ByteArray

    init {
        if (data.size < HEADER_SIZE || !SIGNATURE.indices.all { data[it] == SIGNATURE[it] }) damaged()
        val sectorShift = data.u16(0x1E)
        if (sectorShift != 9 && sectorShift != 12) damaged()
        sectorSize = 1 shl sectorShift
        miniCutoff = data.i32(0x38).takeIf { it > 0 } ?: 4096

        val fatSectors = ArrayList<Int>()
        for (i in 0 until 109) data.i32(0x4C + 4 * i).takeIf { it >= 0 }?.let { fatSectors += it }
        var difat = data.i32(0x44)
        var guard = 0
        while (difat >= 0 && guard++ < MAX_SECTORS) {
            val offset = sectorOffset(difat)
            for (i in 0 until sectorSize / 4 - 1) data.i32(offset + 4 * i).takeIf { it >= 0 }?.let { fatSectors += it }
            difat = data.i32(offset + sectorSize - 4)
        }
        val perSector = sectorSize / 4
        fat = IntArray(fatSectors.size * perSector)
        fatSectors.forEachIndexed { index, sector ->
            val offset = sectorOffset(sector)
            for (i in 0 until perSector) fat[index * perSector + i] = data.i32(offset + 4 * i)
        }

        val directory = chain(data.i32(0x30), Int.MAX_VALUE)
        entries = (0 until directory.size / 128).map { i ->
            val o = i * 128
            val nameLength = directory.u16(o + 0x40).coerceIn(0, 64)
            val name = String(directory, o, (nameLength - 2).coerceAtLeast(0), Charsets.UTF_16LE)
            Entry(
                name = name,
                type = directory.u8(o + 0x42),
                left = directory.i32(o + 0x44),
                right = directory.i32(o + 0x48),
                child = directory.i32(o + 0x4C),
                start = directory.i32(o + 0x74),
                size = directory.i32(o + 0x78).let { if (it < 0) Int.MAX_VALUE else it },
            )
        }
        val root = entries.firstOrNull()?.takeIf { it.type == TYPE_ROOT } ?: damaged()
        val miniFatBytes = data.i32(0x3C).takeIf { it >= 0 }?.let { chain(it, Int.MAX_VALUE) } ?: ByteArray(0)
        miniFat = IntArray(miniFatBytes.size / 4) { miniFatBytes.i32(it * 4) }
        miniStream = if (root.start >= 0 && root.size > 0) chain(root.start, root.size) else ByteArray(0)
    }

    private fun sectorOffset(sector: Int): Int {
        val offset = (sector.toLong() + 1) * sectorSize
        if (sector < 0 || offset >= data.size) damaged() // The last sector may be cut short.
        return offset.toInt()
    }

    /** Follows a FAT chain from [start], returning at most [size] bytes. */
    private fun chain(start: Int, size: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        var sector = start
        var count = 0
        while (sector >= 0 && out.size() < size) {
            if (sector >= fat.size || count++ > fat.size) damaged()
            val offset = sectorOffset(sector)
            val n = minOf(sectorSize, data.size - offset, size - out.size())
            out.write(data, offset, n)
            sector = fat[sector]
        }
        if (size != Int.MAX_VALUE && out.size() < size) damaged()
        return out.toByteArray()
    }

    private fun miniChain(start: Int, size: Int): ByteArray {
        val out = ByteArray(size)
        var sector = start
        var written = 0
        var count = 0
        while (written < size) {
            if (sector < 0 || sector >= miniFat.size || count++ > miniFat.size) damaged()
            val offset = sector * MINI_SECTOR
            val n = minOf(MINI_SECTOR, size - written)
            if (offset + n > miniStream.size) damaged()
            System.arraycopy(miniStream, offset, out, written, n)
            written += n
            sector = miniFat[sector]
        }
        return out
    }

    /** Names of the streams and storages directly under the root. */
    val names: List<String> by lazy {
        val result = ArrayList<String>()
        val seen = HashSet<Int>()
        fun walk(index: Int) {
            if (index < 0 || index >= entries.size || !seen.add(index)) return
            val entry = entries[index]
            walk(entry.left)
            result += entry.name
            walk(entry.right)
        }
        walk(entries[0].child)
        result
    }

    fun has(name: String): Boolean = find(name) != null

    private fun find(name: String): Entry? {
        val wanted = name.lowercase(Locale.ROOT)
        val seen = HashSet<Int>()
        fun walk(index: Int): Entry? {
            if (index < 0 || index >= entries.size || !seen.add(index)) return null
            val entry = entries[index]
            if (entry.name.lowercase(Locale.ROOT) == wanted) return entry
            return walk(entry.left) ?: walk(entry.right)
        }
        return walk(entries[0].child)
    }

    /** The whole content of a top-level stream, or null if there is none with that name. */
    fun stream(name: String): ByteArray? {
        val entry = find(name)?.takeIf { it.type == TYPE_STREAM } ?: return null
        if (entry.size > MAX_STREAM_BYTES) throw OfficeException(OfficeException.Reason.TOO_LARGE)
        if (entry.size == 0) return ByteArray(0)
        return if (entry.size < miniCutoff) miniChain(entry.start, entry.size) else chain(entry.start, entry.size)
    }

    companion object {
        private const val HEADER_SIZE = 512
        private const val MINI_SECTOR = 64
        private const val TYPE_STREAM = 2
        private const val TYPE_ROOT = 5
        private const val MAX_SECTORS = 1 shl 20
        private const val MAX_FILE_BYTES = 80L * 1024 * 1024
        private const val MAX_STREAM_BYTES = 80 * 1024 * 1024

        val SIGNATURE = byteArrayOf(0xD0.toByte(), 0xCF.toByte(), 0x11, 0xE0.toByte(), 0xA1.toByte(), 0xB1.toByte(), 0x1A, 0xE1.toByte())

        fun open(file: File): CompoundFile {
            if (file.length() > MAX_FILE_BYTES) throw OfficeException(OfficeException.Reason.TOO_LARGE)
            return CompoundFile(file.readBytes())
        }

        fun isCompoundFile(head: ByteArray): Boolean = head.size >= 8 && SIGNATURE.indices.all { head[it] == SIGNATURE[it] }

        private fun damaged(): Nothing = throw OfficeException(OfficeException.Reason.DAMAGED)
    }
}

/** Images taken out of a legacy file, served to the viewer from memory. */
internal class MemoryResources(private val images: Map<String, ByteArray>) : DocumentResources {
    override fun openImage(path: String): InputStream? = images[path]?.let { ByteArrayInputStream(it) }

    override fun close() = Unit
}

// Little-endian readers for the binary formats.

internal fun ByteArray.u8(offset: Int): Int = this[offset].toInt() and 0xFF

internal fun ByteArray.u16(offset: Int): Int = (this[offset].toInt() and 0xFF) or ((this[offset + 1].toInt() and 0xFF) shl 8)

internal fun ByteArray.i16(offset: Int): Int = u16(offset).toShort().toInt()

internal fun ByteArray.i32(offset: Int): Int =
    (this[offset].toInt() and 0xFF) or
        ((this[offset + 1].toInt() and 0xFF) shl 8) or
        ((this[offset + 2].toInt() and 0xFF) shl 16) or
        ((this[offset + 3].toInt() and 0xFF) shl 24)

internal fun ByteArray.i64(offset: Int): Long = (i32(offset).toLong() and 0xFFFFFFFFL) or (i32(offset + 4).toLong() shl 32)

internal fun ByteArray.f64(offset: Int): Double = java.lang.Double.longBitsToDouble(i64(offset))

/**
 * OfficeArt pictures (the drawing layer shared by Word, Excel and PowerPoint 97-2003). Only JPEG
 * and PNG are kept: the WebView cannot show the metafiles (EMF/WMF) old Office used for clip art.
 */
internal object OfficeArt {
    const val BLIP_FIRST = 0xF018
    const val BLIP_LAST = 0xF117
    const val FBSE = 0xF007

    /**
     * Reads the blip record at [offset] (header included) and returns the picture bytes with a file
     * extension, or null for formats the viewer cannot show.
     */
    fun blip(data: ByteArray, offset: Int): Pair<String, ByteArray>? {
        if (offset < 0 || offset + 8 > data.size) return null
        val instance = data.u16(offset) ushr 4
        val type = data.u16(offset + 2)
        val length = data.i32(offset + 4)
        if (type !in BLIP_FIRST..BLIP_LAST || length < 0 || offset + 8L + length > data.size) return null
        val (extension, header) = when (instance) {
            0x46A, 0x6E2 -> "jpg" to 17
            0x46B, 0x6E3 -> "jpg" to 33
            0x6E0 -> "png" to 17
            0x6E1 -> "png" to 33
            else -> return null
        }
        if (length <= header) return null
        return extension to data.copyOfRange(offset + 8 + header, offset + 8 + length)
    }

    /**
     * An FBSE record at [offset]: the picture it embeds right after its fixed part, or, when the
     * picture lives elsewhere (PowerPoint's "Pictures" stream), its offset there in the second value.
     */
    fun fbse(data: ByteArray, offset: Int): Pair<Pair<String, ByteArray>?, Int> {
        val length = data.i32(offset + 4)
        val body = offset + 8
        val foDelay = data.i32(body + 28)
        val nameBytes = data.u8(body + 33)
        val embedded = body + 36 + nameBytes
        val picture = if (embedded + 8 <= offset + 8 + length) blip(data, embedded) else null
        return picture to foDelay
    }
}
