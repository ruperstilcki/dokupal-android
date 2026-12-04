package com.example.dokuflow.ui.office

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.FormatBold
import androidx.compose.material.icons.filled.FormatItalic
import androidx.compose.material.icons.filled.FormatUnderlined
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.FilledIconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.dokuflow.R
import com.example.dokuflow.data.SavedFile
import com.example.dokuflow.office.CharFormat
import com.example.dokuflow.office.EditableParagraph
import com.example.dokuflow.office.ParagraphEdit
import com.example.dokuflow.office.StyledText
import com.example.dokuflow.ui.tools.common.ToolStatusHost
import com.example.dokuflow.ui.tools.common.rememberWriteAccess
import com.example.dokuflow.util.openWithOtherApp

/** Where the cursor is: which paragraph, the selection in it, and a style picked for typing. */
private data class Caret(val paragraph: Int, val selection: TextRange, val pending: Int? = null)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DocEditorScreen(
    uri: String,
    name: String,
    viewModel: DocEditorViewModel,
    onBack: () -> Unit,
    onOpenResult: (SavedFile) -> Unit,
) {
    val context = LocalContext.current
    val state by viewModel.state.collectAsStateWithLifecycle()
    val status by viewModel.status.collectAsStateWithLifecycle()
    var confirmLeave by rememberSaveable { mutableStateOf(false) }
    var caret by remember { mutableStateOf<Caret?>(null) }
    val writeAccess = rememberWriteAccess()

    val leave: () -> Unit = { if (state.unsaved) confirmLeave = true else onBack() }
    BackHandler(onBack = leave)

    val ready = state.load as? DocEditorLoad.Ready
    val focusedParagraph = caret?.let { c -> ready?.document?.paragraphs?.getOrNull(c.paragraph)?.takeIf { it.editable } }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(stringResource(R.string.doc_edit_title), maxLines = 1)
                        Text(
                            if (state.edits.isEmpty()) name
                            else pluralStringResource(R.plurals.doc_edit_changes, state.edits.size, state.edits.size),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = leave) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.action_back))
                    }
                },
                actions = {
                    TextButton(onClick = { writeAccess(viewModel::save) }, enabled = state.edits.isNotEmpty()) {
                        Text(stringResource(R.string.sheet_edit_save))
                    }
                },
            )
        },
        bottomBar = {
            if (ready != null) {
                Surface(tonalElevation = 3.dp, modifier = Modifier.imePadding()) {
                    FormatBar(
                        caret = caret.takeIf { focusedParagraph != null },
                        content = caret?.let { viewModel.content(it.paragraph) },
                        typingStyle = focusedParagraph?.typingStyle ?: 0,
                        onToggle = { flag ->
                            val c = caret ?: return@FormatBar
                            val content = viewModel.content(c.paragraph) ?: return@FormatBar
                            if (c.selection.collapsed) {
                                val current = c.pending ?: styleAtCaret(content, c.selection.start, focusedParagraph?.typingStyle ?: 0)
                                caret = c.copy(pending = current xor flag)
                            } else {
                                viewModel.toggle(c.paragraph, c.selection.min, c.selection.max, flag)
                            }
                        },
                        modifier = Modifier.navigationBarsPadding(),
                    )
                }
            }
        },
    ) { padding ->
        Box(
            Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            when (val load = state.load) {
                DocEditorLoad.Loading -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                is DocEditorLoad.Failed -> ErrorContent(
                    reason = load.reason,
                    onOpenWith = { context.openWithOtherApp(uri.toUri(), "application/vnd.openxmlformats-officedocument.wordprocessingml.document") },
                    onBack = onBack,
                )
                is DocEditorLoad.Ready -> {
                    val paragraphs = load.document.paragraphs
                    if (paragraphs.none { it.editable }) {
                        Text(
                            stringResource(R.string.doc_edit_empty),
                            textAlign = TextAlign.Center,
                            modifier = Modifier
                                .align(Alignment.Center)
                                .padding(32.dp),
                        )
                    } else {
                        LazyColumn(Modifier.fillMaxSize()) {
                            item {
                                Text(
                                    stringResource(if (load.document.truncated) R.string.doc_edit_truncated else R.string.doc_edit_note),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                                )
                            }
                            itemsIndexed(paragraphs, key = { index, _ -> index }) { index, paragraph ->
                                val content = state.edits[index] ?: ParagraphEdit(paragraph.text, paragraph.styles)
                                ParagraphRow(paragraph) {
                                    if (paragraph.editable) {
                                        ParagraphField(
                                            paragraph = paragraph,
                                            content = content,
                                            caret = caret?.takeIf { it.paragraph == index },
                                            onCaret = { selection, pending -> caret = Caret(index, selection, pending) },
                                            onBlur = { if (caret?.paragraph == index) caret = null },
                                            onText = { text -> viewModel.changeText(index, text, caret?.takeIf { it.paragraph == index }?.pending) },
                                        )
                                    } else {
                                        LockedParagraph(paragraph)
                                    }
                                }
                            }
                            item { Spacer(Modifier.height(48.dp)) }
                        }
                    }
                }
            }
        }
    }

    ToolStatusHost(status = status, onDismiss = viewModel::dismissStatus, onOpen = onOpenResult)

    if (confirmLeave) {
        AlertDialog(
            onDismissRequest = { confirmLeave = false },
            title = { Text(stringResource(R.string.sheet_edit_discard_title)) },
            text = { Text(stringResource(R.string.sheet_edit_discard_body)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmLeave = false
                    onBack()
                }) { Text(stringResource(R.string.sheet_edit_discard)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmLeave = false }) { Text(stringResource(R.string.sheet_edit_keep)) }
            },
        )
    }
}

