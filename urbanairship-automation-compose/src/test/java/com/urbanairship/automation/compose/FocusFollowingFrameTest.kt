/* Copyright Airship and Contributors */

package com.urbanairship.automation.compose

import android.content.Context
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import junit.framework.TestCase.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
public class FocusFollowingFrameTest {

    @get:Rule
    public val composeRule: ComposeContentTestRule = createComposeRule()

    private lateinit var scrollState: ScrollState
    private lateinit var topView: View
    private lateinit var bottomView: View

    @Before
    public fun setUp() {
        composeRule.setContent {
            scrollState = rememberScrollState()
            val density = LocalDensity.current
            Column(
                modifier = Modifier
                    .height(with(density) { VIEWPORT_PX.toDp() })
                    .verticalScroll(scrollState)
            ) {
                Spacer(Modifier.height(with(density) { ABOVE_FRAME_PX.toDp() }))
                FocusFollowingFrame(onCreate = { frame ->
                    frame.layoutParams = FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
                    frame.addView(stackedViews(frame.context))
                })
            }
        }
    }

    @Test
    public fun testFocusBelowViewportScrollsToFocusedView() {
        focus(topView)
        assertEquals(ABOVE_FRAME_PX + ITEM_PX - VIEWPORT_PX, scrollState.value)
    }

    @Test
    public fun testFocusMovingWithinFrameScrollsToNewView() {
        focus(topView)
        focus(bottomView)
        assertEquals(ABOVE_FRAME_PX + 2 * ITEM_PX + GAP_PX - VIEWPORT_PX, scrollState.value)
    }

    private fun focus(view: View) {
        composeRule.runOnUiThread { view.requestFocus() }
        composeRule.waitForIdle()
    }

    /** Two focusable views, [GAP_PX] apart, so a viewport can't show both. */
    private fun stackedViews(context: Context): View {
        topView = focusableView(context)
        bottomView = focusableView(context)
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(topView, LinearLayout.LayoutParams(MATCH_PARENT, ITEM_PX))
            addView(View(context), LinearLayout.LayoutParams(MATCH_PARENT, GAP_PX))
            addView(bottomView, LinearLayout.LayoutParams(MATCH_PARENT, ITEM_PX))
        }
    }

    private fun focusableView(context: Context) = View(context).apply {
        isFocusable = true
        isFocusableInTouchMode = true
    }

    private companion object {
        const val VIEWPORT_PX = 300
        const val ABOVE_FRAME_PX = 1000
        const val ITEM_PX = 100
        const val GAP_PX = 400
    }
}
