package com.example.dokuflow.ui.home

import android.content.ActivityNotFoundException
import android.net.Uri
import android.text.format.DateUtils
import android.text.format.Formatter
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.FilterChip
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.dokuflow.R
import com.example.dokuflow.data.RecentFile
import com.example.dokuflow.office.DocumentFamily
import com.example.dokuflow.office.OfficeFormat
import com.example.dokuflow.ui.theme.PdfRed
import com.example.dokuflow.ui.theme.SheetGreen
import com.example.dokuflow.ui.theme.SlideOrange
import com.example.dokuflow.ui.theme.TextBlue
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Slideshow
import androidx.compose.material.icons.filled.TableChart
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Handyman
import androidx.compose.material.icons.outlined.History
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.graphics.vector.ImageVector
import com.example.dokuflow.ui.tools.Tool
import com.example.dokuflow.ui.tools.ToolsContent
import com.example.dokuflow.ui.tools.common.ToolStatus
import com.example.dokuflow.ui.tools.common.ToolStatusHost
import com.example.dokuflow.ui.tools.common.rememberWriteAccess
import com.example.dokuflow.ui.tools.scan.ScanViewModel
import com.example.dokuflow.ui.tools.scan.rememberDocumentScanner

private const val PDF_MIME = "application/pdf"

private enum class HomeTab(val labelRes: Int, val icon: ImageVector) {
    RECENT(R.string.home_tab_recent, Icons.Outlined.History),
    FILES(R.string.home_tab_files, Icons.Outlined.Folder),
    TOOLS(R.string.home_tab_tools, Icons.Outlined.Handyman),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    viewModel: HomeViewModel,
    scanViewModel: ScanViewModel,
    filesViewModel: DeviceFilesViewModel,
    onOpenDocument: (Uri) -> Unit,
    onOpenRecent: (RecentFile) -> Unit,
    onOpenSettings: () -> Unit,
    onOpenTool: (Tool) -> Unit,
    onOpenToolWithDocument: (Tool, Uri) -> Unit,
) {
    val context = LocalContext.current
    val recentFiles by viewModel.recentFiles.collectAsStateWithLifecycle()
    val scanStatus by scanViewModel.status.collectAsStateWithLifecycle()
    var showClearDialog by rememberSaveable { mutableStateOf(false) }
    var tab by rememberSaveable { mutableStateOf(HomeTab.RECENT) }
    val writeAccess = rememberWriteAccess()

    val pickPdf = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onOpenDocument(uri)
    }
    val launchPicker: () -> Unit = {
        try {
            pickPdf.launch(OfficeFormat.PICKER_MIME_TYPES)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(context, R.string.viewer_no_app_found, Toast.LENGTH_SHORT).show()
        }
    }

    // Organize and Split start from a PDF the user picks first.
    var pendingTool by rememberSaveable { mutableStateOf<Tool?>(null) }
    val pickSource = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val tool = pendingTool
        pendingTool = null
        if (uri != null && tool != null) onOpenToolWithDocument(tool, uri)
    }
    val startScan = rememberDocumentScanner(onScanned = scanViewModel::importScan)
    val onToolSelected: (Tool) -> Unit = { tool ->
        when {
            tool == Tool.SCAN -> writeAccess(startScan)
            tool.needsSourcePdf -> try {
                pendingTool = tool
                pickSource.launch(arrayOf(PDF_MIME))
            } catch (_: ActivityNotFoundException) {
                pendingTool = null
                Toast.makeText(context, R.string.viewer_no_app_found, Toast.LENGTH_SHORT).show()
            }
            else -> onOpenTool(tool)
        }
    }

    // A finished scan opens straight away; progress and errors use the shared dialogs.
    LaunchedEffect(scanStatus) {
        val done = scanStatus as? ToolStatus.Done ?: return@LaunchedEffect
        scanViewModel.dismissStatus()
        done.files.firstOrNull()?.let { onOpenDocument(it.uri) }
    }

    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeTopAppBar(
                title = { Text(stringResource(R.string.app_name)) },
                actions = {
                    IconButton(onClick = onOpenSettings) {
                        Icon(Icons.Outlined.Settings, contentDescription = stringResource(R.string.home_settings))
                    }
                },
                scrollBehavior = scrollBehavior,
            )
        },
        bottomBar = {
            NavigationBar {
                HomeTab.entries.forEach { item ->
                    NavigationBarItem(
                        selected = tab == item,
                        onClick = { tab = item },
                        icon = { Icon(item.icon, contentDescription = null) },
                        label = { Text(stringResource(item.labelRes)) },
                    )
                }
            }
        },
        floatingActionButton = {
            if (tab == HomeTab.RECENT && !recentFiles.isNullOrEmpty()) {
                val label = stringResource(R.string.home_open_pdf)
                ExtendedFloatingActionButton(
                    onClick = launchPicker,
                    // The animated label of the extended FAB is not exposed to accessibility services.
                    modifier = Modifier.semantics { contentDescription = label },
                    icon = { Icon(Icons.Filled.FileOpen, contentDescription = null) },
                    text = { Text(label) },
                )
            }
        },
    ) { padding ->
        val files = recentFiles
        when {
            tab == HomeTab.TOOLS -> ToolsContent(onToolSelected = onToolSelected, contentPadding = padding)
            tab == HomeTab.FILES -> DeviceFilesContent(filesViewModel, contentPadding = padding, onOpen = onOpenDocument)
            files == null -> Unit
            files.isEmpty() -> EmptyState(onOpen = launchPicker, modifier = Modifier.padding(padding))
            else -> RecentList(
                files = files,
                contentPadding = padding,
                onOpen = onOpenRecent,
                onRemove = viewModel::remove,
                onToggleFavorite = viewModel::toggleFavorite,
                onClearAll = { showClearDialog = true },
            )
        }
    }

    if (scanStatus !is ToolStatus.Done) {
        ToolStatusHost(status = scanStatus, onDismiss = scanViewModel::dismissStatus, onOpen = {})
    }

    if (showClearDialog) {
        ClearRecentsDialog(
            onConfirm = {
                showClearDialog = false
                viewModel.clearAll()
            },
            onDismiss = { showClearDialog = false },
        )
    }
}