/** The style new text at [offset] would get: that of the character before it. */
private fun styleAtCaret(content: ParagraphEdit, offset: Int, fallback: Int): Int = when {
    offset > 0 && offset <= content.styles.size -> content.styles[offset - 1]
    content.styles.isNotEmpty() -> content.styles[0]
    else -> fallback
}

@Composable
private fun FormatBar(
    caret: Caret?,
    content: ParagraphEdit?,
    typingStyle: Int,
    onToggle: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    fun active(flag: Int): Boolean {
        if (caret == null || content == null) return false
        val sel = caret.selection
        return if (sel.collapsed) {
            CharFormat.has(caret.pending ?: styleAtCaret(content, sel.start, typingStyle), flag)
        } else {
            val end = sel.max.coerceAtMost(content.styles.size)
            sel.min < end && StyledText.allHave(content.styles, sel.min, end, flag)
        }
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .padding(horizontal = 12.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val enabled = caret != null
        FORMAT_BUTTONS.forEach { (flag, icon, label) ->
            FilledIconToggleButton(checked = active(flag), onCheckedChange = { onToggle(flag) }, enabled = enabled) {
                Icon(icon, contentDescription = stringResource(label))
            }
        }
        if (!enabled) {
            Text(
                stringResource(R.string.doc_edit_tap_hint),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 4.dp),
            )
        }
    }
}

private val FORMAT_BUTTONS = listOf(
    Triple(CharFormat.BOLD, Icons.Filled.FormatBold, R.string.doc_edit_bold),
    Triple(CharFormat.ITALIC, Icons.Filled.FormatItalic, R.string.doc_edit_italic),
    Triple(CharFormat.UNDERLINE, Icons.Filled.FormatUnderlined, R.string.doc_edit_underline),
)

/** Indent and markers around a paragraph: a bar for table cells, a bullet for list items. */
@Composable
private fun ParagraphRow(paragraph: EditableParagraph, content: @Composable () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .padding(horizontal = 16.dp, vertical = if (paragraph.heading > 0) 8.dp else 4.dp),
    ) {
        if (paragraph.inTable) {
            Box(
                Modifier
                    .width(3.dp)
                    .fillMaxHeight()
                    .background(MaterialTheme.colorScheme.outlineVariant),
            )
            Spacer(Modifier.width(10.dp))
        }
        // Headings are often tied to outline numbering that shows no number; only body list items get a bullet.
        if (paragraph.listItem && paragraph.heading == 0) {
            Text("•", style = paragraphTextStyle(paragraph), modifier = Modifier.padding(end = 8.dp))
        }
        Box(Modifier.weight(1f)) { content() }
    }
}

