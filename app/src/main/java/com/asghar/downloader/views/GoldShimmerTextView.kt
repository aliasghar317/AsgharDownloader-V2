package com.asghar.downloader.views

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Shader
import android.util.AttributeSet
import android.view.animation.LinearInterpolator
import androidx.appcompat.widget.AppCompatTextView

/**
 * Premium gold title with razor-sharp edges (no blurry shadow) and an animated
 * gleaming gold-to-white light sweep that glides across the text continuously.
 */
class GoldShimmerTextView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : AppCompatTextView(context, attrs, defStyleAttr) {

    private var phase = 0f
    private var animator: ValueAnimator? = null

    // Luxury gold palette
    private val goldLight = 0xFFFFE894.toInt()  // Brilliant champagne gold
    private val goldMid = 0xFFFFD700.toInt()    // Radiant pure gold
    private val goldDeep = 0xFFF59E0B.toInt()   // Deep warm gold
    private val shineWhite = 0xFFFFFFFF.toInt() // Diamond gleaming highlight

    init {
        // Remove blurry shadow completely for clean, crisp metallic text
        setShadowLayer(0f, 0f, 0f, Color.TRANSPARENT)
        setTextColor(goldLight)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        startShimmer()
    }

    override fun onDetachedFromWindow() {
        stopShimmer()
        super.onDetachedFromWindow()
    }

    private fun startShimmer() {
        if (animator?.isRunning == true) return
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 2600L
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.RESTART
            interpolator = LinearInterpolator()
            addUpdateListener {
                phase = it.animatedValue as Float
                postInvalidateOnAnimation()
            }
            start()
        }
    }

    private fun stopShimmer() {
        animator?.cancel()
        animator = null
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w > 0f && h > 0f) {
            // Sweep range: glides smoothly from left to right, then a short rest
            val travelFactor = (phase / 0.72f).coerceAtMost(1f)
            val streakWidth = w * 0.45f
            val streakCenter = -streakWidth + travelFactor * (w + 2f * streakWidth)
            val x0 = streakCenter - streakWidth / 2f
            val x1 = streakCenter + streakWidth / 2f

            paint.shader = if (phase < 0.75f) {
                LinearGradient(
                    x0, 0f, x1, 0f,
                    intArrayOf(goldLight, 0xFFFFF59D.toInt(), shineWhite, 0xFFFFF59D.toInt(), goldLight),
                    floatArrayOf(0f, 0.35f, 0.5f, 0.65f, 1f),
                    Shader.TileMode.CLAMP
                )
            } else {
                LinearGradient(
                    0f, 0f, w, 0f,
                    intArrayOf(goldLight, goldMid, goldLight),
                    floatArrayOf(0f, 0.5f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
        }
        super.onDraw(canvas)
    }
}
