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
 * @property autoReached under `auto`, the edges the placement reaches by anchoring or filling an
 * axis, which decide what it hands down before its frame is laid out; null otherwise.
 * @hide
 */
@RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
public data class PlacementSafeArea internal constructor(
    val sizeRelativeTo: SizeRelativeTo,
    val modes: SafeAreaInsets.Edges,
    internal val autoReached: ReachedEdges? = null
) {

    /** True when the placement's `safe_area_insets` is `auto`. */
    internal val isAuto: Boolean get() = autoReached != null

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
     * `respect` and `ignore` hand nothing. `cascade` hands the part of the inset the region doesn't
     * already clear, `max(0, inset - regionOffset)`: the whole inset in the window region, nothing in
     * the safe-area region.
     *
     * Under `auto` each `cascade` edge hands how far the laid-out frame reaches into its inset,
     * `max(0, inset - frameDistance)`: a centred 99%-tall modal in an 844-pixel window with a
     * 50-pixel status bar sits 4 pixels from the top and hands down 46. Before the frame is laid
     * out, only the edges it reaches hand down, `max(0, inset - regionOffset - margin)`.
     *
     * @param received the safe-area insets the placement received.
     * @param marginPx the placement's margin on each physical edge, in pixels.
     * @param isRtl whether the placement lays out right-to-left, which decides the side of start and end.
     * @param frameDistance the laid-out frame's distance from each physical edge of the region
     * [received] is measured from, in pixels, or null before the frame is laid out; read only under
     * `auto`. A frame past an edge hands that edge's whole inset, never more.
     * @return the insets on each physical edge.
     */
    internal fun handed(received: Insets, marginPx: Insets, isRtl: Boolean, frameDistance: Insets?): Insets {
        val cascaded = modes.cascadedOf(received, isRtl)
        val reached = autoReached ?: return minus(cascaded, regionOffset(received))
        if (frameDistance != null) return minus(cascaded, frameDistance)
        return minus(reached.asCascade().cascadedOf(cascaded, isRtl), Insets.add(regionOffset(received), marginPx))
    }

    internal companion object {

        /**
         * Returns how a placement treats the safe area.
         *
         * A [safeAreaInsets] wins over [ignoreSafeArea]; without one, `true` passes on
         * every edge and `false` respects them all. [sizeRelativeTo] defaults to the window for
         * `true` and to the safe area otherwise.
         *
         * Under `auto` every edge passes on, and the frame is laid out as declared, except the free
         * edges of an axis sized to its content (`auto`, not set by an aspect ratio), which are
         * respected: padding there would grow the frame further into the inset. A centred `auto`
         * height respects the top and bottom; pinned to the top, it passes on the top.
         *
         * @param ignoreSafeArea the placement's `ignore_safe_area`.
         * @param safeAreaInsets the placement's `safe_area_insets`, or null when absent.
         * @param sizeRelativeTo the placement's `size_relative_to`, or null when absent.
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
                SafeAreaInsets.Auto ->
                    PlacementSafeArea(region, autoModes(size, position), reachedEdges(size, position))
                null -> PlacementSafeArea(region, SafeAreaInsets.of(ignoreSafeArea))
            }
        }

        /**
         * Returns the edges a placement reaches: the edges it is anchored to, and both edges of an
         * axis it fills (`100%` on that axis, no max below `100%`, and no aspect ratio).
         *
         * @param size the placement's declared size.
         * @param position the placement's position; null is centred on both axes.
         * @return whether the placement reaches each logical edge.
         */
        fun reachedEdges(size: ConstrainedSize, position: Position?): ReachedEdges {
            val fillsWidth = fills(size.width, size.maxWidth, size.aspectRatio)
            val fillsHeight = fills(size.height, size.maxHeight, size.aspectRatio)
            return ReachedEdges(
                top = fillsHeight || position?.vertical == VerticalPosition.TOP,
                bottom = fillsHeight || position?.vertical == VerticalPosition.BOTTOM,
                start = fillsWidth || position?.horizontal == HorizontalPosition.START,
                end = fillsWidth || position?.horizontal == HorizontalPosition.END
            )
        }

        private fun autoModes(size: ConstrainedSize, position: Position?): SafeAreaInsets.Edges {
            fun mode(growsWithContent: Boolean, anchored: Boolean) =
                if (growsWithContent && !anchored) SafeAreaMode.RESPECT else SafeAreaMode.CASCADE
            val fitsRatio = size.aspectRatio != null && size.width.isAuto != size.height.isAuto
            val autoHeight = size.height.isAuto && !fitsRatio
            val autoWidth = size.width.isAuto && !fitsRatio
            return SafeAreaInsets.Edges(
                top = mode(autoHeight, position?.vertical == VerticalPosition.TOP),
                bottom = mode(autoHeight, position?.vertical == VerticalPosition.BOTTOM),
                start = mode(autoWidth, position?.horizontal == HorizontalPosition.START),
                end = mode(autoWidth, position?.horizontal == HorizontalPosition.END)
            )
        }

        /** Returns [insets] less [less] on each edge, where a negative [less] counts as 0 so nothing grows past its inset. */
        private fun minus(insets: Insets, less: Insets): Insets = Insets.of(
            (insets.left - less.left.coerceAtLeast(0)).coerceAtLeast(0),
            (insets.top - less.top.coerceAtLeast(0)).coerceAtLeast(0),
            (insets.right - less.right.coerceAtLeast(0)).coerceAtLeast(0),
            (insets.bottom - less.bottom.coerceAtLeast(0)).coerceAtLeast(0)
        )

        private fun fills(
            dimension: Size.Dimension,
            max: ConstrainedSize.ConstrainedDimension?,
            aspectRatio: Double?
        ): Boolean = aspectRatio == null &&
            dimension.isPercent && dimension.getFloat() == 1f &&
            (max == null || (max.isPercent() && max.getFloat() >= 1f))
    }
}

/** Whether a placement reaches each logical edge of its region; see [PlacementSafeArea.reachedEdges]. */
internal data class ReachedEdges(val top: Boolean, val bottom: Boolean, val start: Boolean, val end: Boolean) {

    /** Returns `cascade` on each reached edge and `respect` on the others. */
    fun asCascade(): SafeAreaInsets.Edges {
        fun mode(reached: Boolean) = if (reached) SafeAreaMode.CASCADE else SafeAreaMode.RESPECT
        return SafeAreaInsets.Edges(top = mode(top), bottom = mode(bottom), start = mode(start), end = mode(end))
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
