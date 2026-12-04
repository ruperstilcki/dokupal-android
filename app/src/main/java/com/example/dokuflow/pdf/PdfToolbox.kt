package com.example.dokuflow.pdf

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import androidx.core.graphics.createBitmap
import com.example.dokuflow.R
import com.example.dokuflow.data.OutputStore
import com.example.dokuflow.data.SavedFile
import com.example.dokuflow.pdf.annotate.Mark
import com.example.dokuflow.pdf.annotate.MarkWriter
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.multipdf.PDFMergerUtility
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.pdmodel.font.PDType0Font
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import com.example.dokuflow.util.queryUriInfo
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import kotlin.coroutines.coroutineContext
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt
import java.util.UUID

enum class ToolError {
    PASSWORD_PROTECTED, UNREADABLE, WRITE_FAILED, TOO_LARGE, WRONG_PASSWORD, NOT_PROTECTED, NOT_SMALLER,
    /** The OCR model is missing and Google Play services could not install it. */
    OCR_UNAVAILABLE,
    /** OCR ran but found no text (blank pages, or a script it cannot read). */
    NO_TEXT_FOUND,
    /** Every page already has text, so OCR had nothing to do. */
    ALREADY_HAS_TEXT,
    /** The pages are in a script OCR cannot read (in practice Cyrillic). */
    UNSUPPORTED_SCRIPT,
}

/** A tool failure with the reason shown to the user. */
class ToolException(val error: ToolError, cause: Throwable? = null) : Exception(error.name, cause)

enum class PageSizeOption { A4, FIT_IMAGE }

enum class ImageFormat(val extension: String, val mimeType: String, val compressFormat: Bitmap.CompressFormat) {
    JPEG("jpg", "image/jpeg", Bitmap.CompressFormat.JPEG),
    PNG("png", "image/png", Bitmap.CompressFormat.PNG),
}

/** A compressed copy and the file sizes before and after, in bytes. */
data class CompressionResult(val file: SavedFile, val sizeBefore: Long, val sizeAfter: Long)

/** Progress of [PdfToolbox.recognizeText]. */
sealed interface OcrProgress {
    /** Play services is installing the recognition model; [percent] is null while unknown. */
    data class Downloading(val percent: Int?) : OcrProgress
    /** Working on zero-based [page] of [pageCount]. */
    data class Page(val page: Int, val pageCount: Int) : OcrProgress
}

/**
 * The searchable copy (and text file), how many pages got new text, and how many were left out
 * because they already had text or looked like an unsupported script.
 */
data class OcrResult(val files: List<SavedFile>, val recognizedPages: Int, val skippedPages: Int, val unsupportedPages: Int)

/** Page-by-page access to a PDF's text, e.g. for reading aloud. Close it when done. */
class PdfTextReader internal constructor(private val document: PDDocument) : java.io.Closeable {
    private val stripper = PDFTextStripper()

    val pageCount: Int get() = document.numberOfPages

    /** The text of zero-based page [index]; empty when there is none or it cannot be read. */
    @Synchronized
    fun pageText(index: Int): String = document.pageText(stripper, index)

    @Synchronized
    override fun close() = document.close()
}

/** Text of zero-based page [index] in content order; empty if it cannot be extracted. */
private fun PDDocument.pageText(stripper: PDFTextStripper, index: Int): String = try {
    stripper.startPage = index + 1
    stripper.endPage = index + 1
    stripper.getText(this)
} catch (_: IOException) {
    ""
} catch (_: RuntimeException) {
    "" // Broken fonts or content streams; treat the page as having no text.
}

/** One entry of a PDF's table of contents; [page] is zero-based, null when it points nowhere. */
data class OutlineEntry(val title: String, val page: Int?, val level: Int)

/**
 * PDF operations built on PDFBox. Everything runs on [Dispatchers.IO]; failures are thrown as
 * [ToolException]. Large documents are buffered in temp files rather than in memory.
 */
class PdfToolbox(private val context: Context, private val output: OutputStore) {

