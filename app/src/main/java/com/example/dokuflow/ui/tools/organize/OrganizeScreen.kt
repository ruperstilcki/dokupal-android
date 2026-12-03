package com.example.dokuflow.ui.tools.organize

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Rotate90DegreesCcw
import androidx.compose.material.icons.filled.Rotate90DegreesCw
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.FileCopy
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material.icons.outlined.SelectAll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.dokuflow.R
import com.example.dokuflow.data.SavedFile
import com.example.dokuflow.pdf.PageItem
import com.example.dokuflow.pdf.PdfThumbnails
import com.example.dokuflow.ui.tools.common.ToolStatusHost
import com.example.dokuflow.ui.tools.common.messageRes
import com.example.dokuflow.ui.tools.common.rememberWriteAccess
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyGridState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OrganizeScreen(
    viewModel: OrganizeViewModel,
    documentName: String,
    onBack: () -> Unit,
    onOpenResult: (SavedFile) -> Unit,
) {
    val source by viewModel.source.collectAsStateWithLifecycle()
    val pages by viewModel.pages.collectAsStateWithLifecycle()
    val selected by viewModel.selected.collectAsStateWithLifecycle()
    val hasChanges by viewModel.hasChanges.collectAsStateWithLifecycle()
    val status by viewModel.status.collectAsStateWithLifecycle()
    val writeAccess = rememberWriteAccess()
    var confirmDiscard by rememberSaveable { mutableStateOf(false) }

    val requestBack = { if (hasChanges) confirmDiscard = true else onBack() }
    BackHandler(enabled = selected.isNotEmpty() || hasChanges) {
        if (selected.isNotEmpty()) viewModel.clearSelection() else confirmDiscard = true
    }

    Scaffold(
        topBar = {
            if (selected.isEmpty()) {
                TopAppBar(
                    title = {
                        Column {
                            Text(documentName, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                            if (pages.isNotEmpty()) {
                                Text(
                                    pluralStringResource(R.plurals.page_count, pages.size, pages.size),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    },
                    navigationIcon = {
                        IconButton(onClick = requestBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.action_back))
                        }
                    },
                    actions = {
                        if (pages.isNotEmpty()) {
                            IconButton(onClick = viewModel::selectAll) {
                                Icon(Icons.Outlined.SelectAll, contentDescription = stringResource(R.string.organize_select_all))
                            }
                        }
                    },
                )
            } else {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
                    title = { Text(pluralStringResource(R.plurals.organize_selected, selected.size, selected.size)) },
                    navigationIcon = {
                        IconButton(onClick = viewModel::clearSelection) {
                            Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.organize_clear_selection))
                        }
                    },
                    actions = {
                        IconButton(onClick = { viewModel.rotateSelected(-90) }) {
                            Icon(Icons.Filled.Rotate90DegreesCcw, contentDescription = stringResource(R.string.organize_rotate_left))
                        }
                        IconButton(onClick = { viewModel.rotateSelected(90) }) {
                            Icon(Icons.Filled.Rotate90DegreesCw, contentDescription = stringResource(R.string.organize_rotate_right))
                        }
                        IconButton(onClick = viewModel::deleteSelected, enabled = selected.size < pages.size) {
                            Icon(Icons.Outlined.Delete, contentDescription = stringResource(R.string.organize_delete))
                        }
                        IconButton(onClick = { writeAccess { viewModel.extractSelected() } }) {
                            Icon(Icons.Outlined.FileCopy, contentDescription = stringResource(R.string.organize_extract))
                        }
                    },
                )
            }
        },
        bottomBar = {
            if (source is SourceState.Ready) {
                Surface(tonalElevation = 3.dp) {
                    Button(
                        onClick = { writeAccess { viewModel.saveAll() } },
                        enabled = hasChanges && pages.isNotEmpty(),
                        modifier = Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .padding(16.dp),
                    ) {
                        Icon(Icons.Outlined.Save, contentDescription = null)
                        Spacer(Modifier.size(8.dp))
                        Text(stringResource(R.string.organize_save))
                    }
                }
            }
        },
    ) { padding ->
        when (val state = source) {
            SourceState.Loading -> Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
            is SourceState.Failed -> Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                Text(
                    stringResource(state.error.messageRes()),
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(32.dp),
                )
            }
            is SourceState.Ready -> PageGrid(
                thumbnails = state.thumbnails,
                pages = pages,
                selected = selected,
                contentPadding = padding,
                onToggle = viewModel::toggle,
                onMove = viewModel::move,
            )
        }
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

@Composable
private fun PageGrid(
    thumbnails: PdfThumbnails,
    pages: List<PageItem>,
    selected: Set<Int>,
    contentPadding: PaddingValues,
    onToggle: (Int) -> Unit,
    onMove: (Any?, Any?) -> Unit,
) {
    val gridState = rememberLazyGridState()
    val reorderState = rememberReorderableLazyGridState(gridState) { from, to -> onMove(from.key, to.key) }
    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = 104.dp),
        state = gridState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = 12.dp,
            end = 12.dp,
            top = contentPadding.calculateTopPadding() + 8.dp,
            bottom = contentPadding.calculateBottomPadding() + 12.dp,
        ),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(key = "hint", span = { GridItemSpan(maxLineSpan) }) {
            Text(
                stringResource(R.string.organize_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
            )
        }
        items(pages, key = { it.sourceIndex }) { item ->
            ReorderableItem(reorderState, key = item.sourceIndex) { isDragging ->
                PageTile(
                    thumbnails = thumbnails,
                    item = item,
                    selected = item.sourceIndex in selected,
                    dragging = isDragging,
                    onClick = { onToggle(item.sourceIndex) },
                    modifier = Modifier.longPressDraggableHandle(),
                )
            }
        }
    }
}

@Composable
private fun PageTile(
    thumbnails: PdfThumbnails,
    item: PageItem,
    selected: Boolean,
    dragging: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val bitmap by produceState<ImageBitmap?>(initialValue = null, thumbnails, item.sourceIndex) {
        value = thumbnails.render(item.sourceIndex)?.asImageBitmap()
    }
    val pageLabel = stringResource(R.string.organize_page_label, item.sourceIndex + 1)
    Card(
        onClick = onClick,
        modifier = modifier,
        border = if (selected) BorderStroke(3.dp, MaterialTheme.colorScheme.primary) else null,
        elevation = CardDefaults.cardElevation(defaultElevation = if (dragging) 8.dp else 0.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
        ),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .padding(8.dp),
            contentAlignment = Alignment.Center,
        ) {
            val image = bitmap
            if (image != null) {
                // A square cell fits the page in any of the four rotations.
                Image(
                    bitmap = image,
                    contentDescription = pageLabel,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .rotate(item.rotation.toFloat()),
                )
            } else {
                CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
            }
            if (selected) {
                Icon(
                    Icons.Filled.CheckCircle,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .background(MaterialTheme.colorScheme.surface, CircleShape),
                )
            }
        }
        Text(
            pageLabel,
            style = MaterialTheme.typography.labelMedium,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 6.dp),
        )
    }
}