@Composable
private fun paragraphTextStyle(paragraph: EditableParagraph): TextStyle {
    val size = when (paragraph.heading) {
        1 -> 24.sp
        2 -> 20.sp
        3 -> 17.sp
        else -> 16.sp
    }
    return MaterialTheme.typography.bodyLarge.copy(
        fontSize = size,
        lineHeight = size * 1.4f,
        color = MaterialTheme.colorScheme.onSurface,
        textAlign = when (paragraph.align) {
            "center" -> TextAlign.Center
            "right", "end" -> TextAlign.End
            "both", "distribute" -> TextAlign.Justify
            else -> TextAlign.Start
        },
    )
}

@Composable
private fun ParagraphField(
    paragraph: EditableParagraph,
    content: ParagraphEdit,
    caret: Caret?,
    onCaret: (TextRange, Int?) -> Unit,
    onBlur: () -> Unit,
    onText: (String) -> Unit,
) {
    var value by remember { mutableStateOf(TextFieldValue(content.text)) }
    if (value.text != content.text) value = value.copy(text = content.text)
    val transformation = remember(content) { FormatTransformation(content.styles) }
    BasicTextField(
        value = value,
        onValueChange = { new ->
            val textChanged = new.text != value.text
            value = new
            if (textChanged) onText(new.text)
            // A style picked for typing applies to the next characters only, and is dropped
            // when the cursor moves elsewhere.
            onCaret(new.selection, if (textChanged || new.selection != caret?.selection) null else caret?.pending)
        },
        textStyle = paragraphTextStyle(paragraph),
        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
        visualTransformation = transformation,
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
        modifier = Modifier
            .fillMaxWidth()
            .onFocusChanged { focus ->
                if (focus.isFocused) onCaret(value.selection, null) else onBlur()
            },
    )
}

/** Paints bold, italic and underline from the per-character styles; the text itself is unchanged. */
private class FormatTransformation(private val styles: IntArray) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        val builder = AnnotatedString.Builder(text.text)
        val length = minOf(text.length, styles.size)
        var i = 0
        while (i < length) {
            val flags = CharFormat.flags(styles[i])
            var j = i + 1
            while (j < length && CharFormat.flags(styles[j]) == flags) j++
            if (flags != 0) {
                builder.addStyle(
                    SpanStyle(
                        fontWeight = if (flags and CharFormat.BOLD != 0) FontWeight.Bold else null,
                        fontStyle = if (flags and CharFormat.ITALIC != 0) FontStyle.Italic else null,
                        textDecoration = if (flags and CharFormat.UNDERLINE != 0) TextDecoration.Underline else null,
                    ),
                    i,
                    j,
                )
            }
            i = j
        }
        return TransformedText(builder.toAnnotatedString(), OffsetMapping.Identity)
    }

    override fun equals(other: Any?) = other is FormatTransformation && other.styles.contentEquals(styles)
    override fun hashCode() = styles.contentHashCode()
}

@Composable
private fun LockedParagraph(paragraph: EditableParagraph) {
    Row(verticalAlignment = Alignment.Top) {
        Icon(
            Icons.Outlined.Lock,
            contentDescription = stringResource(R.string.doc_edit_locked),
            tint = MaterialTheme.colorScheme.outline,
            modifier = Modifier
                .padding(top = 4.dp, end = 6.dp)
                .size(14.dp),
        )
        Text(
            paragraph.text.ifBlank { stringResource(R.string.doc_edit_locked_content) },
            style = paragraphTextStyle(paragraph).copy(color = MaterialTheme.colorScheme.onSurfaceVariant),
        )
    }
}
