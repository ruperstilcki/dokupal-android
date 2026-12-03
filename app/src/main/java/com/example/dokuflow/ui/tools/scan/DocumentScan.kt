package com.example.dokuflow.ui.tools.scan

import android.app.Activity
import android.app.Application
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.example.dokuflow.R
import com.example.dokuflow.pdf.PdfToolbox
import com.example.dokuflow.ui.tools.common.ToolViewModel
import com.example.dokuflow.util.outputTimestamp
import com.google.mlkit.vision.documentscanner.GmsDocumentScanner
import com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions
import com.google.mlkit.vision.documentscanner.GmsDocumentScanning
import com.google.mlkit.vision.documentscanner.GmsDocumentScanningResult

/** Copies a finished scan into the DokuFlow folder so it outlives the scanner's cache. */
class ScanViewModel(private val context: Application, private val toolbox: PdfToolbox) : ToolViewModel() {
    fun importScan(pdf: Uri) {
        val name = context.getString(R.string.scan_output_name, outputTimestamp())
        runTool { listOf(toolbox.importPdf(pdf, name)) }
    }
}

/**
 * Returns a function that starts Google's on-device document scanner (edge detection, cropping,
 * filters, multiple pages). The camera runs inside Google Play services, so DokuFlow needs no
 * camera permission. [onScanned] receives the scanner's temporary PDF.
 */
@Composable
fun rememberDocumentScanner(onScanned: (Uri) -> Unit): () -> Unit {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val scanner = remember { GmsDocumentScanning.getClient(scannerOptions()) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        if (result.resultCode != Activity.RESULT_OK) return@rememberLauncherForActivityResult
        GmsDocumentScanningResult.fromActivityResultIntent(result.data)?.pdf?.uri?.let(onScanned)
    }
    return remember(scanner, launcher, activity) {
        {
            if (activity == null) {
                Toast.makeText(context, R.string.scan_unavailable, Toast.LENGTH_LONG).show()
            } else {
                scanner.start(activity) { request -> launcher.launch(request) }
                    .addOnFailureListener {
                        Toast.makeText(context, R.string.scan_unavailable, Toast.LENGTH_LONG).show()
                    }
            }
        }
    }
}

private fun GmsDocumentScanner.start(activity: Activity, launch: (IntentSenderRequest) -> Unit) =
    getStartScanIntent(activity).addOnSuccessListener { sender ->
        launch(IntentSenderRequest.Builder(sender).build())
    }

private fun scannerOptions(): GmsDocumentScannerOptions =
    GmsDocumentScannerOptions.Builder()
        .setGalleryImportAllowed(true)
        .setResultFormats(GmsDocumentScannerOptions.RESULT_FORMAT_PDF)
        .setScannerMode(GmsDocumentScannerOptions.SCANNER_MODE_FULL)
        .build()
