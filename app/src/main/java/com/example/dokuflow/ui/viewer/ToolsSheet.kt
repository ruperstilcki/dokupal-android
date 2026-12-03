package com.example.dokuflow.ui.viewer

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.dokuflow.R
import com.example.dokuflow.ui.tools.Tool

/** The tools that work on the open document; annotating has its own button, so it is left out. */
private val viewerTools = Tool.entries.filter { it.needsSourcePdf && it != Tool.ANNOTATE }

/** Bottom sheet listing the PDF tools that can be applied to the document being read. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ToolsSheet(onToolSelected: (Tool) -> Unit, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Text(
            stringResource(R.string.viewer_tools),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(start = 24.dp, end = 24.dp, bottom = 8.dp),
        )
        LazyColumn(Modifier.fillMaxWidth()) {
            items(viewerTools, key = { it.name }) { tool ->
                ListItem(
                    modifier = Modifier.clickable { onToolSelected(tool) },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    leadingContent = { Icon(tool.icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
                    headlineContent = { Text(stringResource(tool.titleRes)) },
                    supportingContent = { Text(stringResource(tool.descriptionRes)) },
                )
            }
        }
    }
}
