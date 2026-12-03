package com.example.dokuflow.pdf

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import androidx.core.graphics.createBitmap
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.LruCache
import android.util.SizeF
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.FileNotFoundException

/**
 * Renders small page previews with the platform [PdfRenderer]. The renderer is not
 * thread-safe, so all access is serialized; results are cached in memory.
 */
class PdfThumbnails private constructor(
    private val descriptor: ParcelFileDescriptor,
    private val renderer: PdfRenderer,
) {
    private val mutex = Mutex()
    private var closed = false
    /** Keyed by page index and width, so previews and full-size renders don't collide. */
    private val cache = object : LruCache<Long, Bitmap>(CACHE_BYTES) {
        override fun sizeOf(key: Long, value: Bitmap) = value.byteCount
    }

    val pageCount: Int = renderer.pageCount

    /** Width / height of each page in points, so placeholders can have the right shape. */
    suspend fun aspectRatio(index: Int): Float = mutex.withLock {
        withContext(Dispatchers.IO) {
            if (closed) return@withContext 1f / 1.414f
            renderer.openPage(index).use { it.width.toFloat() / it.height.coerceAtLeast(1) }
        }
    }

    /** Page size in points as displayed (rotation applied), or null once closed. */
    suspend fun pageSize(index: Int): SizeF? = mutex.withLock {
        withContext(Dispatchers.IO) {
            if (closed) return@withContext null
            renderer.openPage(index).use { SizeF(it.width.toFloat(), it.height.toFloat()) }
        }
    }

    suspend fun render(index: Int, widthPx: Int = THUMB_WIDTH_PX): Bitmap? {
        val key = index.toLong() shl 32 or widthPx.toLong()
        cache.get(key)?.let { return it }
        return mutex.withLock {
            withContext(Dispatchers.IO) {
                if (closed) return@withContext null
                renderer.openPage(index).use { page ->
                    val height = (widthPx * page.height.toFloat() / page.width.coerceAtLeast(1)).toInt().coerceAtLeast(1)
                    createBitmap(widthPx, height).also { bitmap ->
                        bitmap.eraseColor(Color.WHITE) // PDF pages are transparent by default
                        page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    }
                }
            }
        }?.also { cache.put(key, it) }
    }

    suspend fun close() {
        mutex.withLock {
            if (closed) return
            closed = true
            renderer.close()
            descriptor.close()
            cache.evictAll()
        }
    }

    companion object {
        const val THUMB_WIDTH_PX = 360
        private const val CACHE_BYTES = 48 * 1024 * 1024

        /**
         * Opens [uri] for previews. Throws [SecurityException] for password-protected files and
         * IOException for unreadable ones.
         */
        suspend fun open(context: Context, uri: Uri): PdfThumbnails = withContext(Dispatchers.IO) {
            val descriptor = context.contentResolver.openFileDescriptor(uri, "r")
                ?: throw FileNotFoundException(uri.toString())
            try {
                PdfThumbnails(descriptor, PdfRenderer(descriptor))
            } catch (t: Throwable) {
                descriptor.close()
                throw t
            }
        }
    }
}
