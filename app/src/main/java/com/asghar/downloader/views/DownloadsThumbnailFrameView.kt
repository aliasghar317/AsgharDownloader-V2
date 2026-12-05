package com.asghar.downloader.views

import android.content.Context
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View

/** Stroke-only gradient frame. It is a sibling overlay, never a filled thumbnail scrim. */
class DownloadsThumbnailFrameView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {
    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    private val outline = Path()
    private val innerOutline = Path()
    private var shader: Shader? = null

    init {
        // This border-only sibling has no ImageView and draws no opaque fill.
        setLayerType(LAYER_TYPE_SOFTWARE, null)
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun dp(n: Float) = n * density

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        outline.reset()
        innerOutline.reset()
        if (w <= 0 || h <= 0) return
        outline.addRoundRect(RectF(dp(1.4f), dp(1.4f), w - dp(1.4f), h - dp(1.4f)), dp(11f), dp(11f), Path.Direction.CW)
        innerOutline.addRoundRect(RectF(dp(3.4f), dp(3.4f), w - dp(3.4f), h - dp(3.4f)), dp(9f), dp(9f), Path.Direction.CW)
        shader = LinearGradient(
            0f, 0f, w.toFloat(), h.toFloat(),
            intArrayOf(0xFFF0ABFC.toInt(), 0xFFB026FF.toInt(), 0xFF5B3BFF.toInt(), 0xFF22D3EE.toInt()),
            floatArrayOf(0f, .42f, .72f, 1f), Shader.TileMode.CLAMP
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val border = shader ?: return
        paint.shader = border
        paint.strokeWidth = dp(2f)
        paint.maskFilter = BlurMaskFilter(dp(6f), BlurMaskFilter.Blur.NORMAL)
        paint.alpha = 145
        canvas.drawPath(outline, paint)
        paint.maskFilter = null
        paint.alpha = 255
        paint.strokeWidth = dp(1.6f)
        canvas.drawPath(outline, paint)
        paint.alpha = 100
        paint.strokeWidth = dp(.8f)
        canvas.drawPath(innerOutline, paint)
        paint.shader = null
        paint.alpha = 255
    }
}
