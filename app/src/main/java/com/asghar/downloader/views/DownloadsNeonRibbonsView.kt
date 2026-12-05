package com.asghar.downloader.views

import android.content.Context
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import kotlin.math.max

/** Fixed, translucent light ribbons behind the scrolling downloads content. */
class DownloadsNeonRibbonsView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {
    private val density = resources.displayMetrics.density
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private var navigationInset = 0f

    init {
        // This is a background-only sibling; it contains no ImageViews/bitmaps.
        setLayerType(LAYER_TYPE_SOFTWARE, null)
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun setNavigationBarInset(bottomInsetPx: Int) {
        val next = bottomInsetPx.toFloat()
        if (navigationInset != next) {
            navigationInset = next
            invalidate()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width == 0 || height == 0) return
        val w = width.toFloat()
        val usableBottom = (height - navigationInset).coerceAtLeast(0f)

        drawCornerGlows(canvas, w)
        drawTopRibbons(canvas, w)
        drawBottomRibbons(canvas, w, usableBottom)
        drawHeaderShade(canvas, w)
    }

    private fun sx(dp: Float) = width * (dp / 411f)
    private fun sy(dp: Float) = dp * density
    private fun col(a: Int, r: Int, g: Int, b: Int) = Color.argb(a, r, g, b)

    private fun drawCornerGlows(canvas: Canvas, w: Float) {
        fill.style = Paint.Style.FILL
        fill.shader = RadialGradient(
            0f, 0f, sy(220f),
            intArrayOf(col(142, 192, 38, 211), col(64, 124, 58, 237), Color.TRANSPARENT),
            floatArrayOf(0f, .52f, 1f), Shader.TileMode.CLAMP
        )
        canvas.drawCircle(0f, 0f, sy(220f), fill)
        fill.shader = RadialGradient(
            w, sy(70f), sy(200f),
            intArrayOf(col(94, 34, 211, 238), col(52, 59, 130, 246), Color.TRANSPARENT),
            floatArrayOf(0f, .5f, 1f), Shader.TileMode.CLAMP
        )
        canvas.drawCircle(w, sy(70f), sy(200f), fill)
        fill.shader = null
    }

    private fun drawTopRibbons(canvas: Canvas, w: Float) {
        val leftA = Path().apply {
            moveTo(0f, 0f); lineTo(sx(240f), 0f)
            cubicTo(sx(220f), sy(8f), sx(203f), sy(12f), sx(190f), sy(12f))
            cubicTo(sx(166f), sy(21f), sx(145f), sy(27f), sx(130f), sy(30f))
            cubicTo(sx(100f), sy(42f), sx(58f), sy(56f), sx(35f), sy(66f))
            cubicTo(sx(19f), sy(73f), sx(7f), sy(82f), 0f, sy(86f)); close()
        }
        val leftB = Path().apply {
            moveTo(0f, 0f); lineTo(sx(270f), sy(8f))
            cubicTo(sx(235f), sy(22f), sx(192f), sy(30f), sx(150f), sy(40f))
            cubicTo(sx(105f), sy(53f), sx(54f), sy(68f), sx(0f), sy(98f)); close()
        }
        drawBand(canvas, leftA, 0f, sx(270f), intArrayOf(
            col(150, 124, 58, 237), col(125, 192, 38, 211), col(0, 67, 56, 202)
        ), floatArrayOf(0f, .45f, 1f))
        drawBand(canvas, leftB, 0f, sx(290f), intArrayOf(
            col(112, 224, 64, 251), col(108, 168, 85, 247), col(0, 67, 56, 202)
        ), floatArrayOf(0f, .48f, 1f))

        val rightA = Path().apply {
            moveTo(w, 0f); lineTo(sx(225f), 0f)
            cubicTo(sx(255f), sy(16f), sx(290f), sy(36f), sx(330f), sy(60f))
            cubicTo(sx(361f), sy(79f), sx(390f), sy(94f), w, sy(100f)); close()
        }
        val rightB = Path().apply {
            moveTo(w, 0f); lineTo(sx(246f), 0f)
            cubicTo(sx(275f), sy(11f), sx(309f), sy(25f), sx(344f), sy(47f))
            cubicTo(sx(373f), sy(64f), sx(395f), sy(76f), w, sy(82f)); close()
        }
        drawBand(canvas, rightA, 0f, w, intArrayOf(
            col(0, 59, 130, 246), col(102, 59, 130, 246), col(142, 34, 211, 238)
        ), floatArrayOf(0f, .62f, 1f))
        drawBand(canvas, rightB, 0f, w, intArrayOf(
            col(0, 59, 56, 202), col(92, 91, 59, 255), col(112, 59, 130, 246)
        ), floatArrayOf(0f, .60f, 1f))

        val leftStrands = listOf(100f, 106f, 112f)
        leftStrands.forEachIndexed { index, startY ->
            val p = Path().apply {
                moveTo(0f, sy(startY))
                cubicTo(sx(80f), sy(startY - 26f), sx(184f), sy(38f - index * 5f), sx(330f), sy(0f))
            }
            drawGlowLine(canvas, p, 1.5f, 12f, 0f, sx(340f), intArrayOf(
                col(105, 240, 171, 252), col(128, 224, 64, 251), col(108, 192, 132, 252),
                Color.TRANSPARENT
            ), floatArrayOf(0f, .32f, .72f, 1f))
        }
        val rightStrand = Path().apply {
            moveTo(w, sy(112f)); cubicTo(sx(360f), sy(100f), sx(300f), sy(72f), sx(250f), 0f)
        }
        drawGlowLine(canvas, rightStrand, 1.5f, 12f, sx(250f), w, intArrayOf(
            Color.TRANSPARENT, col(105, 165, 243, 252), col(142, 34, 211, 238)
        ), floatArrayOf(0f, .48f, 1f))
        val highRight = Path().apply {
            moveTo(w, sy(60f)); cubicTo(sx(383f), sy(49f), sx(362f), sy(36f), sx(340f), sy(28f))
        }
        drawGlowLine(canvas, highRight, 1.2f, 9f, sx(340f), w, intArrayOf(
            Color.TRANSPARENT, col(74, 165, 243, 252), col(100, 34, 211, 238)
        ), floatArrayOf(0f, .5f, 1f))

        val centerFade = Path().apply {
            moveTo(0f, sy(93f)); lineTo(sx(170f), sy(93f))
        }
        drawGlowLine(canvas, centerFade, 1f, 6f, 0f, sx(170f), intArrayOf(
            col(106, 168, 85, 247), Color.TRANSPARENT
        ), floatArrayOf(0f, 1f))
    }

    private fun drawBottomRibbons(canvas: Canvas, w: Float, bottom: Float) {
        val h = bottom
        if (h < sy(64f)) return
        val left1 = Path().apply {
            moveTo(0f, h - sy(58f))
            cubicTo(sx(50f), h - sy(48f), sx(110f), h - sy(30f), sx(170f), h - sy(12f))
            cubicTo(sx(194f), h - sy(5f), sx(216f), h - sy(1f), sx(230f), h)
            lineTo(0f, h); close()
        }
        val right1 = Path().apply {
            moveTo(w, h - sy(62f))
            cubicTo(sx(360f), h - sy(50f), sx(300f), h - sy(32f), sx(250f), h - sy(14f))
            cubicTo(sx(236f), h - sy(7f), sx(222f), h - sy(2f), sx(215f), h)
            lineTo(w, h); close()
        }
        val left2 = Path().apply {
            moveTo(0f, h - sy(40f))
            cubicTo(sx(56f), h - sy(29f), sx(112f), h - sy(18f), sx(174f), h - sy(2f))
            cubicTo(sx(194f), h + sy(3f), sx(216f), h + sy(4f), sx(233f), h)
            lineTo(0f, h); close()
        }
        val right2 = Path().apply {
            moveTo(w, h - sy(43f))
            cubicTo(sx(359f), h - sy(30f), sx(302f), h - sy(17f), sx(248f), h - sy(2f))
            cubicTo(sx(236f), h + sy(1f), sx(222f), h + sy(3f), sx(210f), h)
            lineTo(w, h); close()
        }
        drawBand(canvas, left1, 0f, sx(240f), intArrayOf(
            col(124, 192, 38, 211), col(105, 124, 58, 237), col(0, 67, 56, 202)
        ), floatArrayOf(0f, .65f, 1f))
        drawBand(canvas, left2, 0f, sx(240f), intArrayOf(
            col(82, 224, 64, 251), col(76, 168, 85, 247), col(0, 67, 56, 202)
        ), floatArrayOf(0f, .62f, 1f))
        drawBand(canvas, right1, 0f, w, intArrayOf(
            col(0, 59, 130, 246), col(92, 59, 130, 246), col(124, 34, 211, 238)
        ), floatArrayOf(0f, .55f, 1f))
        drawBand(canvas, right2, 0f, w, intArrayOf(
            col(0, 59, 56, 202), col(78, 91, 59, 255), col(88, 34, 211, 238)
        ), floatArrayOf(0f, .58f, 1f))

        val leftEdge = Path().apply {
            moveTo(0f, h - sy(58f))
            cubicTo(sx(50f), h - sy(48f), sx(110f), h - sy(30f), sx(170f), h - sy(12f))
            cubicTo(sx(194f), h - sy(5f), sx(216f), h - sy(1f), sx(230f), h)
        }
        val rightEdge = Path().apply {
            moveTo(w, h - sy(62f))
            cubicTo(sx(360f), h - sy(50f), sx(300f), h - sy(32f), sx(250f), h - sy(14f))
            cubicTo(sx(236f), h - sy(7f), sx(222f), h - sy(2f), sx(215f), h)
        }
        drawGlowLine(canvas, leftEdge, 1.5f, 13f, 0f, sx(240f), intArrayOf(
            col(142, 224, 64, 251), col(120, 192, 38, 211), Color.TRANSPARENT
        ), floatArrayOf(0f, .62f, 1f))
        drawGlowLine(canvas, rightEdge, 1.5f, 13f, sx(215f), w, intArrayOf(
            Color.TRANSPARENT, col(105, 59, 130, 246), col(142, 34, 211, 238)
        ), floatArrayOf(0f, .45f, 1f))

        val magentaCross = Path().apply {
            moveTo(0f, h - sy(24f)); cubicTo(sx(140f), h - sy(34f), sx(210f), h - sy(22f), sx(260f), h - sy(18f))
        }
        val blueCross = Path().apply {
            moveTo(w, h - sy(28f)); cubicTo(sx(300f), h - sy(18f), sx(270f), h - sy(24f), sx(220f), h - sy(30f))
        }
        drawGlowLine(canvas, magentaCross, 1.2f, 9f, 0f, sx(260f), intArrayOf(
            col(112, 224, 64, 251), col(80, 192, 38, 211), Color.TRANSPARENT
        ), floatArrayOf(0f, .62f, 1f))
        drawGlowLine(canvas, blueCross, 1.2f, 9f, sx(220f), w, intArrayOf(
            Color.TRANSPARENT, col(76, 59, 130, 246), col(108, 34, 211, 238)
        ), floatArrayOf(0f, .45f, 1f))
    }

    private fun drawHeaderShade(canvas: Canvas, w: Float) {
        val bounds = RectF(sx(17f), sy(35f), minOf(sx(125f), w), sy(89f))
        fill.shader = null
        fill.style = Paint.Style.FILL
        fill.color = col(178, 5, 3, 15)
        fill.maskFilter = BlurMaskFilter(sy(12f), BlurMaskFilter.Blur.NORMAL)
        canvas.drawRoundRect(bounds, sy(28f), sy(28f), fill)
        fill.maskFilter = null
        fill.color = col(72, 13, 8, 36)
        canvas.drawRoundRect(bounds, sy(28f), sy(28f), fill)
    }

    private fun drawBand(
        canvas: Canvas,
        path: Path,
        startX: Float,
        endX: Float,
        colors: IntArray,
        positions: FloatArray
    ) {
        fill.style = Paint.Style.FILL
        fill.shader = LinearGradient(startX, 0f, max(startX + 1f, endX), 0f, colors, positions, Shader.TileMode.CLAMP)
        fill.maskFilter = BlurMaskFilter(sy(5f), BlurMaskFilter.Blur.NORMAL)
        fill.alpha = 72
        canvas.drawPath(path, fill)
        fill.maskFilter = null
        fill.alpha = 255
        canvas.drawPath(path, fill)
        fill.shader = null
    }

    private fun drawGlowLine(
        canvas: Canvas,
        path: Path,
        strokeDp: Float,
        blurDp: Float,
        startX: Float,
        endX: Float,
        colors: IntArray,
        positions: FloatArray
    ) {
        line.shader = LinearGradient(startX, 0f, max(startX + 1f, endX), 0f, colors, positions, Shader.TileMode.CLAMP)
        line.strokeWidth = sy(strokeDp)
        line.maskFilter = BlurMaskFilter(sy(blurDp), BlurMaskFilter.Blur.NORMAL)
        line.alpha = 145
        canvas.drawPath(path, line)
        line.maskFilter = null
        line.alpha = 235
        canvas.drawPath(path, line)
        line.shader = null
        line.alpha = 255
    }
}
