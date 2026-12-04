package com.example.dokuflow.ui.annotate

import android.util.SizeF
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.example.dokuflow.pdf.PdfThumbnails
import com.example.dokuflow.pdf.annotate.Mark
import com.example.dokuflow.pdf.annotate.Marks
import com.example.dokuflow.pdf.annotate.PagePoint
import com.example.dokuflow.pdf.annotate.TextMark
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Live drawing settings for the pen/highlighter. */
data class InkStyle(val color: Int, val width: Float, val highlighter: Boolean, val straight: Boolean = false)

/** End of a straight line from [start] towards [end], snapped to horizontal/vertical when close. */
internal fun straightEnd(start: PagePoint, end: PagePoint): PagePoint {
    val dx = end.x - start.x
    val dy = end.y - start.y
    return when {
        abs(dy) <= abs(dx) * SNAP_SLOPE -> PagePoint(end.x, start.y)
        abs(dx) <= abs(dy) * SNAP_SLOPE -> PagePoint(start.x, end.y)
        else -> end
    }
}

/** About 8 degrees. */
private const val SNAP_SLOPE = 0.14f

interface PageEditorCallbacks {
    fun onInk(points: List<PagePoint>)
    fun onTextTap(at: PagePoint)
    fun onSelect(id: Long?)
    fun onEditText(mark: TextMark)
    fun onMove(id: Long, dx: Float, dy: Float)
    fun onErase(from: PagePoint, to: PagePoint, slop: Float, gestureStart: Boolean)
}

/**
 * One page with its marks. One finger draws / moves / erases depending on [tool]; two fingers
 * always zoom and pan, so the user can zoom in to sign or write precisely.
 */
