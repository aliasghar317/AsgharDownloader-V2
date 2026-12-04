package com.asghar.downloader.views

import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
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
    private var downChildId = View.NO_ID
    private var downX = 0f
    private var downY = 0f

    /**
     * Keep RadioGroup selection deterministic even on devices where its
     * custom two-column children don't receive the final click callback.
     * The normal child dispatch still runs first; on release the same row
     * under the original down point is explicitly checked as a safety net.
     */
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            val down = childUnder(ev.x.toInt(), ev.y.toInt())
            downChildId = down?.id ?: View.NO_ID
            downX = ev.x
            downY = ev.y
        }

        val handled = super.dispatchTouchEvent(ev)
        if (ev.actionMasked == MotionEvent.ACTION_UP) {
            val up = childUnder(ev.x.toInt(), ev.y.toInt())
            val travelX = ev.x - downX
            val travelY = ev.y - downY
            val tapSlop = 18f * resources.displayMetrics.density
            if (up is android.widget.RadioButton && up.isEnabled &&
                up.id == downChildId && travelX * travelX + travelY * travelY <= tapSlop * tapSlop) {
                // RadioGroup.check() updates the checked id used by the
                // download path; checking the actual button guarantees its
                // state_checked drawable refreshes immediately as well.
                check(up.id)
                up.isChecked = true
            }
            downChildId = View.NO_ID
            return handled || (up is android.widget.RadioButton)
        }
        if (ev.actionMasked == MotionEvent.ACTION_CANCEL) downChildId = View.NO_ID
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