@Composable
fun ClearRecentsDialog(onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.home_clear_recents_title)) },
        text = { Text(stringResource(R.string.home_clear_recents_body)) },
        confirmButton = {
            TextButton(onClick = onConfirm) { Text(stringResource(R.string.home_clear_recents_confirm)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}

@Composable
private fun EmptyState(onOpen: () -> Unit, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .size(96.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.Outlined.Description,
                contentDescription = null,
                modifier = Modifier.size(48.dp),
                tint = MaterialTheme.colorScheme.onPrimaryContainer,
            )
        }
        Spacer(Modifier.height(24.dp))
        Text(
            stringResource(R.string.home_empty_title),
            style = MaterialTheme.typography.titleLarge,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            stringResource(R.string.home_empty_body),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(24.dp))
        Button(onClick = onOpen) {
            Icon(Icons.Filled.FileOpen, contentDescription = null)
            Spacer(Modifier.size(8.dp))
            Text(stringResource(R.string.home_open_pdf))
        }
        // Keeps the block optically centered under the large top bar.
        Spacer(Modifier.height(96.dp))
    }
}

@Composable
private fun RecentList(
    files: List<RecentFile>,
    contentPadding: PaddingValues,
    onOpen: (RecentFile) -> Unit,
    onRemove: (RecentFile) -> Unit,
    onToggleFavorite: (RecentFile) -> Unit,
    onClearAll: () -> Unit,
) {
    val layoutDirection = LocalLayoutDirection.current
    var favoritesOnly by rememberSaveable { mutableStateOf(false) }
    val hasFavorites = files.any { it.favorite }
    val shown = if (favoritesOnly) files.filter { it.favorite } else files
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = contentPadding.calculateStartPadding(layoutDirection),
            end = contentPadding.calculateEndPadding(layoutDirection),
            top = contentPadding.calculateTopPadding(),
            // Leave room so the last row is not hidden behind the FAB.
            bottom = contentPadding.calculateBottomPadding() + 88.dp,
        ),
    ) {
        item(key = "header") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (hasFavorites || favoritesOnly) {
                    Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = !favoritesOnly,
                            onClick = { favoritesOnly = false },
                            label = { Text(stringResource(R.string.home_filter_all)) },
                        )
                        FilterChip(
                            selected = favoritesOnly,
                            onClick = { favoritesOnly = true },
                            label = { Text(stringResource(R.string.home_filter_favorites)) },
                            leadingIcon = { Icon(Icons.Filled.Star, contentDescription = null, modifier = Modifier.size(18.dp)) },
                        )
                    }
                } else {
                    Text(
                        stringResource(R.string.home_recent_header),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.weight(1f),
                    )
                }
                if (!favoritesOnly) TextButton(onClick = onClearAll) { Text(stringResource(R.string.home_clear_recents)) }
            }
        }
        if (shown.isEmpty()) {
            item(key = "no-favorites") {
                Text(
                    stringResource(R.string.home_favorites_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 24.dp),
                )
            }
        }
        items(shown, key = { it.uri }) { file ->
            RecentFileRow(
                file = file,
                onClick = { onOpen(file) },
                onRemove = { onRemove(file) },
                onToggleFavorite = { onToggleFavorite(file) },
                modifier = Modifier.animateItem(),
            )
        }
    }
}

