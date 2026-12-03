package com.example.dokuflow.util

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import com.example.dokuflow.MainActivity
import com.example.dokuflow.R

private const val PDF_MIME = "application/pdf"

/** Opens the system share sheet for a document, forwarding our read grant to the receiving app. */
fun Context.shareDocument(uri: Uri, displayName: String, mimeType: String = PDF_MIME) {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = mimeType
        putExtra(Intent.EXTRA_STREAM, uri)
        putExtra(Intent.EXTRA_TITLE, displayName)
        clipData = ClipData.newRawUri(displayName, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    val title = getString(if (mimeType == PDF_MIME) R.string.viewer_share_via else R.string.viewer_share_document)
    startSafely(Intent.createChooser(send, title).excludingSelf(this))
}

/** Lets the user open the document in another app (DokuFlow itself is excluded from the list). */
fun Context.openWithOtherApp(uri: Uri, mimeType: String = PDF_MIME) {
    val view = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(uri, mimeType)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    startSafely(Intent.createChooser(view, getString(R.string.viewer_open_with)).excludingSelf(this))
}

/** DokuFlow accepts these documents itself, so hide it from its own chooser. */
private fun Intent.excludingSelf(context: Context): Intent = apply {
    putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, arrayOf(ComponentName(context, MainActivity::class.java)))
}

private fun Context.startSafely(intent: Intent) {
    try {
        startActivity(intent)
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(this, R.string.viewer_no_app_found, Toast.LENGTH_SHORT).show()
    }
}
