package com.example.dokuflow.office

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.xmlpull.v1.XmlPullParserException
import java.io.Closeable
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.util.Locale
import java.util.zip.ZipException

class OfficeException(val reason: Reason, cause: Throwable? = null) : IOException(reason.name, cause) {
    enum class Reason { UNREADABLE, NOT_FOUND, TOO_LARGE, PROTECTED, UNSUPPORTED_VERSION, DAMAGED }
}

/** Pictures of an open document, served to the viewer by path. */
internal interface DocumentResources : Closeable {
    fun openImage(path: String): InputStream?
}

/** One screen of a converted document: the whole document, or one sheet of a workbook. */
data class HtmlPage(val title: String?, val html: String, val truncated: Boolean, val deck: SlideDeck? = null)

/** The slides of a presentation one by one, for showing them full screen. */
class SlideDeck(val width: Float, val height: Float, val slides: List<String>) {
    /** A page with only slide [index], centered on black and scaled to fit a view of the given aspect ratio. */
    fun page(index: Int, viewAspect: Float): String? {
        val slide = slides.getOrNull(index) ?: return null
        return OfficeHtml.presentation(slide, width, height, viewAspect)
    }
}

/**
 * A converted document. Holds the copied file open so the viewer can load its pictures; close it
 * when the viewer goes away (this also deletes the temporary copy).
 */
class RenderedDocument internal constructor(
    val format: OfficeFormat,
    val pages: List<HtmlPage>,
    private val resources: DocumentResources?,
    private val tempFile: File,
) : Closeable {
    val family: DocumentFamily get() = format.family

    /** Set for presentations. */
    val deck: SlideDeck? = pages.firstNotNullOfOrNull { it.deck }

    /** An image of the document for the viewer; anything that is not a displayable image is refused. */
    fun openResource(path: String): InputStream? {
        if (!isDisplayableImage(path)) return null
        return try {
            resources?.openImage(path)
        } catch (_: IOException) {
            null
        } catch (_: IllegalStateException) {
            null // Closed meanwhile.
        }
    }

    override fun close() {
        try {
            resources?.close()
        } catch (_: IOException) {
        }
        tempFile.delete()
    }
}

/** Copies a document out of its provider and converts it to HTML pages. */
class OfficeRenderer(private val context: Context) {

    private val cacheDir get() = File(context.cacheDir, "office")

    /** Removes copies left behind if the app was killed while a document was open. */
    fun clearCache() {
        cacheDir.listFiles()?.forEach { it.delete() }
    }

    suspend fun render(
        uri: Uri,
        displayName: String,
        hint: OfficeFormat,
        labels: OfficeLabels,
    ): RenderedDocument = withContext(Dispatchers.IO) {
        cacheDir.mkdirs()
        val temp = File.createTempFile("doc", ".bin", cacheDir)
        try {
            copy(uri, temp)
            ensureActive()
            OfficeConversion.convert(temp, displayName, hint, labels, Locale.getDefault(Locale.Category.FORMAT))
        } catch (e: Throwable) {
            temp.delete()
            throw e
        }
    }

    /** Copies [uri] into the cache for editing; the caller deletes the file when done. */
    suspend fun copyToCache(uri: Uri): File = withContext(Dispatchers.IO) {
        cacheDir.mkdirs()
        val temp = File.createTempFile("edit", ".bin", cacheDir)
        try {
            copy(uri, temp)
            temp
        } catch (e: Throwable) {
            temp.delete()
            throw e
        }
    }

    private fun copy(uri: Uri, target: File) {
        try {
            val input = context.contentResolver.openInputStream(uri) ?: throw OfficeException(OfficeException.Reason.UNREADABLE)
            input.use { source ->
                target.outputStream().use { sink ->
                    val buffer = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val n = source.read(buffer)
                        if (n < 0) break
                        total += n
                        if (total > MAX_FILE_BYTES) throw OfficeException(OfficeException.Reason.TOO_LARGE)
                        sink.write(buffer, 0, n)
                    }
                }
            }
        } catch (e: SecurityException) {
            throw OfficeException(OfficeException.Reason.UNREADABLE, e)
        } catch (e: FileNotFoundException) {
            throw OfficeException(OfficeException.Reason.NOT_FOUND, e)
        } catch (e: IllegalArgumentException) {
            throw OfficeException(OfficeException.Reason.NOT_FOUND, e) // Unknown provider or malformed URI.
        }
    }

    private companion object {
        const val MAX_FILE_BYTES = 150L * 1024 * 1024
    }
}

