/* Copyright Airship and Contributors */
package com.urbanairship.android.layout.model

import com.urbanairship.android.layout.property.PlacementSafeArea
import com.urbanairship.android.layout.property.SafeAreaInsets
import com.urbanairship.android.layout.property.SizeRelativeTo
import com.urbanairship.json.JsonMap

/**
 * Safe area on a device is usually the area of the nub/status bar and
 * sometimes the navigation on the bottom.
 *
 * In order to use safe area, the banner or modal placement has to first
 * ignore it in order for the safe area insets to be available. The insets are
 * then passed to the children until it's consumed by a layout view.
 *
 * A linear layout will consume the insets (resetting them to 0) and draw itself in
 * the safe area.
 *
 * A container view will allow each child to handle the insets. If safe are is ignored,
 * the insets will be available to child view. If they are not ignored, the insets will be consumed
 * and applied, as margins for the child.
 *
 * Other view wrappers like the controllers and scroll view will just pass insets to the wrapped view.
 * @hide
 */
internal interface SafeAreaAware {
    /**
     * Returns whether the frame may extend under any edge's unsafe area.
     *
     * @return true when at least one edge is `cascade` or `ignore`.
     */
    fun extendsUnderAnyEdge(): Boolean = safeArea.modes.extendsUnderAnyEdge

    /** The region the placement is sized in and each edge's mode. */
    val safeArea: PlacementSafeArea

    companion object {
        fun ignoreSafeAreaFromJson(json: JsonMap): Boolean =
            json.opt("ignore_safe_area").getBoolean(false)

        fun safeAreaInsetsFromJson(json: JsonMap): SafeAreaInsets? =
            SafeAreaInsets.fromJson(json["safe_area_insets"])

        fun sizeRelativeToFromJson(json: JsonMap): SizeRelativeTo? =
            SizeRelativeTo.fromJson(json["size_relative_to"])
    }
}
