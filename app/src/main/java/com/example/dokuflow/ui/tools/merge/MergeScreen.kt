package com.example.dokuflow.ui.tools.merge

import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.MergeType
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material3.Button
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.dokuflow.R
import com.example.dokuflow.data.SavedFile
import com.example.dokuflow.ui.theme.PdfRed
import com.example.dokuflow.ui.tools.common.ToolStatusHost
import com.example.dokuflow.ui.tools.common.rememberWriteAccess
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MergeScreen(viewModel: MergeViewModel, onBack: () -> Unit, onOpenResult: (SavedFile) -> Unit) {
    val context = LocalContext.current
    val items by viewModel.items.collectAsStateWithLifecycle()
    val status by viewModel.status.collectAsStateWithLifecycle()
    val writeAccess = rememberWriteAccess()

    val pickPdfs = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) viewModel.add(uris)
    }
    val addFiles = { pickPdfs.launch(arrayOf("application/pdf")) }

    val listState = rememberLazyListState()
    val reorderState = rememberReorderableLazyListState(listState) { from, to ->
        viewModel.move(from.key, to.key)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.tool_merge_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.action_back))
                    }
                },
                actions = {
                    IconButton(onClick = addFiles) {
                        Icon(Icons.Filled.Add, contentDescription = stringResource(R.string.merge_add_files))
                    }
                },
            )
        },
        bottomBar = {
            Surface(tonalElevation = 3.dp) {
                Button(
                    onClick = { writeAccess { viewModel.merge() } },
                    enabled = items.size >= 2,
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(16.dp),
                ) {
                    Icon(Icons.AutoMirrored.Outlined.MergeType, contentDescription = null)
                    Spacer(Modifier.size(8.dp))
                    Text(pluralStringResource(R.plurals.merge_button, items.size, items.size))
                }
            }
        },
    ) { padding ->
        if (items.isEmpty()) {
            EmptyHint(
                text = stringResource(R.string.merge_empty),
                buttonText = stringResource(R.string.merge_add_files),
                onClick = addFiles,
                modifier = Modifier.padding(padding),
            )
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = padding.calculateTopPadding() + 8.dp,
                    bottom = padding.calculateBottomPadding() + 8.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item(key = "hint") {
                    Text(
                        stringResource(R.string.merge_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 4.dp),
                    )
                }
                itemsIndexed(items, key = { _, item -> item.uri.toString() }) { index, item ->
                    ReorderableItem(reorderState, key = item.uri.toString()) { isDragging ->
                        ElevatedCard(
                            elevation = androidx.compose.material3.CardDefaults.elevatedCardElevation(
                                defaultElevation = if (isDragging) 8.dp else 1.dp,
                            ),
                        ) {
                            ListItem(
                                colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
                                leadingContent = {
                                    Icon(
                                        Icons.Filled.DragHandle,
                                        contentDescription = stringResource(R.string.merge_drag),
                                        modifier = Modifier.draggableHandle(),
                                    )
                                },
                                headlineContent = {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            "${index + 1}.",
                                            style = MaterialTheme.typography.labelLarge,
                                            color = MaterialTheme.colorScheme.primary,
                                        )
                                        Spacer(Modifier.size(8.dp))
                                        Icon(Icons.Filled.PictureAsPdf, contentDescription = null, tint = PdfRed, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.size(6.dp))
                                        Text(item.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                },
                                supportingContent = item.sizeBytes?.let { size ->
                                    { Text(Formatter.formatShortFileSize(context, size)) }
                                },
                                trailingContent = {
                                    IconButton(onClick = { viewModel.remove(item) }) {
                                        Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.merge_remove))
                                    }
                                },
                            )
                        }
                    }
                }
                item(key = "add") {
                    OutlinedButton(onClick = addFiles, modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Filled.Add, contentDescription = null)
                        Spacer(Modifier.size(8.dp))
                        Text(stringResource(R.string.merge_add_files))
                    }
                }
            }
        }
    }

    ToolStatusHost(status = status, onDismiss = viewModel::dismissStatus, onOpen = onOpenResult)
}

@Composable
fun EmptyHint(text: String, buttonText: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(32.dp),
        ) {
            Text(
                text,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(16.dp))
            Button(onClick = onClick) {
                Icon(Icons.Filled.Add, contentDescription = null)
                Spacer(Modifier.size(8.dp))
                Text(buttonText)
            }
        }
    }
}
