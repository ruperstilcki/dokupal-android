package com.example.dokuflow.pdf

import android.graphics.Bitmap
import androidx.core.graphics.scale
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.graphics.PDXObject
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import java.io.IOException
import java.util.IdentityHashMap
import kotlin.math.max
import kotlin.math.roundToInt

/** How hard to squeeze pictures: their longest side in pixels and the JPEG quality. */
enum class CompressionLevel(val maxSide: Int, val quality: Float) {
    LIGHT(2400, 0.8f),
    MEDIUM(1600, 0.65f),
    STRONG(1100, 0.5f),
}

/**
 * Makes PDFs smaller by re-encoding large pictures as JPEG at a lower resolution. Text and
 * vector graphics are not touched. Pictures that would not get smaller, black-and-white scans
 * (which compress better as they are) and image masks are kept as they are.
 */
class PdfCompressor(private val level: CompressionLevel) {

    /** Number of pictures that were replaced. */
    var replaced = 0
        private set

    /** Original image stream → its replacement (or null when kept), so shared pictures are done once. */
    private val done = IdentityHashMap<COSBase, PDImageXObject?>()
    private val visitedForms = IdentityHashMap<COSBase, Unit>()

    fun compress(document: PDDocument, checkCancelled: () -> Unit) {
        for (page in document.pages) {
            checkCancelled()
            page.resources?.let { process(document, it, depth = 0, checkCancelled) }
        }
    }

    private fun process(document: PDDocument, resources: PDResources, depth: Int, checkCancelled: () -> Unit) {
        if (depth > MAX_FORM_DEPTH) return
        for (name in resources.xObjectNames.toList()) {
            checkCancelled()
            val xObject: PDXObject = try {
                resources.getXObject(name) ?: continue
            } catch (_: IOException) {
                continue
            }
            when (xObject) {
                is PDImageXObject -> {
                    val key = xObject.cosObject
                    val replacement = if (done.containsKey(key)) done[key] else recompress(document, xObject).also { done[key] = it }
                    if (replacement != null) resources.put(name, replacement)
                }
                is PDFormXObject -> {
                    val key = xObject.cosObject
                    if (visitedForms.put(key, Unit) == null) {
                        xObject.resources?.let { process(document, it, depth + 1, checkCancelled) }
                    }
                }
            }
        }
    }

    private fun recompress(document: PDDocument, image: PDImageXObject): PDImageXObject? {
        if (image.isStencil || image.bitsPerComponent == 1) return null
        val originalBytes = image.cosObject.length
        if (originalBytes < MIN_IMAGE_BYTES) return null
        val width = image.width
        val height = image.height
        if (width <= 0 || height <= 0) return null
        val longSide = max(width, height)
        // Decode at reduced resolution right away (every n-th pixel) so huge scans fit in memory.
        val subsampling = max(1, longSide / (level.maxSide * 2))
        if (width.toLong() * height / (subsampling.toLong() * subsampling) > MAX_DECODED_PIXELS) return null
        val decoded: Bitmap = try {
            image.getImage(null, subsampling) ?: return null
        } catch (_: IOException) {
            return null // e.g. JPEG 2000, which Android cannot decode
        } catch (_: RuntimeException) {
            return null
        } catch (_: OutOfMemoryError) {
            return null
        }
        var scaled: Bitmap? = null
        try {
            val masked = image.cosObject.containsKey(COSName.SMASK) || image.cosObject.containsKey(COSName.MASK)
            val currentLong = max(decoded.width, decoded.height)
            scaled = if (currentLong > level.maxSide) {
                val f = level.maxSide.toFloat() / currentLong
                decoded.scale((decoded.width * f).roundToInt().coerceAtLeast(1), (decoded.height * f).roundToInt().coerceAtLeast(1))
            } else {
                decoded
            }
            // Without a mask the alpha channel is meaningless; dropping it avoids an extra soft mask.
            if (!masked && scaled.config == Bitmap.Config.ARGB_8888) scaled.setHasAlpha(false)
            val candidate = JPEGFactory.createFromImage(document, scaled, level.quality)
            val newBytes = candidate.cosObject.length + (candidate.cosObject.getCOSStream(COSName.SMASK)?.length ?: 0L)
            if (newBytes >= originalBytes * 0.9) return null
            replaced++
            return candidate
        } catch (_: IOException) {
            return null
        } catch (_: OutOfMemoryError) {
            return null
        } finally {
            if (scaled != null && scaled !== decoded) scaled.recycle()
            decoded.recycle()
        }
    }

    private companion object {
        const val MIN_IMAGE_BYTES = 24 * 1024L
        const val MAX_DECODED_PIXELS = 30_000_000L
        const val MAX_FORM_DEPTH = 12
    }
}
