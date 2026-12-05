package com.asghar.downloader.views

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.GradientDrawable
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import com.asghar.downloader.R
import kotlin.math.roundToInt

/** A folder row whose child zones follow the transparent regions in bg_card_frame. */
class PlatformFolderCardRow @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : FrameLayout(context, attrs) {
    private val density = resources.displayMetrics.density
    private val guidePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.RED
        style = Paint.Style.STROKE
        strokeWidth = maxOf(1f, density)
    }
    private var imageMode = false
    private var transparentHole = true
    private var geometryReady = false

    init {
        clipChildren = false
        clipToPadding = false
        setWillNotDraw(false)
    }

    fun setCardFrame(frame: CardFrameSpec.LoadedFrame?) {
        val art = findViewById<ImageView>(R.id.ivCardFrame)
        val glow = findViewById<DownloadsCardGlowView>(R.id.oldCardGlow)
        val thumbRim = findViewById<DownloadsThumbnailFrameView>(R.id.oldThumbRim)
        val divider = findViewById<View>(R.id.oldFolderDivider)
        val openVisual = findViewById<View>(R.id.folderOpenVisual)
        if (frame == null) {
            imageMode = false
            art.visibility = View.GONE
            background = resources.getDrawable(R.drawable.downloads_folder_card, context.theme)
            glow.visibility = View.VISIBLE
            thumbRim.visibility = View.VISIBLE
            divider.visibility = View.VISIBLE
            openVisual.background = resources.getDrawable(R.drawable.downloads_open_pill, context.theme)
            elevation = dp(7f).toFloat()
            return
        }

        imageMode = true
        transparentHole = frame.transparentThumbnailHole
        art.setImageBitmap(frame.bitmap)
        art.scaleType = ImageView.ScaleType.FIT_XY
        (art.drawable as? BitmapDrawable)?.let { drawable ->
            drawable.setFilterBitmap(true)
            drawable.setDither(true)
        }
        art.visibility = View.VISIBLE
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(Color.rgb(5, 3, 15))
            cornerRadius = dp(25f).toFloat()
        }
        elevation = 0f
        glow.visibility = View.GONE
        thumbRim.visibility = View.GONE
        divider.visibility = View.GONE
        openVisual.background = null

        // In the supplied image the transparent hole is over the thumbnail, so
        // the art is drawn after the thumbnail and before text/Open overlays.
        // Keep the inverse order available for a future opaque-hole asset.
        val thumb = findViewById<View>(R.id.folderThumbLayer)
        val artIndex = indexOfChild(art)
        val thumbIndex = indexOfChild(thumb)
        if (transparentHole && artIndex < thumbIndex) {
            removeView(art)
            addView(art, thumbIndex)
        } else if (!transparentHole && artIndex > thumbIndex) {
            removeView(art)
            addView(art, thumbIndex)
        }
        applyThumbnailClip()
        if (geometryReady) applyZoneLayout()
    }

    fun isImageMode(): Boolean = imageMode

    fun layoutForWidth(parentWidthPx: Int) {
        if (parentWidthPx <= 0) return
        val side = dp(CardFrameSpec.ROW_SIDE_MARGIN_DP)
        val max = dp(CardFrameSpec.MAX_ROW_WIDTH_DP)
        val rowWidth = (parentWidthPx - 2 * side).coerceAtLeast(1).coerceAtMost(max)
        // Keep one geometry in both image-art and fallback modes. Previously
        // a late frame load changed rows from 82dp to the artwork aspect ratio,
        // visibly resizing and moving every folder card while the list refreshed.
        val rowHeight = (rowWidth / CardFrameSpec.IMAGE_ASPECT).roundToInt().coerceAtLeast(1)
        val lp = layoutParams ?: return
        val centeredMargin = ((parentWidthPx - rowWidth) / 2).coerceAtLeast(0)
        if (lp.width != rowWidth || lp.height != rowHeight || lp is android.view.ViewGroup.MarginLayoutParams &&
            (lp.leftMargin != centeredMargin || lp.rightMargin != centeredMargin || lp.bottomMargin != dp(CardFrameSpec.ROW_GAP_DP))) {
            lp.width = rowWidth
            lp.height = rowHeight
            if (lp is android.view.ViewGroup.MarginLayoutParams) {
                lp.leftMargin = centeredMargin
                lp.rightMargin = centeredMargin
                lp.bottomMargin = dp(CardFrameSpec.ROW_GAP_DP)
            }
            layoutParams = lp
        }
        geometryReady = true
        applyZoneLayout()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        geometryReady = w > 0 && h > 0
        if (geometryReady) applyZoneLayout()
    }

    private fun applyZoneLayout() {
        val w = width
        val h = height
        if (w <= 0 || h <= 0) return
        val k = (w / (CardFrameSpec.BASE_ROW_WIDTH_DP * density)).coerceIn(0.85f, 1.25f)
        fun zone(left: Float, top: Float, right: Float, bottom: Float): RectF = RectF(
            left * w, top * h, right * w, bottom * h
        )
        fun place(view: View, rect: RectF, gravity: Int = Gravity.TOP or Gravity.LEFT) {
            val params = view.layoutParams as? LayoutParams ?: LayoutParams(0, 0)
            params.width = rect.width().roundToInt().coerceAtLeast(1)
            params.height = rect.height().roundToInt().coerceAtLeast(1)
            params.leftMargin = rect.left.roundToInt()
            params.topMargin = rect.top.roundToInt()
            params.gravity = gravity
            view.layoutParams = params
        }

        findViewById<ViewGroup>(R.id.folderThumbLayer)?.let {
            val thumb = zone(CardFrameSpec.THUMB_L, CardFrameSpec.THUMB_T, CardFrameSpec.THUMB_R, CardFrameSpec.THUMB_B)
            place(it, thumb)
            val clip = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                setColor(Color.TRANSPARENT)
                cornerRadius = dp(CardFrameSpec.THUMB_CORNER_DP * k).toFloat()
            }
            it.background = clip
            it.clipToOutline = true
            it.clipChildren = true
            it.clipToPadding = true
        }
        findViewById<ImageView>(R.id.ivFolderThumb)?.let { thumb ->
            val inset = if (imageMode && !transparentHole) dp(CardFrameSpec.THUMB_INSET_DP * k) else 0
            val params = thumb.layoutParams as? LayoutParams ?: LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
            params.width = LayoutParams.MATCH_PARENT
            params.height = LayoutParams.MATCH_PARENT
            params.setMargins(inset, inset, inset, inset)
            thumb.layoutParams = params
        }
        findViewById<View>(R.id.folderPlayBadge)?.let { badge ->
            val size = dp(26f * k)
            badge.layoutParams = (badge.layoutParams as? LayoutParams ?: LayoutParams(size, size)).apply {
                width = size
                height = size
                gravity = Gravity.CENTER
                leftMargin = 0
                topMargin = 0
            }
            badge.findViewById<View>(R.id.ivFolderPlayIcon)?.let { icon ->
                icon.layoutParams = icon.layoutParams.apply {
                    width = dp(16f * k)
                    height = dp(16f * k)
                }
            }
        }

        findViewById<ImageView>(R.id.ivCardFrame)?.let { place(it, RectF(0f, 0f, w.toFloat(), h.toFloat())) }

        listOf(R.id.ivFolderKind, R.id.ivFolderStatus).forEach { id ->
            findViewById<View>(id)?.let { icon ->
                // Preserve the parent's LinearLayout.LayoutParams; replacing these with
                // FrameLayout.LayoutParams crashes as soon as a completed row is measured.
                icon.layoutParams = icon.layoutParams.apply {
                    width = dp(14f * k)
                    height = dp(14f * k)
                    if (this is android.view.ViewGroup.MarginLayoutParams) {
                        marginEnd = dp(5f * k)
                    }
                }
            }
        }

        findViewById<View>(R.id.llFolderMetaRow)?.let { row ->
            val params = row.layoutParams
            if (params is ViewGroup.MarginLayoutParams) {
                params.topMargin = dp(2f * k)
                row.layoutParams = params
            }
        }
        findViewById<View>(R.id.folderStatusRow)?.let { row ->
            val params = row.layoutParams
            if (params is ViewGroup.MarginLayoutParams) {
                params.topMargin = dp(1f * k)
                row.layoutParams = params
            }
        }
        findViewById<View>(R.id.tvFolderOpenText)?.let { label ->
            val params = label.layoutParams
            if (params is ViewGroup.MarginLayoutParams) {
                params.marginStart = dp(6f * k)
                label.layoutParams = params
            }
        }

        findViewById<View>(R.id.folderTextColumn)?.let {
            val textRect = zone(CardFrameSpec.TEXT_L, 0f, CardFrameSpec.TEXT_R, 1f)
            val params = (it.layoutParams as? LayoutParams) ?: LayoutParams(textRect.width().roundToInt(), LayoutParams.WRAP_CONTENT)
            params.width = textRect.width().roundToInt().coerceAtLeast(1)
            params.height = LayoutParams.WRAP_CONTENT
            params.leftMargin = textRect.left.roundToInt()
            params.topMargin = 0
            params.gravity = Gravity.CENTER_VERTICAL or Gravity.LEFT
            it.layoutParams = params
        }

        val pill = zone(CardFrameSpec.PILL_L, CardFrameSpec.PILL_T, CardFrameSpec.PILL_R, CardFrameSpec.PILL_B)
        val hitPad = dp(6f)
        val pillHitHeight = maxOf(pill.height().roundToInt() + hitPad * 2, dp(44f))
        val hitTop = (pill.centerY() - pillHitHeight / 2f).roundToInt().coerceAtLeast(0)
        val hitLeft = (pill.left - hitPad).roundToInt().coerceAtLeast(0)
        val hitRight = (pill.right + hitPad).roundToInt().coerceAtMost(w)
        val hitBottom = (hitTop + pillHitHeight).coerceAtMost(h)
        val open = findViewById<View>(R.id.btnFolderOpen)
        place(open, RectF(hitLeft.toFloat(), hitTop.toFloat(), hitRight.toFloat(), hitBottom.toFloat()))
        val visual = findViewById<View>(R.id.folderOpenVisual)
        val visualLeft = (pill.left - hitLeft).roundToInt().coerceAtLeast(0)
        val visualTop = (pill.centerY() - pill.height() / 2f - hitTop).roundToInt().coerceAtLeast(0)
        val visualWidth = pill.width().roundToInt().coerceAtMost(hitRight - hitLeft)
        val visualHeight = pill.height().roundToInt().coerceAtMost(hitBottom - hitTop)
        val visualParams = (visual.layoutParams as? LayoutParams) ?: LayoutParams(visualWidth, visualHeight)
        visualParams.width = visualWidth.coerceAtLeast(1)
        visualParams.height = visualHeight.coerceAtLeast(1)
        visualParams.leftMargin = visualLeft
        visualParams.topMargin = visualTop
        visualParams.gravity = Gravity.TOP or Gravity.LEFT
        visual.layoutParams = visualParams

        findViewById<View>(R.id.oldFolderDivider)?.let {
            val x = (CardFrameSpec.TEXT_R + 0.035f) * w
            val bounds = RectF(x, h * 0.31f, x + dp(1f), h * 0.69f)
            place(it, bounds)
        }
        findViewById<View>(R.id.folderOpenContent)?.let { content ->
            content.scaleX = 1f
            content.scaleY = 1f
            val icon = content.findViewById<View>(R.id.ivOpenExternal)
            icon?.let { child ->
                child.layoutParams = child.layoutParams.apply {
                    width = dp(18f * k)
                    height = dp(18f * k)
                }
            }
        }
        findViewById<View>(R.id.folderOpenHighlight)?.let { highlight ->
            highlight.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                setColor(0x2EFFFFFF)
                cornerRadius = pill.height() / 2f
            }
        }
        requestLayout()
        invalidate()
    }

    private fun applyThumbnailClip() {
        val thumbLayer = findViewById<ViewGroup>(R.id.folderThumbLayer) ?: return
        thumbLayer.clipToOutline = true
        thumbLayer.clipChildren = true
        thumbLayer.clipToPadding = true
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        if (!CardFrameSpec.DEBUG_CARD_GUIDES || width <= 0 || height <= 0) return
        canvas.drawRect(width * CardFrameSpec.THUMB_L, height * CardFrameSpec.THUMB_T,
            width * CardFrameSpec.THUMB_R, height * CardFrameSpec.THUMB_B, guidePaint)
        canvas.drawRect(width * CardFrameSpec.TEXT_L, 0f,
            width * CardFrameSpec.TEXT_R, height.toFloat(), guidePaint)
        canvas.drawRect(width * CardFrameSpec.PILL_L, height * CardFrameSpec.PILL_T,
            width * CardFrameSpec.PILL_R, height * CardFrameSpec.PILL_B, guidePaint)
    }

    private fun dp(value: Float): Int = (value * density).roundToInt()
}
