package com.asghar.downloader.views

import android.content.Context
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View

/** Fixed, softly glowing fluid ribbons behind the downloads screen. */
class DownloadsNeonRibbonsView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {
    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val ribbonColors = intArrayOf(
        0xFFDB00FF.toInt(), 0xFF7A22FF.toInt(), 0xFF264CFF.toInt(), 0xFF00D9FF.toInt()
    )

    init {
        setLayerType(LAYER_TYPE_SOFTWARE, null)
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width == 0 || height == 0) return
        val ribbonHeight = 158f * density
        val shader = LinearGradient(
            0f, 0f, width.toFloat(), 0f, ribbonColors, null, Shader.TileMode.CLAMP
        )
        paint.shader = shader

        val top = makeRibbon(width.toFloat(), ribbonHeight)
        paint.maskFilter = BlurMaskFilter(18f * density, BlurMaskFilter.Blur.NORMAL)
        paint.alpha = 105
        canvas.drawPath(top, paint)
        paint.maskFilter = null
        paint.alpha = 178
        canvas.drawPath(top, paint)

        // A second, finer wave gives the ribbons their layered, liquid edge.
        val fine = makeFineRibbon(width.toFloat(), ribbonHeight)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.7f * density
        paint.alpha = 230
        canvas.drawPath(fine, paint)
        paint.style = Paint.Style.FILL

        canvas.save()
        canvas.scale(1f, -1f, 0f, height / 2f)
        paint.maskFilter = BlurMaskFilter(18f * density, BlurMaskFilter.Blur.NORMAL)
        paint.alpha = 105
        canvas.drawPath(top, paint)
        paint.maskFilter = null
        paint.alpha = 178
        canvas.drawPath(top, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.7f * density
        paint.alpha = 230
        canvas.drawPath(fine, paint)
        paint.style = Paint.Style.FILL
        canvas.restore()
        paint.shader = null
        paint.alpha = 255
    }

    private fun makeRibbon(w: Float, h: Float) = Path().apply {
        moveTo(0f, 0f)
        lineTo(w, 0f)
        cubicTo(w * .87f, h * .20f, w * .72f, h * .04f, w * .57f, h * .23f)
        cubicTo(w * .38f, h * .49f, w * .20f, h * .42f, 0f, h * .19f)
        close()
        moveTo(0f, h * .36f)
        cubicTo(w * .16f, h * .12f, w * .24f, h * .74f, w * .47f, h * .47f)
        cubicTo(w * .70f, h * .20f, w * .80f, h * .34f, w, h * .55f)
        lineTo(w, h * .78f)
        cubicTo(w * .76f, h * .52f, w * .66f, h * .59f, w * .48f, h * .78f)
        cubicTo(w * .27f, h * 1.01f, w * .15f, h * .50f, 0f, h * .77f)
        close()
    }

    private fun makeFineRibbon(w: Float, h: Float) = Path().apply {
        moveTo(-4f, h * .60f)
        cubicTo(w * .20f, h * .26f, w * .33f, h * .92f, w * .55f, h * .53f)
        cubicTo(w * .75f, h * .18f, w * .88f, h * .53f, w + 4f, h * .31f)
    }
}
