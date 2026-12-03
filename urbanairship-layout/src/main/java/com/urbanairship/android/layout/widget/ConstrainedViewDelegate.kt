/* Copyright Airship and Contributors */
package com.urbanairship.android.layout.widget

import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.view.ViewGroup.MarginLayoutParams
import com.urbanairship.android.layout.property.ConstrainedSize
import com.urbanairship.android.layout.property.ConstrainedSize.ConstrainedDimension
import com.urbanairship.android.layout.property.ConstrainedSize.ConstrainedDimensionType
import com.urbanairship.android.layout.util.ResourceUtils.dpToPx
import java.lang.ref.WeakReference
import kotlin.math.max

public class ConstrainedViewDelegate internal constructor(
    view: View,
    private val size: ConstrainedSize
) {

    private val weakView = WeakReference(view)

    public fun interface ChildMeasurer {
        public fun measureChild(child: View, widthMeasureSpec: Int, heightMeasureSpec: Int)
    }

    public fun interface Measurable {
        public fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int)
    }

    public fun onMeasure(
        widthMeasureSpec: Int,
        heightMeasureSpec: Int,
        childMeasurer: ChildMeasurer,
        superMeasurer: Measurable
    ) {
        var widthMeasureSpec = widthMeasureSpec
        var heightMeasureSpec = heightMeasureSpec
        val view = weakView.get() ?: return

        val widthSize = MeasureSpec.getSize(widthMeasureSpec)
        val heightSize = MeasureSpec.getSize(heightMeasureSpec)

        var maxWidth = 0
        var maxHeight = 0

        val wrapContentWidth = view.layoutParams.width == ViewGroup.LayoutParams.WRAP_CONTENT
        val wrapContentHeight = view.layoutParams.height == ViewGroup.LayoutParams.WRAP_CONTENT

        if (!wrapContentWidth) {
            maxWidth = widthSize
        }

        if (!wrapContentHeight) {
            maxHeight = heightSize
        }

        if (wrapContentWidth || wrapContentHeight) {
            if (view is ViewGroup) {
                val viewGroup = view
                for (i in 0..<viewGroup.childCount) {
                    val child = viewGroup.getChildAt(i)
                    childMeasurer.measureChild(child, widthMeasureSpec, heightMeasureSpec)
                    val lp = child.layoutParams as MarginLayoutParams
                    if (wrapContentWidth) {
                        maxWidth = max(maxWidth, child.measuredWidth + lp.leftMargin + lp.rightMargin)
                    }
                    if (wrapContentHeight) {
                        maxHeight = max( maxHeight, child.getMeasuredHeight() + lp.topMargin + lp.bottomMargin)
                    }
                }
            }

            // Children are measured inside this view's padding, so the sizes gathered above
            // exclude it. Add it back before constraining, or the view ends up exactly as
            // large as its content and then squeezes the child by the padding when it lays
            // out (e.g. a border stroke, which is applied as padding on the view).
            //
            // An `auto` length is the content plus the border, not the content with the border
            // eaten out of it -- which is also how iOS sizes it, where a placement border is a
            // `padding(strokeWidth)` wrapped around the content once it has been measured.
            if (wrapContentWidth) {
                maxWidth += view.paddingLeft + view.paddingRight
            }
            if (wrapContentHeight) {
                maxHeight += view.paddingTop + view.paddingBottom
            }

            val margins = view.layoutParams as? MarginLayoutParams
            val widthMargins = margins?.let { it.leftMargin + it.rightMargin } ?: 0
            val heightMargins = margins?.let { it.topMargin + it.bottomMargin } ?: 0
            val constrainedWidth = constrainDimension(size.minWidth, size.maxWidth, widthMeasureSpec, maxWidth, widthMargins)
            val constrainedHeight = constrainDimension(size.minHeight, size.maxHeight, heightMeasureSpec, maxHeight, heightMargins)

            widthMeasureSpec = MeasureSpec.makeMeasureSpec(constrainedWidth, MeasureSpec.EXACTLY)
            heightMeasureSpec = MeasureSpec.makeMeasureSpec(constrainedHeight, MeasureSpec.EXACTLY)
        }

        superMeasurer.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    /**
     * Returns [measuredMaxSize] held between [min] and [max].
     *
     * A percentage bound is a share of the spec, and the frame's own [margins] come out of that share
     * where the parent offered its room: `min_height: 50%` with 20 above and below in an 800 parent is
     * 360. An exact spec is the view's own length, its margins already out.
     *
     * @param min the lower bound, if any.
     * @param max the upper bound, if any.
     * @param measureSpec the spec the parent offered along this axis.
     * @param measuredMaxSize the length the content asks for.
     * @param margins the frame's margins along this axis, in pixels.
     * @return the bounded length, in pixels.
     */
    private fun constrainDimension(
        min: ConstrainedDimension?, max: ConstrainedDimension?, measureSpec: Int, measuredMaxSize: Int, margins: Int
    ): Int {
        val view = weakView.get() ?: return measuredMaxSize
        val specSize = MeasureSpec.getSize(measureSpec)
        val isExact = MeasureSpec.getMode(measureSpec) == MeasureSpec.EXACTLY
        val outsideSpec = if (isExact) 0 else margins

        var constrainedDimension = measuredMaxSize
        if (min != null) {
            val minSize = when (min.type) {
                ConstrainedDimensionType.PERCENT -> if (specSize > 0) share(specSize, min, outsideSpec) else Int.MIN_VALUE
                ConstrainedDimensionType.ABSOLUTE -> dpToPx(view.context, min.getInt()).toInt()
            }

            // An exact size the parent already resolved wins over the minimum, or the content outgrows the view.
            val reachableMin = if (isExact) minOf(minSize, specSize) else minSize
            if (constrainedDimension < reachableMin) {
                constrainedDimension = reachableMin
            }
        }
        if (max != null) {
            val maxSize = when (max.type) {
                ConstrainedDimensionType.PERCENT -> if (specSize > 0) share(specSize, max, outsideSpec) else Int.MAX_VALUE
                ConstrainedDimensionType.ABSOLUTE -> dpToPx(view.context, max.getInt()).toInt()
            }

            if (constrainedDimension > maxSize) {
                constrainedDimension = maxSize
            }
        }
        return constrainedDimension
    }

    private fun share(specSize: Int, bound: ConstrainedDimension, margins: Int): Int =
        ((specSize * bound.getFloat()).toInt() - margins).coerceAtLeast(0)
}
