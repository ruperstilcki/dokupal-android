package com.example.dokuflow.ui.annotate

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.automirrored.outlined.StickyNote2
import androidx.compose.material.icons.outlined.AddPhotoAlternate
import androidx.compose.material.icons.outlined.HorizontalRule
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Draw
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.PanTool
import androidx.compose.material.icons.outlined.TextFields
import androidx.compose.material.icons.outlined.ZoomIn
import androidx.compose.material.icons.outlined.ZoomOut
import androidx.compose.material.icons.outlined.AutoFixNormal
import androidx.compose.material.icons.outlined.BorderColor
import androidx.compose.material.icons.outlined.Gesture
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.dokuflow.R
import com.example.dokuflow.data.SavedFile
import com.example.dokuflow.pdf.annotate.PagePoint
import com.example.dokuflow.pdf.annotate.Marks
import com.example.dokuflow.pdf.annotate.TextMark
import com.example.dokuflow.ui.tools.common.ToolStatusHost
import com.example.dokuflow.ui.tools.common.messageRes
import com.example.dokuflow.ui.tools.common.rememberWriteAccess
import com.example.dokuflow.ui.tools.organize.SourceState

/** What the text dialog is doing: adding at a point, or editing an existing mark. */
private sealed interface TextEdit {
    data class New(val at: PagePoint) : TextEdit
    data class Existing(val mark: TextMark) : TextEdit
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AnnotateScreen(
    viewModel: AnnotateViewModel,
    documentName: String,
    onBack: () -> Unit,
    onOpenResult: (SavedFile) -> Unit,
) {
    val source by viewModel.source.collectAsStateWithLifecycle()
    val state by viewModel.state.collectAsStateWithLifecycle()
    val history by viewModel.history.collectAsStateWithLifecycle()
    val hasChanges by viewModel.hasChanges.collectAsStateWithLifecycle()
    val signatures by viewModel.signatures.collectAsStateWithLifecycle()
    val status by viewModel.status.collectAsStateWithLifecycle()
    val writeAccess = rememberWriteAccess()
    val textPainter = rememberMarkTextPainter()

    var confirmDiscard by rememberSaveable { mutableStateOf(false) }
    var showSignatureSheet by rememberSaveable { mutableStateOf(false) }
    var showSignaturePad by rememberSaveable { mutableStateOf(false) }
    var textEdit by remember { mutableStateOf<TextEdit?>(null) }
    val pickImage = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) viewModel.placeImage(uri)
    }

    val requestBack = { if (hasChanges) confirmDiscard = true else onBack() }
    BackHandler(enabled = hasChanges || state.selectedId != null) {
        if (state.selectedId != null) viewModel.select(null) else confirmDiscard = true
    }

    val selectedMark = history.marks.firstOrNull { it.id == state.selectedId }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(stringResource(R.string.annotate_title), style = MaterialTheme.typography.titleMedium)
                        Text(
                            documentName,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = requestBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.action_back))
                    }
                },
                actions = {
                    IconButton(onClick = viewModel::undo, enabled = history.canUndo) {
                        Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = stringResource(R.string.annotate_undo))
                    }
                    IconButton(onClick = viewModel::redo, enabled = history.canRedo) {
                        Icon(Icons.AutoMirrored.Filled.Redo, contentDescription = stringResource(R.string.annotate_redo))
                    }
                    TextButton(
                        onClick = { writeAccess { viewModel.save() } },
                        enabled = hasChanges && history.marks.isNotEmpty(),
                    ) {
                        Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.annotate_save))
                    }
                },
            )
        },
        bottomBar = {
            if (source is SourceState.Ready) {
                Surface(tonalElevation = 3.dp) {
                    Column(Modifier.navigationBarsPadding()) {
                        when {
                            selectedMark != null && state.tool == AnnotateTool.SELECT -> SelectionBar(
                                isText = selectedMark is TextMark,
                                isScalable = Marks.isScalable(selectedMark),
                                onEdit = { (selectedMark as? TextMark)?.let { textEdit = TextEdit.Existing(it) } },
                                onSmaller = { viewModel.scaleSelected(1f / 1.15f) },
                                onLarger = { viewModel.scaleSelected(1.15f) },
                                onDelete = viewModel::deleteSelected,
                            )
                            else -> ToolOptions(state = state, viewModel = viewModel)
                        }
                        ToolRow(
                            tool = state.tool,
                            onTool = viewModel::setTool,
                            onSign = {
                                if (signatures.isEmpty()) showSignaturePad = true else showSignatureSheet = true
                            },
                            onImage = {
                                pickImage.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                            },
                        )
                    }
                }
            }
        },
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .background(MaterialTheme.colorScheme.surfaceContainerHighest),
        ) {
            when (val s = source) {
                SourceState.Loading -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                is SourceState.Failed -> Text(
                    stringResource(s.error.messageRes()),
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(32.dp),
                )
                is SourceState.Ready -> {
                    val pageSize = state.pageSize
                    if (pageSize != null) {
                        val callbacks = remember(viewModel) {
                            object : PageEditorCallbacks {
                                override fun onInk(points: List<PagePoint>) = viewModel.addInk(points)
                                override fun onTextTap(at: PagePoint) {
                                    textEdit = TextEdit.New(at)
                                }
                                override fun onSelect(id: Long?) = viewModel.select(id)
                                override fun onEditText(mark: TextMark) {
                                    textEdit = TextEdit.Existing(mark)
                                }
                                override fun onMove(id: Long, dx: Float, dy: Float) = viewModel.move(id, dx, dy)
                                override fun onErase(from: PagePoint, to: PagePoint, slop: Float, gestureStart: Boolean) =
                                    viewModel.erase(from, to, slop, gestureStart)
                            }
                        }
                        PageEditor(
                            thumbnails = s.thumbnails,
                            page = state.page,
                            pageSize = pageSize,
                            marks = history.marks.filter { it.page == state.page },
                            tool = state.tool,
                            inkStyle = InkStyle(
                                color = if (state.tool == AnnotateTool.HIGHLIGHTER) state.highlighterColor else state.penColor,
                                width = if (state.tool == AnnotateTool.HIGHLIGHTER) HIGHLIGHTER_WIDTH else state.penWidth,
                                highlighter = state.tool == AnnotateTool.HIGHLIGHTER,
                                straight = state.straight,
                            ),
                            selectedId = state.selectedId,
                            textPainter = textPainter,
                            callbacks = callbacks,
                        )
                    }
                    if (state.loadingImage) CircularProgressIndicator(Modifier.align(Alignment.Center))
                    if (state.pageCount > 1) {
                        PageSwitcher(
                            page = state.page,
                            pageCount = state.pageCount,
                            onPage = viewModel::goToPage,
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .padding(bottom = 12.dp),
                        )
                    }
                }
            }
        }
    }

    textEdit?.let { edit ->
        val existing = (edit as? TextEdit.Existing)?.mark
        TextMarkDialog(
            initialText = existing?.text.orEmpty(),
            initialSize = existing?.size ?: state.textSize,
            initialColor = existing?.color ?: state.textColor,
            initialNote = existing?.note ?: state.textNote,
            onDismiss = { textEdit = null },
            onConfirm = { text, size, color, note ->
                val (w, h) = textPainter.measure(text.ifBlank { " " }, size)
                when (edit) {
                    is TextEdit.New -> viewModel.addText(edit.at, text, size, color, w, h, note)
                    is TextEdit.Existing -> viewModel.updateText(edit.mark.id, text, size, color, w, h, note)
                }
                textEdit = null
            },
        )
    }

    if (showSignatureSheet) {
        SignatureSheet(
            signatures = signatures,
            color = state.signatureColor,
            onPick = {
                showSignatureSheet = false
                viewModel.placeSignature(it)
            },
            onDelete = { viewModel.forgetSignature(it.id) },
            onDrawNew = {
                showSignatureSheet = false
                showSignaturePad = true
            },
            onDismiss = { showSignatureSheet = false },
        )
    }

    if (showSignaturePad) {
        SignaturePadDialog(
            color = state.signatureColor,
            colors = PEN_COLORS.take(2),
            onColorChange = viewModel::setSignatureColor,
            onDone = { strokes, rememberIt ->
                showSignaturePad = false
                viewModel.createSignature(strokes, rememberIt)
            },
            onDismiss = { showSignaturePad = false },
        )
    }

    if (confirmDiscard) {
        AlertDialog(
            onDismissRequest = { confirmDiscard = false },
            title = { Text(stringResource(R.string.organize_discard_title)) },
            text = { Text(stringResource(R.string.organize_discard_body)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmDiscard = false
                    onBack()
                }) { Text(stringResource(R.string.organize_discard_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDiscard = false }) { Text(stringResource(R.string.organize_keep_editing)) }
            },
        )
    }

    ToolStatusHost(status = status, onDismiss = viewModel::dismissStatus, onOpen = onOpenResult)
}