    private val resolver get() = context.contentResolver

    /** Appends [sources] in order, keeping bookmarks and form fields where possible. */
    suspend fun merge(sources: List<Uri>, outputName: String): SavedFile = runTool {
        PDDocument(memorySetting()).use { destination ->
            val opened = mutableListOf<PDDocument>()
            try {
                val merger = PDFMergerUtility()
                for (uri in sources) {
                    coroutineContext.ensureActive()
                    val source = load(uri).also { opened += it }
                    merger.appendDocument(destination, source)
                }
                save(destination, outputName)
            } finally {
                opened.forEach { it.closeQuietly() }
            }
        }
    }

    /** Writes one new PDF per entry of [files]; each entry lists zero-based source pages. */
    suspend fun split(source: Uri, files: List<List<Int>>, outputName: (index: Int, pages: List<Int>) -> String): List<SavedFile> = runTool {
        load(source).use { document ->
            files.mapIndexed { index, pages ->
                coroutineContext.ensureActive()
                writeSubset(document, pages.map { PageItem(it) }, outputName(index, pages))
            }
        }
    }

    /** Rebuilds [source] with the pages, order and rotations in [pages]. */
    suspend fun rebuild(source: Uri, pages: List<PageItem>, outputName: String): SavedFile = runTool {
        load(source).use { document -> writeSubset(document, pages, outputName) }
    }

    /** One page per image, in order. Images are scaled down to print quality to keep files small. */
    suspend fun imagesToPdf(images: List<Uri>, pageSize: PageSizeOption, outputName: String): SavedFile = runTool {
        PDDocument(memorySetting()).use { document ->
            for (uri in images) {
                coroutineContext.ensureActive()
                val bitmap = decodeImage(uri)
                val image = try {
                    JPEGFactory.createFromImage(document, bitmap, JPEG_QUALITY)
                } finally {
                    bitmap.recycle()
                }
                val landscape = image.width > image.height
                val box = when (pageSize) {
                    PageSizeOption.A4 -> if (landscape) PDRectangle(A4.height, A4.width) else A4
                    PageSizeOption.FIT_IMAGE -> PDRectangle(A4.width, A4.width * image.height / image.width)
                }
                val margin = if (pageSize == PageSizeOption.A4) A4_MARGIN else 0f
                val scale = min((box.width - 2 * margin) / image.width, (box.height - 2 * margin) / image.height)
                val w = image.width * scale
                val h = image.height * scale
                val page = PDPage(box)
                document.addPage(page)
                PDPageContentStream(document, page).use { content ->
                    content.drawImage(image, (box.width - w) / 2, (box.height - h) / 2, w, h)
                }
            }
            save(document, outputName)
        }
    }

    /** Draws [marks] onto a copy of [source]; the original file is never modified. */
    @SuppressLint("ResourceType") // A font resource is a plain file; reading its bytes is intended.
    suspend fun annotate(source: Uri, marks: List<Mark>, outputName: String): SavedFile = runTool {
        load(source).use { document ->
            MarkWriter(
                openFont = { context.resources.openRawResource(R.font.noto_sans_regular) },
                loadImage = ::loadMarkImage,
            ).draw(document, marks)
            save(document, outputName)
        }
    }

    /** Adds page numbers to a copy of [source]. */
    suspend fun addPageNumbers(source: Uri, options: PageNumberOptions, outputName: String): SavedFile = runTool {
        val job = coroutineContext
        load(source).use { document ->
            stamper().addPageNumbers(document, options) { job.ensureActive() }
            save(document, outputName)
        }
    }

    /** Writes [options] text across every page of a copy of [source]. */
    suspend fun addWatermark(source: Uri, options: WatermarkOptions, outputName: String): SavedFile = runTool {
        val job = coroutineContext
        load(source).use { document ->
            stamper().addWatermark(document, options) { job.ensureActive() }
            save(document, outputName)
        }
    }

