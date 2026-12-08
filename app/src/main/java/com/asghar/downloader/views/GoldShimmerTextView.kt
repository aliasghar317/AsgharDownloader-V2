package com.asghar.downloader.views

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.util.AttributeSet
import android.view.animation.LinearInterpolator
import androidx.appcompat.widget.AppCompatTextView

/**
 * Premium gold title with razor-sharp edges (no blurry shadow) and an animated
 * gleaming white-gold light streak that glides across the lettering every 2.6 seconds.
 */
class GoldShimmerTextView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : AppCompatTextView(context, attrs, defStyleAttr) {

    private var shinePhase = 0f
    private var shineAnimator: ValueAnimator? = null

    // Paint for the travelling shine reflection
    private val shinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.LEFT
    }

    // Rich gold base color
    private val goldBright = 0xFFFFE894.toInt()

    init {
        // Crisp text without blurry shadow
        setShadowLayer(0f, 0f, 0f, Color.TRANSPARENT)
        setTextColor(goldBright)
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
        if (shineAnimator?.isRunning == true) return
        shineAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 2600L
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener {
                shinePhase = it.animatedValue as Float
                postInvalidateOnAnimation()
            }
            start()
        }
    }

    private fun stopShimmer() {
        shineAnimator?.cancel()
        shineAnimator = null
    }

    override fun onDraw(canvas: Canvas) {
        // 1. Crisp base text pass (solid gold, sharp metallic edges)
        super.onDraw(canvas)

        // 2. Gleaming reflection pass: white-gold light streak glides across the letters
        val textStr = text?.toString().orEmpty()
        if (textStr.isNotEmpty() && width > 0 && height > 0) {
            val textWidth = paint.measureText(textStr)
            val band = textWidth * 0.38f

            // Sweep happens during 0..0.72 of cycle, resting during 0.72..1.0
            if (shinePhase < 0.72f) {
                val travel = shinePhase / 0.72f
                val startX = compoundPaddingLeft.toFloat()
                val shineX = startX - band + travel * (textWidth + 2f * band)

                val fm = paint.fontMetrics
                val baseline = (height / 2f) - (fm.descent + fm.ascent) / 2f

                shinePaint.textSize = paint.textSize
                shinePaint.typeface = paint.typeface
                shinePaint.shader = LinearGradient(
                    shineX, 0f, shineX + band, 0f,
                    intArrayOf(
                        0x00FFE57F,
                        0x70FFE894.toInt(),
                        0xF0FFFFFF.toInt(),
                        0x70FFE894.toInt(),
                        0x00FFE57F
                    ),
                    floatArrayOf(0f, 0.28f, 0.5f, 0.72f, 1f),
                    Shader.TileMode.CLAMP
                )
                canvas.drawText(textStr, startX, baseline, shinePaint)
                shinePaint.shader = null
            }
        }
    }
}
