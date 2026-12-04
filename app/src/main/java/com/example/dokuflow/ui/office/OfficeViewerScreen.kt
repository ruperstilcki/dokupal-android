package com.example.dokuflow.ui.office

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.print.PrintAttributes
import android.print.PrintManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.outlined.Slideshow
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.dokuflow.R
import com.example.dokuflow.office.DocumentFamily
import com.example.dokuflow.office.OfficeException
import com.example.dokuflow.office.OfficeFormat
import com.example.dokuflow.office.OfficeHtml
import com.example.dokuflow.office.RenderedDocument
import com.example.dokuflow.util.openWithOtherApp
import com.example.dokuflow.util.shareDocument
import java.io.ByteArrayInputStream

/**
 * Read-only preview of Office / OpenDocument / text files. Documents are converted to HTML and
 * shown in a WebView without JavaScript; the page and its pictures are served from the open
 * document through [OfficeHtml.RESOURCE_HOST], and nothing else can be loaded.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OfficeViewerScreen(
    uri: String,
    name: String,
    viewModel: OfficeViewModel,
    onBack: () -> Unit,
    onEditCells: () -> Unit,
    onEditText: () -> Unit,
) {
    val context = LocalContext.current
    val state by viewModel.state.collectAsStateWithLifecycle()
    val page by viewModel.page.collectAsStateWithLifecycle()
    val documentUri = remember(uri) { uri.toUri() }
    val mimeType = remember(documentUri) {
        runCatching { context.contentResolver.getType(documentUri) }.getOrNull() ?: viewModel.format.mimeTypes.first()
    }
    var webView by remember { mutableStateOf<WebView?>(null) }
    var searching by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var matches by remember { mutableStateOf(0 to 0) }
    var menuOpen by remember { mutableStateOf(false) }
    val ready = state as? OfficeState.Ready
    var presenting by rememberSaveable { mutableStateOf(false) }
    var slide by rememberSaveable { mutableIntStateOf(0) }
    val deck = ready?.document?.deck?.takeIf { it.slides.isNotEmpty() }

    val closeSearch: () -> Unit = {
        searching = false
        query = ""
        matches = 0 to 0
        webView?.clearMatches()
    }
    BackHandler(enabled = searching) { closeSearch() }

    Box(Modifier.fillMaxSize()) {
        Scaffold(
            topBar = {
                if (searching) {
                    SearchBar(
                        query = query,
                        matches = matches,
                        onQueryChange = {
                            query = it
                            if (it.isBlank()) {
                                webView?.clearMatches()
                                matches = 0 to 0
                            } else {
                                webView?.findAllAsync(it)
                            }
                        },
                        onNext = { webView?.findNext(true) },
                        onPrevious = { webView?.findNext(false) },
                        onClose = closeSearch,
                    )
                } else {
                    TopAppBar(
                        title = {
                            Column {
                                Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                                Text(
                                    stringResource(formatLabel(viewModel.format)),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        },
                        navigationIcon = {
                            IconButton(onClick = onBack) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.action_back))
                            }
                        },
                        actions = {
                            if (ready != null && viewModel.format == OfficeFormat.XLSX) {
                                IconButton(onClick = onEditCells) {
                                    Icon(Icons.Outlined.Edit, contentDescription = stringResource(R.string.sheet_edit_action))
                                }
                            }
                            if (ready != null && viewModel.format == OfficeFormat.DOCX) {
                                IconButton(onClick = onEditText) {
                                    Icon(Icons.Outlined.Edit, contentDescription = stringResource(R.string.doc_edit_action))
                                }
                            }
                            if (deck != null) {
                                IconButton(onClick = {
                                    slide = slide.coerceIn(0, deck.slides.lastIndex)
                                    presenting = true
                                }) {
                                    Icon(Icons.Outlined.Slideshow, contentDescription = stringResource(R.string.office_present))
                                }
                            }
                            if (ready != null) {
                                IconButton(onClick = { searching = true }) {
                                    Icon(Icons.Filled.Search, contentDescription = stringResource(R.string.viewer_search))
                                }
                            }
                            IconButton(onClick = { context.shareDocument(documentUri, name, mimeType) }) {
                                Icon(Icons.Filled.Share, contentDescription = stringResource(R.string.viewer_share))
                            }
                            Box {
                                IconButton(onClick = { menuOpen = true }) {
                                    Icon(Icons.Filled.MoreVert, contentDescription = stringResource(R.string.action_more))
                                }
                                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                    if (ready != null) {
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.office_save_as_pdf)) },
                                            leadingIcon = { Icon(Icons.Outlined.PictureAsPdf, contentDescription = null) },
                                            onClick = {
                                                menuOpen = false
                                                webView?.let { print(context, it, name, ready.document.family) }
                                            },
                                        )
                                    }
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.viewer_open_with)) },
                                        leadingIcon = { Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null) },
                                        onClick = {
                                            menuOpen = false
                                            context.openWithOtherApp(documentUri, mimeType)
                                        },
                                    )
                                }
                            }
                        },
                    )
                }
            },
        ) { padding ->
            Box(
                Modifier
                    .fillMaxSize()
                    .padding(padding),
            ) {
                when (val s = state) {
                    OfficeState.Loading -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                    is OfficeState.Failed -> ErrorContent(s.reason, onOpenWith = { context.openWithOtherApp(documentUri, mimeType) }, onBack = onBack)
                    is OfficeState.Ready -> Column(Modifier.fillMaxSize()) {
                        val pages = s.document.pages
                        if (pages.size > 1) {
                            PrimaryScrollableTabRow(selectedTabIndex = page, edgePadding = 8.dp) {
                                pages.forEachIndexed { index, p ->
                                    Tab(
                                        selected = index == page,
                                        onClick = {
                                            closeSearch()
                                            viewModel.selectPage(index)
                                        },
                                        text = { Text(p.title.orEmpty(), maxLines = 1) },
                                    )
                                }
                            }
                        }
                        DocumentWebView(
                            document = s.document,
                            page = page,
                            onWebView = { webView = it },
                            onFindResult = { active, total -> matches = active to total },
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f),
                        )
                    }
                }
            }
        }
        if (presenting && ready != null && deck != null) {
            PresentationMode(
                document = ready.document,
                deck = deck,
                index = slide.coerceIn(0, deck.slides.lastIndex),
                onIndexChange = { slide = it },
                onClose = { presenting = false },
            )
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun DocumentWebView(
    document: RenderedDocument,
    page: Int,
    onWebView: (WebView?) -> Unit,
    onFindResult: (Int, Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val surround = MaterialTheme.colorScheme.surfaceContainerHighest
    val caption = MaterialTheme.colorScheme.onSurfaceVariant
    val currentDocument by rememberUpdatedState(document)
    val surroundCss = cssColor(surround)
    val captionCss = cssColor(caption)
    val currentSurround by rememberUpdatedState(surroundCss)
    val currentCaption by rememberUpdatedState(captionCss)
    val currentFind by rememberUpdatedState(onFindResult)

    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            WebView(ctx).apply {
                settings.apply {
                    javaScriptEnabled = false
                    allowFileAccess = false
                    allowContentAccess = false
                    setSupportZoom(true)
                    builtInZoomControls = true
                    displayZoomControls = false
                    useWideViewPort = true
                    loadWithOverviewMode = true
                    textZoom = 100
                    setGeolocationEnabled(false)
                    safeBrowsingEnabled = false
                }
                setBackgroundColor(surround.toArgb())
                webViewClient = DocumentClient(
                    page = { index ->
                        currentDocument.pages.getOrNull(index)?.let { OfficeHtml.themed(it.html, currentSurround, currentCaption) }
                    },
                    resource = { path -> currentDocument.openResource(path) },
                    onExternalLink = { link -> openExternal(context, link) },
                )
                setFindListener { active, total, _ -> currentFind(if (total == 0) 0 else active + 1, total) }
                onWebView(this)
            }
        },
        update = { view ->
            val key = "${System.identityHashCode(document)}/$page/$surroundCss"
            if (view.tag != key) {
                view.tag = key
                view.setBackgroundColor(surround.toArgb())
                view.loadUrl("${OfficeHtml.BASE_URL}~page/$page")
            }
        },
        onRelease = { view ->
            onWebView(null)
            view.stopLoading()
            view.destroy()
        },
    )
    DisposableEffect(Unit) { onDispose { onWebView(null) } }
}

private fun cssColor(color: Color): String {
    val argb = color.toArgb()
    return "#%06X".format(argb and 0xFFFFFF)
}

/** Serves the converted page and its pictures; blocks every other request. */
internal class DocumentClient(
    private val page: (Int) -> String?,
    private val resource: (String) -> java.io.InputStream?,
    private val onExternalLink: (Uri) -> Unit,
) : WebViewClient() {

    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
        val url = request.url
        if (url.host == OfficeHtml.RESOURCE_HOST) {
            val path = url.path.orEmpty().removePrefix("/")
            if (path.startsWith(PAGE_PREFIX)) {
                val html = path.removePrefix(PAGE_PREFIX).toIntOrNull()?.let(page)
                if (html != null) return WebResourceResponse("text/html", "utf-8", ByteArrayInputStream(html.toByteArray()))
            } else {
                resource(path)?.let { return WebResourceResponse(OfficeHtml.mimeType(path), null, it) }
            }
        }
        return WebResourceResponse("text/plain", "utf-8", 404, "Not Found", emptyMap(), ByteArrayInputStream(ByteArray(0)))
    }

    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
        val url = request.url
        if (url.host == OfficeHtml.RESOURCE_HOST) {
            // Same page with a different #fragment (footnotes, table of contents) is fine.
            return url.path != view.url?.toUri()?.path
        }
        if (request.hasGesture() && url.scheme?.lowercase() in setOf("http", "https", "mailto", "tel")) onExternalLink(url)
        return true
    }

    private companion object {
        const val PAGE_PREFIX = "~page/"
    }
}

