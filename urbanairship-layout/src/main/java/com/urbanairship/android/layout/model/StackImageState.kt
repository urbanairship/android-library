/* Copyright Airship and Contributors */
package com.urbanairship.android.layout.model

import android.content.Context
import com.urbanairship.android.layout.environment.ThomasState
import com.urbanairship.android.layout.info.LocalizedContentDescription
import com.urbanairship.android.layout.info.StackImage
import com.urbanairship.android.layout.info.StackItemInfo
import com.urbanairship.android.layout.util.resolveContentDescription

/**
 * The items and description a [StackImage] shows for one state.
 *
 * @property items The items to draw, bottom first.
 * @property contentDescription The plain description, if any.
 * @property localizedContentDescription The localized description, if any.
 */
internal data class StackImageState(
    val items: List<StackItemInfo>?,
    val contentDescription: String? = null,
    val localizedContentDescription: LocalizedContentDescription? = null
) {
    /**
     * Returns the description to announce, preferring the plain description over the localized one.
     *
     * @param context The context that resolves localized string resources.
     * @return The description, or `null` if neither is set.
     */
    fun resolveContentDescription(context: Context): String? =
        context.resolveContentDescription(contentDescription, localizedContentDescription)
}

/**
 * Returns the items and description this view shows for [state], applying its `view_overrides`.
 *
 * @param state The current state, or `null` before any state arrives, which selects the declared values.
 * @return The resolved items and description.
 */
internal fun StackImage.resolveState(state: ThomasState?): StackImageState {
    if (state == null) {
        return StackImageState(items, contentDescription, localizedContentDescription)
    }

    val overriddenDescription = state.resolveOptional(overrides = viewOverrides?.contentDescription)
    val overriddenLocalized = state.resolveOptional(overrides = viewOverrides?.localizedContentDescription)
    // A matching description override replaces both declared ones, so neither declared field can hide it.
    val isOverridden = overriddenDescription != null || overriddenLocalized != null

    return StackImageState(
        items = state.resolveOptional(overrides = viewOverrides?.items, default = items),
        contentDescription = if (isOverridden) overriddenDescription else contentDescription,
        localizedContentDescription = if (isOverridden) overriddenLocalized else localizedContentDescription
    )
}
