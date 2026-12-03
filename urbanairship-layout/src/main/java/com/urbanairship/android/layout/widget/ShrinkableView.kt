package com.urbanairship.android.layout.widget

import android.view.View

/**
 * Interface for Views that support shrinking when placed in a container that doesn't have enough
 * room to fit all child content.
 */
internal interface ShrinkableView {

    /** Returns whether or not this view should be considered for shrinking. */
    fun isShrinkable(): Boolean

    /**
     * Returns whether this view can give up room along one axis when it is shrunk.
     *
     * @param horizontal true for the width, false for the height.
     * @return whether the view can be made smaller along that axis; [isShrinkable] unless overridden.
     */
    fun isShrinkable(horizontal: Boolean): Boolean = isShrinkable()
}

/**
 * Returns whether this view, held by a shrinkable wrapper, can give up room along one axis.
 *
 * A wrapper that answers from its own flag alone would offer an axis its content can't give, such
 * as the height of a horizontal scroll.
 *
 * @param horizontal true for the width, false for the height.
 * @return the view's own per-axis answer, or true for a view that isn't a [ShrinkableView].
 */
internal fun View.shrinksAlong(horizontal: Boolean): Boolean =
    (this as? ShrinkableView)?.isShrinkable(horizontal) != false
