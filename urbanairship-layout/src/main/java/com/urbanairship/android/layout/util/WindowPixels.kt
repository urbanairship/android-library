/* Copyright Airship and Contributors */
package com.urbanairship.android.layout.util

import androidx.core.graphics.Insets

/**
 * A window's size in pixels, with and without its unsafe area (system bars and display cutout).
 *
 * @property width the whole window's width.
 * @property height the whole window's height.
 * @property safeWidth the width left after the unsafe area.
 * @property safeHeight the height left after the unsafe area.
 */
internal data class WindowPixels(
    val width: Int,
    val height: Int,
    val safeWidth: Int,
    val safeHeight: Int
) {

    /** Returns [width], or [safeWidth] unless [ignoreSafeArea]. */
    fun width(ignoreSafeArea: Boolean): Int = if (ignoreSafeArea) width else safeWidth

    /** Returns [height], or [safeHeight] unless [ignoreSafeArea]. */
    fun height(ignoreSafeArea: Boolean): Int = if (ignoreSafeArea) height else safeHeight

    companion object {

        /**
         * Returns a window of [width] by [height] whose safe area is what [unsafe] leaves.
         *
         * @param width the whole window's width.
         * @param height the whole window's height.
         * @param unsafe the unsafe area's insets on each edge of that window.
         * @return the window's size with and without the unsafe area.
         */
        fun of(width: Int, height: Int, unsafe: Insets): WindowPixels = WindowPixels(
            width = width,
            height = height,
            safeWidth = (width - unsafe.left - unsafe.right).coerceAtLeast(0),
            safeHeight = (height - unsafe.top - unsafe.bottom).coerceAtLeast(0)
        )
    }
}
