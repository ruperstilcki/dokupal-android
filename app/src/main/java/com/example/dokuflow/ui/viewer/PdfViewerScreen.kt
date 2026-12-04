package com.example.dokuflow.ui.viewer

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.Print
import androidx.compose.material.icons.outlined.StarOutline
import com.example.dokuflow.util.printPdf
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.automirrored.outlined.List
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.outlined.DarkMode
import androidx.compose.material.icons.outlined.Draw
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Handyman
import androidx.compose.material.icons.outlined.Pages
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.fragment.compose.AndroidFragment
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.dokuflow.R
import com.example.dokuflow.ui.tools.Tool
import com.example.dokuflow.util.openWithOtherApp
import com.example.dokuflow.util.shareDocument

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PdfViewerScreen(
    uri: String,
    name: String,
    viewModel: ViewerViewModel,
    onBack: () -> Unit,
    onOpenTool: (Tool) -> Unit,
    onAnnotate: (page: Int) -> Unit,
) {
    val context = LocalContext.current
    val documentUri = remember(uri) { uri.toUri() }
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    var fragment by remember { mutableStateOf<DokuPdfViewerFragment?>(null) }
    var chromeVisible by rememberSaveable { mutableStateOf(true) }
    var showGoToPage by rememberSaveable { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    var showNavigation by rememberSaveable { mutableStateOf(false) }
    var showTools by rememberSaveable { mutableStateOf(false) }
    var showNoText by rememberSaveable { mutableStateOf(false) }
    val outline by viewModel.outline.collectAsStateWithLifecycle()
    val readAloudAvailability by viewModel.readAloudAvailability.collectAsStateWithLifecycle()
    val reading by viewModel.readAloud.state.collectAsStateWithLifecycle()

    val callbacks = remember(viewModel) {
        object : DokuPdfViewerFragment.Callbacks {
            override fun onDocumentLoaded(pageCount: Int) = viewModel.onDocumentLoaded(pageCount)
            override fun onDocumentError(error: Throwable) = viewModel.onDocumentError(error)
            override fun onImmersiveModeRequested(enterImmersive: Boolean) {
                chromeVisible = !enterImmersive
            }
            override fun onVisiblePageChanged(page: Int) = viewModel.onPageChanged(page)
        }
    }

    LaunchedEffect(fragment, state.initialPage) {
        val page = state.initialPage ?: return@LaunchedEffect
        fragment?.setInitialPage(page)
    }
    LaunchedEffect(fragment, state.nightReading) {
        fragment?.setNightReading(state.nightReading)
    }
    // While reading aloud, the viewer follows along to each new page.
    LaunchedEffect(fragment, reading.active, reading.page) {
        if (reading.active && reading.page != state.currentPage) fragment?.goToPage(reading.page)
    }
    LaunchedEffect(reading.error) {
        val message = when (reading.error) {
            ReadAloudError.NO_ENGINE -> R.string.read_aloud_error_engine
            ReadAloudError.UNREADABLE -> R.string.read_aloud_error_text
            null -> return@LaunchedEffect
        }
        Toast.makeText(context, message, Toast.LENGTH_LONG).show()
        viewModel.readAloud.stop()
    }
    DisposableEffect(fragment) {
        val current = fragment
        onDispose { current?.callbacks = null }
    }
    // Back closes the search bar first, then leaves the document.
    BackHandler {
        if (fragment?.closeSearchIfActive() != true) onBack()
    }

    Scaffold(
        topBar = {
            AnimatedVisibility(
                visible = chromeVisible || state.error != null,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut(),
            ) {
                TopAppBar(
                    title = {
                        Column {
                            Text(
                                name,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.titleMedium,
                            )
                            if (state.pageCount > 0) {
                                Text(
                                    stringResource(R.string.recent_page_progress, state.currentPage + 1, state.pageCount),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    },
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.action_back))
                        }
                    },
                    actions = {
                        if (state.error == null) {
                            IconButton(onClick = { fragment?.isTextSearchActive = true }) {
                                Icon(Icons.Filled.Search, contentDescription = stringResource(R.string.viewer_search))
                            }
                            if (state.pageCount > 0) {
                                val bookmarked = state.currentPage in state.bookmarks
                                IconButton(onClick = { viewModel.toggleBookmark() }) {
                                    Icon(
                                        if (bookmarked) Icons.Filled.Bookmark else Icons.Outlined.BookmarkBorder,
                                        contentDescription = stringResource(
                                            if (bookmarked) R.string.viewer_remove_bookmark else R.string.viewer_add_bookmark,
                                        ),
                                    )
                                }
                            }
                            IconButton(onClick = { context.shareDocument(documentUri, name) }) {
                                Icon(Icons.Filled.Share, contentDescription = stringResource(R.string.viewer_share))
                            }
                        }
                        Box {
                            IconButton(onClick = { menuOpen = true }) {
                                Icon(Icons.Filled.MoreVert, contentDescription = stringResource(R.string.action_more))
                            }
                            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                // Hidden for Cyrillic text, which the speech engines can't be relied on to read.
                                if (readAloudAvailability == ReadAloudAvailability.AVAILABLE ||
                                    readAloudAvailability == ReadAloudAvailability.NO_TEXT
                                ) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.read_aloud_title)) },
                                        leadingIcon = { Icon(Icons.AutoMirrored.Outlined.VolumeUp, contentDescription = null) },
                                        enabled = state.pageCount > 0 && state.error == null,
                                        onClick = {
                                            menuOpen = false
                                            if (readAloudAvailability == ReadAloudAvailability.NO_TEXT) {
                                                showNoText = true
                                            } else {
                                                viewModel.readAloud.start(state.currentPage)
                                            }
                                        },
                                    )
                                }
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.viewer_navigation)) },
                                    leadingIcon = { Icon(Icons.AutoMirrored.Outlined.List, contentDescription = null) },
                                    enabled = state.pageCount > 0 && state.error == null,
                                    onClick = {
                                        menuOpen = false
                                        showNavigation = true
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.viewer_go_to_page)) },
                                    leadingIcon = { Icon(Icons.Outlined.Pages, contentDescription = null) },
                                    enabled = state.pageCount > 1 && state.error == null,
                                    onClick = {
                                        menuOpen = false
                                        showGoToPage = true
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.viewer_night_reading)) },
                                    leadingIcon = { Icon(Icons.Outlined.DarkMode, contentDescription = null) },
                                    trailingIcon = { Checkbox(checked = state.nightReading, onCheckedChange = null) },
                                    enabled = state.error == null,
                                    onClick = {
                                        menuOpen = false
                                        viewModel.setNightReading(!state.nightReading)
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.viewer_annotate)) },
                                    leadingIcon = { Icon(Icons.Outlined.Draw, contentDescription = null) },
                                    enabled = state.pageCount > 0 && state.error == null,
                                    onClick = {
                                        menuOpen = false
                                        onAnnotate(state.currentPage)
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.viewer_tools)) },
                                    leadingIcon = { Icon(Icons.Outlined.Handyman, contentDescription = null) },
                                    enabled = state.error == null,
                                    onClick = {
                                        menuOpen = false
                                        showTools = true
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(if (state.favorite) R.string.action_remove_favorite else R.string.action_add_favorite)) },
                                    leadingIcon = { Icon(if (state.favorite) Icons.Filled.Star else Icons.Outlined.StarOutline, contentDescription = null) },
                                    enabled = state.error == null,
                                    onClick = {
                                        menuOpen = false
                                        viewModel.toggleFavorite()
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.viewer_print)) },
                                    leadingIcon = { Icon(Icons.Outlined.Print, contentDescription = null) },
                                    enabled = state.pageCount > 0 && state.error == null,
                                    onClick = {
                                        menuOpen = false
                                        context.printPdf(documentUri, name)
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.viewer_open_with)) },
                                    leadingIcon = { Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null) },
                                    onClick = {
                                        menuOpen = false
                                        context.openWithOtherApp(documentUri)
                                    },
                                )
                            }
                        }
                    },
                )
            }
        },
        bottomBar = {
            if (reading.active && state.error == null) {
                ReadAloudBar(
                    state = reading,
                    pageCount = state.pageCount,
                    onPlayPause = { if (reading.playing) viewModel.readAloud.pause() else viewModel.readAloud.resume() },
                    onPrevious = viewModel.readAloud::previousPage,
                    onNext = viewModel.readAloud::nextPage,
                    onSpeed = {
                        val speeds = ReadAloudController.SPEEDS
                        viewModel.readAloud.setSpeed(speeds[(speeds.indexOf(reading.speed) + 1) % speeds.size])
                    },
                    onClose = viewModel.readAloud::stop,
                )
            }
        },
        floatingActionButton = {
            AnimatedVisibility(
                visible = chromeVisible && state.error == null && state.pageCount > 0 && !reading.active,
                enter = fadeIn(),
                exit = fadeOut(),
            ) {
                FloatingActionButton(onClick = { onAnnotate(state.currentPage) }) {
                    Icon(Icons.Outlined.Draw, contentDescription = stringResource(R.string.viewer_annotate))
                }
            }
        },
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .consumeWindowInsets(padding),
        ) {
            val error = state.error
            if (error == null) {
                AndroidFragment<DokuPdfViewerFragment>(modifier = Modifier.fillMaxSize()) { f ->
                    fragment = f
                    f.callbacks = callbacks
                    f.isToolboxVisible = false
                    if (f.documentUri != documentUri) f.documentUri = documentUri
                }
            } else {
                ViewerErrorPane(
                    error = error,
                    onRemove = {
                        viewModel.forget()
                        onBack()
                    },
                    onBack = onBack,
                )
            }
        }
    }

    if (showNavigation) {
        NavigationSheet(
            bookmarks = state.bookmarks,
            outline = outline,
            onLoadOutline = viewModel::loadOutline,
            onGoToPage = { page ->
                showNavigation = false
                fragment?.goToPage(page)
            },
            onRemoveBookmark = { viewModel.toggleBookmark(it) },
            onDismiss = { showNavigation = false },
        )
    }

    if (showNoText) {
        NoTextDialog(
            onRecognize = {
                showNoText = false
                onOpenTool(Tool.OCR)
            },
            onDismiss = { showNoText = false },
        )
    }

    if (showTools) {
        ToolsSheet(
            onToolSelected = { tool ->
                showTools = false
                onOpenTool(tool)
            },
            onDismiss = { showTools = false },
        )
    }

    if (showGoToPage && state.pageCount > 0) {
        GoToPageDialog(
            pageCount = state.pageCount,
            currentPage = state.currentPage + 1,
            onDismiss = { showGoToPage = false },
            onGo = { page ->
                showGoToPage = false
                fragment?.goToPage(page - 1)
            },
        )
    }
}

