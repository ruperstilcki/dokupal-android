package com.example.dokuflow.util

import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.PrintManager
import android.widget.Toast
import com.example.dokuflow.R
import java.io.FileOutputStream
import java.io.IOException
import kotlin.concurrent.thread

/** Sends a PDF to the system print dialog (which also offers "Save as PDF" and cloud printers). */
fun Context.printPdf(uri: Uri, displayName: String) {
    val manager = getSystemService(PrintManager::class.java) ?: return
    val job = displayName.substringBeforeLast('.').ifBlank { displayName }
    try {
        manager.print(job, PdfPrintAdapter(applicationContext, uri, job), PrintAttributes.Builder().build())
    } catch (_: RuntimeException) {
        Toast.makeText(this, R.string.viewer_no_app_found, Toast.LENGTH_SHORT).show()
    }
}

/** Hands the file to the print system as it is: the printer service lays out the pages itself. */
private class PdfPrintAdapter(private val context: Context, private val uri: Uri, private val job: String) : PrintDocumentAdapter() {
    private val main = Handler(Looper.getMainLooper())

    override fun onLayout(
        oldAttributes: PrintAttributes?,
        newAttributes: PrintAttributes,
        cancellationSignal: CancellationSignal,
        callback: LayoutResultCallback,
        extras: Bundle?,
    ) {
        if (cancellationSignal.isCanceled) {
            callback.onLayoutCancelled()
            return
        }
        val info = PrintDocumentInfo.Builder("$job.pdf")
            .setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
            .setPageCount(PrintDocumentInfo.PAGE_COUNT_UNKNOWN)
            .build()
        callback.onLayoutFinished(info, oldAttributes == null)
    }

    override fun onWrite(
        pages: Array<out PageRange>,
        destination: ParcelFileDescriptor,
        cancellationSignal: CancellationSignal,
        callback: WriteResultCallback,
    ) {
        thread(name = "print-copy") {
            val error = try {
                val input = context.contentResolver.openInputStream(uri) ?: throw IOException("No stream")
                input.use { source ->
                    FileOutputStream(destination.fileDescriptor).use { sink ->
                        val buffer = ByteArray(64 * 1024)
                        while (!cancellationSignal.isCanceled) {
                            val n = source.read(buffer)
                            if (n < 0) break
                            sink.write(buffer, 0, n)
                        }
                    }
                }
                null
            } catch (e: IOException) {
                e.message ?: "I/O error"
            } catch (e: SecurityException) {
                e.message ?: "Permission denied"
            }
            main.post {
                when {
                    cancellationSignal.isCanceled -> callback.onWriteCancelled()
                    error != null -> callback.onWriteFailed(error)
                    else -> callback.onWriteFinished(arrayOf(PageRange.ALL_PAGES))
                }
            }
        }
    }
}