    /**
     * Saves a copy that needs [password] to open (AES-256). A random owner password keeps the
     * chosen restrictions in place; editing is never allowed.
     */
    suspend fun protect(source: Uri, password: String, allowPrinting: Boolean, allowCopying: Boolean, outputName: String): SavedFile =
        runTool {
            load(source).use { document ->
                val permissions = AccessPermission().apply {
                    setCanPrint(allowPrinting)
                    setCanPrintFaithful(allowPrinting)
                    setCanExtractContent(allowCopying)
                    setCanExtractForAccessibility(true)
                    setCanModify(false)
                    setCanModifyAnnotations(false)
                    setCanAssembleDocument(false)
                    setCanFillInForm(true)
                }
                val owner = UUID.randomUUID().toString() + UUID.randomUUID().toString()
                document.protect(StandardProtectionPolicy(owner, password, permissions).apply { encryptionKeyLength = 256 })
                save(document, outputName)
            }
        }

    /** Saves a copy without password and restrictions; [password] opens the original. */
    suspend fun unlock(source: Uri, password: String, outputName: String): SavedFile = runTool {
        val input = resolver.openInputStream(source) ?: throw FileNotFoundException(source.toString())
        val document = try {
            input.use { PDDocument.load(it, password, memorySetting()) }
        } catch (e: InvalidPasswordException) {
            throw ToolException(ToolError.WRONG_PASSWORD, e)
        }
        document.use {
            if (!it.isEncrypted) throw ToolException(ToolError.NOT_PROTECTED)
            it.isAllSecurityToBeRemoved = true
            save(it, outputName)
        }
    }

    /** Re-encodes large pictures; fails with [ToolError.NOT_SMALLER] when that saves (almost) nothing. */
    suspend fun compress(source: Uri, level: CompressionLevel, outputName: String): CompressionResult = runTool {
        val job = coroutineContext
        val before = sizeOf(source)
        load(source).use { document ->
            PdfCompressor(level).compress(document) { job.ensureActive() }
            val temp = File.createTempFile("compressed", ".pdf", context.cacheDir)
            try {
                try {
                    temp.outputStream().buffered().use { document.save(it) }
                } catch (e: IOException) {
                    throw ToolException(ToolError.WRITE_FAILED, e)
                }
                val after = temp.length()
                if (after >= before * 0.97) throw ToolException(ToolError.NOT_SMALLER)
                job.ensureActive()
                val saved = try {
                    output.savePdf(outputName) { out -> temp.inputStream().use { it.copyTo(out) } }
                } catch (e: IOException) {
                    throw ToolException(ToolError.WRITE_FAILED, e)
                }
                CompressionResult(saved, before, after)
            } finally {
                temp.delete()
            }
        }
    }

    /**
     * Renders [pages] (zero-based; all when null) to image files at [dpi]. Very large pages are
     * rendered smaller so they fit in memory.
     */
    suspend fun toImages(
        source: Uri,
        pages: List<Int>?,
        dpi: Int,
        format: ImageFormat,
        outputName: (page: Int) -> String,
    ): List<SavedFile> = runTool {
        val job = coroutineContext
        val descriptor = resolver.openFileDescriptor(source, "r") ?: throw FileNotFoundException(source.toString())
        descriptor.use { fd ->
            val renderer = try {
                PdfRenderer(fd)
            } catch (e: SecurityException) {
                throw ToolException(ToolError.PASSWORD_PROTECTED, e) // How PdfRenderer reports encryption.
            }
            renderer.use {
                val indices = pages ?: (0 until renderer.pageCount).toList()
                indices.map { index ->
                    job.ensureActive()
                    val bitmap = renderer.renderPage(index, dpi, MAX_RENDER_SIDE, MAX_RENDER_PIXELS)
                    try {
                        output.saveFile(outputName(index), format.extension, format.mimeType) { out ->
                            bitmap.compress(format.compressFormat, IMAGE_QUALITY, out)
                        }
                    } catch (e: IOException) {
                        throw ToolException(ToolError.WRITE_FAILED, e)
                    } finally {
                        bitmap.recycle()
                    }
                }
            }
        }
    }

