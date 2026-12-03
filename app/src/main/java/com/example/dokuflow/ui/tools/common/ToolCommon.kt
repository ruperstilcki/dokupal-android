package com.example.dokuflow.ui.tools.common

import com.example.dokuflow.ui.theme.SlideOrange
import com.example.dokuflow.ui.theme.SheetGreen
import com.example.dokuflow.office.OfficeFormat
import com.example.dokuflow.office.DocumentFamily
import androidx.compose.material.icons.filled.Slideshow
import androidx.compose.material.icons.filled.TableChart
import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.dokuflow.R
import com.example.dokuflow.data.SavedFile
import com.example.dokuflow.pdf.PageRanges
import com.example.dokuflow.pdf.ToolError
import com.example.dokuflow.pdf.ToolException
import com.example.dokuflow.ui.theme.PdfRed
import com.example.dokuflow.ui.theme.TextBlue
import com.example.dokuflow.util.openWithOtherApp
import com.example.dokuflow.util.shareDocument
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

sealed interface ToolStatus {
    data object Idle : ToolStatus
    /** [progress] is an optional line such as "Page 3 of 12". */
    data class Working(val progress: String? = null) : ToolStatus
    /** [summary] is an extra line for the result, e.g. how much smaller a file got. */
    data class Done(val files: List<SavedFile>, val summary: String? = null) : ToolStatus
    data class Failed(val error: ToolError) : ToolStatus
}

/** Base for tool screens: runs one operation at a time and exposes its progress/result. */
abstract class ToolViewModel : ViewModel() {
    private val _status = MutableStateFlow<ToolStatus>(ToolStatus.Idle)
    val status: StateFlow<ToolStatus> = _status.asStateFlow()

    fun dismissStatus() {
        if (_status.value !is ToolStatus.Working) _status.value = ToolStatus.Idle
    }

    /** Updates the progress line while a tool runs; ignored once it has finished. */
    protected fun reportProgress(text: String) {
        _status.update { if (it is ToolStatus.Working) ToolStatus.Working(text) else it }
    }

    protected fun runTool(block: suspend () -> List<SavedFile>) = runToolWithSummary { block() to null }

    protected fun runToolWithSummary(block: suspend () -> Pair<List<SavedFile>, String?>) {
        if (_status.value is ToolStatus.Working) return
        _status.value = ToolStatus.Working()
        viewModelScope.launch {
            _status.value = try {
                val (files, summary) = block()
                ToolStatus.Done(files, summary)
            } catch (e: ToolException) {
                ToolStatus.Failed(e.error)
            }
        }
    }
}

/** "Report (page 5)" or "Report (pages 1-3, 7)" for a file made of zero-based [pages]. */
fun Context.pagesOutputName(baseName: String, pages: List<Int>): String =
    if (pages.size == 1) getString(R.string.page_output_name, baseName, pages[0] + 1)
    else getString(R.string.pages_output_name, baseName, PageRanges.format(pages))

fun ToolError.messageRes(): Int = when (this) {
    ToolError.PASSWORD_PROTECTED -> R.string.tool_error_password
    ToolError.UNREADABLE -> R.string.tool_error_unreadable
    ToolError.WRITE_FAILED -> R.string.tool_error_write
    ToolError.TOO_LARGE -> R.string.tool_error_too_large
    ToolError.WRONG_PASSWORD -> R.string.tool_error_wrong_password
    ToolError.NOT_PROTECTED -> R.string.tool_error_not_protected
    ToolError.NOT_SMALLER -> R.string.tool_error_not_smaller
    ToolError.OCR_UNAVAILABLE -> R.string.tool_error_ocr_unavailable
    ToolError.NO_TEXT_FOUND -> R.string.tool_error_no_text_found
    ToolError.ALREADY_HAS_TEXT -> R.string.tool_error_already_has_text
    ToolError.UNSUPPORTED_SCRIPT -> R.string.tool_error_unsupported_script
}

