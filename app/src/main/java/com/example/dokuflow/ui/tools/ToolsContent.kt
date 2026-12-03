package com.example.dokuflow.ui.tools

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.CallSplit
import androidx.compose.material.icons.outlined.DocumentScanner
import androidx.compose.material.icons.outlined.Draw
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.automirrored.outlined.MergeType
import androidx.compose.material.icons.outlined.BrandingWatermark
import androidx.compose.material.icons.outlined.Collections
import androidx.compose.material.icons.outlined.Compress
import androidx.compose.material.icons.outlined.FormatListNumbered
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.TextFields
import androidx.compose.material.icons.outlined.ViewModule
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.dokuflow.R

enum class Tool(val titleRes: Int, val descriptionRes: Int, val icon: ImageVector) {
    SCAN(R.string.tool_scan_title, R.string.tool_scan_desc, Icons.Outlined.DocumentScanner),
    OCR(R.string.tool_ocr_title, R.string.tool_ocr_desc, Icons.Outlined.TextFields),
    ANNOTATE(R.string.tool_annotate_title, R.string.tool_annotate_desc, Icons.Outlined.Draw),
    ORGANIZE(R.string.tool_organize_title, R.string.tool_organize_desc, Icons.Outlined.ViewModule),
    MERGE(R.string.tool_merge_title, R.string.tool_merge_desc, Icons.AutoMirrored.Outlined.MergeType),
    SPLIT(R.string.tool_split_title, R.string.tool_split_desc, Icons.AutoMirrored.Outlined.CallSplit),
    IMAGES_TO_PDF(R.string.tool_images_title, R.string.tool_images_desc, Icons.Outlined.Image),
    COMPRESS(R.string.tool_compress_title, R.string.tool_compress_desc, Icons.Outlined.Compress),
    PAGE_NUMBERS(R.string.tool_page_numbers_title, R.string.tool_page_numbers_desc, Icons.Outlined.FormatListNumbered),
    WATERMARK(R.string.tool_watermark_title, R.string.tool_watermark_desc, Icons.Outlined.BrandingWatermark),
    PROTECT(R.string.tool_protect_title, R.string.tool_protect_desc, Icons.Outlined.Lock),
    UNLOCK(R.string.tool_unlock_title, R.string.tool_unlock_desc, Icons.Outlined.LockOpen),
    PDF_TO_IMAGES(R.string.tool_to_images_title, R.string.tool_to_images_desc, Icons.Outlined.Collections),
    ;

    /** Tools that start from one existing PDF, which the user picks first. */
    val needsSourcePdf: Boolean get() = this != SCAN && this != MERGE && this != IMAGES_TO_PDF
}

@Composable
fun ToolsContent(onToolSelected: (Tool) -> Unit, contentPadding: PaddingValues) {
    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = 160.dp),
        contentPadding = PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = contentPadding.calculateTopPadding() + 8.dp,
            bottom = contentPadding.calculateBottomPadding() + 16.dp,
        ),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        items(Tool.entries, key = { it.name }) { tool ->
            ToolCard(tool, onClick = { onToolSelected(tool) })
        }
    }
}

@Composable
private fun ToolCard(tool: Tool, onClick: () -> Unit) {
    ElevatedCard(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .padding(16.dp)
                .heightIn(min = 132.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = androidx.compose.ui.Alignment.Center,
            ) {
                Icon(tool.icon, contentDescription = null, tint = MaterialTheme.colorScheme.onPrimaryContainer)
            }
            Spacer(Modifier.height(12.dp))
            Text(stringResource(tool.titleRes), style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(4.dp))
            Text(
                stringResource(tool.descriptionRes),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
