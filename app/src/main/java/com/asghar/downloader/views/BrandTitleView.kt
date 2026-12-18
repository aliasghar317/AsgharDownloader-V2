package com.asghar.downloader.views

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator

/**
 * The app name in the header of the home screen: "Asghar" + "Downloader".
 *
 * The reference design draws the name on one line with two colour ramps:
 * "Asghar" runs from white to light purple and "Downloader" runs from
 * magenta through purple to cyan-blue, both with a soft neon glow. A
 * single TextView cannot carry two gradients, so the line is painted here.
 *
 * The size of the letters is chosen per measurement so that the whole name
 * always fits the width it is given. On the first attempt the name was
 * measured at a fixed size and simply centred, which on a narrow screen
 * pushed the first and last letters past both edges of the view and cut
 * them off; the view now shrinks the type until the two words and the gap
 * between them fit, and never grows past the design size.
 */
class BrandTitleView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val density = resources.displayMetrics.density
    private val scaledDensity = resources.displayMetrics.scaledDensity

    private var FIRST = "Asghar"
    private var SECOND = "Downloader"

    /**
     * The size of the name in the reference design.
     *
     * The name was made larger twice and both times it was too large: it
     * stood over the tile of the app and over the crown of the picture.
     * It is a little larger than it was at the start and a little smaller
     * than it was the last time, and it is still shrunk when it does not
     * fit the place it is given.
     */
    private var designSizeSp = 21f

    /** The smallest the name is allowed to shrink to, so it stays legible. */
    private val minSizeSp = 12f

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        // The phone this app was screenshotted on renders its system font
        // in a serif face, which made the name look old. The reference is a
        // clean bold sans, so the face is asked for by name instead of
        // being inherited from the system.
        typeface = BrandTypefaces.bold(context)
        isFakeBoldText = true
        textAlign = Paint.Align.LEFT
    }
    private val glowPaint = Paint(textPaint).apply {
        maskFilter = BlurMaskFilter(7f * density, BlurMaskFilter.Blur.NORMAL)
    }
    private val shinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = BrandTypefaces.bold(context)
        textAlign = Paint.Align.LEFT
    }
    private var shinePhase = 0f
    private val shineAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 3000L
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            shinePhase = it.animatedValue as Float
            postInvalidateOnAnimation()
        }
    }

    private var firstWidth = 0f
    private var secondWidth = 0f

    /**
     * When this is true, the name is drawn at the right end of the view
     * instead of in the middle of it.
     *
     * The home screen gives the name a place whose right end is where
     * the crown of the picture stands, so that the crown sits above the
     * last letters of the name.
     */
    var alignToEnd: Boolean = false
        set(value) {
            field = value
            invalidate()
        }

    /**
     * When this is true, the name is drawn at the left start of the view
     * instead of being centred or aligned to the end.
     */
    var alignStart: Boolean = false
        set(value) {
            field = value
            invalidate()
        }

    /** X position of the join between Asghar and Downloader, in this view. */
    val wordBoundaryX: Float
        get() {
            val total = firstWidth + 2f * density + secondWidth
            val startX = startX()
            return startX + firstWidth
        }

    /**
     * Where the name begins in this view.
     *
     * In the middle of the view by default, and at the right end when
     * the name is told to stand there.
     */
    private fun startX(): Float {
        val total = firstWidth + 2f * density + secondWidth
        return when {
            alignStart -> paddingLeft.toFloat()
            alignToEnd -> (width - total - paddingRight.toFloat()).coerceAtLeast(paddingLeft.toFloat())
            else -> ((width - total) / 2f).coerceAtLeast(paddingLeft.toFloat())
        }
    }

    init {
        // The accessibility label of the line, so a screen reader reads the name.
        contentDescription = "AsgharDownloader"
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    }

    /** Change the painted title without changing the surrounding artwork. */
    fun setLiveTitle(first: String, second: String, sizeSp: Float?, xDp: Float, yDp: Float) {
        val newSize = sizeSp ?: 21f
        if (FIRST != first || SECOND != second || designSizeSp != newSize) {
            FIRST = first
            SECOND = second
            designSizeSp = newSize
            contentDescription = "$first $second"
            requestLayout()
            invalidate()
        }
        translationX = xDp * density
        translationY = yDp * density
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (!shineAnimator.isStarted) shineAnimator.start()
    }

    override fun onDetachedFromWindow() {
        shineAnimator.cancel()
        super.onDetachedFromWindow()
    }

    override fun onMeasure(widthMeasureSpec: Int, widthSpecHeight: Int) {
        val available = (MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight)
            .coerceAtLeast(1)

        // Shrink the type until both words fit the space, then use it.
        var sizeSp = designSizeSp
        textPaint.textSize = sizeSp * scaledDensity
        val gapAt = 2f * density
        var total = textPaint.measureText(FIRST) + gapAt + textPaint.measureText(SECOND)
        while (total > available && sizeSp > minSizeSp) {
            sizeSp -= 0.5f
            textPaint.textSize = sizeSp * scaledDensity
            total = textPaint.measureText(FIRST) + gapAt + textPaint.measureText(SECOND)
        }

        firstWidth = textPaint.measureText(FIRST)
        secondWidth = textPaint.measureText(SECOND)

        val mode = MeasureSpec.getMode(widthMeasureSpec)
        val w = if (mode == MeasureSpec.EXACTLY) {
            MeasureSpec.getSize(widthMeasureSpec)
        } else {
            minOf((total + paddingLeft + paddingRight).toInt(), available + paddingLeft + paddingRight)
        }
        val fontMetrics = textPaint.fontMetrics
        val h = ((fontMetrics.bottom - fontMetrics.top) + paddingTop + paddingBottom).toInt()
        setMeasuredDimension(w, h)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val gap = 2f * density
        val total = firstWidth + gap + secondWidth
        // The line is centred in the view, or stands at its right end,
        // and because onMeasure shrank the type to fit, it cannot run
        // past either edge any more.
        val startX = startX()
        val fm = textPaint.fontMetrics
        val baseline = paddingTop + (-fm.top)

        // ---- the glow pass: the same text drawn blurred underneath -----
        glowPaint.shader = LinearGradient(
            startX, 0f, startX + firstWidth, 0f,
            0x66C9A6FF.toInt(), 0x66B026FF.toInt(), Shader.TileMode.CLAMP
        )
        canvas.drawText(FIRST, startX, baseline, glowPaint)
        glowPaint.shader = LinearGradient(
            startX + firstWidth + gap, 0f, startX + total, 0f,
            intArrayOf(0x66FF35D3.toInt(), 0x66A02BFF.toInt(), 0x6635E8FF.toInt()),
            null, Shader.TileMode.CLAMP
        )
        canvas.drawText(SECOND, startX + firstWidth + gap, baseline, glowPaint)

        // ---- the crisp pass --------------------------------------------
        textPaint.shader = LinearGradient(
            startX, 0f, startX + firstWidth, 0f,
            0xFFFFFFFF.toInt(), 0xFFC9A6FF.toInt(), Shader.TileMode.CLAMP
        )
        canvas.drawText(FIRST, startX, baseline, textPaint)
        textPaint.shader = LinearGradient(
            startX + firstWidth + gap, 0f, startX + total, 0f,
            intArrayOf(0xFFFF35D3.toInt(), 0xFFA02BFF.toInt(), 0xFF35E8FF.toInt()),
            null, Shader.TileMode.CLAMP
        )
        canvas.drawText(SECOND, startX + firstWidth + gap, baseline, textPaint)
        textPaint.shader = null

        // A narrow white reflection travels across the same lettering every 3 seconds.
        val band = total * 0.18f
        val shineX = startX - band + shinePhase * (total + band)
        shinePaint.textSize = textPaint.textSize
        shinePaint.shader = LinearGradient(
            shineX, 0f, shineX + band, 0f,
            intArrayOf(0x00FFFFFF, 0xAFFFFFFF.toInt(), 0x00FFFFFF),
            floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP
        )
        canvas.drawText(FIRST, startX, baseline, shinePaint)
        canvas.drawText(SECOND, startX + firstWidth + gap, baseline, shinePaint)
        shinePaint.shader = null
    }
}