/** Shows the progress dialog, the "saved" result, or the error for [status]. */
@Composable
fun ToolStatusHost(
    status: ToolStatus,
    onDismiss: () -> Unit,
    onOpen: (SavedFile) -> Unit,
) {
    when (status) {
        ToolStatus.Idle -> Unit
        is ToolStatus.Working -> WorkingDialog(status.progress)
        is ToolStatus.Done -> ResultDialog(status.files, status.summary, onOpen = onOpen, onDismiss = onDismiss)
        is ToolStatus.Failed -> AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(stringResource(R.string.tool_error_title)) },
            text = { Text(stringResource(status.error.messageRes())) },
            confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.tool_ok)) } },
        )
    }
}

@Composable
private fun WorkingDialog(progress: String?) {
    Dialog(
        onDismissRequest = {},
        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
    ) {
        Card {
            Row(
                modifier = Modifier.padding(24.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CircularProgressIndicator(modifier = Modifier.size(32.dp))
                Spacer(Modifier.width(20.dp))
                Column {
                    Text(stringResource(R.string.tool_working), style = MaterialTheme.typography.bodyLarge)
                    progress?.let {
                        Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

@Composable
private fun ResultDialog(files: List<SavedFile>, summary: String?, onOpen: (SavedFile) -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val single = files.singleOrNull()
    // DokuFlow opens PDFs, Office and text files itself; pictures go to the gallery or another viewer.
    val open: (SavedFile) -> Unit = { file ->
        if (file.family != null) onOpen(file) else context.openWithOtherApp(file.uri, file.mimeType)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.tool_saved_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    pluralStringResource(R.plurals.tool_saved_count, files.size, files.size),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                summary?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                files.take(MAX_LISTED).forEach { file ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        val (icon, tint) = when (file.family) {
                            DocumentFamily.PDF -> Icons.Filled.PictureAsPdf to PdfRed
                            DocumentFamily.TEXT -> Icons.Filled.Description to TextBlue
                            DocumentFamily.SPREADSHEET -> Icons.Filled.TableChart to SheetGreen
                            DocumentFamily.PRESENTATION -> Icons.Filled.Slideshow to SlideOrange
                            null -> Icons.Outlined.Image to MaterialTheme.colorScheme.primary
                        }
                        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            file.displayName,
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        IconButton(onClick = { context.shareDocument(file.uri, file.displayName, file.mimeType) }) {
                            Icon(Icons.Filled.Share, contentDescription = stringResource(R.string.viewer_share))
                        }
                        if (single == null) {
                            IconButton(onClick = { open(file) }) {
                                Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = stringResource(R.string.tool_open))
                            }
                        }
                    }
                }
                if (files.size > MAX_LISTED) {
                    val more = files.size - MAX_LISTED
                    Text(pluralStringResource(R.plurals.tool_saved_more, more, more))
                }
            }
        },
        confirmButton = {
            if (single != null) {
                TextButton(onClick = { open(single) }) { Text(stringResource(R.string.tool_open)) }
            } else {
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.tool_done)) }
            }
        },
        dismissButton = {
            if (single != null) TextButton(onClick = onDismiss) { Text(stringResource(R.string.tool_done)) }
        },
    )
}

private const val MAX_LISTED = 6

/** The kind of document DokuFlow can open itself, or null for pictures and other files. */
private val SavedFile.family: DocumentFamily?
    get() = if (isPdf) DocumentFamily.PDF else OfficeFormat.detect(displayName, mimeType)?.family

/**
 * Wraps actions that write into Downloads. On Android 9 that needs WRITE_EXTERNAL_STORAGE,
 * which is requested first; on newer versions the action runs immediately.
 */
@Composable
fun rememberWriteAccess(): (action: () -> Unit) -> Unit {
    val context = LocalContext.current
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        return remember { { action -> action() } }
    }
    var pending by remember { mutableStateOf<(() -> Unit)?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val action = pending
        pending = null
        if (granted) {
            action?.invoke()
        } else {
            Toast.makeText(context, R.string.tool_storage_denied, Toast.LENGTH_LONG).show()
        }
    }
    return remember(launcher) {
        { action ->
            val permission = Manifest.permission.WRITE_EXTERNAL_STORAGE
            if (ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED) {
                action()
            } else {
                pending = action
                launcher.launch(permission)
            }
        }
    }
}
