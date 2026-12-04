package com.asghar.downloader.views

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import androidx.core.graphics.withSave

/** A crisp, vector-drawn gold crown sticker with glossy highlights. */
class CrownStickerView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val crownPath = Path()
    private val bandPath = Path()
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val edgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    private val glossPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val gemPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        // Software rendering keeps the warm outer glow crisp at this small size.
        setLayerType(LAYER_TYPE_SOFTWARE, null)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        canvas.withSave {
            // Draw on a 100 x 100 design grid so the shape stays sharp at any density.
            scale(w / 100f, h / 100f)

            crownPath.reset()
            crownPath.moveTo(10f, 18f)
            crownPath.quadTo(8f, 13f, 13f, 16f)
            crownPath.lineTo(31f, 43f)
            crownPath.lineTo(46f, 8f)
            crownPath.quadTo(50f, 1f, 54f, 8f)
            crownPath.lineTo(69f, 43f)
            crownPath.lineTo(87f, 16f)
            crownPath.quadTo(93f, 12f, 91f, 20f)
            crownPath.lineTo(83f, 77f)
            crownPath.quadTo(81f, 84f, 74f, 84f)
            crownPath.lineTo(25f, 84f)
            crownPath.quadTo(18f, 84f, 17f, 77f)
            crownPath.close()

            // Soft gold aura behind the crown silhouette.
            edgePaint.color = 0x66FFC83D
            edgePaint.strokeWidth = 5.5f
            edgePaint.setShadowLayer(8f, 0f, 0f, 0xCCFFB600.toInt())
            canvas.drawPath(crownPath, edgePaint)
            edgePaint.clearShadowLayer()

            fillPaint.style = Paint.Style.FILL
            fillPaint.shader = LinearGradient(
                0f, 10f, 0f, 87f,
                intArrayOf(0xFFFFF2A1.toInt(), 0xFFFFC928.toInt(), 0xFFFF9200.toInt(), 0xFFFFD84C.toInt()),
                floatArrayOf(0f, 0.34f, 0.72f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawPath(crownPath, fillPaint)
            fillPaint.shader = null

            // Deep amber edge and inner gold rim add a polished sticker finish.
            edgePaint.color = 0xFF9A4C00.toInt()
            edgePaint.strokeWidth = 3.2f
            canvas.drawPath(crownPath, edgePaint)
            edgePaint.color = 0xFFFFF2A8.toInt()
            edgePaint.strokeWidth = 1.1f
            canvas.drawPath(crownPath, edgePaint)

            // Bright, softly rounded highlights on the crown's front face.
            bandPath.reset()
            bandPath.moveTo(20f, 67f)
            bandPath.quadTo(50f, 74f, 80f, 67f)
            bandPath.lineTo(78f, 78f)
            bandPath.quadTo(50f, 84f, 22f, 78f)
            bandPath.close()
            fillPaint.shader = LinearGradient(
                0f, 66f, 0f, 81f,
                intArrayOf(0xFFFFF8C8.toInt(), 0xFFFFB51B.toInt(), 0xFFE77A00.toInt()),
                null,
                Shader.TileMode.CLAMP
            )
            canvas.drawPath(bandPath, fillPaint)
            fillPaint.shader = null
            edgePaint.color = 0xFFFFF2A8.toInt()
            edgePaint.strokeWidth = 1.2f
            canvas.drawPath(bandPath, edgePaint)

            // Specular glints: a broad sheen and three tiny bright jewels.
            glossPaint.style = Paint.Style.STROKE
            glossPaint.strokeCap = Paint.Cap.ROUND
            glossPaint.strokeWidth = 3.2f
            glossPaint.color = 0xBFFFFFFF.toInt()
            canvas.drawLine(21f, 25f, 31f, 39f, glossPaint)
            glossPaint.strokeWidth = 1.8f
            glossPaint.color = 0x99FFFFFF.toInt()
            canvas.drawLine(48f, 13f, 51f, 24f, glossPaint)
            canvas.drawLine(80f, 26f, 74f, 37f, glossPaint)

            gemPaint.style = Paint.Style.FILL
            gemPaint.color = 0xFFFFFCE5.toInt()
            canvas.drawCircle(13f, 17f, 3.1f, gemPaint)
            canvas.drawCircle(50f, 8f, 3.4f, gemPaint)
            canvas.drawCircle(89f, 17f, 3.1f, gemPaint)
            gemPaint.color = 0xFFFF8A00.toInt()
            canvas.drawCircle(50f, 51f, 4.3f, gemPaint)
            gemPaint.color = 0xFFFFF7C2.toInt()
            canvas.drawCircle(48.7f, 49.7f, 1.5f, gemPaint)
        }
    }
}