private data class ToolInfo(val tool: AnnotateTool, val icon: ImageVector, val label: Int)

private val TOOLS = listOf(
    ToolInfo(AnnotateTool.PEN, Icons.Outlined.Gesture, R.string.annotate_tool_pen),
    ToolInfo(AnnotateTool.HIGHLIGHTER, Icons.Outlined.BorderColor, R.string.annotate_tool_highlighter),
    ToolInfo(AnnotateTool.TEXT, Icons.Outlined.TextFields, R.string.annotate_tool_text),
    ToolInfo(AnnotateTool.ERASER, Icons.Outlined.AutoFixNormal, R.string.annotate_tool_eraser),
    ToolInfo(AnnotateTool.SELECT, Icons.Outlined.PanTool, R.string.annotate_tool_select),
)

@Composable
private fun ToolRow(tool: AnnotateTool, onTool: (AnnotateTool) -> Unit, onSign: () -> Unit, onImage: () -> Unit) {
    // Spread out when the tools fit, scroll on narrow screens.
    BoxWithConstraints(Modifier.fillMaxWidth()) {
    Row(
        modifier = Modifier
            .horizontalScroll(rememberScrollState())
            .widthIn(min = maxWidth)
            .padding(horizontal = 4.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceEvenly,
    ) {
        TOOLS.forEach { info ->
            ToolButton(
                icon = info.icon,
                label = stringResource(info.label),
                selected = tool == info.tool,
                onClick = { onTool(info.tool) },
            )
        }
        ToolButton(
            icon = Icons.Outlined.Draw,
            label = stringResource(R.string.annotate_tool_sign),
            selected = false,
            onClick = onSign,
        )
        ToolButton(
            icon = Icons.Outlined.AddPhotoAlternate,
            label = stringResource(R.string.annotate_tool_image),
            selected = false,
            onClick = onImage,
        )
    }
    }
}

@Composable
private fun ToolButton(icon: ImageVector, label: String, selected: Boolean, onClick: () -> Unit) {
    val container = if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent
    val content = if (selected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .semantics {
                role = Role.Tab
                this.selected = selected
            }
            .clickable(onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 4.dp),
    ) {
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(16.dp))
                .background(container)
                .padding(horizontal = 12.dp, vertical = 4.dp),
        ) {
            Icon(icon, contentDescription = null, tint = content)
        }
        Text(label, style = MaterialTheme.typography.labelSmall, color = content, maxLines = 1)
    }
}

