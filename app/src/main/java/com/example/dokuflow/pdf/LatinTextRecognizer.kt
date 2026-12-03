package com.example.dokuflow.pdf

import android.content.Context
import android.graphics.Bitmap
import com.google.android.gms.common.moduleinstall.InstallStatusListener
import com.google.android.gms.common.moduleinstall.ModuleInstall
import com.google.android.gms.common.moduleinstall.ModuleInstallRequest
import com.google.android.gms.common.moduleinstall.ModuleInstallStatusUpdate
import com.google.android.gms.common.moduleinstall.ModuleInstallStatusUpdate.InstallState
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.common.MlKitException
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.Closeable
import java.util.concurrent.ExecutionException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * On-device OCR for Latin script (English, Serbian Latin, German, …) with ML Kit. The model is
 * not bundled: Google Play services installs it once, which [ensureModel] takes care of.
 * Cyrillic is not supported.
 */
class LatinTextRecognizer(private val context: Context) : Closeable {

    private val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

    /**
     * Waits until the recognition model is installed, asking Play services to download it if
     * needed. [onDownload] reports the progress in percent (null while unknown).
     */
    suspend fun ensureModel(onDownload: (Int?) -> Unit) {
        val client = ModuleInstall.getClient(context)
        val available = try {
            Tasks.await(client.areModulesAvailable(recognizer)).areModulesAvailable()
        } catch (e: ExecutionException) {
            throw ToolException(ToolError.OCR_UNAVAILABLE, e)
        }
        if (available) return
        onDownload(null)
        suspendCancellableCoroutine { continuation ->
            val listener = object : InstallStatusListener {
                override fun onInstallStatusUpdated(update: ModuleInstallStatusUpdate) {
                    when (update.installState) {
                        InstallState.STATE_COMPLETED -> finish(this) { continuation.resume(Unit) }
                        InstallState.STATE_FAILED, InstallState.STATE_CANCELED -> finish(this) {
                            continuation.resumeWithException(ToolException(ToolError.OCR_UNAVAILABLE))
                        }
                        else -> update.progressInfo?.let { info ->
                            if (info.totalBytesToDownload > 0) onDownload((info.bytesDownloaded * 100 / info.totalBytesToDownload).toInt())
                        }
                    }
                }

                private fun finish(listener: InstallStatusListener, resume: () -> Unit) {
                    client.unregisterListener(listener)
                    if (continuation.isActive) resume()
                }
            }
            val request = ModuleInstallRequest.newBuilder().addApi(recognizer).setListener(listener).build()
            client.installModules(request)
                .addOnSuccessListener { response ->
                    if (response.areModulesAlreadyInstalled()) {
                        client.unregisterListener(listener)
                        if (continuation.isActive) continuation.resume(Unit)
                    }
                }
                .addOnFailureListener { e ->
                    client.unregisterListener(listener)
                    if (continuation.isActive) continuation.resumeWithException(ToolException(ToolError.OCR_UNAVAILABLE, e))
                }
            continuation.invokeOnCancellation { client.unregisterListener(listener) }
        }
    }

    /** Recognizes the lines of text on [bitmap]. Blocks; call it off the main thread. */
    fun recognize(bitmap: Bitmap): List<OcrLine> {
        val text = try {
            Tasks.await(recognizer.process(InputImage.fromBitmap(bitmap, 0)))
        } catch (e: ExecutionException) {
            val cause = e.cause
            if (cause is MlKitException && cause.errorCode == MlKitException.UNAVAILABLE) {
                throw ToolException(ToolError.OCR_UNAVAILABLE, cause)
            }
            throw ToolException(ToolError.UNREADABLE, e)
        }
        return text.textBlocks.flatMap { block ->
            block.lines.mapNotNull { line ->
                val box = line.boundingBox ?: return@mapNotNull null
                OcrLine(line.text, box.left.toFloat(), box.top.toFloat(), box.right.toFloat(), box.bottom.toFloat())
            }
        }
    }

    override fun close() = recognizer.close()
}
