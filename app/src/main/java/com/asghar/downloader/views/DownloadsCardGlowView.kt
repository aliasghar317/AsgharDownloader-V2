package com.asghar.downloader.views

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import java.util.WeakHashMap

/** Shared pulse drives every visible card glow; this view never owns image content. */
object DownloadsCardGlowPulse {
    private val attached = WeakHashMap<DownloadsCardGlowView, Unit>()
    private var animator: ValueAnimator? = null
    @Volatile var alpha: Float = .75f
        private set

    @Synchronized fun register(view: DownloadsCardGlowView) {
        attached[view] = Unit
    }

    @Synchronized fun unregister(view: DownloadsCardGlowView) {
        attached.remove(view)
    }

    @Synchronized fun start() {
        if (animator?.isStarted == true) return
        animator = ValueAnimator.ofFloat(.75f, 1f).apply {
            duration = 2_500L
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener {
                alpha = it.animatedValue as Float
                val views = synchronized(this@DownloadsCardGlowPulse) { attached.keys.toList() }
                views.forEach { it.postInvalidateOnAnimation() }
            }
            start()
        }
    }

    @Synchronized fun stop() {
        animator?.cancel()
        animator = null
    }
}

/** Separate, software-rendered glow layer; no thumbnail or bitmap is a child of this view. */
class DownloadsCardGlowView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {
    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val card = Path()
    private val insetLine = Path()
    private val highlight = Path()
    private var borderShader: Shader? = null
    private var highlightShader: Shader? = null

    init {
        setLayerType(LAYER_TYPE_SOFTWARE, null)
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun dp(value: Float) = value * density

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        card.reset()
        insetLine.reset()
        highlight.reset()
        if (w <= 0 || h <= 0) return
        val outer = RectF(dp(2f), dp(2f), w - dp(2f), h - dp(2f))
        val inner = RectF(dp(5f), dp(5f), w - dp(5f), h - dp(5f))
        card.addRoundRect(outer, dp(24f), dp(24f), Path.Direction.CW)
        insetLine.addRoundRect(inner, dp(21f), dp(21f), Path.Direction.CW)
        highlight.moveTo(dp(24f), dp(2.5f))
        highlight.cubicTo(dp(42f), dp(1.8f), dp(65f), dp(1.8f), dp(88f), dp(2.5f))
        borderShader = LinearGradient(
            0f, 0f, w.toFloat(), h.toFloat(),
            intArrayOf(Color.rgb(192, 38, 211), Color.rgb(168, 85, 247), Color.rgb(59, 130, 246), Color.rgb(34, 211, 238)),
            floatArrayOf(0f, .38f, .74f, 1f), Shader.TileMode.CLAMP
        )
        highlightShader = LinearGradient(
            0f, 0f, dp(100f), 0f,
            intArrayOf(Color.TRANSPARENT, 0x72FFFFFF, 0x20FFFFFF, Color.TRANSPARENT),
            floatArrayOf(0f, .36f, .68f, 1f), Shader.TileMode.CLAMP
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val shader = borderShader ?: return
        val pulse = DownloadsCardGlowPulse.alpha
        paint.style = Paint.Style.STROKE
        paint.shader = shader
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeJoin = Paint.Join.ROUND
        paint.strokeWidth = dp(2f)
        paint.maskFilter = BlurMaskFilter(dp(12f), BlurMaskFilter.Blur.NORMAL)
        paint.alpha = (130 * pulse).toInt()
        canvas.drawPath(card, paint)
        paint.maskFilter = null
        paint.alpha = (238 * pulse).toInt()
        paint.strokeWidth = dp(1.35f)
        canvas.drawPath(card, paint)

        paint.shader = LinearGradient(
            0f, 0f, width.toFloat(), height.toFloat(),
            intArrayOf(0x667F55FF, 0x664A91FF, 0x6622D3EE), null, Shader.TileMode.CLAMP
        )
        paint.strokeWidth = dp(0.8f)
        paint.alpha = 255
        canvas.drawPath(insetLine, paint)

        paint.shader = highlightShader
        paint.strokeWidth = dp(1.2f)
        paint.alpha = 120
        canvas.drawPath(highlight, paint)
        paint.shader = null
        paint.alpha = 255
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        DownloadsCardGlowPulse.register(this)
    }

    override fun onDetachedFromWindow() {
        DownloadsCardGlowPulse.unregister(this)
        super.onDetachedFromWindow()
    }
}
