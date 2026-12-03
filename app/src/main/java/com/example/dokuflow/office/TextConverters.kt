package com.example.dokuflow.office

import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/** Plain text and comma/semicolon/tab separated files. */
internal object TextConverters {

    private const val MAX_TEXT_BYTES = 8 * 1024 * 1024

    /** Decodes with a BOM if present, else strict UTF-8, else Windows-1252 (never fails). */
    fun decode(bytes: ByteArray): String {
        return when {
            bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte() ->
                String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
            bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte() -> String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
            bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte() -> String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
            else -> try {
                Charsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString()
            } catch (_: CharacterCodingException) {
                String(bytes, Charset.forName("windows-1252"))
            }
        }
    }

    private fun read(file: File): Pair<String, Boolean> {
        val size = file.length()
        val truncated = size > MAX_TEXT_BYTES
        val bytes = file.inputStream().use { input ->
            val buffer = ByteArray(minOf(size, MAX_TEXT_BYTES.toLong()).toInt())
            var read = 0
            while (read < buffer.size) {
                val n = input.read(buffer, read, buffer.size - read)
                if (n < 0) break
                read += n
            }
            if (read < buffer.size) buffer.copyOf(read) else buffer
        }
        return decode(bytes) to truncated
    }

    fun plainText(file: File, labels: OfficeLabels): ConvertedDocument {
        val (text, truncated) = read(file)
        val out = HtmlBuilder()
        out.raw("<div class=\"page\"><pre>")
        if (text.isBlank()) out.text(labels.emptyDocument) else out.text(text.replace("\r\n", "\n"))
        out.raw("</pre></div>")
        return ConvertedDocument(out.toString(), truncated)
    }

    fun csv(file: File, name: String, labels: OfficeLabels): ConvertedSheet {
        val (text, truncated) = read(file)
        val grid = SheetGrid(name)
        grid.truncated = truncated
        val delimiter = detectDelimiter(text, name)
        var row = 0
        parseCsv(text, delimiter) { fields ->
            if (row >= SheetGrid.MAX_ROWS) {
                grid.truncated = true
                return@parseCsv false
            }
            fields.forEachIndexed { col, value ->
                val number = value.trim().replace(',', '.').toDoubleOrNull()
                val align = if (number != null && value.isNotBlank()) CellAlign.RIGHT else CellAlign.LEFT
                grid.put(row, col, SheetCell(value, null, align, '\n' in value))
            }
            row++
            true
        }
        return ConvertedSheet(name, grid.render(labels), grid.truncated)
    }

    fun detectDelimiter(text: String, name: String): Char {
        if (name.endsWith(".tsv", ignoreCase = true)) return '\t'
        val sample = text.lineSequence().take(10).toList()
        return listOf(',', ';', '\t', '|').maxByOrNull { d -> sample.sumOf { line -> countOutsideQuotes(line, d) } } ?: ','
    }

    private fun countOutsideQuotes(line: String, delimiter: Char): Int {
        var quoted = false
        var count = 0
        for (c in line) {
            if (c == '"') quoted = !quoted else if (c == delimiter && !quoted) count++
        }
        return count
    }

    /** RFC 4180 parsing; [onRow] returns false to stop. */
    fun parseCsv(text: String, delimiter: Char, onRow: (List<String>) -> Boolean) {
        val fields = ArrayList<String>()
        val field = StringBuilder()
        var quoted = false
        var i = 0
        var rowHasData = false
        while (i < text.length) {
            val c = text[i]
            if (quoted) {
                if (c == '"') {
                    if (i + 1 < text.length && text[i + 1] == '"') {
                        field.append('"')
                        i++
                    } else {
                        quoted = false
                    }
                } else {
                    field.append(c)
                }
            } else {
                when (c) {
                    '"' -> {
                        quoted = true
                        rowHasData = true
                    }
                    delimiter -> {
                        fields += field.toString()
                        field.clear()
                        rowHasData = true
                    }
                    '\r' -> Unit
                    '\n' -> {
                        fields += field.toString()
                        field.clear()
                        if (!onRow(fields.toList())) return
                        fields.clear()
                        rowHasData = false
                    }
                    else -> {
                        field.append(c)
                        rowHasData = true
                    }
                }
            }
            i++
        }
        if (rowHasData || field.isNotEmpty()) {
            fields += field.toString()
            onRow(fields.toList())
        }
    }
}
