package com.example.dokuflow.ui.tools.common

import android.app.Application
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material3.Button
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewModelScope
import com.example.dokuflow.R
import com.example.dokuflow.data.OutputStore
import com.example.dokuflow.data.SavedFile
import com.example.dokuflow.pdf.ToolError
import com.example.dokuflow.ui.theme.PdfRed
import com.example.dokuflow.ui.tools.organize.SourceState
import com.example.dokuflow.ui.tools.organize.openThumbnails
import com.example.dokuflow.util.queryUriInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What a tool knows about the PDF it works on. */
data class SourceInfo(val pageCount: Int? = null, val sizeBytes: Long? = null, val error: ToolError? = null) {
    val loading: Boolean get() = pageCount == null && error == null
}

/** Base for tools that turn one PDF into new files: loads the page count and file size up front. */
abstract class SourceToolViewModel(
    protected val context: Application,
    protected val uri: Uri,
    documentName: String,
) : ToolViewModel() {

    protected val baseName = OutputStore.baseName(documentName)

    private val _source = MutableStateFlow(SourceInfo())
    val source: StateFlow<SourceInfo> = _source.asStateFlow()

    init {
        viewModelScope.launch {
            val size = withContext(Dispatchers.IO) {
                runCatching { context.contentResolver.queryUriInfo(uri).sizeBytes }.getOrNull()
            }
            _source.update { it.copy(sizeBytes = size) }
            when (val opened = openThumbnails(context, uri)) {
                is SourceState.Ready -> {
                    val count = opened.thumbnails.pageCount
                    opened.thumbnails.close()
                    _source.update { it.copy(pageCount = count) }
                }
                is SourceState.Failed -> _source.update { it.copy(error = opened.error) }
                SourceState.Loading -> Unit
            }
        }
    }
}

/**
 * Screen frame shared by single-PDF tools: the document card, the tool's options and an action
 * button pinned to the bottom (above the keyboard). [sourceNote] replaces the page count line.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SourceToolScaffold(
    title: String,
    documentName: String,
    source: SourceInfo,
    status: ToolStatus,
    buttonText: String,
    buttonIcon: ImageVector,
    buttonEnabled: Boolean,
    onRun: () -> Unit,
    onBack: () -> Unit,
    onDismissStatus: () -> Unit,
    onOpenResult: (SavedFile) -> Unit,
    sourceNote: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val writeAccess = rememberWriteAccess()
    val context = LocalContext.current
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.action_back))
                    }
                },
            )
        },
        bottomBar = {
            Surface(tonalElevation = 3.dp) {
                Button(
                    onClick = { writeAccess(onRun) },
                    enabled = buttonEnabled,
                    modifier = Modifier
                        .fillMaxWidth()
                        .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))
                        .padding(16.dp),
                ) {
                    Icon(buttonIcon, contentDescription = null)
                    Spacer(Modifier.size(8.dp))
                    Text(buttonText)
                }
            }
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ElevatedCard(Modifier.fillMaxWidth()) {
                ListItem(
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    leadingContent = { Icon(Icons.Filled.PictureAsPdf, contentDescription = null, tint = PdfRed) },
                    headlineContent = { Text(documentName, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    supportingContent = {
                        val count = source.pageCount
                        when {
                            sourceNote != null -> Text(sourceNote)
                            source.error != null -> Text(stringResource(source.error.messageRes()), color = MaterialTheme.colorScheme.error)
                            count != null -> {
                                val pages = pluralStringResource(R.plurals.page_count, count, count)
                                val size = source.sizeBytes?.let { android.text.format.Formatter.formatShortFileSize(context, it) }
                                Text(listOfNotNull(pages, size).joinToString(" · "))
                            }
                            else -> Text(stringResource(R.string.tool_working))
                        }
                    },
                )
            }
            Spacer(Modifier.size(4.dp))
            content()
        }
    }
    ToolStatusHost(status = status, onDismiss = onDismissStatus, onOpen = onOpenResult)
}

/** A small heading above a group of options. */
@Composable
fun OptionLabel(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(top = 12.dp, bottom = 4.dp),
    )
}

/** Segmented buttons for a handful of short choices. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun <T> SegmentedChoice(options: List<T>, selected: T, label: @Composable (T) -> String, onSelect: (T) -> Unit) {
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        options.forEachIndexed { index, option ->
            SegmentedButton(
                selected = option == selected,
                onClick = { onSelect(option) },
                shape = SegmentedButtonDefaults.itemShape(index, options.size),
                label = { Text(label(option), maxLines = 1) },
            )
        }
    }
}

/** A vertical list of radio options with an optional description each. */
@Composable
fun <T> RadioChoice(
    options: List<T>,
    selected: T,
    title: @Composable (T) -> String,
    description: (@Composable (T) -> String)? = null,
    onSelect: (T) -> Unit,
) {
    Column(Modifier.selectableGroup()) {
        options.forEach { option ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                ListItem(
                    modifier = Modifier.selectable(selected = option == selected, onClick = { onSelect(option) }, role = Role.RadioButton),
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    leadingContent = { RadioButton(selected = option == selected, onClick = null) },
                    headlineContent = { Text(title(option)) },
                    supportingContent = description?.let { d -> { Text(d(option)) } },
                )
            }
        }
    }
}
