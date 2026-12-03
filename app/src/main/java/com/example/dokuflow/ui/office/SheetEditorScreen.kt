package com.example.dokuflow.ui.office

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.dokuflow.R
import com.example.dokuflow.data.SavedFile
import com.example.dokuflow.office.CellEdit
import com.example.dokuflow.office.CellLock
import com.example.dokuflow.office.EditableCell
import com.example.dokuflow.office.EditableSheet
import com.example.dokuflow.office.SheetGrid
import com.example.dokuflow.office.SheetXmlPatcher
import com.example.dokuflow.ui.tools.common.ToolStatusHost
import com.example.dokuflow.ui.tools.common.rememberWriteAccess
import com.example.dokuflow.util.openWithOtherApp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SheetEditorScreen(
    uri: String,
    name: String,
    viewModel: SheetEditorViewModel,
    onBack: () -> Unit,
    onOpenResult: (SavedFile) -> Unit,
) {
    val context = LocalContext.current
    val state by viewModel.state.collectAsStateWithLifecycle()
    val status by viewModel.status.collectAsStateWithLifecycle()
    var editing by rememberSaveable { mutableStateOf<Long?>(null) }
    var confirmLeave by rememberSaveable { mutableStateOf(false) }
    val writeAccess = rememberWriteAccess()

    val leave: () -> Unit = { if (state.unsaved) confirmLeave = true else onBack() }
    BackHandler(onBack = leave)

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(stringResource(R.string.sheet_edit_title), maxLines = 1)
                        Text(
                            if (state.changeCount == 0) name
                            else pluralStringResource(R.plurals.sheet_edit_changes, state.changeCount, state.changeCount),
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
                    IconButton(onClick = viewModel::undo, enabled = state.canUndo) {
                        Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = stringResource(R.string.sheet_edit_undo))
                    }
                    TextButton(onClick = { writeAccess(viewModel::save) }, enabled = state.changeCount > 0) {
                        Text(stringResource(R.string.sheet_edit_save))
                    }
                },
            )
        },
    ) { padding ->
        Box(
            Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            when (val load = state.load) {
                SheetEditorLoad.Loading -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                is SheetEditorLoad.Failed -> ErrorContent(
                    reason = load.reason,
                    onOpenWith = { context.openWithOtherApp(uri.toUri(), "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet") },
                    onBack = onBack,
                )
                is SheetEditorLoad.Ready -> {
                    val sheet = load.sheets.getOrNull(state.sheet)
                    if (sheet == null) {
                        Text(
                            stringResource(R.string.sheet_edit_empty),
                            textAlign = TextAlign.Center,
                            modifier = Modifier
                                .align(Alignment.Center)
                                .padding(32.dp),
                        )
                    } else {
                        Column(Modifier.fillMaxSize()) {
                            if (load.sheets.size > 1) {
                                PrimaryScrollableTabRow(selectedTabIndex = state.sheet, edgePadding = 8.dp) {
                                    load.sheets.forEachIndexed { index, s ->
                                        Tab(
                                            selected = index == state.sheet,
                                            onClick = { viewModel.selectSheet(index) },
                                            text = { Text(s.name, maxLines = 1) },
                                        )
                                    }
                                }
                            }
                            Text(
                                stringResource(if (sheet.truncated) R.string.sheet_edit_truncated else R.string.sheet_edit_note),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                            )
                            EditableGrid(
                                sheet = sheet,
                                edits = state.edits[state.sheet].orEmpty(),
                                shown = state.shown[state.sheet].orEmpty(),
                                selected = editing,
                                onCellClick = { editing = it },
                            )
                        }
                        editing?.let { key ->
                            CellDialog(
                                key = key,
                                cell = sheet.cells[key],
                                edit = state.edits[state.sheet]?.get(key),
                                shown = state.shown[state.sheet]?.get(key),
                                lock = sheet.locked[key],
                                onApply = { input ->
                                    viewModel.edit(key, input).also { applied -> if (applied) editing = null }
                                },
                                onDismiss = { editing = null },
                            )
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

/** A spreadsheet grid with fixed column letters and row numbers; all rows scroll sideways together. */
@Composable
private fun EditableGrid(
    sheet: EditableSheet,
    edits: Map<Long, CellEdit>,
    shown: Map<Long, ShownCell>,
    selected: Long?,
    onCellClick: (Long) -> Unit,
) {
    val lastEditedRow = edits.keys.maxOfOrNull { (it shr 20).toInt() } ?: -1
    val lastEditedCol = edits.keys.maxOfOrNull { (it and 0xFFFFF).toInt() } ?: -1
    // A few empty rows and columns beyond the data, so values can be added next to it.
    val rows = (maxOf(sheet.maxRow, lastEditedRow) + 1 + EXTRA_ROWS).coerceAtMost(SheetGrid.MAX_ROWS)
    val cols = (maxOf(sheet.maxCol, lastEditedCol) + 1 + EXTRA_COLS).coerceAtMost(MAX_EDIT_COLS)
    val widths = remember(sheet, cols) {
        // Wide enough for the longest value, so dates and amounts are not cut off.
        val longest = IntArray(cols)
        for ((key, cell) in sheet.cells) {
            val c = (key and 0xFFFFF).toInt()
            if (c < cols) longest[c] = maxOf(longest[c], cell.display.length)
        }
        List(cols) { c ->
            val set = sheet.columnWidths[c] ?: SheetGrid.DEFAULT_COLUMN_PX
            maxOf(set, longest[c] * 8f + 14f).coerceIn(48f, 280f).dp
        }
    }
    val horizontal = rememberScrollState()
    val headerColor = MaterialTheme.colorScheme.surfaceContainerHigh
    val lineColor = MaterialTheme.colorScheme.outlineVariant

    @OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
    LazyColumn(Modifier.fillMaxSize()) {
        stickyHeader(key = "header") {
            Row(Modifier.background(headerColor)) {
                HeaderCell("", ROW_HEADER_WIDTH, lineColor)
                Row(Modifier.horizontalScroll(horizontal)) {
                    for (c in 0 until cols) HeaderCell(SheetGrid.columnName(c), widths[c], lineColor)
                }
            }
        }
        items(rows, key = { it }) { r ->
            Row {
                HeaderCell((r + 1).toString(), ROW_HEADER_WIDTH, lineColor, Modifier.background(headerColor))
                Row(Modifier.horizontalScroll(horizontal)) {
                    for (c in 0 until cols) {
                        val key = SheetGrid.key(r, c)
                        GridCell(
                            cell = sheet.cells[key],
                            shown = shown[key],
                            locked = key in sheet.locked,
                            selected = key == selected,
                            width = widths[c],
                            lineColor = lineColor,
                            onClick = { onCellClick(key) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun HeaderCell(text: String, width: Dp, lineColor: androidx.compose.ui.graphics.Color, modifier: Modifier = Modifier) {
    Box(
        modifier
            .width(width)
            .height(CELL_HEIGHT)
            .border(Dp.Hairline, lineColor),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
    }
}

@Composable
private fun GridCell(
    cell: EditableCell?,
    shown: ShownCell?,
    locked: Boolean,
    selected: Boolean,
    width: Dp,
    lineColor: androidx.compose.ui.graphics.Color,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val text = shown?.text ?: cell?.display.orEmpty()
    val alignEnd = shown?.alignEnd ?: (cell?.alignEnd == true)
    val edited = shown?.kind == ShownCell.Kind.EDITED
    Box(
        Modifier
            .width(width)
            .height(CELL_HEIGHT)
            .background(if (edited) colors.tertiaryContainer else colors.surface)
            .border(if (selected) 2.dp else Dp.Hairline, if (selected) colors.primary else lineColor)
            .clickable(onClick = onClick)
            .padding(horizontal = 6.dp),
        contentAlignment = if (alignEnd) Alignment.CenterEnd else Alignment.CenterStart,
    ) {
        Text(
            text.replace('\n', ' '),
            style = MaterialTheme.typography.bodyMedium,
            color = when {
                edited -> colors.onTertiaryContainer
                // Results that changed because of an edit stand out; pending ones look dimmed.
                shown?.kind == ShownCell.Kind.RECALCULATED -> colors.primary
                shown?.kind == ShownCell.Kind.PENDING || locked -> colors.onSurfaceVariant
                else -> colors.onSurface
            },
            fontStyle = if (shown?.kind == ShownCell.Kind.PENDING) FontStyle.Italic else FontStyle.Normal,
            fontWeight = if (shown?.kind == ShownCell.Kind.RECALCULATED) FontWeight.SemiBold else null,
            maxLines = 1,
            overflow = TextOverflow.Clip,
        )
    }
}

@Composable
private fun CellDialog(
    key: Long,
    cell: EditableCell?,
    edit: CellEdit?,
    shown: ShownCell?,
    lock: CellLock?,
    /** Returns false when the input can't be used (a broken formula). */
    onApply: (String) -> Boolean,
    onDismiss: () -> Unit,
) {
    val reference = SheetXmlPatcher.reference((key shr 20).toInt(), (key and 0xFFFFF).toInt())
    val initial = when (edit) {
        null -> cell?.input.orEmpty()
        is CellEdit.Formula -> "=${edit.expression}"
        else -> edit.display
    }
    var value by remember(key) { mutableStateOf(TextFieldValue(initial, TextRange(0, initial.length))) }
    var invalid by remember(key) { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    val apply: (String) -> Unit = { text -> invalid = !onApply(text) }
    val shownAs = shown?.text ?: cell?.display

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(reference, fontWeight = FontWeight.SemiBold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (lock != null) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Outlined.Lock, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(
                            stringResource(if (lock == CellLock.SHARED_FORMULA) R.string.sheet_edit_locked_formula else R.string.sheet_edit_locked_header),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                    if (cell != null) Text(cell.display, style = MaterialTheme.typography.bodyLarge)
                } else {
                    if (edit == null && cell?.calculated == true) {
                        Text(stringResource(R.string.sheet_edit_calculated), style = MaterialTheme.typography.bodyMedium)
                    }
                    if (!shownAs.isNullOrEmpty() && shownAs != value.text) {
                        Text(
                            stringResource(R.string.sheet_edit_shown_as, shownAs),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    OutlinedTextField(
                        value = value,
                        onValueChange = {
                            if (it.text != value.text) invalid = false
                            value = it
                        },
                        label = { Text(stringResource(R.string.sheet_edit_value)) },
                        isError = invalid,
                        supportingText = { Text(stringResource(if (invalid) R.string.sheet_edit_bad_formula else R.string.sheet_edit_hint)) },
                        maxLines = 4,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { apply(value.text) }),
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(focus)
                            // A hardware Enter applies, like in a spreadsheet; Shift+Enter starts a new line.
                            .onPreviewKeyEvent { e ->
                                if (e.key == Key.Enter && !e.isShiftPressed) {
                                    if (e.type == KeyEventType.KeyDown) apply(value.text)
                                    true
                                } else {
                                    false
                                }
                            },
                    )
                    LaunchedEffect(Unit) { focus.requestFocus() }
                }
            }
        },
        confirmButton = {
            if (lock != null) {
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.tool_ok)) }
            } else {
                TextButton(onClick = { apply(value.text) }) { Text(stringResource(R.string.sheet_edit_apply)) }
            }
        },
        dismissButton = {
            if (lock == null) {
                Row {
                    TextButton(onClick = { apply("") }) { Text(stringResource(R.string.sheet_edit_clear)) }
                    TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
                }
            }
        },
    )
}

private val CELL_HEIGHT = 36.dp
private val ROW_HEADER_WIDTH = 48.dp
private const val EXTRA_ROWS = 20
private const val EXTRA_COLS = 3
/** A..CZ; very wide sheets are cut here to keep scrolling smooth. */
private const val MAX_EDIT_COLS = 104