@Composable
private fun ToolOptions(state: AnnotateUiState, viewModel: AnnotateViewModel) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        when (state.tool) {
            AnnotateTool.PEN -> {
                PEN_COLORS.forEach { c -> ColorDot(c, selected = c == state.penColor, onClick = { viewModel.setPenColor(c) }) }
                Spacer(Modifier.width(4.dp))
                PEN_WIDTHS.forEachIndexed { index, w ->
                    WidthDot(
                        dotSize = (6 + index * 5).dp,
                        selected = w == state.penWidth,
                        label = stringResource(WIDTH_LABELS[index]),
                        onClick = { viewModel.setPenWidth(w) },
                    )
                }
                StraightToggle(state.straight, viewModel::setStraight)
            }
            AnnotateTool.HIGHLIGHTER -> {
                HIGHLIGHTER_COLORS.forEach { c ->
                    ColorDot(c, selected = c == state.highlighterColor, onClick = { viewModel.setHighlighterColor(c) })
                }
                Spacer(Modifier.width(4.dp))
                StraightToggle(state.straight, viewModel::setStraight)
            }
            AnnotateTool.TEXT -> Hint(R.string.annotate_hint_text)
            AnnotateTool.ERASER -> Hint(R.string.annotate_hint_eraser)
            AnnotateTool.SELECT -> Hint(R.string.annotate_hint_select)
        }
    }
}