    /**
     * Makes scanned pages searchable: renders each page, recognizes its Latin-script text on the
     * device and adds it as an invisible layer to a copy. Pages that already have text are kept
     * as they are when [skipPagesWithText] is set. With [saveText] the text also goes to a .txt file.
     */
    @SuppressLint("ResourceType") // A font resource is a plain file; reading its bytes is intended.
    suspend fun recognizeText(
        source: Uri,
        skipPagesWithText: Boolean,
        saveText: Boolean,
        outputName: String,
        onProgress: (OcrProgress) -> Unit,
    ): OcrResult = runTool {
        val job = coroutineContext
        LatinTextRecognizer(context).use { recognizer ->
            recognizer.ensureModel { percent -> onProgress(OcrProgress.Downloading(percent)) }
            val descriptor = resolver.openFileDescriptor(source, "r") ?: throw FileNotFoundException(source.toString())
            descriptor.use { fd ->
                val renderer = try {
                    PdfRenderer(fd)
                } catch (e: SecurityException) {
                    throw ToolException(ToolError.PASSWORD_PROTECTED, e)
                }
                renderer.use {
                    load(source).use { document ->
                        val pageCount = min(renderer.pageCount, document.numberOfPages)
                        val font = context.resources.openRawResource(R.font.noto_sans_regular).use { PDType0Font.load(document, it, true) }
                        val writer = OcrTextWriter(font)
                        val stripper = PDFTextStripper()
                        val pageTexts = ArrayList<String>(pageCount)
                        var recognized = 0
                        var skipped = 0
                        var unsupported = 0
                        for (index in 0 until pageCount) {
                            job.ensureActive()
                            onProgress(OcrProgress.Page(index, pageCount))
                            val existing = document.pageText(stripper, index)
                            if (skipPagesWithText && ScriptSample.of(existing).hasText) {
                                skipped++
                                pageTexts += existing.trim()
                                continue
                            }
                            val bitmap = renderer.renderPage(index, OCR_DPI, OCR_MAX_SIDE, OCR_MAX_PIXELS)
                            val imageWidth = bitmap.width
                            val imageHeight = bitmap.height
                            val lines = try {
                                recognizer.recognize(bitmap)
                            } finally {
                                bitmap.recycle()
                            }
                            val pageText = lines.joinToString("\n") { it.text }
                            when {
                                lines.isEmpty() -> pageTexts += ""
                                // Cyrillic read as Latin is gibberish; an empty page beats a wrong text layer.
                                MisreadScript.isLikely(pageText) -> {
                                    unsupported++
                                    pageTexts += ""
                                }
                                else -> {
                                    writer.write(document, document.getPage(index), lines, imageWidth, imageHeight)
                                    recognized++
                                    pageTexts += pageText
                                }
                            }
                        }
                        if (recognized == 0) {
                            throw ToolException(
                                when {
                                    unsupported > 0 -> ToolError.UNSUPPORTED_SCRIPT
                                    pageCount > 0 && skipped == pageCount -> ToolError.ALREADY_HAS_TEXT
                                    else -> ToolError.NO_TEXT_FOUND
                                },
                            )
                        }
                        job.ensureActive()
                        val files = mutableListOf(save(document, outputName))
                        if (saveText) {
                            val text = pageTexts.joinToString("\n\n").trim() + "\n"
                            files += try {
                                output.saveFile(outputName, "txt", "text/plain") { out -> out.write(text.toByteArray(Charsets.UTF_8)) }
                            } catch (e: IOException) {
                                throw ToolException(ToolError.WRITE_FAILED, e)
                            }
                        }
                        OcrResult(files, recognized, skipped, unsupported)
                    }
                }
            }
        }
    }

    /** Opens [source] for reading its text page by page; the caller closes the reader. */
    suspend fun openTextReader(source: Uri): PdfTextReader = runTool { PdfTextReader(load(source)) }

