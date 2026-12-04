package com.example.dokuflow.ui.office

import android.view.WindowManager
import android.webkit.WebView
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.example.dokuflow.R
import com.example.dokuflow.office.OfficeHtml
import com.example.dokuflow.office.RenderedDocument
import com.example.dokuflow.office.SlideDeck
import kotlin.math.abs

/**
 * Shows a presentation one slide at a time on a black, full-screen background. Tap the right side
 * or swipe left for the next slide, tap the left side or swipe right for the previous one.
 */
@Composable
internal fun PresentationMode(
    document: RenderedDocument,
    deck: SlideDeck,
    index: Int,
    onIndexChange: (Int) -> Unit,
    onClose: () -> Unit,
) {
    val activity = LocalActivity.current
    DisposableEffect(activity) {
        val window = activity?.window
        val controller = window?.let { WindowCompat.getInsetsController(it, it.decorView) }
        controller?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller?.hide(WindowInsetsCompat.Type.systemBars())
        window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose {
            controller?.show(WindowInsetsCompat.Type.systemBars())
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }
    BackHandler(onBack = onClose)

    val count = deck.slides.size
    val current by rememberUpdatedState(index)
    val go: (Int) -> Unit = { target -> if (target in 0 until count) onIndexChange(target) }
    var size by remember { mutableStateOf(IntSize.Zero) }
    val aspect = if (size.height > 0) size.width.toFloat() / size.height else 16f / 9f
    val currentAspect by rememberUpdatedState(aspect)
    val currentDocument by rememberUpdatedState(document)
    val description = stringResource(R.string.office_present_hint)

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .onSizeChanged { size = it },
    ) {
        if (size != IntSize.Zero) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    WebView(ctx).apply {
                        settings.apply {
                            javaScriptEnabled = false
                            allowFileAccess = false
                            allowContentAccess = false
                            setSupportZoom(false)
                            useWideViewPort = true
                            loadWithOverviewMode = true
                            textZoom = 100
                            safeBrowsingEnabled = false
                        }
                        setBackgroundColor(android.graphics.Color.BLACK)
                        isVerticalScrollBarEnabled = false
                        isHorizontalScrollBarEnabled = false
                        webViewClient = DocumentClient(
                            page = { i -> currentDocument.deck?.page(i, currentAspect) },
                            resource = { path -> currentDocument.openResource(path) },
                            onExternalLink = {},
                        )
                    }
                },
                update = { view ->
                    val key = "$index/${size.width}x${size.height}"
                    if (view.tag != key) {
                        view.tag = key
                        view.loadUrl("${OfficeHtml.BASE_URL}~page/$index")
                    }
                },
                onRelease = { view ->
                    view.stopLoading()
                    view.destroy()
                },
            )
        }
        // Takes every touch so the slide cannot be scrolled or zoomed by accident.
        Box(
            Modifier
                .fillMaxSize()
                .semantics { contentDescription = description }
                .pointerInput(count) {
                    detectTapGestures { offset -> go(if (offset.x < this.size.width / 3f) current - 1 else current + 1) }
                }
                .pointerInput(count) {
                    var drag = 0f
                    detectHorizontalDragGestures(
                        onDragStart = { drag = 0f },
                        onDragEnd = {
                            if (abs(drag) > 48.dp.toPx()) go(if (drag < 0) current + 1 else current - 1)
                        },
                        onHorizontalDrag = { _, amount -> drag += amount },
                    )
                },
        )
        Text(
            stringResource(R.string.office_present_counter, index + 1, count),
            color = Color.White.copy(alpha = 0.7f),
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .safeDrawingPadding()
                .padding(bottom = 8.dp)
                .background(Color.Black.copy(alpha = 0.4f), RoundedCornerShape(12.dp))
                .padding(horizontal = 10.dp, vertical = 4.dp),
        )
        IconButton(
            onClick = onClose,
            colors = IconButtonDefaults.iconButtonColors(contentColor = Color.White.copy(alpha = 0.8f)),
            modifier = Modifier
                .align(Alignment.TopEnd)
                .safeDrawingPadding()
                .padding(4.dp),
        ) {
            Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.office_present_exit))
        }
    }
}
