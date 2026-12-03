/* Copyright Airship and Contributors */
package com.urbanairship.android.layout.util

import android.graphics.Rect
import android.os.Build
import android.view.DisplayCutout
import android.view.WindowInsets
import androidx.core.graphics.Insets
import androidx.core.view.WindowInsetsCompat
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter

/**
 * Returns window insets with [bars] as the system bars and [cutout] as a platform display cutout,
 * as a notched device dispatches them on any API level from 28.
 *
 * Below API 30 `WindowInsetsCompat.Builder` can't set a cutout, so the platform insets are built directly.
 *
 * @param bars the system bar insets.
 * @param cutout the display cutout's safe insets.
 * @return the insets.
 */
@Suppress("DEPRECATION")
internal fun insetsWithCutout(bars: Insets, cutout: Insets): WindowInsetsCompat {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        return WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.systemBars(), bars)
            .setInsets(WindowInsetsCompat.Type.displayCutout(), cutout)
            .build()
    }
    val displayCutout = DisplayCutout(Rect(cutout.left, cutout.top, cutout.right, cutout.bottom), emptyList())
    val platform = if (Build.VERSION.SDK_INT == Build.VERSION_CODES.Q) {
        WindowInsets.Builder()
            .setSystemWindowInsets(bars.toPlatformInsets())
            .setStableInsets(bars.toPlatformInsets())
            .setDisplayCutout(displayCutout)
            .build()
    } else {
        val rect = Rect(bars.left, bars.top, bars.right, bars.bottom)
        ReflectionHelpers.callConstructor(
            WindowInsets::class.java,
            ClassParameter.from(Rect::class.java, rect),
            ClassParameter.from(Rect::class.java, Rect()),
            ClassParameter.from(Rect::class.java, rect),
            ClassParameter.from(Boolean::class.javaPrimitiveType, false),
            ClassParameter.from(Boolean::class.javaPrimitiveType, false),
            ClassParameter.from(DisplayCutout::class.java, displayCutout)
        )
    }
    return WindowInsetsCompat.toWindowInsetsCompat(platform)
}
