package com.example.dokuflow.ui.tools.images

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.BrokenImage
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.dokuflow.R
import com.example.dokuflow.data.SavedFile
import com.example.dokuflow.pdf.PageSizeOption
import com.example.dokuflow.ui.tools.common.ToolStatusHost
import com.example.dokuflow.ui.tools.common.rememberWriteAccess
import com.example.dokuflow.ui.tools.merge.EmptyHint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyGridState
import java.io.IOException
import kotlin.math.max

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ImagesToPdfScreen(viewModel: ImagesToPdfViewModel, onBack: () -> Unit, onOpenResult: (SavedFile) -> Unit) {
    val items by viewModel.items.collectAsStateWithLifecycle()
    val pageSize by viewModel.pageSize.collectAsStateWithLifecycle()
    val status by viewModel.status.collectAsStateWithLifecycle()
    val writeAccess = rememberWriteAccess()

    val pickImages = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris ->
        if (uris.isNotEmpty()) viewModel.add(uris)
    }
    val addImages = {
        pickImages.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
    }

    val gridState = rememberLazyGridState()
    val reorderState = rememberReorderableLazyGridState(gridState) { from, to ->
        viewModel.move(from.key, to.key)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.tool_images_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.action_back))
                    }
                },
                actions = {
                    IconButton(onClick = addImages) {
                        Icon(Icons.Filled.AddPhotoAlternate, contentDescription = stringResource(R.string.images_add))
                    }
                },
            )
        },
        bottomBar = {
            Surface(tonalElevation = 3.dp) {
                Column(
                    modifier = Modifier
                        .navigationBarsPadding()
                        .padding(16.dp),
                ) {
                    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                        PageSizeOption.entries.forEachIndexed { index, option ->
                            SegmentedButton(
                                selected = pageSize == option,
                                onClick = { viewModel.setPageSize(option) },
                                shape = SegmentedButtonDefaults.itemShape(index, PageSizeOption.entries.size),
                            ) {
                                Text(stringResource(option.labelRes))
                            }
                        }
                    }
                    Spacer(Modifier.size(12.dp))
                    Button(
                        onClick = { writeAccess { viewModel.create() } },
                        enabled = items.isNotEmpty(),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Filled.PictureAsPdf, contentDescription = null)
                        Spacer(Modifier.size(8.dp))
                        Text(stringResource(R.string.images_button, items.size))
                    }
                }
            }
        },
    ) { padding ->
        if (items.isEmpty()) {
            EmptyHint(
                text = stringResource(R.string.images_empty),
                buttonText = stringResource(R.string.images_add),
                onClick = addImages,
                modifier = Modifier.padding(padding),
            )
        } else {
            LazyVerticalGrid(
                state = gridState,
                columns = GridCells.Adaptive(minSize = 110.dp),
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = 12.dp,
                    end = 12.dp,
                    top = padding.calculateTopPadding() + 8.dp,
                    bottom = padding.calculateBottomPadding() + 8.dp,
                ),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item(key = "hint", span = { GridItemSpan(maxLineSpan) }) {
                    Text(
                        stringResource(R.string.images_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
                    )
                }
                itemsIndexed(items, key = { _, item -> item.id }) { index, item ->
                    ReorderableItem(reorderState, key = item.id) { isDragging ->
                        ImageTile(
                            item = item,
                            number = index + 1,
                            isDragging = isDragging,
                            onRemove = { viewModel.remove(item) },
                            modifier = Modifier.longPressDraggableHandle(),
                        )
                    }
                }
            }
        }
    }

    ToolStatusHost(status = status, onDismiss = viewModel::dismissStatus, onOpen = onOpenResult)
}

@Composable
private fun ImageTile(
    item: ImageItem,
    number: Int,
    isDragging: Boolean,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val thumbnail by produceState<ThumbnailState>(ThumbnailState.Loading, item.uri) {
        value = loadThumbnail(context, item.uri)?.let { ThumbnailState.Loaded(it) } ?: ThumbnailState.Failed
    }
    Card(
        modifier = modifier,
        elevation = CardDefaults.cardElevation(defaultElevation = if (isDragging) 8.dp else 1.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(0.75f)
                .background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            when (val state = thumbnail) {
                is ThumbnailState.Loaded -> Image(
                    bitmap = state.bitmap.asImageBitmap(),
                    contentDescription = stringResource(R.string.images_item, number),
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize(),
                )
                ThumbnailState.Failed -> Icon(
                    Icons.Filled.BrokenImage,
                    contentDescription = stringResource(R.string.images_item, number),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                ThumbnailState.Loading -> Unit
            }
            Row(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .fillMaxWidth()
                    .padding(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary)
                        .padding(horizontal = 8.dp, vertical = 2.dp),
                ) {
                    Text(
                        number.toString(),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onPrimary,
                    )
                }
                Spacer(Modifier.weight(1f))
                FilledTonalIconButton(
                    onClick = onRemove,
                    modifier = Modifier.size(32.dp),
                    colors = IconButtonDefaults.filledTonalIconButtonColors(
                        containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
                    ),
                ) {
                    Icon(
                        Icons.Filled.Close,
                        contentDescription = stringResource(R.string.images_remove, number),
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}

private sealed interface ThumbnailState {
    data object Loading : ThumbnailState
    data class Loaded(val bitmap: Bitmap) : ThumbnailState
    data object Failed : ThumbnailState
}

private suspend fun loadThumbnail(context: Context, uri: Uri): Bitmap? = withContext(Dispatchers.IO) {
    try {
        val source = ImageDecoder.createSource(context.contentResolver, uri)
        ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            val longSide = max(info.size.width, info.size.height)
            if (longSide > THUMBNAIL_SIDE) {
                val scale = THUMBNAIL_SIDE.toFloat() / longSide
                decoder.setTargetSize(
                    (info.size.width * scale).toInt().coerceAtLeast(1),
                    (info.size.height * scale).toInt().coerceAtLeast(1),
                )
            }
        }
    } catch (_: IOException) {
        null
    } catch (_: SecurityException) {
        null
    }
}

private const val THUMBNAIL_SIDE = 360

private val PageSizeOption.labelRes: Int
    get() = when (this) {
        PageSizeOption.A4 -> R.string.images_size_a4
        PageSizeOption.FIT_IMAGE -> R.string.images_size_fit
    }
