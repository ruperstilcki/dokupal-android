package com.example.dokuflow.ui.home

import android.Manifest
import android.content.ActivityNotFoundException
import android.net.Uri
import android.os.Build
import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.example.dokuflow.R
import com.example.dokuflow.data.DeviceFile
import com.example.dokuflow.data.DeviceFiles
import com.example.dokuflow.office.DocumentFamily
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.text.Collator

enum class FileFilter(val labelRes: Int, val family: DocumentFamily?) {
    ALL(R.string.files_filter_all, null),
    PDF(R.string.files_filter_pdf, DocumentFamily.PDF),
    TEXT(R.string.files_filter_documents, DocumentFamily.TEXT),
    SPREADSHEET(R.string.files_filter_spreadsheets, DocumentFamily.SPREADSHEET),
    PRESENTATION(R.string.files_filter_presentations, DocumentFamily.PRESENTATION),
}

enum class FileSort(val labelRes: Int) {
    NEWEST(R.string.files_sort_newest),
    NAME(R.string.files_sort_name),
    LARGEST(R.string.files_sort_largest),
}

data class DeviceFilesState(
    val hasAccess: Boolean = false,
    val loading: Boolean = false,
    /** null until the first scan finished. */
    val files: List<DeviceFile>? = null,
    val filter: FileFilter = FileFilter.ALL,
    val sort: FileSort = FileSort.NEWEST,
    val query: String = "",
) {
    val visible: List<DeviceFile>
        get() {
            val all = files ?: return emptyList()
            val needle = query.trim()
            val matching = all.filter { file ->
                (filter.family == null || file.family == filter.family) &&
                    (needle.isEmpty() || file.name.contains(needle, ignoreCase = true))
            }
            return when (sort) {
                FileSort.NEWEST -> matching // Already newest first from the media index.
                FileSort.NAME -> matching.sortedWith(compareBy(nameCollator) { it.name })
                FileSort.LARGEST -> matching.sortedByDescending { it.sizeBytes }
            }
        }

    private companion object {
        val nameCollator: Collator = Collator.getInstance().apply { strength = Collator.PRIMARY }
    }
}

class DeviceFilesViewModel(private val deviceFiles: DeviceFiles) : ViewModel() {

    private val _state = MutableStateFlow(DeviceFilesState())
    val state: StateFlow<DeviceFilesState> = _state.asStateFlow()

    private var scan: Job? = null

    val accessSettingsIntents get() = deviceFiles.accessSettingsIntents()

    /** Re-checks access (it can change in the system settings) and rescans the storage. */
    fun refresh() {
        val access = deviceFiles.hasAccess()
        _state.update { it.copy(hasAccess = access, files = if (access) it.files else null) }
        if (!access || scan?.isActive == true) return
        _state.update { it.copy(loading = true) }
        scan = viewModelScope.launch {
            val files = deviceFiles.list()
            _state.update { it.copy(files = files, loading = false) }
        }
    }

    fun setFilter(filter: FileFilter) = _state.update { it.copy(filter = filter) }
    fun setSort(sort: FileSort) = _state.update { it.copy(sort = sort) }
    fun setQuery(query: String) = _state.update { it.copy(query = query) }
}

