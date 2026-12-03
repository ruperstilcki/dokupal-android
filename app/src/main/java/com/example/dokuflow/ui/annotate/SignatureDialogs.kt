package com.example.dokuflow.ui.annotate

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Draw
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.dokuflow.R
import com.example.dokuflow.pdf.annotate.Marks
import com.example.dokuflow.pdf.annotate.PagePoint
import com.example.dokuflow.pdf.annotate.Signature

/** Lists remembered signatures; picking one places it on the page. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SignatureSheet(
    signatures: List<Signature>,
    color: Int,
    onPick: (Signature) -> Unit,
    onDelete: (Signature) -> Unit,
    onDrawNew: () -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(R.string.annotate_signatures_title), style = MaterialTheme.typography.titleMedium)
            signatures.forEach { signature ->
                OutlinedCard(onClick = { onPick(signature) }, modifier = Modifier.fillMaxWidth()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        SignaturePreview(
                            signature = signature,
                            color = Color(color),
                            modifier = Modifier
                                .weight(1f)
                                .height(72.dp)
                                .padding(8.dp),
                        )
                        IconButton(onClick = { onDelete(signature) }) {
                            Icon(Icons.Outlined.Delete, contentDescription = stringResource(R.string.annotate_signature_delete))
                        }
                    }
                }
            }
            Button(onClick = onDrawNew, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Outlined.Draw, contentDescription = null)
                Spacer(Modifier.size(8.dp))
                Text(stringResource(R.string.annotate_signature_new))
            }
        }
    }
}

@Composable
private fun SignaturePreview(signature: Signature, color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        // Fit the signature's box into the available space, keeping its proportions.
        val boxW = minOf(size.width, size.height * signature.aspectRatio)
        val boxH = boxW / signature.aspectRatio
        val left = (size.width - boxW) / 2
        val top = (size.height - boxH) / 2
        for (stroke in signature.strokes) {
            drawStroke(
                stroke.map { PagePoint(left + it.x * boxW, top + it.y * boxH) },
                color,
                width = (boxW * Marks.SIGNATURE_STROKE * 1.5f).coerceAtLeast(1.5f),
                highlighter = false,
            )
        }
    }
}

/** Full-screen pad for drawing a new signature with a finger or stylus. */
@Composable
fun SignaturePadDialog(
    color: Int,
    colors: List<Int>,
    onColorChange: (Int) -> Unit,
    onDone: (strokes: List<List<PagePoint>>, remember: Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    val strokes = remember { mutableStateListOf<List<PagePoint>>() }
    val current = remember { mutableStateListOf<PagePoint>() }
    var rememberIt by rememberSaveable { mutableStateOf(true) }
    val lineColor = MaterialTheme.colorScheme.outline

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(modifier = Modifier.fillMaxSize()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .padding(16.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.action_cancel))
                    }
                    Text(
                        stringResource(R.string.annotate_signature_pad_title),
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = { strokes.clear() }, enabled = strokes.isNotEmpty()) {
                        Text(stringResource(R.string.annotate_signature_clear))
                    }
                }
                Spacer(Modifier.height(16.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .aspectRatio(1.6f)
                        .clip(RoundedCornerShape(16.dp))
                        .background(Color.White)
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(16.dp)),
                ) {
                    Canvas(
                        modifier = Modifier
                            .fillMaxSize()
                            .clipToBounds()
                            .pointerInput(Unit) {
                                awaitEachGesture {
                                    val down = awaitFirstDown()
                                    current.clear()
                                    current.add(PagePoint(down.position.x, down.position.y))
                                    while (true) {
                                        val event = awaitPointerEvent()
                                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                        if (!change.pressed) break
                                        current.add(PagePoint(change.position.x, change.position.y))
                                        change.consume()
                                    }
                                    strokes.add(current.toList())
                                    current.clear()
                                }
                            },
                    ) {
                        val baseline = size.height * 0.72f
                        drawLine(
                            lineColor,
                            Offset(size.width * 0.08f, baseline),
                            Offset(size.width * 0.92f, baseline),
                            strokeWidth = 2f,
                            pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 8f)),
                        )
                        val width = 3.dp.toPx()
                        strokes.forEach { drawStroke(it, Color(color), width, highlighter = false) }
                        drawStroke(current, Color(color), width, highlighter = false)
                    }
                    if (strokes.isEmpty() && current.isEmpty()) {
                        Text(
                            stringResource(R.string.annotate_signature_hint),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.outline,
                            modifier = Modifier.align(Alignment.Center),
                        )
                    }
                }
                Spacer(Modifier.height(16.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    colors.forEach { c ->
                        ColorDot(color = c, selected = c == color, onClick = { onColorChange(c) })
                    }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 8.dp)
                        .clickable { rememberIt = !rememberIt },
                ) {
                    Checkbox(checked = rememberIt, onCheckedChange = { rememberIt = it })
                    Text(stringResource(R.string.annotate_signature_remember))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f)) {
                        Text(stringResource(R.string.action_cancel))
                    }
                    Button(
                        onClick = { onDone(strokes.toList(), rememberIt) },
                        enabled = strokes.isNotEmpty(),
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Filled.Check, contentDescription = null)
                        Spacer(Modifier.size(8.dp))
                        Text(stringResource(R.string.annotate_signature_use))
                    }
                }
            }
        }
    }
}

/** A round color swatch used by all annotation tools. */
@Composable
fun ColorDot(color: Int, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val label = stringResource(R.string.annotate_color)
    Box(
        modifier = modifier
            .size(36.dp)
            .clip(CircleShape)
            .border(
                width = if (selected) 3.dp else 1.dp,
                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                shape = CircleShape,
            )
            .padding(if (selected) 5.dp else 3.dp)
            .clip(CircleShape)
            .background(Color(color))
            // Keeps dark colors visible on a dark background.
            .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.5f), CircleShape)
            .clickable(onClick = onClick)
            .semantics {
                contentDescription = label
                role = Role.RadioButton
                this.selected = selected
            },
    )
}
