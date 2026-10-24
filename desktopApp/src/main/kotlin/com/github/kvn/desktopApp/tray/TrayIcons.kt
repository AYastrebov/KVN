package com.github.kvn.desktopApp.tray

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The four tray icons, drawn rather than shipped as files.
 *
 * Told apart by shape and glyph, not colour: an outline for idle, the
 * outline with a dot while connecting, a filled shield with a check when
 * connected, a filled shield with a mark on error. One mid-grey for the
 * shield, because AWT on macOS has no template-image API and the same
 * bitmap has to read on a light and a dark menu bar; glyphs in white.
 *
 * [painter] feeds Compose's `Tray()`; [argb] feeds a StatusNotifierItem's
 * `IconPixmap`, which wants ARGB32 in network byte order per pixel.
 */
object TrayIcons {
    /** Mid grey, full alpha: legible on a light and on a dark bar. */
    private const val SHIELD_ARGB = 0xFF8A8A8E
    private val shield = Color(SHIELD_ARGB)
    private val glyph = Color.White
    private const val INTRINSIC = 64f

    fun painter(icon: IndicatorIcon): Painter = IconPainter(icon)

    fun argb(
        icon: IndicatorIcon,
        size: Int,
    ): ByteArray {
        val bitmap = ImageBitmap(size, size)
        CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(bitmap), Size(size.toFloat(), size.toFloat())) {
            draw(icon)
        }
        val pixels = bitmap.toPixelMap()
        // Network byte order per pixel is what the SNI spec asks for, and it
        // is exactly a big-endian int of the ARGB value.
        val out = ByteBuffer.allocate(size * size * Int.SIZE_BYTES).order(ByteOrder.BIG_ENDIAN)
        for (y in 0 until size) {
            for (x in 0 until size) {
                out.putInt(pixels[x, y].toArgb())
            }
        }
        return out.array()
    }

    private class IconPainter(
        private val icon: IndicatorIcon,
    ) : Painter() {
        override val intrinsicSize: Size = Size(INTRINSIC, INTRINSIC)

        override fun DrawScope.onDraw() = draw(icon)
    }

    private fun DrawScope.draw(icon: IndicatorIcon) {
        val w = size.width
        val h = size.height
        val outline = shieldPath(w, h)
        val strokeWidth = w * STROKE
        when (icon) {
            IndicatorIcon.IDLE -> drawPath(outline, shield, style = Stroke(strokeWidth, join = StrokeJoin.Round))
            IndicatorIcon.CONNECTING -> {
                drawPath(outline, shield, style = Stroke(strokeWidth, join = StrokeJoin.Round))
                drawCircle(shield, radius = w * DOT, center = Offset(w / 2, h * CENTRE_Y))
            }
            IndicatorIcon.CONNECTED -> {
                drawPath(outline, shield, style = Fill)
                val rounded = Stroke(strokeWidth, cap = StrokeCap.Round, join = StrokeJoin.Round)
                drawPath(checkPath(w, h), glyph, style = rounded)
            }
            IndicatorIcon.ERROR -> {
                drawPath(outline, shield, style = Fill)
                drawLine(
                    glyph,
                    Offset(w / 2, h * MARK_TOP),
                    Offset(w / 2, h * MARK_BOTTOM),
                    strokeWidth = strokeWidth,
                    cap = StrokeCap.Round,
                )
                drawCircle(glyph, radius = strokeWidth * MARK_DOT, center = Offset(w / 2, h * MARK_DOT_Y))
            }
        }
    }

    /** A shield: flat top, straight sides, rounded point at the bottom. */
    private fun shieldPath(
        w: Float,
        h: Float,
    ): Path =
        Path().apply {
            moveTo(w * LEFT, h * TOP)
            lineTo(w * RIGHT, h * TOP)
            lineTo(w * RIGHT, h * SHOULDER)
            quadraticTo(w * RIGHT, h * CURVE, w / 2, h * BOTTOM)
            quadraticTo(w * LEFT, h * CURVE, w * LEFT, h * SHOULDER)
            close()
        }

    private fun checkPath(
        w: Float,
        h: Float,
    ): Path =
        Path().apply {
            moveTo(w * CHECK_X0, h * CHECK_Y0)
            lineTo(w * CHECK_X1, h * CHECK_Y1)
            lineTo(w * CHECK_X2, h * CHECK_Y2)
        }

    // Proportions of the drawing area. Named so the shape is one place to tune.
    private const val LEFT = 0.16f
    private const val RIGHT = 0.84f
    private const val TOP = 0.10f
    private const val SHOULDER = 0.52f
    private const val CURVE = 0.82f
    private const val BOTTOM = 0.93f
    private const val STROKE = 0.09f
    private const val DOT = 0.11f
    private const val CENTRE_Y = 0.48f
    private const val CHECK_X0 = 0.32f
    private const val CHECK_Y0 = 0.50f
    private const val CHECK_X1 = 0.45f
    private const val CHECK_Y1 = 0.63f
    private const val CHECK_X2 = 0.68f
    private const val CHECK_Y2 = 0.36f
    private const val MARK_TOP = 0.26f
    private const val MARK_BOTTOM = 0.56f
    private const val MARK_DOT = 0.65f
    private const val MARK_DOT_Y = 0.70f
}
