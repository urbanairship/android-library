package com.urbanairship.android.layout.widget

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
