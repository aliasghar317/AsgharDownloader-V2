package com.asghar.downloader.views

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.asghar.downloader.R
import kotlin.math.max

/** Geometry for the supplied Downloads folder card art. Fractions refer to the full PNG. */
object CardFrameSpec {
    // Read from drawable-nodpi/bg_card_frame.png on first load. The bundled image is 2172 x 724 (3:1).
    @Volatile var IMAGE_ASPECT: Float = 3f
        private set

    // Measured transparent thumbnail hole, containing the requested sample point.
    const val THUMB_L = 0.0267035f
    const val THUMB_R = 0.3337937f
    const val THUMB_T = 0.2361878f
    const val THUMB_B = 0.7113260f

    // Measured saturated/bright pixels of the actual Open capsule, isolated from the card's neon rim.
    const val PILL_L = 0.7697974f
    const val PILL_R = 0.9940147f
    const val PILL_T = 0.2997238f
    const val PILL_B = 0.6988950f

    const val TEXT_L = 0.38f
    const val TEXT_R = 0.755f
    const val THUMB_CORNER_DP = 7f
    const val THUMB_INSET_DP = 2f
    const val ROW_SIDE_MARGIN_DP = 16f
    const val ROW_GAP_DP = 10f
    const val MAX_ROW_WIDTH_DP = 560f
    const val BASE_ROW_WIDTH_DP = 391f
    const val DEBUG_CARD_GUIDES = false

    data class LoadedFrame(val bitmap: Bitmap, val transparentThumbnailHole: Boolean)

    @Volatile private var cachedFrame: LoadedFrame? = null

    /** Decodes the art once, at a bounded size, and shares the bitmap across rows. */
    fun load(context: Context): LoadedFrame? {
        cachedFrame?.let { return it }
        synchronized(this) {
            cachedFrame?.let { return it }
            return runCatching {
                val app = context.applicationContext
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeResource(app.resources, R.drawable.bg_card_frame, bounds)
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

                IMAGE_ASPECT = bounds.outWidth.toFloat() / bounds.outHeight.toFloat()
                val maxWidthPx = (MAX_ROW_WIDTH_DP * app.resources.displayMetrics.density).toInt().coerceAtLeast(1)
                val options = BitmapFactory.Options().apply {
                    inSampleSize = sampleSize(bounds.outWidth, maxWidthPx)
                    inDither = true
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
                val decoded = BitmapFactory.decodeResource(app.resources, R.drawable.bg_card_frame, options)
                    ?: return null
                val bitmap = if (decoded.width > maxWidthPx) {
                    Bitmap.createScaledBitmap(decoded, maxWidthPx,
                        (decoded.height * maxWidthPx.toFloat() / decoded.width).toInt().coerceAtLeast(1), true)
                        .also { if (it !== decoded) decoded.recycle() }
                } else decoded
                val sampleX = (bitmap.width * 0.17f).toInt().coerceIn(0, bitmap.width - 1)
                val sampleY = (bitmap.height * 0.5f).toInt().coerceIn(0, bitmap.height - 1)
                val transparent = (bitmap.getPixel(sampleX, sampleY) ushr 24) < 30
                LoadedFrame(bitmap, transparent).also { cachedFrame = it }
            }.getOrNull()
        }
    }

    private fun sampleSize(sourceWidth: Int, targetWidth: Int): Int {
        var sample = 1
        while (sourceWidth / (sample * 2) >= targetWidth && sample <= (1 shl 29)) {
            sample *= 2
        }
        // For a source only slightly wider than target, one half-sized sample is still preferable
        // to retaining pixels that cannot be shown at this row's maximum size.
        if (sample == 1 && sourceWidth > targetWidth * 1.25f) sample = 2
        return max(1, sample)
    }
}