@Composable
private fun ViewerErrorPane(error: ViewerError, onRemove: () -> Unit, onBack: () -> Unit) {
    val message = when (error) {
        ViewerError.PERMISSION_LOST -> R.string.viewer_error_permission
        ViewerError.NOT_FOUND -> R.string.viewer_error_not_found
        ViewerError.UNREADABLE -> R.string.viewer_error_generic
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            Icons.Outlined.ErrorOutline,
            contentDescription = null,
            modifier = Modifier.size(56.dp),
            tint = MaterialTheme.colorScheme.error,
        )
        Spacer(Modifier.height(16.dp))
        Text(
            stringResource(R.string.viewer_error_title),
            style = MaterialTheme.typography.titleLarge,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            stringResource(message),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(24.dp))
        Button(onClick = onBack) { Text(stringResource(R.string.action_back)) }
        Spacer(Modifier.height(8.dp))
        OutlinedButton(onClick = onRemove) { Text(stringResource(R.string.viewer_error_remove)) }
    }
}

@Composable
private fun GoToPageDialog(
    pageCount: Int,
    currentPage: Int,
    onDismiss: () -> Unit,
    onGo: (Int) -> Unit,
) {
    // Starts with the current page selected, so typing replaces it.
    var field by rememberSaveable(stateSaver = TextFieldValue.Saver) {
        val initial = currentPage.toString()
        mutableStateOf(TextFieldValue(initial, selection = TextRange(0, initial.length)))
    }
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) { focusRequester.requestFocus() }
    val page = field.text.toIntOrNull()?.takeIf { it in 1..pageCount }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.viewer_go_to_page)) },
        text = {
            OutlinedTextField(
                value = field,
                onValueChange = { value ->
                    val digits = value.text.filter(Char::isDigit).take(6)
                    field = if (digits == value.text) value else TextFieldValue(digits, TextRange(digits.length))
                },
                modifier = Modifier.focusRequester(focusRequester),
                label = { Text(stringResource(R.string.viewer_go_to_page_label, pageCount)) },
                singleLine = true,
                isError = field.text.isNotEmpty() && page == null,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { page?.let(onGo) }),
            )
        },
        confirmButton = {
            TextButton(onClick = { page?.let(onGo) }, enabled = page != null) {
                Text(stringResource(R.string.viewer_go))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}