    /** Counts letters (and Cyrillic ones) on the first pages, up to about [enoughLetters]. */
    suspend fun sampleText(source: Uri, maxPages: Int = 10, enoughLetters: Int = 400): ScriptSample = runTool {
        load(source).use { document ->
            val stripper = PDFTextStripper()
            var sample = ScriptSample.EMPTY
            for (index in 0 until min(maxPages, document.numberOfPages)) {
                coroutineContext.ensureActive()
                sample += ScriptSample.of(document.pageText(stripper, index))
                if (sample.letters >= enoughLetters) break
            }
            sample
        }
    }

    /** Reads the document's table of contents (bookmarks embedded by the author), flattened. */
    suspend fun readOutline(source: Uri): List<OutlineEntry> = runTool {
        load(source).use { document ->
            val root = document.documentCatalog.documentOutline ?: return@use emptyList()
            val pages = document.pages
            val entries = mutableListOf<OutlineEntry>()
            // Iterative walk with a cap: broken files can contain cycles.
            val stack = ArrayDeque<Pair<PDOutlineItem, Int>>()
            root.firstChild?.let { stack.addLast(it to 0) }
            while (stack.isNotEmpty() && entries.size < MAX_OUTLINE_ENTRIES) {
                val (item, level) = stack.removeLast()
                val page = try {
                    item.findDestinationPage(document)?.let { pages.indexOf(it) }?.takeIf { it >= 0 }
                } catch (_: IOException) {
                    null
                }
                entries += OutlineEntry(item.title?.trim().orEmpty(), page, level)
                item.nextSibling?.let { stack.addLast(it to level) }
                if (level < MAX_OUTLINE_DEPTH) item.firstChild?.let { stack.addLast(it to level + 1) }
            }
            entries
        }
    }

    /** Copies a PDF produced elsewhere (e.g. the document scanner) into the DokuFlow folder. */
    suspend fun importPdf(source: Uri, outputName: String): SavedFile = runTool {
        val input = resolver.openInputStream(source) ?: throw FileNotFoundException(source.toString())
        input.use { stream -> output.savePdf(outputName) { out -> stream.copyTo(out) } }
    }

    @SuppressLint("ResourceType") // A font resource is a plain file; reading its bytes is intended.
    private fun stamper() = PdfStamper { context.resources.openRawResource(R.font.noto_sans_regular) }

    private fun sizeOf(uri: Uri): Long {
        resolver.queryUriInfo(uri).sizeBytes?.takeIf { it > 0 }?.let { return it }
        val input = resolver.openInputStream(uri) ?: throw FileNotFoundException(uri.toString())
        return input.use { stream ->
            val buffer = ByteArray(64 * 1024)
            var total = 0L
            while (true) {
                val n = stream.read(buffer)
                if (n < 0) break
                total += n
            }
            total
        }
    }

    private suspend fun writeSubset(document: PDDocument, pages: List<PageItem>, outputName: String): SavedFile {
        PDDocument(memorySetting()).use { target ->
            for (item in pages) {
                val imported = target.importPage(document.getPage(item.sourceIndex))
                if (item.rotation != 0) imported.rotation = (imported.rotation + item.rotation) % 360
            }
            return save(target, outputName)
        }
    }

    private suspend fun save(document: PDDocument, outputName: String): SavedFile =
        try {
            output.savePdf(outputName) { out -> document.save(out) }
        } catch (e: IOException) {
            throw ToolException(ToolError.WRITE_FAILED, e)
        }

    private fun load(uri: Uri): PDDocument {
        val input = resolver.openInputStream(uri) ?: throw FileNotFoundException(uri.toString())
        return input.use { PDDocument.load(it, memorySetting()) }
    }

    /** Pictures placed while annotating were saved as JPEG (embedded as is) or PNG (keeps transparency). */
    private fun loadMarkImage(document: PDDocument, path: String): PDImageXObject {
        val file = File(path)
        if (file.extension.equals("jpg", ignoreCase = true)) {
            return file.inputStream().use { JPEGFactory.createFromStream(document, it) }
        }
        val bitmap = BitmapFactory.decodeFile(path) ?: throw IOException("Unreadable picture")
        return try {
            LosslessFactory.createFromImage(document, bitmap)
        } finally {
            bitmap.recycle()
        }
    }

