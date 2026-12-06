package com.asghar.downloader.views

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import android.view.animation.DecelerateInterpolator
import com.asghar.downloader.HomeBgSpec

/**
 * The turning over of the DOWNLOAD pill.
 *
 * When the button is tapped, a piece of the background picture - the
 * pill itself, with the light around it - is shown over the pill and is
 * turned over around its horizontal axis. The word DOWNLOAD is written
 * on it, so that it looks like the same button while it turns.
 *
 * The view is invisible at rest, and it is hidden again when the turning
 * is over.
 */
class DownloadFlipView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val density = resources.displayMetrics.density

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        isFilterBitmap = true
        isDither = true
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x66FFFFFF.toInt()
    }

    private var bitmap: Bitmap? = null
    private val srcRect = Rect()
    private val dstRect = RectF()

    /** The place of the pill in the picture, in fractions. */
    private var pillLeft = HomeBgSpec.DOWNLOAD_L
    private var pillTop = HomeBgSpec.DOWNLOAD_T
    private var pillRight = HomeBgSpec.DOWNLOAD_R
    private var pillBottom = HomeBgSpec.DOWNLOAD_B

    /** How much of the picture is taken around the pill, in pixels of the
     *  picture, so that the light around it comes with it. */
    private var marginImagePx = 14f

    /** The word that is written on the pill. */
    var label: String = "DOWNLOAD"
        set(value) {
            field = value
            invalidate()
        }

    /** How much the text is scaled, with the size of the screen. */
    private var textSizeSp = 24f

    /** True while the pill is turning over. */
    private var turning = false

    init {
        visibility = View.GONE
        setLayerType(LAYER_TYPE_HARDWARE, null)
    }

    /** The picture of the background, so that the pill can be cut out of
     *  it and shown again while it turns. */
    fun setImage(image: Bitmap?) {
        bitmap = image
        invalidate()
    }

    /** The place of the pill in the picture. */
    fun setPill(left: Float, top: Float, right: Float, bottom: Float) {
        pillLeft = left
        pillTop = top
        pillRight = right
        pillBottom = bottom
        invalidate()
    }

    /** The size of the word on the pill. */
    fun setLabelSize(sp: Float) {
        textSizeSp = sp
        invalidate()
    }

    /** True while the pill is turning over, so that the tap can be
     *  ignored for that time. */
    fun isTurning(): Boolean = turning

    /**
     * Turns the pill over.
     *
     * The turning is done with the rotation of the view around its
     * horizontal axis, so that the piece of the picture looks as if it
     * were a real card that is turned.
     */
    fun flip(onEnd: (() -> Unit)? = null) {
        if (turning) return
        turning = true
        visibility = View.VISIBLE
        cameraDistance = 12000f * density

        val animator = ValueAnimator.ofFloat(0f, 360f).apply {
            duration = 520L
            interpolator = DecelerateInterpolator(1.5f)
            addUpdateListener {
                val v = it.animatedValue as Float
                rotationX = v
                // A small push past the end, so that the card settles
                // instead of stopping dead.
                val over = if (v > 340f) (v - 340f) / 20f else 0f
                scaleY = 1f - over * 0.05f
                alpha = if (v > 180f) {
                    ((360f - v) / 180f).coerceIn(0f, 1f)
                } else 1f
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    turning = false
                    visibility = View.GONE
                    rotationX = 0f
                    scaleY = 1f
                    alpha = 1f
                    onEnd?.invoke()
                }
            })
            start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        val bmp = bitmap
        if (bmp == null || bmp.width == 0 || bmp.height == 0) return

        // The piece of the picture that is shown: the pill and the light
        // around it.
        val mx = marginImagePx
        val sx = ((pillLeft * bmp.width - mx).toInt()).coerceIn(0, bmp.width - 1)
        val sy = ((pillTop * bmp.height - mx).toInt()).coerceIn(0, bmp.height - 1)
        val ex = ((pillRight * bmp.width + mx).toInt()).coerceIn(1, bmp.width)
        val ey = ((pillBottom * bmp.height + mx).toInt()).coerceIn(1, bmp.height)
        srcRect.set(sx, sy, ex, ey)
        dstRect.set(0f, 0f, width.toFloat(), height.toFloat())
        canvas.drawBitmap(bmp, srcRect, dstRect, paint)

        // The word on the pill, in the same place as the word of the
        // screen.
        val text = label
        if (text.isNotEmpty()) {
            textPaint.textSize = textSizeSp * resources.displayMetrics.scaledDensity
            val baseline = height * 0.5f + (textPaint.descent() + textPaint.ascent()) / 2f
            // A soft light behind the word, as in the design.
            glowPaint.alpha = 60
            canvas.drawText(text, width * 0.5f, baseline, glowPaint)
            canvas.drawText(text, width * 0.5f, baseline, textPaint)
        }
    }
}