/** Straight lines: underline or strike through text with the pen, mark whole lines with the highlighter. */
@Composable
private fun StraightToggle(straight: Boolean, onChange: (Boolean) -> Unit) {
    FilterChip(
        selected = straight,
        onClick = { onChange(!straight) },
        label = { Text(stringResource(R.string.annotate_straight)) },
        leadingIcon = { Icon(Icons.Outlined.HorizontalRule, contentDescription = null, modifier = Modifier.size(18.dp)) },
    )
}

@Composable
private fun WidthDot(dotSize: androidx.compose.ui.unit.Dp, selected: Boolean, label: String, onClick: () -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(40.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
            .clickable(onClick = onClick)
            .semantics {
                contentDescription = label
                role = Role.RadioButton
                this.selected = selected
            },
    ) {
        Box(
            Modifier
                .size(dotSize)
                .clip(RoundedCornerShape(50))
                .background(MaterialTheme.colorScheme.onSurface),
        )
    }
}

private val WIDTH_LABELS = listOf(R.string.annotate_width_thin, R.string.annotate_width_medium, R.string.annotate_width_thick)

@Composable
private fun Hint(text: Int) {
    Text(
        stringResource(text),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun SelectionBar(
    isText: Boolean,
    isScalable: Boolean,
    onEdit: () -> Unit,
    onSmaller: () -> Unit,
    onLarger: () -> Unit,
    onDelete: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            stringResource(R.string.annotate_hint_drag),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .weight(1f)
                .padding(start = 8.dp),
        )
        if (isText) {
            IconButton(onClick = onEdit) {
                Icon(Icons.Outlined.Edit, contentDescription = stringResource(R.string.annotate_edit_text))
            }
        }
        if (isScalable) {
            IconButton(onClick = onSmaller) {
                Icon(Icons.Outlined.ZoomOut, contentDescription = stringResource(R.string.annotate_smaller))
            }
            IconButton(onClick = onLarger) {
                Icon(Icons.Outlined.ZoomIn, contentDescription = stringResource(R.string.annotate_larger))
            }
        }
        IconButton(onClick = onDelete) {
            Icon(Icons.Outlined.Delete, contentDescription = stringResource(R.string.annotate_delete))
        }
    }
}

@Composable
private fun PageSwitcher(page: Int, pageCount: Int, onPage: (Int) -> Unit, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(24.dp),
        tonalElevation = 6.dp,
        shadowElevation = 3.dp,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { onPage(page - 1) }, enabled = page > 0) {
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = stringResource(R.string.annotate_previous_page))
            }
            Text(
                stringResource(R.string.recent_page_progress, page + 1, pageCount),
                style = MaterialTheme.typography.labelLarge,
            )
            IconButton(onClick = { onPage(page + 1) }, enabled = page < pageCount - 1) {
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = stringResource(R.string.annotate_next_page))
            }
        }
    }
}

@Composable
private fun TextMarkDialog(
    initialText: String,
    initialSize: Float,
    initialColor: Int,
    initialNote: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (text: String, size: Float, color: Int, note: Boolean) -> Unit,
) {
    var note by rememberSaveable { mutableStateOf(initialNote) }
    var text by rememberSaveable { mutableStateOf(initialText) }
    var size by rememberSaveable { mutableFloatStateOf(initialSize) }
    var color by rememberSaveable { mutableIntStateOf(initialColor) }
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) { focusRequester.requestFocus() }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (initialText.isEmpty()) R.string.annotate_add_text else R.string.annotate_edit_text)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    minLines = 2,
                    maxLines = 6,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(focusRequester),
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TEXT_SIZES.forEachIndexed { index, s ->
                        FilterChip(
                            selected = s == size,
                            onClick = { size = s },
                            label = { Text(stringResource(SIZE_LABELS[index])) },
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    PEN_COLORS.forEach { c -> ColorDot(c, selected = c == color, onClick = { color = c }) }
                }
                FilterChip(
                    selected = note,
                    onClick = { note = !note },
                    label = { Text(stringResource(R.string.annotate_note_style)) },
                    leadingIcon = {
                        Icon(Icons.AutoMirrored.Outlined.StickyNote2, contentDescription = null, modifier = Modifier.size(18.dp))
                    },
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(text, size, color, note) }, enabled = text.isNotBlank() || initialText.isNotEmpty()) {
                Text(stringResource(R.string.tool_done))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}

private val SIZE_LABELS = listOf(R.string.annotate_size_s, R.string.annotate_size_m, R.string.annotate_size_l, R.string.annotate_size_xl)