/** Format sniffing and conversion of a local copy; free of Android types so it runs in JVM tests. */
internal object OfficeConversion {

    /**
     * Converts [file] into pages. The returned document owns [file]: closing it deletes the file.
     * Every failure is reported as an [OfficeException].
     */
    fun convert(file: File, displayName: String, hint: OfficeFormat, labels: OfficeLabels, locale: Locale): RenderedDocument {
        var pkg: DocumentResources? = null
        try {
            val format = sniff(file, hint)
            val pages: List<HtmlPage> = when (format) {
                OfficeFormat.DOC, OfficeFormat.XLS, OfficeFormat.PPT -> {
                    val (pages, images) = convertLegacy(CompoundFile.open(file), format, displayName, labels, locale)
                    pkg = MemoryResources(images)
                    pages
                }
                OfficeFormat.TXT -> listOf(page(displayName, TextConverters.plainText(file, labels), labels))
                OfficeFormat.CSV -> {
                    val sheet = TextConverters.csv(file, displayName, labels)
                    listOf(HtmlPage(null, OfficeHtml.sheet(sheet.body, displayName), sheet.truncated))
                }
                else -> {
                    val zip = openPackage(file)
                    pkg = zip
                    convert(zip, format, displayName, labels, locale)
                }
            }
            return RenderedDocument(format, pages, pkg, file)
        } catch (e: Throwable) {
            try {
                pkg?.close()
            } catch (_: IOException) {
            }
            throw when (e) {
                is OfficeException -> e
                is kotlinx.coroutines.CancellationException -> e
                is XmlPullParserException, is ZipException, is IOException -> OfficeException(OfficeException.Reason.DAMAGED, e)
                is OutOfMemoryError -> OfficeException(OfficeException.Reason.TOO_LARGE, null)
                is RuntimeException, is StackOverflowError -> OfficeException(OfficeException.Reason.DAMAGED, e)
                else -> e
            }
        }
    }

    private fun convertLegacy(
        cfb: CompoundFile,
        format: OfficeFormat,
        title: String,
        labels: OfficeLabels,
        locale: Locale,
    ): Pair<List<HtmlPage>, Map<String, ByteArray>> = when (format) {
        OfficeFormat.DOC -> {
            val converter = DocConverter(cfb, labels)
            listOf(page(title, converter.convert(), labels)) to converter.images
        }
        OfficeFormat.XLS -> sheetPages(XlsConverter(cfb, labels, locale).convert(), title, labels) to emptyMap()
        OfficeFormat.PPT -> {
            val converter = PptConverter(cfb, labels)
            listOf(slidePage(converter.convert(), title, labels)) to converter.images
        }
        else -> error("not a legacy format")
    }

    private fun sheetPages(sheets: List<ConvertedSheet>, title: String, labels: OfficeLabels): List<HtmlPage> =
        sheets.map { HtmlPage(it.name, OfficeHtml.sheet(it.body, it.name), it.truncated) }
            .ifEmpty { listOf(HtmlPage(null, OfficeHtml.sheet("<div class=\"empty\">${escapeHtml(labels.emptySheet)}</div>", title), false)) }

    private fun slidePage(slides: ConvertedSlides, title: String, labels: OfficeLabels): HtmlPage {
        val body = (if (slides.truncated) "<div class=\"note\">${escapeHtml(labels.truncated)}</div>" else "") + slides.body
        val deck = SlideDeck(slides.width, slides.height, SLIDE.findAll(slides.body).map { it.value }.toList())
        return HtmlPage(null, OfficeHtml.slides(body, title, slides.width, slides.height), slides.truncated, deck)
    }

    private fun page(title: String, doc: ConvertedDocument, labels: OfficeLabels): HtmlPage {
        val body = (if (doc.truncated) "<div class=\"note\">${escapeHtml(labels.truncated)}</div>" else "") + doc.body
        return HtmlPage(null, OfficeHtml.document(body, title), doc.truncated)
    }

