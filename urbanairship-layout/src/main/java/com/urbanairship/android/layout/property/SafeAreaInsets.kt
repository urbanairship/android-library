/* Copyright Airship and Contributors */
package com.urbanairship.android.layout.property

import android.os.Build
import androidx.annotation.RestrictTo
import androidx.core.graphics.Insets
import androidx.core.view.WindowInsetsCompat
import com.urbanairship.json.JsonException
import com.urbanairship.json.JsonMap
import com.urbanairship.json.JsonValue
import com.urbanairship.json.requireField

/** The window inset types that make up the safe area: the system bars and the display cutout. */
internal val SAFE_AREA_TYPES: Int
    get() = WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()

/**
 * Returns the safe-area inset on each physical edge: the system bars and the display cutout these
 * insets were dispatched with.
 *
 * Below API 30 `getInsets(displayCutout())` reads the window's root cutout whenever the insets were
 * wrapped with a view, which would bring back a cutout an ancestor zeroed.
 *
 * @return the safe-area insets.
 */
internal fun WindowInsetsCompat.safeAreaInsets(): Insets {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) return getInsets(SAFE_AREA_TYPES)
    val cutout = displayCutout?.let {
        Insets.of(it.safeInsetLeft, it.safeInsetTop, it.safeInsetRight, it.safeInsetBottom)
    } ?: Insets.NONE
    return Insets.max(getInsets(WindowInsetsCompat.Type.systemBars()), cutout)
}

/**
 * Returns a copy of these insets whose [safeAreaInsets] are exactly [insets].
 *
 * Below API 30 the builder can't write a display cutout, so [insets] travel in the system bars and
 * the cutout is consumed.
 *
 * @param insets the safe-area inset on each physical edge.
 * @return the insets to dispatch.
 */
internal fun WindowInsetsCompat.withSafeArea(insets: Insets): WindowInsetsCompat {
    val built = WindowInsetsCompat.Builder(this).setInsets(SAFE_AREA_TYPES, insets).build()
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) built else built.consumeDisplayCutout()
}

/**
 * What a frame does with one edge's unsafe area.
 *
 * @property RESPECT the frame stays out of it and hands its children nothing for the edge.
 * @property CASCADE the frame may extend under it and hands its children the inset it received.
 * @property IGNORE the frame may extend under it and hands its children nothing for the edge.
 * @hide
 */
@RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
public enum class SafeAreaMode(internal val value: String) {
    RESPECT("respect"),
    CASCADE("cascade"),
    IGNORE("ignore");

    internal companion object {
        /**
         * Returns the mode named [value].
         *
         * @param value the JSON string naming the mode.
         * @return the matching mode.
         * @throws JsonException if [value] isn't a string naming a known mode.
         */
        @Throws(JsonException::class)
        fun from(value: JsonValue): SafeAreaMode {
            val content = value.requireString()
            return entries.firstOrNull { it.value == content }
                ?: throw JsonException("Unknown SafeAreaMode value: $value")
        }
    }
}

/**
 * A `safe_area_insets` setting.
 *
 * @hide
 */
@RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
public sealed class SafeAreaInsets {

