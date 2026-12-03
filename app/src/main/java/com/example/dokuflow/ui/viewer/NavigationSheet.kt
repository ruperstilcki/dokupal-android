package com.example.dokuflow.ui.viewer

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Bookmark
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.dokuflow.R

/** Bottom sheet with the user's bookmarks and the document's own table of contents. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NavigationSheet(
    bookmarks: List<Int>,
    outline: OutlineState,
    onLoadOutline: () -> Unit,
    onGoToPage: (Int) -> Unit,
    onRemoveBookmark: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    var tab by rememberSaveable { mutableIntStateOf(if (bookmarks.isEmpty()) TAB_CONTENTS else TAB_BOOKMARKS) }
    LaunchedEffect(tab) { if (tab == TAB_CONTENTS) onLoadOutline() }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth()) {
            PrimaryTabRow(selectedTabIndex = tab, containerColor = Color.Transparent) {
                Tab(selected = tab == TAB_BOOKMARKS, onClick = { tab = TAB_BOOKMARKS }, text = { Text(stringResource(R.string.viewer_bookmarks)) })
                Tab(selected = tab == TAB_CONTENTS, onClick = { tab = TAB_CONTENTS }, text = { Text(stringResource(R.string.viewer_contents)) })
            }
            Box(Modifier.heightIn(min = 160.dp, max = 520.dp)) {
                if (tab == TAB_BOOKMARKS) {
                    if (bookmarks.isEmpty()) {
                        Message(stringResource(R.string.viewer_bookmarks_empty))
                    } else {
                        LazyColumn {
                            items(bookmarks, key = { it }) { page ->
                                ListItem(
                                    modifier = Modifier.clickable { onGoToPage(page) },
                                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                                    leadingContent = { Icon(Icons.Outlined.Bookmark, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
                                    headlineContent = { Text(stringResource(R.string.organize_page_label, page + 1)) },
                                    trailingContent = {
                                        IconButton(onClick = { onRemoveBookmark(page) }) {
                                            Icon(Icons.Outlined.Close, contentDescription = stringResource(R.string.viewer_remove_bookmark))
                                        }
                                    },
                                )
                            }
                        }
                    }
                } else {
                    when (outline) {
                        OutlineState.Idle, OutlineState.Loading -> CircularProgressIndicator(
                            Modifier
                                .align(Alignment.Center)
                                .padding(24.dp),
                        )
                        OutlineState.Unavailable -> Message(stringResource(R.string.viewer_contents_unavailable))
                        is OutlineState.Loaded -> if (outline.entries.isEmpty()) {
                            Message(stringResource(R.string.viewer_contents_empty))
                        } else {
                            LazyColumn {
                                itemsIndexed(outline.entries) { _, entry ->
                                    val page = entry.page
                                    ListItem(
                                        modifier = Modifier
                                            .clickable(enabled = page != null) { page?.let(onGoToPage) }
                                            .padding(start = (entry.level * 16).dp),
                                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                                        headlineContent = {
                                            Text(
                                                entry.title.ifEmpty { "—" },
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                                style = if (entry.level == 0) MaterialTheme.typography.titleSmall else MaterialTheme.typography.bodyMedium,
                                            )
                                        },
                                        trailingContent = page?.let { { Text((it + 1).toString(), style = MaterialTheme.typography.labelLarge) } },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Message(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier
            .fillMaxWidth()
            .padding(32.dp),
    )
}

private const val TAB_BOOKMARKS = 0
private const val TAB_CONTENTS = 1
