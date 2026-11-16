/* Copyright Airship and Contributors */

package com.urbanairship.automation.compose

import android.content.Context
import android.graphics.Rect
import android.view.View
import android.widget.FrameLayout
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toComposeRect
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.launch

/**
 * Hosts a [FrameLayout] in an [AndroidView], and scrolls Compose ancestors to show any view
 * inside it that takes focus.
 *
 * `AndroidView` doesn't pass a focused view's bounds on to Compose, so a `verticalScroll` or lazy
 * list parent would leave D-pad focus on a view it never scrolls to.
 *
 * @param modifier The modifier for the hosting [AndroidView].
 * @param onCreate Called once with the new frame.
 * @param onUpdate Called with the frame whenever the [AndroidView] updates.
 * @param onReset Called with the frame before the [AndroidView] is reused, or `null` to keep it from being reused.
 */
@Composable
internal fun FocusFollowingFrame(
    modifier: Modifier = Modifier,
    onCreate: (FrameLayout) -> Unit = {},
    onUpdate: (FrameLayout) -> Unit = {},
    onReset: ((FrameLayout) -> Unit)? = null
) {
    val bringIntoViewRequester = remember { BringIntoViewRequester() }
    val scope = rememberCoroutineScope()

    AndroidView(
        factory = { context -> FocusReportingFrameLayout(context).also(onCreate) },
        update = { frame ->
            // Not set in `factory`: a reused frame outlives the scope and requester remembered here.
            frame.onDescendantFocused = { bounds ->
                scope.launch { bringIntoViewRequester.bringIntoView(bounds.toComposeRect()) }
            }
            onUpdate(frame)
        },
        onReset = onReset,
        modifier = modifier.bringIntoViewRequester(bringIntoViewRequester)
    )
}

/**
 * A [FrameLayout] that reports the bounds of each descendant that takes focus.
 *
 * @param context The view context.
 */
internal class FocusReportingFrameLayout(context: Context) : FrameLayout(context) {

    /** Called with the focused descendant's bounds, in this layout's pixels. */
    var onDescendantFocused: ((Rect) -> Unit)? = null

    override fun requestChildFocus(child: View?, focused: View?) {
        super.requestChildFocus(child, focused)
        val target = focused ?: return
        val bounds = Rect()
        target.getDrawingRect(bounds)
        offsetDescendantRectToMyCoords(target, bounds)
        onDescendantFocused?.invoke(bounds)
    }
}
