package com.example.dokuflow.ui.viewer

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.dokuflow.R
import java.text.DecimalFormat

/** Player shown at the bottom of the viewer while a document is read aloud. */
@Composable
fun ReadAloudBar(
    state: ReadAloudState,
    pageCount: Int,
    onPlayPause: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onSpeed: () -> Unit,
    onClose: () -> Unit,
) {
    Surface(tonalElevation = 3.dp, shadowElevation = 3.dp) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.navigationBars)
                .padding(horizontal = 4.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onClose) {
                Icon(Icons.Outlined.Close, contentDescription = stringResource(R.string.read_aloud_stop))
            }
            Column(Modifier.weight(1f)) {
                Text(
                    stringResource(if (state.finished) R.string.read_aloud_finished else R.string.read_aloud_title),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    stringResource(R.string.recent_page_progress, state.page + 1, pageCount.coerceAtLeast(state.page + 1)),
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                )
            }
            IconButton(onClick = onPrevious, enabled = state.page > 0) {
                Icon(Icons.Filled.SkipPrevious, contentDescription = stringResource(R.string.read_aloud_previous))
            }
            FilledIconButton(onClick = onPlayPause) {
                if (state.preparing) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary,
                    )
                } else {
                    Icon(
                        if (state.playing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                        contentDescription = stringResource(if (state.playing) R.string.read_aloud_pause else R.string.read_aloud_play),
                    )
                }
            }
            IconButton(onClick = onNext, enabled = state.page + 1 < pageCount) {
                Icon(Icons.Filled.SkipNext, contentDescription = stringResource(R.string.read_aloud_next))
            }
            TextButton(onClick = onSpeed) {
                Text(stringResource(R.string.read_aloud_speed, speedFormat.format(state.speed)))
            }
        }
    }
}

private val speedFormat = DecimalFormat("0.##")

/** Offered when "Read aloud" is chosen for a PDF without a text layer. */
@Composable
fun NoTextDialog(onRecognize: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.read_aloud_no_text_title)) },
        text = { Text(stringResource(R.string.read_aloud_no_text_body)) },
        confirmButton = { TextButton(onClick = onRecognize) { Text(stringResource(R.string.tool_ocr_title)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}
