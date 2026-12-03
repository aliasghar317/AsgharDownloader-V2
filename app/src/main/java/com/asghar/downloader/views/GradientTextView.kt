package com.asghar.downloader.views

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import com.asghar.downloader.R

class GradientTextView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    // The word that is shown. It can be changed while the screen is open,
    // so that the settings file can give the screen a new name.
    private var text: String = "ASGHAR DOWNLOADER"
    private val baseColor: Int

    private val paintBase = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        isFakeBoldText = true
        textAlign = Paint.Align.CENTER
    }
    private val paintGlow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        isFakeBoldText = true
        textAlign = Paint.Align.CENTER
    }
    private val paintLightning = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        isFakeBoldText = true
        textAlign = Paint.Align.CENTER
    }

    private var phaseSlow = 0f
    private var phaseFast = 0f
    private var boltAlpha = 0f

    private val slowAnimator: ValueAnimator
    private val fastAnimator: ValueAnimator
    private val boltAnimator: ValueAnimator

    /**
     * Puts a new word on the screen.
     *
     * The word is taken from the settings file, so that the name of the
     * screen can be changed without a new APK.
     */
    fun setTitle(value: String) {
        if (value.isBlank() || value == text) return
        text = value
        invalidate()
    }

    init {
        baseColor = 0xFF6D28D9.toInt()

        // Optional custom text size (app:textSizeSp) so the same animated title can be
        // shown larger on the audio player screen than on the home screen.
        val textSizeSp = run {
            val typed = context.obtainStyledAttributes(attrs, R.styleable.GradientTextView, defStyleAttr, 0)
            try {
                typed.getFloat(R.styleable.GradientTextView_textSizeSp, 18f)
            } finally {
                typed.recycle()
            }
        }
        val px = textSizeSp * resources.displayMetrics.scaledDensity
        paintBase.textSize = px
        paintGlow.textSize = px
        paintLightning.textSize = px

        paintBase.color = baseColor
        paintGlow.color = 0xFFEC4899.toInt()
        paintGlow.maskFilter = BlurMaskFilter(18f, BlurMaskFilter.Blur.OUTER)
        paintLightning.color = Color.WHITE
        paintLightning.maskFilter = BlurMaskFilter(4f, BlurMaskFilter.Blur.NORMAL)

        slowAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 3000L
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.RESTART
            interpolator = LinearInterpolator()
            addUpdateListener {
                phaseSlow = it.animatedValue as Float
                postInvalidateOnAnimation()
            }
        }

        fastAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1200L
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.RESTART
            interpolator = LinearInterpolator()
            addUpdateListener {
                phaseFast = it.animatedValue as Float
                postInvalidateOnAnimation()
            }
        }

        boltAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1800L
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener {
                val v = it.animatedValue as Float
                boltAlpha = if (v < 0.15f) v / 0.15f
                else if (v < 0.35f) 1f
                else 1f - ((v - 0.35f) / 0.65f)
                postInvalidateOnAnimation()
            }
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (!slowAnimator.isStarted) slowAnimator.start()
        if (!fastAnimator.isStarted) fastAnimator.start()
        if (!boltAnimator.isStarted) boltAnimator.start()
    }

    /**
     * Force-(re)start all three animators. Used when this view is placed
     * inside a dialog window: onAttachedToWindow can fire before the
     * dialog's window is actually ready to animate, so callers can invoke
     * this once the dialog is confirmed visible (setOnShowListener) as a
     * safety net.
     */
    fun restartAnimation() {
        slowAnimator.cancel(); slowAnimator.start()
        fastAnimator.cancel(); fastAnimator.start()
        boltAnimator.cancel(); boltAnimator.start()
        postInvalidateOnAnimation()
    }

    override fun onDetachedFromWindow() {
        slowAnimator.cancel()
        fastAnimator.cancel()
        boltAnimator.cancel()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width == 0 || height == 0) return

        val textWidth = paintBase.measureText(text)
        val cx = width / 2f
        val cy = height / 2f + paintBase.textSize / 3f

        val gradientWidth = textWidth * 0.6f
        val slowOffset = (phaseSlow * (textWidth + gradientWidth)) - gradientWidth
        val slowShader = LinearGradient(
            cx - textWidth / 2f + slowOffset, cy,
            cx - textWidth / 2f + slowOffset + gradientWidth, cy,
            intArrayOf(0xFF38BDF8.toInt(), baseColor, 0xFFEC4899.toInt(), baseColor, 0xFF38BDF8.toInt()),
            floatArrayOf(0f, 0.3f, 0.5f, 0.7f, 1f),
            Shader.TileMode.CLAMP
        )
        paintBase.shader = slowShader
        canvas.drawText(text, cx, cy, paintBase)
        paintBase.shader = null

        paintGlow.alpha = (180f * (0.4f + 0.6f * kotlin.math.abs(kotlin.math.sin(phaseSlow * 6.28f)))).toInt()
        canvas.drawText(text, cx, cy, paintGlow)

        val fastWidth = textWidth * 0.4f
        val fastOffset = (phaseFast * (textWidth + fastWidth)) - fastWidth
        val fastShader = LinearGradient(
            cx - textWidth / 2f + fastOffset, cy,
            cx - textWidth / 2f + fastOffset + fastWidth, cy,
            intArrayOf(Color.TRANSPARENT, 0xFFFACC15.toInt(), Color.WHITE, 0xFFFACC15.toInt(), Color.TRANSPARENT),
            floatArrayOf(0f, 0.3f, 0.5f, 0.7f, 1f),
            Shader.TileMode.CLAMP
        )
        paintLightning.shader = fastShader
        paintLightning.alpha = (255f * boltAlpha).toInt()
        canvas.drawText(text, cx, cy, paintLightning)
        paintLightning.shader = null
    }
}