    private fun convert(
        pkg: OfficePackage,
        format: OfficeFormat,
        title: String,
        labels: OfficeLabels,
        locale: Locale,
    ): List<HtmlPage> = when (format) {
        OfficeFormat.DOCX -> listOf(page(title, DocxConverter(pkg, labels).convert(), labels))
        OfficeFormat.ODT -> listOf(page(title, OdtConverter(pkg, labels).convert(), labels))
        OfficeFormat.XLSX, OfficeFormat.ODS -> {
            val sheets = if (format == OfficeFormat.XLSX) XlsxConverter(pkg, labels, locale).convert() else OdsConverter(pkg, labels).convert()
            sheetPages(sheets, title, labels)
        }
        OfficeFormat.PPTX, OfficeFormat.ODP -> {
            val slides = if (format == OfficeFormat.PPTX) PptxConverter(pkg, labels).convert() else OdpConverter(pkg, labels).convert()
            listOf(slidePage(slides, title, labels))
        }
        else -> error("not a package format")
    }

    /** Converters escape all text, so a slide's markup cannot contain its own end tag. */
    private val SLIDE = Regex("<section class=\"slide\".*?</section>", RegexOption.DOT_MATCHES_ALL)

    /** Trusts the file content over its name: a ".docx" may really be an ODF file, or encrypted. */
    fun sniff(file: File, hint: OfficeFormat): OfficeFormat {
        val head = ByteArray(8)
        val read = file.inputStream().use { it.read(head) }
        if (read >= 8 && CompoundFile.isCompoundFile(head)) return sniffCompound(CompoundFile.open(file))
        val isZip = read >= 4 && head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte()
        if (!isZip) {
            return when (hint) {
                OfficeFormat.TXT, OfficeFormat.CSV -> hint
                else -> throw OfficeException(OfficeException.Reason.DAMAGED)
            }
        }
        openPackage(file).use {
            val mimetype = it.open("mimetype", 256)?.use { s -> s.readBytes().toString(Charsets.US_ASCII).trim() }
            when {
                mimetype != null && mimetype.startsWith("application/vnd.oasis.opendocument.text") -> return OfficeFormat.ODT
                mimetype != null && mimetype.startsWith("application/vnd.oasis.opendocument.spreadsheet") -> return OfficeFormat.ODS
                mimetype != null && mimetype.startsWith("application/vnd.oasis.opendocument.presentation") -> return OfficeFormat.ODP
                mimetype != null -> throw OfficeException(OfficeException.Reason.DAMAGED)
            }
            val main = it.relationshipOfType("", "officeDocument")?.target.orEmpty()
            return when {
                main.startsWith("word/") -> OfficeFormat.DOCX
                main.startsWith("xl/") -> OfficeFormat.XLSX
                main.startsWith("ppt/") -> OfficeFormat.PPTX
                it.has("word/document.xml") -> OfficeFormat.DOCX
                it.has("xl/workbook.xml") -> OfficeFormat.XLSX
                it.has("ppt/presentation.xml") -> OfficeFormat.PPTX
                else -> throw OfficeException(OfficeException.Reason.DAMAGED)
            }
        }
    }

    /** A legacy binary file, or an OOXML file encrypted with a password (also an OLE2 container). */
    private fun sniffCompound(cfb: CompoundFile): OfficeFormat = when {
        cfb.has("EncryptedPackage") || cfb.has("EncryptionInfo") -> throw OfficeException(OfficeException.Reason.PROTECTED)
        cfb.has("WordDocument") -> OfficeFormat.DOC
        cfb.has("Workbook") || cfb.has("Book") -> OfficeFormat.XLS
        cfb.has("PowerPoint Document") || cfb.has("PP40") -> OfficeFormat.PPT
        else -> throw OfficeException(OfficeException.Reason.UNSUPPORTED_VERSION)
    }

    private fun openPackage(file: File): OfficePackage = try {
        OfficePackage(file)
    } catch (e: ZipException) {
        throw OfficeException(OfficeException.Reason.DAMAGED, e)
    }
}