private fun openExternal(context: Context, uri: Uri) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE))
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(context, R.string.viewer_no_app_found, Toast.LENGTH_SHORT).show()
    }
}

private fun print(context: Context, webView: WebView, name: String, family: DocumentFamily) {
    val manager = context.getSystemService(PrintManager::class.java) ?: return
    val job = name.substringBeforeLast('.').ifBlank { name }
    val media = if (family == DocumentFamily.TEXT) PrintAttributes.MediaSize.ISO_A4 else PrintAttributes.MediaSize.ISO_A4.asLandscape()
    try {
        manager.print(job, webView.createPrintDocumentAdapter(job), PrintAttributes.Builder().setMediaSize(media).build())
    } catch (_: RuntimeException) {
        Toast.makeText(context, R.string.viewer_no_app_found, Toast.LENGTH_SHORT).show()
    }
}

private fun formatLabel(format: OfficeFormat): Int = when (format) {
    OfficeFormat.DOCX -> R.string.office_format_docx
    OfficeFormat.ODT -> R.string.office_format_odt
    OfficeFormat.XLSX -> R.string.office_format_xlsx
    OfficeFormat.ODS -> R.string.office_format_ods
    OfficeFormat.CSV -> R.string.office_format_csv
    OfficeFormat.PPTX -> R.string.office_format_pptx
    OfficeFormat.ODP -> R.string.office_format_odp
    OfficeFormat.DOC -> R.string.office_format_doc
    OfficeFormat.XLS -> R.string.office_format_xls
    OfficeFormat.PPT -> R.string.office_format_ppt
    OfficeFormat.TXT -> R.string.office_format_txt
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SearchBar(
    query: String,
    matches: Pair<Int, Int>,
    onQueryChange: (String) -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    onClose: () -> Unit,
) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    TopAppBar(
        navigationIcon = {
            IconButton(onClick = onClose) {
                Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.office_close_search))
            }
        },
        title = {
            TextField(
                value = query,
                onValueChange = onQueryChange,
                placeholder = { Text(stringResource(R.string.office_search_hint)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { onNext() }),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = Color.Transparent,
                    unfocusedContainerColor = Color.Transparent,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(focus),
            )
        },
        actions = {
            if (query.isNotBlank()) {
                Text(
                    if (matches.second == 0) stringResource(R.string.office_search_none)
                    else stringResource(R.string.office_search_count, matches.first, matches.second),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            IconButton(onClick = onPrevious, enabled = matches.second > 0) {
                Icon(Icons.Filled.KeyboardArrowUp, contentDescription = stringResource(R.string.office_previous_match))
            }
            IconButton(onClick = onNext, enabled = matches.second > 0) {
                Icon(Icons.Filled.KeyboardArrowDown, contentDescription = stringResource(R.string.office_next_match))
            }
        },
    )
}

@Composable
internal fun ErrorContent(reason: OfficeException.Reason, onOpenWith: () -> Unit, onBack: () -> Unit) {
    val message = when (reason) {
        OfficeException.Reason.UNREADABLE -> R.string.viewer_error_permission
        OfficeException.Reason.NOT_FOUND -> R.string.viewer_error_not_found
        OfficeException.Reason.TOO_LARGE -> R.string.office_error_too_large
        OfficeException.Reason.PROTECTED -> R.string.office_error_protected
        OfficeException.Reason.UNSUPPORTED_VERSION -> R.string.office_error_old_version
        OfficeException.Reason.DAMAGED -> R.string.office_error_damaged
    }
    Column(
        Modifier
            .fillMaxSize()
            .padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(Icons.Outlined.ErrorOutline, contentDescription = null, modifier = Modifier.size(48.dp), tint = MaterialTheme.colorScheme.error)
        Spacer(Modifier.height(16.dp))
        Text(stringResource(R.string.office_error_title), style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Text(
            stringResource(message),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(24.dp))
        Button(onClick = onOpenWith) { Text(stringResource(R.string.viewer_open_with)) }
        TextButton(onClick = onBack) { Text(stringResource(R.string.action_back)) }
    }
}
