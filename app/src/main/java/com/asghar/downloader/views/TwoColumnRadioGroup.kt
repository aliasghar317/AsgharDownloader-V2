package com.asghar.downloader.views

import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.widget.RadioGroup

/**
 * A [RadioGroup] that lays its children out in TWO columns instead of one.
 *
 * The reference design of the quality card puts the seven options side by
 * side: the first half of the options (4K Video, 1080p HD, 720p HD) in the
 * left column and the rest (480p, 360p, 240p, MP3 Audio) in the right one,
 * paired row by row. A plain RadioGroup can only stack its children in a
 * single line, and the quality selection code needs a real RadioGroup
 * (addView / check / setOnCheckedChangeListener), so the two-column look is
 * produced here by measuring and placing the children by hand.
 *
 * The number of children in the left column is half of the total (rounded
 * down), which is exactly the split of the reference for seven options:
 * three on the left and four on the right. When the settings file changes
 * the list of qualities, the split follows the new count automatically.
 *
 * Because an odd number of options leaves the right column one longer than
 * the left one, the loop below runs over the LONGER of the two columns and
 * simply skips whichever side has no child in its last row. An earlier
 * version walked only the left column, so with seven options the last child
 * of the right column - the MP3 Audio row - was measured for nothing and
 * never placed, and the option disappeared from the screen.
 */
class TwoColumnRadioGroup @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : RadioGroup(context, attrs) {

    private var leftCount = 0
    private var downX = 0f
    private var downY = 0f
    private var hasDown = false

    /**
     * Keep selection deterministic for the custom-placed RadioButtons.
     * Coordinates are captured BEFORE normal dispatch because ViewGroup may
     * offset the MotionEvent while forwarding it to a child. The release
     * point is then hit-tested in this group's own coordinate space, even if
     * the child callback or framework hit rectangle misses the touch.
     */
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        val action = ev.actionMasked
        val eventX = ev.x
        val eventY = ev.y
        if (action == MotionEvent.ACTION_DOWN) {
            downX = eventX
            downY = eventY
            hasDown = true
        }

        val handled = super.dispatchTouchEvent(ev)
        if (action == MotionEvent.ACTION_UP) {
            val hit = childUnder(eventX.toInt(), eventY.toInt())
            val dx = eventX - downX
            val dy = eventY - downY
            val tapSlop = 28f * resources.displayMetrics.density
            if (hasDown && hit is android.widget.RadioButton && hit.isEnabled &&
                dx * dx + dy * dy <= tapSlop * tapSlop) {
                // This is the same checked id read by startSelectedDownload().
                check(hit.id)
                hit.isChecked = true
            }
            hasDown = false
            return handled || (hit is android.widget.RadioButton)
        }
        if (action == MotionEvent.ACTION_CANCEL) hasDown = false
        return handled
    }

    /**
     * The option whose placed rectangle covers a point, or null. The group
     * places its children by hand, so the hit test walks the placed rows
     * itself instead of relying on the framework helper.
     */
    private fun childUnder(x: Int, y: Int): android.view.View? {
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (x >= c.left && x < c.right && y >= c.top && y < c.bottom) return c
        }
        return null
    }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val n = childCount
        if (n <= 1) {
            super.onMeasure(widthSpec, heightSpec)
            return
        }
        leftCount = n / 2
        val rightCount = n - leftCount
        // The taller of the two columns decides how many rows there are.
        val rows = maxOf(leftCount, rightCount)

        val totalWidth = MeasureSpec.getSize(widthSpec)
        val columnWidth = totalWidth / 2
        val widthMode = MeasureSpec.getMode(widthSpec)
        // Each option is given the WHOLE width of its column, and not merely
        // room for its own letters. Measuring with AT_MOST made every option
        // only as wide as its text, so the empty part of the column belonged
        // to nothing and a tap there did not select anything.
        val childWidthSpec = when (widthMode) {
            MeasureSpec.EXACTLY, MeasureSpec.AT_MOST ->
                MeasureSpec.makeMeasureSpec(columnWidth, MeasureSpec.EXACTLY)
            else -> MeasureSpec.makeMeasureSpec(columnWidth, MeasureSpec.UNSPECIFIED)
        }
        val childHeightSpec = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)

        val heights = IntArray(n)
        for (i in 0 until n) {
            val child = getChildAt(i)
            child.measure(childWidthSpec, childHeightSpec)
            heights[i] = child.measuredHeight
        }

        // Every row is as tall as its taller side.
        var height = paddingTop + paddingBottom
        for (row in 0 until rows) {
            val hLeft = if (row < leftCount) heights[row] else 0
            val hRight = if (row < rightCount) heights[leftCount + row] else 0
            height += maxOf(hLeft, hRight)
        }
        setMeasuredDimension(totalWidth, height)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val n = childCount
        if (n <= 1) {
            super.onLayout(changed, l, t, r, b)
            return
        }
        if (leftCount == 0) leftCount = n / 2
        val rightCount = n - leftCount
        val rows = maxOf(leftCount, rightCount)

        // Keep the 4K and HD chips on the left column aligned to the same
        // vertical guide: use the longest left label's natural badge start.
        val sharedBadgeStart = (0 until leftCount)
            .mapNotNull { getChildAt(it) as? QualityRadioButton }
            .filter { it.hasTextBadge }
            .maxOfOrNull { it.naturalBadgeStart() }
        for (i in 0 until n) {
            val option = getChildAt(i) as? QualityRadioButton ?: continue
            option.setBadgeStartOverride(
                if (i < leftCount && option.hasTextBadge) sharedBadgeStart else null
            )
        }

        val columnWidth = (r - l - paddingLeft - paddingRight) / 2
        var y = paddingTop
        for (row in 0 until rows) {
            // Either side may be missing in the last row of an odd count.
            val left = if (row < leftCount) getChildAt(row) else null
            val rightIndex = leftCount + row
            val right = if (rightIndex < n) getChildAt(rightIndex) else null

            val rowHeight = maxOf(left?.measuredHeight ?: 0, right?.measuredHeight ?: 0)

            if (left != null) {
                val top = y + (rowHeight - left.measuredHeight) / 2
                left.layout(
                    paddingLeft, top,
                    paddingLeft + left.measuredWidth, top + left.measuredHeight
                )
            }
            if (right != null) {
                val top = y + (rowHeight - right.measuredHeight) / 2
                right.layout(
                    paddingLeft + columnWidth, top,
                    paddingLeft + columnWidth + right.measuredWidth, top + right.measuredHeight
                )
            }
            y += rowHeight
        }
    }
}