@Composable
fun PageEditor(
    thumbnails: PdfThumbnails,
    page: Int,
    pageSize: SizeF,
    marks: List<Mark>,
    tool: AnnotateTool,
    inkStyle: InkStyle,
    selectedId: Long?,
    textPainter: MarkTextPainter,
    callbacks: PageEditorCallbacks,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val selectionColor = MaterialTheme.colorScheme.primary
    val pw = pageSize.width
    val ph = pageSize.height

    var container by remember { mutableStateOf(IntSize.Zero) }
    val margin = with(density) { 12.dp.toPx() }
    val fitScale = if (container == IntSize.Zero) 0f
    else min((container.width - 2 * margin) / pw, (container.height - 2 * margin) / ph).coerceAtLeast(0.01f)

    // Viewport: screen = origin + point * scale. Reset when the page or the space changes.
    val viewport = remember(page, container, pw, ph) { Viewport() }
    if (viewport.scale == 0f && fitScale > 0f) {
        viewport.scale = fitScale
        viewport.origin = Offset((container.width - pw * fitScale) / 2, (container.height - ph * fitScale) / 2)
    }

    val renderWidth = (pw * fitScale * RENDER_FACTOR).roundToInt().coerceIn(1, MAX_RENDER_WIDTH)
    val bitmap by produceState<ImageBitmap?>(null, thumbnails, page, renderWidth) {
        value = null
        if (fitScale > 0f) value = thumbnails.render(page, renderWidth)?.asImageBitmap()
    }

    val liveStroke = remember(page) { mutableStateListOf<PagePoint>() }
    var dragOffset by remember { mutableStateOf(Offset.Zero) }
    var draggingId by remember { mutableStateOf<Long?>(null) }

    val currentMarks by rememberUpdatedState(marks)
    val currentTool by rememberUpdatedState(tool)
    val currentSelected by rememberUpdatedState(selectedId)
    val currentCallbacks by rememberUpdatedState(callbacks)
    val currentFit by rememberUpdatedState(fitScale)
    val currentViewport by rememberUpdatedState(viewport)
    val currentContainer by rememberUpdatedState(container)
    val currentStraight by rememberUpdatedState(inkStyle.straight)

    Canvas(
        modifier = modifier
            .fillMaxSize()
            .clipToBounds()
            .onSizeChanged { container = it }
            .pointerInput(page, pw, ph) {
                val touchSlop = viewConfiguration.touchSlop
                val hitSlopPx = 14.dp.toPx()
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val viewport = currentViewport
                    val container = currentContainer
                    if (viewport.scale == 0f) return@awaitEachGesture
                    val toPage = { pos: Offset ->
                        PagePoint((pos.x - viewport.origin.x) / viewport.scale, (pos.y - viewport.origin.y) / viewport.scale)
                    }
                    val start = toPage(down.position)
                    val slop = hitSlopPx / viewport.scale
                    val mode = when (currentTool) {
                        AnnotateTool.PEN, AnnotateTool.HIGHLIGHTER -> GestureMode.DRAW
                        AnnotateTool.ERASER -> GestureMode.ERASE
                        AnnotateTool.TEXT -> GestureMode.TAP_TEXT
                        AnnotateTool.SELECT -> {
                            val hit = Marks.hitTest(currentMarks, page, start, slop)
                            if (hit != null) {
                                draggingId = hit.id
                                GestureMode.MOVE
                            } else {
                                GestureMode.PAN
                            }
                        }
                    }
                    val hitMark = draggingId?.let { id -> currentMarks.firstOrNull { it.id == id } }
                    val wasSelected = hitMark != null && hitMark.id == currentSelected
                    if (mode == GestureMode.MOVE) currentCallbacks.onSelect(hitMark?.id)
                    if (mode == GestureMode.DRAW) {
                        liveStroke.clear()
                        liveStroke.add(start)
                    }
                    var lastErase = start
                    if (mode == GestureMode.ERASE) currentCallbacks.onErase(start, start, slop, true)

                    var moved = false
                    var multiTouch = false
                    while (true) {
                        val event = awaitPointerEvent()
                        val pressed = event.changes.filter { it.pressed }
                        if (pressed.isEmpty()) break
                        if (pressed.size >= 2) {
                            if (!multiTouch) {
                                multiTouch = true
                                liveStroke.clear()
                                dragOffset = Offset.Zero
                                draggingId = null
                            }
                            viewport.transform(
                                zoom = event.calculateZoom(),
                                pan = event.calculatePan(),
                                centroid = event.calculateCentroid(useCurrent = true),
                                fitScale = currentFit,
                                container = container,
                                pageWidth = pw,
                                pageHeight = ph,
                            )
                            event.changes.forEach { it.consume() }
                            continue
                        }
                        // After a pinch, wait for all fingers to lift before doing anything else.
                        if (multiTouch) continue
                        val change = pressed.first()
                        if (!moved && (change.position - down.position).getDistance() > touchSlop) moved = true
                        when (mode) {
                            GestureMode.DRAW -> if (currentStraight) {
                                if (moved) {
                                    val end = straightEnd(start, toPage(change.position))
                                    if (liveStroke.size < 2) liveStroke.add(end) else liveStroke[1] = end
                                }
                            } else {
                                liveStroke.add(toPage(change.position))
                            }
                            GestureMode.ERASE -> {
                                val point = toPage(change.position)
                                currentCallbacks.onErase(lastErase, point, slop, false)
                                lastErase = point
                            }
                            GestureMode.MOVE -> if (moved) dragOffset += change.positionChange() / viewport.scale
                            GestureMode.PAN, GestureMode.TAP_TEXT -> if (moved) {
                                viewport.transform(1f, change.positionChange(), change.position, currentFit, container, pw, ph)
                            }
                        }
                        change.consume()
                    }

                    if (!multiTouch) {
                        when (mode) {
                            GestureMode.DRAW -> currentCallbacks.onInk(liveStroke.toList())
                            GestureMode.MOVE -> {
                                val id = draggingId
                                if (id != null && moved) {
                                    currentCallbacks.onMove(id, dragOffset.x, dragOffset.y)
                                } else if (!moved && wasSelected && hitMark is TextMark) {
                                    currentCallbacks.onEditText(hitMark)
                                }
                            }
                            GestureMode.PAN -> if (!moved) currentCallbacks.onSelect(null)
                            GestureMode.TAP_TEXT -> if (!moved) currentCallbacks.onTextTap(start)
                            GestureMode.ERASE -> Unit
                        }
                    }
                    liveStroke.clear()
                    dragOffset = Offset.Zero
                    draggingId = null
                }
            },
    ) {
        val scale = viewport.scale
        if (scale == 0f) return@Canvas
        val origin = viewport.origin
        val pageSizePx = IntSize((pw * scale).roundToInt(), (ph * scale).roundToInt())

        // Page sheet with a soft edge, then the rendered page.
        drawRect(Color.Black.copy(alpha = 0.08f), topLeft = origin + Offset(0f, 2f), size = Size(pageSizePx.width.toFloat(), pageSizePx.height.toFloat()))
        drawRect(Color.White, topLeft = origin, size = Size(pageSizePx.width.toFloat(), pageSizePx.height.toFloat()))
        bitmap?.let {
            drawImage(
                it,
                dstOffset = IntOffset(origin.x.roundToInt(), origin.y.roundToInt()),
                dstSize = pageSizePx,
                filterQuality = FilterQuality.Medium,
            )
        }

        withTransform({
            translate(origin.x, origin.y)
            scale(scale, scale, pivot = Offset.Zero)
        }) {
            for (mark in marks) {
                if (mark.id == draggingId) {
                    translate(dragOffset.x, dragOffset.y) { drawMark(mark, textPainter) }
                } else {
                    drawMark(mark, textPainter)
                }
            }
            drawStroke(liveStroke, Color(inkStyle.color), inkStyle.width, inkStyle.highlighter)

            val selected = marks.firstOrNull { it.id == selectedId }
            if (selected != null && tool == AnnotateTool.SELECT) {
                val b = Marks.bounds(selected)
                val pad = 4f / scale * density.density
                val offset = if (selected.id == draggingId) dragOffset else Offset.Zero
                drawRect(
                    selectionColor,
                    topLeft = Offset(b.left - pad, b.top - pad) + offset,
                    size = Size(b.width + 2 * pad, b.height + 2 * pad),
                    style = Stroke(
                        width = 1.5f * density.density / scale,
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f / scale * density.density, 4f / scale * density.density)),
                    ),
                )
            }
        }
    }
}

