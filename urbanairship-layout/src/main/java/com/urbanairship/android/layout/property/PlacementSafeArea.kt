/* Copyright Airship and Contributors */
package com.urbanairship.android.layout.property

import android.content.Context
import androidx.annotation.RestrictTo
import androidx.core.graphics.Insets
import com.urbanairship.android.layout.util.ResourceUtils

/**
 * How a modal or banner placement treats the safe area: the region it is sized in and what each
 * edge does with its inset.
 *
 * @property sizeRelativeTo the region the placement's sizes, position and margin resolve in.
 * @property modes each edge's mode, with `auto` already decided from the placement's geometry.
 * @property isAuto whether [modes] came from `auto`, whose `pass_on` edges also subtract the margin
 * from what they hand down.
 * @hide
 */
@RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
public data class PlacementSafeArea internal constructor(
    val sizeRelativeTo: SizeRelativeTo,
    val modes: SafeAreaInsets.Edges,
    val isAuto: Boolean = false
) {

    /** True when the region is the whole window. */
    internal val isWindow: Boolean get() = sizeRelativeTo == SizeRelativeTo.WINDOW

    /**
     * Returns the region's distance from each window edge.
     *
     * @param insets the safe-area insets on each edge.
     * @return none for the window region, [insets] for the safe-area region.
     */
    internal fun regionOffset(insets: Insets): Insets = if (isWindow) Insets.NONE else insets

    /**
     * Returns what each edge hands the placement's scene.
     *
     * `respect` and `ignore` hand nothing. `pass_on` hands the part of the inset the region doesn't
     * already clear, `max(0, inset - regionOffset)`: the whole inset in the window region, nothing in
     * the safe-area region. Under `auto` it also subtracts the margin, `max(0, inset - regionOffset - margin)`.
     *
     * @param received the safe-area insets the placement received.
     * @param marginPx the placement's margin on each physical edge, in pixels; subtracted only under `auto`.
     * @param isRtl whether the placement lays out right-to-left, which decides the side of start and end.
     * @return the insets on each physical edge.
     */
    internal fun handed(received: Insets, marginPx: Insets, isRtl: Boolean): Insets {
        val passed = modes.passedOnOf(received, isRtl)
        val region = regionOffset(received)
        val margin = if (isAuto) marginPx else Insets.NONE
        return Insets.of(
            (passed.left - region.left - margin.left).coerceAtLeast(0),
            (passed.top - region.top - margin.top).coerceAtLeast(0),
            (passed.right - region.right - margin.right).coerceAtLeast(0),
            (passed.bottom - region.bottom - margin.bottom).coerceAtLeast(0)
        )
    }

    internal companion object {

        /**
         * Returns how a placement treats the safe area.
         *
         * A recognized [safeAreaInsets] wins over [ignoreSafeArea]; without one, `true` passes on
         * every edge and `false` respects them all. [sizeRelativeTo] defaults to the window for
         * `true` and to the safe area otherwise.
         *
         * Under `auto`, an edge the placement reaches passes on and the others are respected. It
         * reaches an edge it is anchored to, and both edges of an axis it fills: `100%` on that
         * axis, no max below `100%`, and no aspect ratio. A centred `90%` card reaches none; a
         * `100%`-wide banner at the top reaches the top, start and end.
         *
         * @param ignoreSafeArea the placement's `ignore_safe_area`.
         * @param safeAreaInsets the placement's `safe_area_insets`, or null when absent or not understood.
         * @param sizeRelativeTo the placement's `size_relative_to`, or null when absent or not understood.
         * @param size the placement's declared size.
         * @param position the placement's position; null is centred on both axes.
         * @return the resolved handling.
         */
        fun resolve(
            ignoreSafeArea: Boolean,
            safeAreaInsets: SafeAreaInsets?,
            sizeRelativeTo: SizeRelativeTo?,
            size: ConstrainedSize,
            position: Position?
        ): PlacementSafeArea {
            val region = sizeRelativeTo
                ?: if (ignoreSafeArea) SizeRelativeTo.WINDOW else SizeRelativeTo.SAFE_AREA
            return when (safeAreaInsets) {
                is SafeAreaInsets.Edges -> PlacementSafeArea(region, safeAreaInsets)
                SafeAreaInsets.Auto -> PlacementSafeArea(region, autoModes(size, position), isAuto = true)
                null -> PlacementSafeArea(region, SafeAreaInsets.of(ignoreSafeArea))
            }
        }

        private fun autoModes(size: ConstrainedSize, position: Position?): SafeAreaInsets.Edges {
            val fillsWidth = fills(size.width, size.maxWidth, size.aspectRatio)
            val fillsHeight = fills(size.height, size.maxHeight, size.aspectRatio)
            fun mode(reached: Boolean) = if (reached) SafeAreaMode.PASS_ON else SafeAreaMode.RESPECT
            return SafeAreaInsets.Edges(
                top = mode(fillsHeight || position?.vertical == VerticalPosition.TOP),
                bottom = mode(fillsHeight || position?.vertical == VerticalPosition.BOTTOM),
                start = mode(fillsWidth || position?.horizontal == HorizontalPosition.START),
                end = mode(fillsWidth || position?.horizontal == HorizontalPosition.END)
            )
        }

        private fun fills(
            dimension: Size.Dimension,
            max: ConstrainedSize.ConstrainedDimension?,
            aspectRatio: Double?
        ): Boolean = aspectRatio == null &&
            dimension.isPercent && dimension.getFloat() == 1f &&
            (max == null || (max.isPercent() && max.getFloat() >= 1f))
    }
}

/**
 * Returns the margin on each physical edge in pixels, with start and end placed by layout direction.
 *
 * @param context the context whose density converts the margin.
 * @param isRtl whether start is the right edge.
 * @return the margin in pixels, or none for a null margin.
 */
internal fun Margin?.toPhysicalPx(context: Context, isRtl: Boolean): Insets {
    if (this == null) return Insets.NONE
    val start = ResourceUtils.dpToPx(context, start).toInt()
    val end = ResourceUtils.dpToPx(context, end).toInt()
    return Insets.of(
        if (isRtl) end else start,
        ResourceUtils.dpToPx(context, top).toInt(),
        if (isRtl) start else end,
        ResourceUtils.dpToPx(context, bottom).toInt()
    )
}