/** Home tab listing every document on the device, once "All files access" is granted. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DeviceFilesContent(
    viewModel: DeviceFilesViewModel,
    contentPadding: PaddingValues,
    onOpen: (Uri) -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    // Coming back from the system settings (or the app) re-checks access and picks up new files.
    LifecycleResumeEffect(viewModel) {
        viewModel.refresh()
        onPauseOrDispose { }
    }

    if (!state.hasAccess) {
        AccessRequest(viewModel, Modifier.padding(contentPadding))
        return
    }

    val layoutDirection = LocalLayoutDirection.current
    PullToRefreshBox(
        isRefreshing = state.loading,
        onRefresh = viewModel::refresh,
        modifier = Modifier
            .fillMaxSize()
            .padding(top = contentPadding.calculateTopPadding()),
    ) {
        val visible = state.visible
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = contentPadding.calculateStartPadding(layoutDirection),
                end = contentPadding.calculateEndPadding(layoutDirection),
                bottom = contentPadding.calculateBottomPadding() + 16.dp,
            ),
        ) {
            item(key = "controls") { Controls(state, viewModel) }
            if (state.files != null && visible.isEmpty()) {
                item(key = "empty") {
                    Text(
                        stringResource(if (state.files.isNullOrEmpty()) R.string.files_empty else R.string.files_no_match),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(32.dp),
                    )
                }
            }
            items(visible, key = { it.uri.toString() }) { file ->
                DeviceFileRow(file, onClick = { onOpen(file.uri) })
            }
        }
    }
}

@Composable
private fun Controls(state: DeviceFilesState, viewModel: DeviceFilesViewModel) {
    var sortMenu by remember { mutableStateOf(false) }
    Column(Modifier.padding(horizontal = 16.dp)) {
        OutlinedTextField(
            value = state.query,
            onValueChange = viewModel::setQuery,
            placeholder = { Text(stringResource(R.string.files_search)) },
            leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
            trailingIcon = {
                if (state.query.isNotEmpty()) {
                    IconButton(onClick = { viewModel.setQuery("") }) {
                        Icon(Icons.Outlined.Close, contentDescription = stringResource(R.string.files_clear_search))
                    }
                }
            },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FileFilter.entries.forEach { filter ->
                    FilterChip(
                        selected = state.filter == filter,
                        onClick = { viewModel.setFilter(filter) },
                        label = { Text(stringResource(filter.labelRes)) },
                    )
                }
            }
            Box {
                IconButton(onClick = { sortMenu = true }) {
                    Icon(Icons.AutoMirrored.Filled.Sort, contentDescription = stringResource(R.string.files_sort))
                }
                DropdownMenu(expanded = sortMenu, onDismissRequest = { sortMenu = false }) {
                    FileSort.entries.forEach { sort ->
                        DropdownMenuItem(
                            text = { Text(stringResource(sort.labelRes)) },
                            trailingIcon = { if (state.sort == sort) Icon(Icons.Filled.Check, contentDescription = null) },
                            onClick = {
                                sortMenu = false
                                viewModel.setSort(sort)
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DeviceFileRow(file: DeviceFile, onClick: () -> Unit) {
    val context = LocalContext.current
    val subtitle = listOfNotNull(
        Formatter.formatShortFileSize(context, file.sizeBytes),
        DateUtils.formatDateTime(context, file.modified, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH),
        file.folder,
    ).joinToString(" · ")
    ListItem(
        modifier = Modifier.clickable(onClick = onClick),
        leadingContent = { FileBadge(file.family) },
        headlineContent = { Text(file.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        supportingContent = { Text(subtitle, maxLines = 1, overflow = TextOverflow.Ellipsis) },
    )
}

@Composable
private fun AccessRequest(viewModel: DeviceFilesViewModel, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val requestLegacy = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { viewModel.refresh() }
    val ask: () -> Unit = {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            // The first screen the device has; the general list is the fallback.
            viewModel.accessSettingsIntents.firstOrNull { intent ->
                try {
                    context.startActivity(intent)
                    true
                } catch (_: ActivityNotFoundException) {
                    false
                }
            }
        } else {
            requestLegacy.launch(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
    }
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
                Icons.Outlined.FolderOpen,
                contentDescription = null,
                modifier = Modifier.size(48.dp),
                tint = MaterialTheme.colorScheme.onPrimaryContainer,
            )
        }
        Spacer(Modifier.height(24.dp))
        Text(stringResource(R.string.files_access_title), style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Text(
            stringResource(R.string.files_access_body),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(24.dp))
        Button(onClick = ask) { Text(stringResource(R.string.files_access_button)) }
        Spacer(Modifier.height(96.dp))
    }
}