private enum class GestureMode { DRAW, ERASE, MOVE, PAN, TAP_TEXT }

/** Zoom and scroll position of the page; plain mutable state shared with the gesture handler. */
private class Viewport {
    var scale by mutableFloatStateOf(0f)
    var origin by mutableStateOf(Offset.Zero)

    fun transform(
        zoom: Float,
        pan: Offset,
        centroid: Offset,
        fitScale: Float,
        container: IntSize,
        pageWidth: Float,
        pageHeight: Float,
    ) {
        val newScale = (scale * zoom).coerceIn(fitScale, fitScale * MAX_ZOOM)
        val k = newScale / scale
        var o = centroid - (centroid - origin) * k + pan
        val w = pageWidth * newScale
        val h = pageHeight * newScale
        o = Offset(clamp(o.x, w, container.width.toFloat()), clamp(o.y, h, container.height.toFloat()))
        scale = newScale
        origin = o
    }

    /** Centers content smaller than the view; otherwise keeps the edges from scrolling inside it. */
    private fun clamp(pos: Float, content: Float, view: Float): Float =
        if (content <= view) (view - content) / 2 else min(0f, max(view - content, pos))
}

private const val MAX_ZOOM = 5f
private const val RENDER_FACTOR = 1.6f
private const val MAX_RENDER_WIDTH = 2400