@Composable
private fun RecentFileRow(
    file: RecentFile,
    onClick: () -> Unit,
    onRemove: () -> Unit,
    onToggleFavorite: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var menuOpen by remember { mutableStateOf(false) }
    val pages = file.pageCount
    val pageProgress = if (pages != null && file.lastPage > 0) {
        stringResource(R.string.recent_page_progress, file.lastPage + 1, pages)
    } else {
        null
    }
    val subtitle = buildList {
        file.sizeBytes?.let { add(Formatter.formatShortFileSize(context, it)) }
        add(
            DateUtils.getRelativeTimeSpanString(
                file.lastOpened,
                System.currentTimeMillis(),
                DateUtils.MINUTE_IN_MILLIS,
                DateUtils.FORMAT_ABBREV_RELATIVE,
            ).toString(),
        )
        pageProgress?.let(::add)
    }.joinToString(" · ")

    ListItem(
        modifier = modifier.clickable(onClick = onClick),
        leadingContent = { FileBadge(OfficeFormat.familyOf(file.name, file.mimeType)) },
        headlineContent = { Text(file.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        supportingContent = { Text(subtitle, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        trailingContent = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (file.favorite) {
                    Icon(
                        Icons.Filled.Star,
                        contentDescription = stringResource(R.string.favorite_label),
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp),
                    )
                }
                Box {
                    IconButton(onClick = { menuOpen = true }) {
                        Icon(Icons.Filled.MoreVert, contentDescription = stringResource(R.string.action_more))
                    }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        DropdownMenuItem(
                            text = { Text(stringResource(if (file.favorite) R.string.action_remove_favorite else R.string.action_add_favorite)) },
                            leadingIcon = { Icon(if (file.favorite) Icons.Outlined.StarOutline else Icons.Filled.Star, contentDescription = null) },
                            onClick = {
                                menuOpen = false
                                onToggleFavorite()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.home_remove_from_recents)) },
                            leadingIcon = { Icon(Icons.Outlined.Delete, contentDescription = null) },
                            onClick = {
                                menuOpen = false
                                onRemove()
                            },
                        )
                    }
                }
            }
        },
    )
}

@Composable
internal fun FileBadge(family: DocumentFamily) {
    val (icon, color) = when (family) {
        DocumentFamily.PDF -> Icons.Filled.PictureAsPdf to PdfRed
        DocumentFamily.TEXT -> Icons.Filled.Description to TextBlue
        DocumentFamily.SPREADSHEET -> Icons.Filled.TableChart to SheetGreen
        DocumentFamily.PRESENTATION -> Icons.Filled.Slideshow to SlideOrange
    }
    Box(
        modifier = Modifier
            .size(40.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(color.copy(alpha = 0.12f)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = null, tint = color)
    }
}
