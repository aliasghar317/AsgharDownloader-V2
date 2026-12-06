package com.asghar.downloader.views

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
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
 * too tall, it is made shorter instead, and the space that is left on
 * the sides is left plain, so that the colour of the background of the
 * app is seen there.
 *
 * The picture is also made a little smaller than the screen on every
 * side, so that a thin rim of that plain colour is seen at the edges of
 * the screen and the picture does not bleed over them.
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

    private val srcRect = Rect()
    private val dstRect = Rect()
    private val dstRectF = RectF()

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
        // the sides are left empty, so that the plain colour of the
        // background of the app is seen there.
        val scale = w.toFloat() / bmp.width
        val scaledHeight = bmp.height * scale
        val tooTall = scaledHeight > h
        val drawHeight = if (tooTall) h.toFloat() else scaledHeight

        // The picture is made narrower as well, so that it is the same
        // shape as the space that is left on the sides.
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
        // The parts that are drawn on top of the picture are told where
        // the picture stands, now that it has found its place. It is
        // told after the screen has been laid out, because where the
        // picture stands on the screen also depends on where the screen
        // has put this view, and that is only known afterwards.
        post { onPicturePlaced?.invoke() }
    }

    override fun onDraw(canvas: Canvas) {
        val bmp = bitmap ?: return
        if (bmp.width == 0 || bmp.height == 0) return

        // The picture itself. It is drawn first, and the rectangles of
        // the picture and of the screen are set again here, because the
        // picture may have been made smaller than the screen.
        srcRect.set(0, 0, bmp.width, bmp.height)
        dstRect.set(
            dstRectF.left.toInt(),
            dstRectF.top.toInt(),
            dstRectF.right.toInt(),
            dstRectF.bottom.toInt()
        )
        canvas.drawBitmap(bmp, srcRect, dstRect, paint)

        // The space on the sides and below the picture is left empty, so
        // that the plain colour of the background of the app is seen
        // there. The column of the picture is not stretched into it: the
        // column carries the edge of the card of the qualities with it,
        // and when it was stretched it showed as a ring outside the card,
        // on the edge of the screen.
    }

    /**
     * Told when the picture has found its place on the screen.
     *
     * The parts that are drawn on top of the picture have to be told
     * where the picture stands, and they can only be told after the
     * picture has been measured. The size of this view is set twice: the
     * first time when the screen is laid out, and the second time when
     * the bars of the system have been given to the screen and the
     * screen has become a little smaller. So the parts are told every
     * time, and not only the first time.
     */
    var onPicturePlaced: (() -> Unit)? = null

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

    /**
     * Where the picture stands on the screen, in the coordinates of the
     * screen itself.
     *
     * The place of the picture inside this view is not enough on its
     * own: the view itself can still be on its old place when the
     * screen has just been laid out, and then every part that is drawn
     * on top of the picture stands a little away from it. The place of
     * the view on the screen is asked of the screen itself here, so it
     * is always the right one.
     */
    fun pictureRectOnScreen(): FloatArray? {
        if (dstRectF.width() <= 0f || dstRectF.height() <= 0f) return null
        val place = IntArray(2)
        getLocationOnScreen(place)
        return floatArrayOf(
            place[0] + dstRectF.left,
            place[1] + dstRectF.top,
            dstRectF.width(),
            dstRectF.height()
        )
    }

    /** The picture, so that a part of it can be shown by another view. */
    fun image(): Bitmap? = bitmap
}
