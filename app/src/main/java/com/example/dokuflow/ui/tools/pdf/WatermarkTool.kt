package com.example.dokuflow.ui.tools.pdf

import android.app.Application
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.BrandingWatermark
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.dokuflow.R
import com.example.dokuflow.data.SavedFile
import com.example.dokuflow.pdf.PdfToolbox
import com.example.dokuflow.pdf.StampLayout
import com.example.dokuflow.pdf.WatermarkOptions
import com.example.dokuflow.ui.tools.common.OptionLabel
import com.example.dokuflow.ui.tools.common.SegmentedChoice
import com.example.dokuflow.ui.tools.common.SourceToolScaffold
import com.example.dokuflow.ui.tools.common.SourceToolViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class WatermarkColor(val rgb: Int, val labelRes: Int) {
    GRAY(0x808080, R.string.color_gray),
    RED(0xD32F2F, R.string.color_red),
    BLUE(0x1E5BC6, R.string.color_blue),
}

enum class WatermarkSpan(val share: Float, val labelRes: Int) {
    SMALL(0.45f, R.string.option_small),
    MEDIUM(0.7f, R.string.option_medium),
    LARGE(0.9f, R.string.option_large),
}

enum class WatermarkOpacity(val alpha: Float) { FAINT(0.15f), LIGHT(0.3f), STRONG(0.5f) }

data class WatermarkState(
    val text: String = "",
    val diagonal: Boolean = true,
    val span: WatermarkSpan = WatermarkSpan.MEDIUM,
    val opacity: WatermarkOpacity = WatermarkOpacity.LIGHT,
    val color: WatermarkColor = WatermarkColor.GRAY,
)

class WatermarkViewModel(
    context: Application,
    uri: Uri,
    documentName: String,
    private val toolbox: PdfToolbox,
) : SourceToolViewModel(context, uri, documentName) {

    private val _state = MutableStateFlow(WatermarkState(text = context.getString(R.string.watermark_default)))
    val state: StateFlow<WatermarkState> = _state.asStateFlow()

    fun update(transform: (WatermarkState) -> WatermarkState) = _state.update(transform)

    fun run() {
        val s = _state.value
        if (s.text.isBlank()) return
        val options = WatermarkOptions(s.text, s.diagonal, s.span.share, s.opacity.alpha, s.color.rgb)
        runTool { listOf(toolbox.addWatermark(uri, options, context.getString(R.string.watermark_output_name, baseName))) }
    }
}

@Composable
fun WatermarkScreen(
    viewModel: WatermarkViewModel,
    documentName: String,
    onBack: () -> Unit,
    onOpenResult: (SavedFile) -> Unit,
) {
    val source by viewModel.source.collectAsStateWithLifecycle()
    val state by viewModel.state.collectAsStateWithLifecycle()
    val status by viewModel.status.collectAsStateWithLifecycle()

    SourceToolScaffold(
        title = stringResource(R.string.tool_watermark_title),
        documentName = documentName,
        source = source,
        status = status,
        buttonText = stringResource(R.string.watermark_button),
        buttonIcon = Icons.Outlined.BrandingWatermark,
        buttonEnabled = source.pageCount != null && state.text.isNotBlank(),
        onRun = viewModel::run,
        onBack = onBack,
        onDismissStatus = viewModel::dismissStatus,
        onOpenResult = onOpenResult,
    ) {
        OutlinedTextField(
            value = state.text,
            onValueChange = { text -> viewModel.update { it.copy(text = text.replace('\n', ' ').take(80)) } },
            label = { Text(stringResource(R.string.watermark_text)) },
            singleLine = true,
            isError = state.text.isBlank(),
            modifier = Modifier.fillMaxWidth(),
        )
        Preview(state)

        OptionLabel(stringResource(R.string.watermark_direction))
        SegmentedChoice(listOf(true, false), state.diagonal, {
            stringResource(if (it) R.string.watermark_diagonal else R.string.watermark_horizontal)
        }) { diagonal -> viewModel.update { it.copy(diagonal = diagonal) } }

        OptionLabel(stringResource(R.string.watermark_size))
        SegmentedChoice(WatermarkSpan.entries, state.span, { stringResource(it.labelRes) }) { span ->
            viewModel.update { it.copy(span = span) }
        }

        OptionLabel(stringResource(R.string.watermark_opacity))
        SegmentedChoice(WatermarkOpacity.entries, state.opacity, {
            stringResource(R.string.percent, (it.alpha * 100).toInt())
        }) { opacity -> viewModel.update { it.copy(opacity = opacity) } }

        OptionLabel(stringResource(R.string.watermark_color))
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            WatermarkColor.entries.forEach { color ->
                val label = stringResource(color.labelRes)
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF000000 or color.rgb.toLong()))
                        .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.5f), CircleShape)
                        .selectable(selected = color == state.color, onClick = { viewModel.update { it.copy(color = color) } }, role = Role.RadioButton)
                        .semantics { contentDescription = label },
                    contentAlignment = Alignment.Center,
                ) {
                    if (color == state.color) Icon(Icons.Filled.Check, contentDescription = null, tint = Color.White)
                }
            }
        }
    }
}

/** A rough preview on an A4-shaped card; the real stamp is sized the same way relative to the page. */
@Composable
private fun Preview(state: WatermarkState) {
    val pageW = 150f
    val pageH = 212f
    val options = WatermarkOptions(state.text.ifBlank { " " }, state.diagonal, state.span.share)
    val degrees = Math.toDegrees(StampLayout.watermarkAngle(options, pageW, pageH).toDouble()).toFloat()
    val available = if (state.diagonal) kotlin.math.hypot(pageW, pageH) else pageW
    // Roughly 0.55 em per character for Noto Sans capitals and lowercase mixed.
    val fontPx = (available * state.span.share / (state.text.length.coerceAtLeast(1) * 0.6f)).coerceIn(6f, pageW * 0.6f)
    Box(Modifier.fillMaxWidth().padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
        Box(
            modifier = Modifier
                .size(pageW.dp, pageH.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(Color.White)
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(4.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                state.text,
                color = Color(0xFF000000 or state.color.rgb.toLong()).copy(alpha = state.opacity.alpha.coerceAtLeast(0.15f)),
                // In dp, so the preview ignores the system font scale like the page itself does.
                fontSize = with(LocalDensity.current) { fontPx.dp.toSp() },
                fontWeight = FontWeight.Normal,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Visible,
                modifier = Modifier.rotate(-degrees),
            )
        }
    }
}
