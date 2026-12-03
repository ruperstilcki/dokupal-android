package com.example.dokuflow.ui.tools.pdf

import android.app.Application
import android.net.Uri
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FormatListNumbered
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.dokuflow.R
import com.example.dokuflow.data.SavedFile
import com.example.dokuflow.pdf.PageNumberOptions
import com.example.dokuflow.pdf.PdfToolbox
import com.example.dokuflow.pdf.StampPosition
import com.example.dokuflow.ui.tools.common.OptionLabel
import com.example.dokuflow.ui.tools.common.RadioChoice
import com.example.dokuflow.ui.tools.common.SegmentedChoice
import com.example.dokuflow.ui.tools.common.SourceToolScaffold
import com.example.dokuflow.ui.tools.common.SourceToolViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class NumberStyle { NUMBER, PAGE_NUMBER, NUMBER_OF_TOTAL, PAGE_NUMBER_OF_TOTAL }

/** Text sizes offered for stamps, in points. */
enum class StampSize(val points: Float, val labelRes: Int) {
    SMALL(9f, R.string.option_small),
    MEDIUM(11f, R.string.option_medium),
    LARGE(14f, R.string.option_large),
}

data class PageNumbersState(
    val position: StampPosition = StampPosition.BOTTOM_CENTER,
    val style: NumberStyle = NumberStyle.NUMBER,
    val firstNumberText: String = "1",
    val skipFirstPage: Boolean = false,
    val size: StampSize = StampSize.MEDIUM,
) {
    val firstNumber: Int? get() = firstNumberText.toIntOrNull()?.takeIf { it in 0..99_999 }
}

class PageNumbersViewModel(
    context: Application,
    uri: Uri,
    documentName: String,
    private val toolbox: PdfToolbox,
) : SourceToolViewModel(context, uri, documentName) {

    private val _state = MutableStateFlow(PageNumbersState())
    val state: StateFlow<PageNumbersState> = _state.asStateFlow()

    fun update(transform: (PageNumbersState) -> PageNumbersState) = _state.update(transform)

    fun run() {
        val s = _state.value
        val first = s.firstNumber ?: return
        val options = PageNumberOptions(
            position = s.position,
            firstNumber = first,
            skipFirstPage = s.skipFirstPage,
            fontSize = s.size.points,
            label = { number, last -> context.numberLabel(s.style, number, last) },
        )
        runTool { listOf(toolbox.addPageNumbers(uri, options, context.getString(R.string.numbered_output_name, baseName))) }
    }
}

private fun android.content.Context.numberLabel(style: NumberStyle, number: Int, last: Int): String = when (style) {
    NumberStyle.NUMBER -> number.toString()
    NumberStyle.PAGE_NUMBER -> getString(R.string.numbers_format_page, number)
    NumberStyle.NUMBER_OF_TOTAL -> getString(R.string.numbers_format_of, number, last)
    NumberStyle.PAGE_NUMBER_OF_TOTAL -> getString(R.string.numbers_format_page_of, number, last)
}

@Composable
fun PageNumbersScreen(
    viewModel: PageNumbersViewModel,
    documentName: String,
    onBack: () -> Unit,
    onOpenResult: (SavedFile) -> Unit,
) {
    val source by viewModel.source.collectAsStateWithLifecycle()
    val state by viewModel.state.collectAsStateWithLifecycle()
    val status by viewModel.status.collectAsStateWithLifecycle()
    val total = source.pageCount ?: 12
    val first = state.firstNumber ?: 1

    SourceToolScaffold(
        title = stringResource(R.string.tool_page_numbers_title),
        documentName = documentName,
        source = source,
        status = status,
        buttonText = stringResource(R.string.numbers_button),
        buttonIcon = Icons.Outlined.FormatListNumbered,
        buttonEnabled = source.pageCount != null && state.firstNumber != null,
        onRun = viewModel::run,
        onBack = onBack,
        onDismissStatus = viewModel::dismissStatus,
        onOpenResult = onOpenResult,
    ) {
        OptionLabel(stringResource(R.string.numbers_position))
        PositionPicker(state.position) { p -> viewModel.update { it.copy(position = p) } }

        OptionLabel(stringResource(R.string.numbers_format))
        val context = androidx.compose.ui.platform.LocalContext.current
        RadioChoice(
            options = NumberStyle.entries,
            selected = state.style,
            title = { style -> context.numberLabel(style, first, first + total - 1) },
            onSelect = { style -> viewModel.update { it.copy(style = style) } },
        )

        OptionLabel(stringResource(R.string.numbers_size))
        SegmentedChoice(StampSize.entries, state.size, { stringResource(it.labelRes) }) { size ->
            viewModel.update { it.copy(size = size) }
        }

        OutlinedTextField(
            value = state.firstNumberText,
            onValueChange = { text -> viewModel.update { it.copy(firstNumberText = text.filter(Char::isDigit).take(5)) } },
            label = { Text(stringResource(R.string.numbers_first)) },
            singleLine = true,
            isError = state.firstNumber == null,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 12.dp),
        )
        ListItem(
            modifier = Modifier.selectable(
                selected = state.skipFirstPage,
                onClick = { viewModel.update { it.copy(skipFirstPage = !it.skipFirstPage) } },
                role = Role.Switch,
            ),
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            headlineContent = { Text(stringResource(R.string.numbers_skip_first)) },
            supportingContent = { Text(stringResource(R.string.numbers_skip_first_desc)) },
            trailingContent = { Switch(checked = state.skipFirstPage, onCheckedChange = null) },
        )
    }
}

/** A miniature page with the six places a number can go. */
@Composable
private fun PositionPicker(selected: StampPosition, onSelect: (StampPosition) -> Unit) {
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Column(
            modifier = Modifier
                .width(150.dp)
                .height(200.dp)
                .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(6.dp))
                .padding(4.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            for (top in listOf(true, false)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    for (position in StampPosition.entries.filter { it.top == top }) {
                        val label = stringResource(position.labelRes)
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .selectable(selected = position == selected, onClick = { onSelect(position) }, role = Role.RadioButton)
                                .semantics { contentDescription = label },
                            contentAlignment = Alignment.Center,
                        ) {
                            RadioButton(selected = position == selected, onClick = null)
                        }
                    }
                }
            }
        }
    }
}

private val StampPosition.labelRes: Int
    get() = when (this) {
        StampPosition.TOP_LEFT -> R.string.position_top_left
        StampPosition.TOP_CENTER -> R.string.position_top_center
        StampPosition.TOP_RIGHT -> R.string.position_top_right
        StampPosition.BOTTOM_LEFT -> R.string.position_bottom_left
        StampPosition.BOTTOM_CENTER -> R.string.position_bottom_center
        StampPosition.BOTTOM_RIGHT -> R.string.position_bottom_right
    }