    /**
     * A fixed mode for each edge.
     *
     * [start] and [end] are the leading and trailing edges, so they swap sides in a right-to-left
     * layout.
     */
    public data class Edges(
        val top: SafeAreaMode = SafeAreaMode.RESPECT,
        val bottom: SafeAreaMode = SafeAreaMode.RESPECT,
        val start: SafeAreaMode = SafeAreaMode.RESPECT,
        val end: SafeAreaMode = SafeAreaMode.RESPECT
    ) : SafeAreaInsets() {

        /** True when at least one edge may extend under its unsafe area. */
        val extendsUnderAnyEdge: Boolean
            get() = listOf(top, bottom, start, end).any { it != SafeAreaMode.RESPECT }

        /**
         * Returns [insets] kept on the respected edges and zeroed on the others.
         *
         * @param insets the inset on each physical edge.
         * @param isRtl whether the layout is right-to-left, so [start] is the right edge.
         * @return [insets] with every edge that isn't `respect` zeroed.
         */
        internal fun respectedOf(insets: Insets, isRtl: Boolean): Insets =
            keep(insets, isRtl) { it == SafeAreaMode.RESPECT }

        /**
         * Returns [insets] kept on the `cascade` edges and zeroed on the others.
         *
         * @param insets the inset on each physical edge.
         * @param isRtl whether the layout is right-to-left, so [start] is the right edge.
         * @return [insets] with every edge that isn't `cascade` zeroed.
         */
        internal fun cascadedOf(insets: Insets, isRtl: Boolean): Insets =
            keep(insets, isRtl) { it == SafeAreaMode.CASCADE }

        /**
         * Returns the mode of the physical left edge, which is [end] in a right-to-left layout.
         *
         * @param isRtl whether the layout is right-to-left.
         * @return the left edge's mode.
         */
        internal fun left(isRtl: Boolean): SafeAreaMode = if (isRtl) end else start

        /**
         * Returns the mode of the physical right edge, which is [start] in a right-to-left layout.
         *
         * @param isRtl whether the layout is right-to-left.
         * @return the right edge's mode.
         */
        internal fun right(isRtl: Boolean): SafeAreaMode = if (isRtl) start else end

        private fun keep(insets: Insets, isRtl: Boolean, test: (SafeAreaMode) -> Boolean): Insets = Insets.of(
            if (test(left(isRtl))) insets.left else 0,
            if (test(top)) insets.top else 0,
            if (test(right(isRtl))) insets.right else 0,
            if (test(bottom)) insets.bottom else 0
        )

        internal companion object {
            private const val KEY_TYPE = "type"
            private const val KEY_MODE = "mode"
            private const val KEY_TOP = "top"
            private const val KEY_BOTTOM = "bottom"
            private const val KEY_START = "start"
            private const val KEY_END = "end"
            private const val TYPE_ALL = "all"
            private const val TYPE_PER_EDGE = "per_edge"

            /**
             * Returns the `all` or `per_edge` setting in [json], or null when absent.
             *
             * A missing `mode` is `respect`; `per_edge` requires all four edges.
             *
             * @param json the `safe_area_insets` value, or null when absent.
             * @return the setting, or null.
             */
            @Throws(JsonException::class)
            fun fromJson(json: JsonValue?): Edges? {
                val map = json?.requireMap() ?: return null
                return when (val type = map.requireField<String>(KEY_TYPE)) {
                    TYPE_ALL -> mode(map, KEY_MODE).let { Edges(it, it, it, it) }
                    TYPE_PER_EDGE -> Edges(
                        top = SafeAreaMode.from(map.requireField(KEY_TOP)),
                        bottom = SafeAreaMode.from(map.requireField(KEY_BOTTOM)),
                        start = SafeAreaMode.from(map.requireField(KEY_START)),
                        end = SafeAreaMode.from(map.requireField(KEY_END))
                    )
                    else -> throw JsonException("Unknown safe_area_insets type: $type")
                }
            }

            /** Returns the mode at [key], respect when missing. */
            private fun mode(map: JsonMap, key: String): SafeAreaMode =
                map[key]?.let(SafeAreaMode::from) ?: SafeAreaMode.RESPECT
        }
    }

    /** Modes a placement decides per edge from its declared position and size. */
    public object Auto : SafeAreaInsets()

    /** @hide */
    @RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
    public companion object {
        private const val KEY_TYPE = "type"
        private const val TYPE_AUTO = "auto"

        /**
         * Returns the modes `ignore_safe_area: [ignore]` means: every edge passes on, or every
         * edge is respected.
         *
         * @param ignore the `ignore_safe_area` value, false when absent.
         * @return the same mode on all four edges.
         */
        @JvmStatic
        public fun of(ignore: Boolean): Edges = all(if (ignore) SafeAreaMode.CASCADE else SafeAreaMode.RESPECT)

        private fun all(mode: SafeAreaMode) = Edges(mode, mode, mode, mode)

        /**
         * Returns a placement's setting in [json]: `auto`, or the `all` and `per_edge` an item also
         * takes. Null when absent.
         *
         * @param json the `safe_area_insets` value, or null when absent.
         * @return the setting, or null.
         */
        @JvmStatic
        @Throws(JsonException::class)
        public fun fromJson(json: JsonValue?): SafeAreaInsets? {
            val map = json?.requireMap() ?: return null
            return if (map.requireField<String>(KEY_TYPE) == TYPE_AUTO) Auto else Edges.fromJson(json)
        }
    }
}

/**
 * The region a placement's percent sizes, min and max sizes, position and margin resolve in.
 *
 * @hide
 */
@RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
public enum class SizeRelativeTo(internal val value: String) {
    /** The whole window. */
    WINDOW("window"),

    /** The window less its safe-area insets. */
    SAFE_AREA("safe_area");

    /** @hide */
    @RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
    public companion object {
        /**
         * Returns the region in a `size_relative_to` value, or null when absent.
         *
         * @param json the `size_relative_to` value, or null when absent.
         * @return the region, or null.
         */
        @JvmStatic
        @Throws(JsonException::class)
        public fun fromJson(json: JsonValue?): SizeRelativeTo? {
            val type = json?.requireMap()?.requireField<String>("type") ?: return null
            return entries.firstOrNull { it.value == type }
                ?: throw JsonException("Unknown size_relative_to type: $type")
        }
    }
}
