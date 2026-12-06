package com.asghar.downloader.views

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import com.asghar.downloader.HomeBgSpec

/**
 * The picture that is the ground of the home screen.
 *
 * The picture is fixed: it never scrolls and it never changes. It is
 * drawn once, stretched to the size of the screen, and it is anchored at
 * the top of the screen, so that the transparent bar of the system shows
 * the picture behind it.
 *
 * The picture is not always the right shape for the screen. When it is
 * too tall, it is made shorter instead, and the colour of its first and
 * last column is stretched into the empty space on the sides, so that
 * there is no seam. When it is too short, the colour of its last row is
 * stretched into the empty space below.
 *
 * Some parts of the picture are painted over with the plain colour of the
 * background: the pill of the download button while it is turning over,
 * and the lines of the footer so that the words of the app can stand
 * clear of them.
 */
class HomeBackgroundView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    /** The picture itself. It is read once and kept for the whole life of
     *  the screen. */
    private var bitmap: Bitmap? = null

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        isFilterBitmap = true
        isDither = true
    }

    /** The colour that is used to paint over a part of the picture. */
    private val patchPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = HomeBgSpec.BASE_COLOR
    }

    /** The soft edge of the patch, so that it does not end in a hard line. */
    private val featherPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = HomeBgSpec.BASE_COLOR
    }

    private val srcRect = Rect()
    private val dstRect = Rect()
    private val dstRectF = RectF()

    /** The part of the picture that is painted over, if there is one. */
    private var patch: RectF? = null
    /** How soft the edge of the patch is, in pixels of the screen. */
    private var patchFeather = 0f

    /** The row of the picture that is stretched into the space below. */
    private var bottomRow: Int = -1
    /** The column of the picture that is stretched into the space on the
     *  left and on the right. */
    private var leftColumn: Int = -1
    private var rightColumn: Int = -1

    init {
        setWillNotDraw(false)
        loadBitmap()
    }

    /**
     * Reads the picture. It is only made smaller when it is much wider
     * than the screen, so that a big phone does not pay for a big picture.
     */
    private fun loadBitmap() {
        if (bitmap != null) return
        val res = HomeBgSpec.BACKGROUND_RES
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeResource(resources, res, bounds)
        val width = bounds.outWidth
        val height = bounds.outHeight
        var sample = 1
        if (width > 0) {
            val screen = resources.displayMetrics.widthPixels
            while (width / (sample * 2) >= screen) sample *= 2
        }
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        bitmap = runCatching { BitmapFactory.decodeResource(resources, res, options) }.getOrNull()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val bmp = bitmap ?: return
        if (bmp.width == 0 || bmp.height == 0) return

        // The picture is put at the top of the screen and is made as big
        // as it can be. When it would be too tall, it is made shorter and
        // the sides are filled with the colour of its edge columns.
        val scale = w.toFloat() / bmp.width
        val scaledHeight = bmp.height * scale
        val tooTall = scaledHeight > h
        val drawHeight = if (tooTall) h.toFloat() else scaledHeight

        // The space on the left and on the right is filled by the first
        // and the last column of the picture, stretched.
        val imageWidth = if (tooTall) {
            bmp.width * (h.toFloat() / bmp.height)
        } else {
            w.toFloat()
        }
        val side = ((w - imageWidth) / 2f).coerceAtLeast(0f)

        // The picture is made a little smaller than the screen, so that
        // a thin rim of the plain colour of the background is seen at
        // the edges of the screen and the picture does not bleed over
        // them.
        val rim = HomeBgSpec.PICTURE_RIM * w
        dstRectF.set(
            side + rim,
            rim,
            side + imageWidth - rim,
            drawHeight - rim
        )
        dstRect.set(
            dstRectF.left.toInt(),
            dstRectF.top.toInt(),
            dstRectF.right.toInt(),
            dstRectF.bottom.toInt()
        )
        srcRect.set(0, 0, bmp.width, bmp.height)

        leftColumn = if (tooTall && side > 0f) 0 else -1
        rightColumn = if (tooTall && side > 0f) bmp.width - 1 else -1
        bottomRow = if (!tooTall && h > drawHeight) bmp.height - 1 else -1
    }
    /**
     * Paints over a part of the picture, so that the app can draw
     * something of its own there.
     *
     * The patch is in the fractions of the picture, like every other
     * place of the screen.
     */
    fun setPatch(left: Float, top: Float, right: Float, bottom: Float, feather: Float) {
        val bmp = bitmap ?: return
        // The place is given in fractions of the picture, and it is turned
        // into the place on the screen with the same way the picture
        // itself is drawn.
        val x0 = dstRectF.left + left * dstRectF.width()
        val x1 = dstRectF.left + right * dstRectF.width()
        val y0 = dstRectF.top + top * dstRectF.height()
        val y1 = dstRectF.top + bottom * dstRectF.height()
        patch = RectF(x0, y0, x1, y1)
        patchFeather = feather * dstRectF.width() / bmp.width
        invalidate()
    }

    /** Takes the patch away, so that the picture shows again. */
    fun clearPatch() {
        patch = null
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val bmp = bitmap ?: return
        if (bmp.width == 0 || bmp.height == 0) return

        // The picture itself. It is drawn first, and the rectangles of
        // the picture and of the screen are set again here, because the
        // columns on the sides use them as well.
        srcRect.set(0, 0, bmp.width, bmp.height)
        dstRect.set(
            dstRectF.left.toInt(),
            dstRectF.top.toInt(),
            dstRectF.right.toInt(),
            dstRectF.bottom.toInt()
        )
        canvas.drawBitmap(bmp, srcRect, dstRect, paint)

        // The first and the last column, stretched into the space on the
        // sides, when the picture was made shorter than the screen.
        if (leftColumn >= 0 && rightColumn >= 0) {
            val side = dstRectF.left
            if (side > 0.5f) {
                srcRect.set(leftColumn, 0, leftColumn + 1, bmp.height)
                dstRect.set(0, 0, side.toInt(), dstRectF.bottom.toInt())
                canvas.drawBitmap(bmp, srcRect, dstRect, paint)
                srcRect.set(rightColumn, 0, rightColumn + 1, bmp.height)
                dstRect.set(dstRectF.right.toInt(), 0, width, dstRectF.bottom.toInt())
                canvas.drawBitmap(bmp, srcRect, dstRect, paint)
            }
        }

        // The last row, stretched into the space below, when the picture
        // was not as tall as the screen.
        if (bottomRow >= 0 && height > dstRectF.bottom) {
            srcRect.set(0, bottomRow, bmp.width, bottomRow + 1)
            dstRect.set(0, dstRectF.bottom.toInt(), width, height)
            canvas.drawBitmap(bmp, srcRect, dstRect, paint)
        }

        // The parts that are painted over.
        val area = patch
        if (area != null) {
            val feather = patchFeather
            if (feather > 0.5f) {
                // The soft edge: the colour of the picture is mixed into
                // the patch over the width of the feather.
                val steps = 14
                for (i in 0 until steps) {
                    val f = i.toFloat() / steps
                    val a = (255 * (1f - f)).toInt().coerceIn(0, 255)
                    featherPaint.alpha = a
                    val t = feather * f
                    canvas.drawRect(
                        area.left - feather + t,
                        area.top - feather + t,
                        area.right + feather - t,
                        area.bottom + feather - t,
                        featherPaint
                    )
                }
                featherPaint.alpha = 255
            }
            canvas.drawRect(area, patchPaint)
        }
    }

    /** The size of the picture on the screen, so that other views can
     *  find the same places in it. */
    fun imageScale(): Float {
        val bmp = bitmap ?: return 1f
        return dstRectF.width() / bmp.width
    }

    /**
     * Where the picture stands on the screen: the left edge, the top
     * edge, the width and the height.
     *
     * The parts that are drawn on top of the picture need this, because
     * the picture does not always fill the screen.
     */
    fun pictureRect(): FloatArray = floatArrayOf(
        dstRectF.left, dstRectF.top, dstRectF.width(), dstRectF.height()
    )

    /** The picture, so that a part of it can be shown by another view. */
    fun image(): Bitmap? = bitmap
}
