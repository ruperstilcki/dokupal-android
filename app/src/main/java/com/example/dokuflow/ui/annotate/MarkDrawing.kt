package com.example.dokuflow.ui.annotate

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.Paint
import android.util.LruCache
import android.graphics.Typeface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.res.ResourcesCompat
import com.example.dokuflow.R
import com.example.dokuflow.pdf.annotate.ImageMark
import com.example.dokuflow.pdf.annotate.InkMark
import com.example.dokuflow.pdf.annotate.Mark
import com.example.dokuflow.pdf.annotate.MarkWriter
import com.example.dokuflow.pdf.annotate.Marks
import com.example.dokuflow.pdf.annotate.PagePoint
import com.example.dokuflow.pdf.annotate.SignatureMark
import com.example.dokuflow.pdf.annotate.TextLayout
import com.example.dokuflow.pdf.annotate.TextMark

/**
 * Measures and paints text with the same bundled font (Noto Sans) that is embedded in the PDF,
 * so what the user sees while editing matches the saved file.
 */
class MarkTextPainter(context: Context) {
    /** Decoded pictures for [ImageMark]s, by file path. Files are small (scaled down when picked). */
    private val images = object : LruCache<String, ImageBitmap>(48 * 1024 * 1024) {
        override fun sizeOf(key: String, value: ImageBitmap) = value.width * value.height * 4
    }

    fun image(path: String): ImageBitmap? = images[path] ?: BitmapFactory.decodeFile(path)?.asImageBitmap()?.also { images.put(path, it) }

    private val typeface: Typeface = ResourcesCompat.getFont(context, R.font.noto_sans_regular) ?: Typeface.SANS_SERIF
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG or Paint.LINEAR_TEXT_FLAG).apply {
        this.typeface = this@MarkTextPainter.typeface
    }

    /** Width and height in points of [text] at [size] points. */
    fun measure(text: String, size: Float): Pair<Float, Float> {
        paint.textSize = size
        val lines = text.trimEnd().lines()
        val width = lines.maxOf { paint.measureText(it) }
        return width to TextLayout.height(lines.size, size)
    }

    fun draw(scope: DrawScope, mark: TextMark) {
        paint.textSize = mark.size
        paint.color = mark.color
        val canvas = scope.drawContext.canvas.nativeCanvas
        mark.lines.forEachIndexed { index, line ->
            canvas.drawText(line, mark.x, TextLayout.baseline(mark, index), paint)
        }
    }
}

@Composable
fun rememberMarkTextPainter(): MarkTextPainter {
    val context = LocalContext.current
    return remember(context) { MarkTextPainter(context.applicationContext) }
}

/** Draws [mark] in page coordinates (the caller has already scaled the canvas to points). */
fun DrawScope.drawMark(mark: Mark, textPainter: MarkTextPainter) {
    when (mark) {
        is InkMark -> drawStroke(mark.points, Color(mark.color), mark.width, mark.highlighter)
        is TextMark -> {
            if (mark.note) {
                val b = Marks.bounds(mark)
                drawRect(Color(TextLayout.NOTE_COLOR), Offset(b.left, b.top), Size(b.width, b.height))
                drawRect(
                    Color(TextLayout.NOTE_BORDER),
                    Offset(b.left, b.top),
                    Size(b.width, b.height),
                    style = Stroke(width = MarkWriter.NOTE_BORDER_WIDTH),
                )
            }
            textPainter.draw(this, mark)
        }
        is ImageMark -> {
            val image = textPainter.image(mark.path)
            if (image == null) {
                drawRect(Color.LightGray, Offset(mark.x, mark.y), Size(mark.width, mark.height))
            } else {
                // Scale the canvas rather than the destination, which would be rounded to whole points.
                withTransform({
                    translate(mark.x, mark.y)
                    scale(mark.width / image.width, mark.height / image.height, pivot = Offset.Zero)
                }) {
                    drawImage(image, dstSize = IntSize(image.width, image.height), filterQuality = FilterQuality.Medium)
                }
            }
        }
        is SignatureMark -> {
            val width = mark.width * Marks.SIGNATURE_STROKE
            for (stroke in mark.strokes) {
                drawStroke(
                    stroke.map { PagePoint(mark.x + it.x * mark.width, mark.y + it.y * mark.height) },
                    Color(mark.color),
                    width,
                    highlighter = false,
                )
            }
        }
    }
}

fun DrawScope.drawStroke(points: List<PagePoint>, color: Color, width: Float, highlighter: Boolean) {
    if (points.isEmpty()) return
    val paintColor = if (highlighter) color.copy(alpha = MarkWriter.HIGHLIGHTER_ALPHA) else color
    val blend = if (highlighter) BlendMode.Multiply else BlendMode.SrcOver
    if (points.size == 1) {
        drawCircle(paintColor, radius = width / 2, center = Offset(points[0].x, points[0].y), blendMode = blend)
        return
    }
    val path = Path().apply {
        moveTo(points[0].x, points[0].y)
        for (i in 1 until points.size) lineTo(points[i].x, points[i].y)
    }
    drawPath(
        path,
        paintColor,
        style = Stroke(width = width, cap = StrokeCap.Round, join = StrokeJoin.Round),
        blendMode = blend,
    )
}
