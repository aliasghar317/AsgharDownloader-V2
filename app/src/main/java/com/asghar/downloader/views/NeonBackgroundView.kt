package com.asghar.downloader.views

import android.content.Context
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View

/**
 * The neon background of the home screen.
 *
 * The reference design of the home screen sits on a deep black background
 * with glowing curved light ribbons in the corners and soft neon waves at
 * the bottom. Drawing that with shape drawables is not possible (shape
 * drawables cannot blur), so the background is painted here with Paint:
 *
 *  - a deep black base (#03040B) with dark navy (#070B20) radial glows,
 *  - soft coloured halos in the corners (purple, magenta, electric blue),
 *  - three curved light ribbons with a gradient stroke and a blur, which
 *    are the "neon ribbons" of the reference,
 *  - two soft waves near the bottom edge.
 *
 * Everything is static: the paths are built once per size change, so the
 * view costs nothing while the screen is open. The view never takes focus
 * or clicks - it is only the backdrop behind the content.
 */
class NeonBackgroundView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val density = resources.displayMetrics.density
    private fun dp(value: Float) = value * density

    private val basePaint = Paint().apply {
        style = Paint.Style.FILL
        color = 0xFF03040B.toInt()
    }

    /** One soft coloured halo of the background. */
    private class Halo(val path: Path, val paint: Paint)

    /** One glowing ribbon or wave of the background. */
    private class Ribbon(val path: Path, val paint: Paint, val colors: IntArray)

    private val halos = ArrayList<Halo>()
    private val ribbons = ArrayList<Ribbon>()

    private fun haloPaint(cx: Float, cy: Float, radius: Float, color: Int): Paint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(cx, cy, radius, intArrayOf(color, color and 0x00FFFFFF), floatArrayOf(0f, 1f), Shader.TileMode.CLAMP)
            style = Paint.Style.FILL
        }

    private fun ribbonPaint(colors: IntArray, width: Float, blur: Float): Paint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = width
            strokeCap = Paint.Cap.ROUND
            maskFilter = BlurMaskFilter(blur, BlurMaskFilter.Blur.NORMAL)
        }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return
        val fw = w.toFloat()
        val fh = h.toFloat()
        halos.clear()
        ribbons.clear()

        // ---- soft coloured halos in the corners -------------------------
        halos += Halo(Path().apply {
            addCircle(fw * 0.16f, fh * 0.02f, fw * 0.55f, Path.Direction.CW)
        }, haloPaint(fw * 0.16f, fh * 0.02f, fw * 0.55f, 0x4DB026FF))
        halos += Halo(Path().apply {
            addCircle(fw * 0.02f, fh * 0.14f, fw * 0.34f, Path.Direction.CW)
        }, haloPaint(fw * 0.02f, fh * 0.14f, fw * 0.34f, 0x40E000FF))
        halos += Halo(Path().apply {
            addCircle(fw * 0.98f, fh * 0.30f, fw * 0.50f, Path.Direction.CW)
        }, haloPaint(fw * 0.98f, fh * 0.30f, fw * 0.50f, 0x38155BFF))
        halos += Halo(Path().apply {
            addCircle(fw * 0.92f, fh * 0.88f, fw * 0.46f, Path.Direction.CW)
        }, haloPaint(fw * 0.92f, fh * 0.88f, fw * 0.46f, 0x3D7200FF))
        halos += Halo(Path().apply {
            addCircle(fw * 0.08f, fh * 0.96f, fw * 0.40f, Path.Direction.CW)
        }, haloPaint(fw * 0.08f, fh * 0.96f, fw * 0.40f, 0x33E000FF))
        // A violet breath under the middle of the screen and a cyan one at
        // the bottom-right, so the footer sits on lit waves like the
        // reference instead of on flat black.
        halos += Halo(Path().apply {
            addCircle(fw * 0.50f, fh * 1.02f, fw * 0.62f, Path.Direction.CW)
        }, haloPaint(fw * 0.50f, fh * 1.02f, fw * 0.62f, 0x407200FF))
        halos += Halo(Path().apply {
            addCircle(fw * 0.86f, fh * 1.00f, fw * 0.42f, Path.Direction.CW)
        }, haloPaint(fw * 0.86f, fh * 1.00f, fw * 0.42f, 0x3300C8FF))
        // A dark navy breath in the middle so the black is not empty.
        halos += Halo(Path().apply {
            addCircle(fw * 0.5f, fh * 0.45f, fw * 0.75f, Path.Direction.CW)
        }, haloPaint(fw * 0.5f, fh * 0.45f, fw * 0.75f, 0x33070B20))

        // ---- the curved neon ribbons ------------------------------------
        ribbons += Ribbon(
            Path().apply {
                moveTo(-fw * 0.10f, fh * 0.155f)
                cubicTo(fw * 0.22f, fh * 0.015f, fw * 0.55f, fh * 0.105f, fw * 1.10f, -fh * 0.05f)
            },
            ribbonPaint(intArrayOf(0xFFE000FF.toInt(), 0xFF7200FF.toInt(), 0xFF00C8FF.toInt()), dp(3f), dp(9f)),
            intArrayOf(0xFFE000FF.toInt(), 0xFF7200FF.toInt(), 0xFF00C8FF.toInt())
        )
        ribbons += Ribbon(
            Path().apply {
                moveTo(-fw * 0.10f, fh * 0.235f)
                cubicTo(fw * 0.30f, fh * 0.095f, fw * 0.70f, fh * 0.225f, fw * 1.10f, fh * 0.055f)
            },
            ribbonPaint(intArrayOf(0xFFB026FF.toInt(), 0xFF155BFF.toInt()), dp(2f), dp(7f)),
            intArrayOf(0xFFB026FF.toInt(), 0xFF155BFF.toInt())
        )
        ribbons += Ribbon(
            Path().apply {
                moveTo(fw * 1.06f, fh * 0.42f)
                cubicTo(fw * 0.80f, fh * 0.55f, fw * 0.92f, fh * 0.72f, fw * 1.06f, fh * 0.84f)
            },
            ribbonPaint(intArrayOf(0xFF155BFF.toInt(), 0xFF8B2CFF.toInt()), dp(2.4f), dp(8f)),
            intArrayOf(0xFF155BFF.toInt(), 0xFF8B2CFF.toInt())
        )

        // ---- the soft waves at the bottom --------------------------------
        ribbons += Ribbon(
            Path().apply {
                moveTo(-fw * 0.05f, fh * 0.965f)
                cubicTo(fw * 0.30f, fh * 0.90f, fw * 0.70f, fh * 1.02f, fw * 1.05f, fh * 0.925f)
            },
            ribbonPaint(intArrayOf(0xFF7200FF.toInt(), 0xFFE000FF.toInt(), 0xFF00C8FF.toInt()), dp(3f), dp(11f)),
            intArrayOf(0xFF7200FF.toInt(), 0xFFE000FF.toInt(), 0xFF00C8FF.toInt())
        )
        ribbons += Ribbon(
            Path().apply {
                moveTo(-fw * 0.05f, fh * 0.995f)
                cubicTo(fw * 0.35f, fh * 0.94f, fw * 0.65f, fh * 1.04f, fw * 1.05f, fh * 0.96f)
            },
            ribbonPaint(intArrayOf(0xFF155BFF.toInt(), 0xFFB026FF.toInt()), dp(2f), dp(9f)),
            intArrayOf(0xFF155BFF.toInt(), 0xFFB026FF.toInt())
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), basePaint)
        for (halo in halos) canvas.drawPath(halo.path, halo.paint)
        // The ribbon shader spans the width of the view, so it is (re)set
        // here, once per draw.
        val span = width.toFloat().coerceAtLeast(1f)
        for (ribbon in ribbons) {
            ribbon.paint.shader = LinearGradient(0f, 0f, span, 0f, ribbon.colors, null, Shader.TileMode.CLAMP)
            canvas.drawPath(ribbon.path, ribbon.paint)
        }
    }
}