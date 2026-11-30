package com.urbanairship.android.layout.property

import com.urbanairship.json.JsonException
import com.urbanairship.json.JsonValue
import com.urbanairship.json.optionalField
import com.urbanairship.json.optionalList
import com.urbanairship.json.requireField

public data class Shadow(
    val androidShadow: ElevationShadow?,
    val boxShadow: BoxShadow? = null
) {

    public companion object {
        @Throws(JsonException::class)
        public fun fromJson(json: JsonValue): Shadow {
            val map = json.requireMap()
            return Shadow(
                androidShadow = map["android_shadow"]?.let { ElevationShadow.fromJson(it) },
                boxShadow = map["box_shadow"]?.let { BoxShadow.fromJson(it) }
            )
        }

        /**
         * Returns the shadow of the first selector in a `{ "selectors": [...] }` object that
         * targets Android or no platform, or `null` when none does.
         *
         * @param json The object holding the `selectors` list.
         * @return The selected shadow, or `null`.
         */
        @Throws(JsonException::class)
        internal fun fromSelectorsJson(json: JsonValue): Shadow? {
            return json.optMap()
                .optionalList("selectors")
                ?.map(ShadowSelector::fromJson)
                ?.firstOrNull { it.platform == null || it.platform == Platform.ANDROID }
                ?.shadow
        }
    }

    public data class ElevationShadow(
        val color: Color, val elevation: Float
    ) {
        public companion object {
            @Throws(JsonException::class)
            public fun fromJson(json: JsonValue): ElevationShadow {
                val map = json.requireMap()
                return ElevationShadow(
                    color = Color.fromJson(map.requireField("color")),
                    elevation = map.requireField("elevation")
                )
            }
        }
    }

    /**
     * A CSS-style outer shadow: the view's shape grown by [radius], blurred by [blurRadius] and
     * moved by the offsets, all in dp.
     */
    public data class BoxShadow(
        val color: Color,
        val radius: Float,
        val blurRadius: Float,
        val offsetX: Float = 0f,
        val offsetY: Float = 0f
    ) {
        public companion object {
            @Throws(JsonException::class)
            public fun fromJson(json: JsonValue): BoxShadow {
                val map = json.requireMap()
                return BoxShadow(
                    color = Color.fromJson(map.requireField("color")),
                    radius = map.requireField("radius"),
                    blurRadius = map.requireField("blur_radius"),
                    offsetX = map.optionalField<Float>("offset_x") ?: 0f,
                    offsetY = map.optionalField<Float>("offset_y") ?: 0f
                )
            }
        }
    }
}