    private fun decodeImage(uri: Uri): Bitmap {
        val source = ImageDecoder.createSource(resolver, uri)
        // ImageDecoder applies EXIF rotation, so phone photos come out upright.
        val decoded = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            val longSide = max(info.size.width, info.size.height)
            if (longSide > MAX_IMAGE_SIDE) {
                val scale = MAX_IMAGE_SIDE.toFloat() / longSide
                decoder.setTargetSize((info.size.width * scale).toInt().coerceAtLeast(1), (info.size.height * scale).toInt().coerceAtLeast(1))
            }
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
        if (!decoded.hasAlpha()) return decoded
        // JPEG has no transparency: flatten onto white so transparent areas don't turn black.
        val flat = createBitmap(decoded.width, decoded.height)
        Canvas(flat).apply {
            drawColor(Color.WHITE)
            drawBitmap(decoded, 0f, 0f, null)
        }
        decoded.recycle()
        return flat
    }

    /** Renders zero-based page [index] on white at [dpi], smaller when it would exceed the limits. */
    private fun PdfRenderer.renderPage(index: Int, dpi: Int, maxSide: Float, maxPixels: Float): Bitmap =
        openPage(index).use { page ->
            val w = page.width.coerceAtLeast(1).toFloat()
            val h = page.height.coerceAtLeast(1).toFloat()
            val scale = minOf(dpi / 72f, maxSide / max(w, h), sqrt(maxPixels / (w * h)))
            createBitmap((w * scale).roundToInt().coerceAtLeast(1), (h * scale).roundToInt().coerceAtLeast(1)).also { bmp ->
                bmp.eraseColor(Color.WHITE)
                page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            }
        }

    private fun memorySetting(): MemoryUsageSetting =
        MemoryUsageSetting.setupMixed(MAIN_MEMORY_BYTES).setTempDir(context.cacheDir)

    /** Runs [block] on the IO dispatcher and translates failures into [ToolException]s. */
    private suspend fun <T> runTool(block: suspend () -> T): T = withContext(Dispatchers.IO) {
        try {
            block()
        } catch (e: ToolException) {
            throw e
        } catch (e: InvalidPasswordException) {
            throw ToolException(ToolError.PASSWORD_PROTECTED, e)
        } catch (e: OutOfMemoryError) {
            throw ToolException(ToolError.TOO_LARGE, e)
        } catch (e: IOException) {
            throw ToolException(ToolError.UNREADABLE, e)
        } catch (e: SecurityException) {
            throw ToolException(ToolError.UNREADABLE, e)
        } catch (e: IllegalArgumentException) {
            throw ToolException(ToolError.UNREADABLE, e)
        }
    }

    private fun PDDocument.closeQuietly() {
        try {
            close()
        } catch (_: IOException) {
        }
    }

    private companion object {
        val A4: PDRectangle = PDRectangle.A4
        const val A4_MARGIN = 24f
        const val JPEG_QUALITY = 0.85f
        /** ~A4 at 300 dpi. */
        const val MAX_IMAGE_SIDE = 3508
        const val MAIN_MEMORY_BYTES = 32L * 1024 * 1024
        const val MAX_OUTLINE_ENTRIES = 2000
        const val MAX_OUTLINE_DEPTH = 8
        const val MAX_RENDER_SIDE = 6000f
        const val MAX_RENDER_PIXELS = 24_000_000f
        const val IMAGE_QUALITY = 92
        /** Body text at 240 dpi is ~30 px tall, plenty for ML Kit, at a third of 300 dpi's memory. */
        const val OCR_DPI = 240
        const val OCR_MAX_SIDE = 3200f
        const val OCR_MAX_PIXELS = 8_000_000f
    }
}
