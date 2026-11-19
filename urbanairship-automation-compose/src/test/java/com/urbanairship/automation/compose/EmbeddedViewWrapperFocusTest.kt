/* Copyright Airship and Contributors */

package com.urbanairship.automation.compose

import android.content.Context
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.ReusableContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.urbanairship.android.layout.ui.EmbeddedLayout
import io.mockk.every
import io.mockk.mockk
import junit.framework.TestCase.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
public class EmbeddedViewWrapperFocusTest {

    @get:Rule
    public val composeRule: ComposeContentTestRule = createComposeRule()

    private lateinit var scrollState: ScrollState
    private var shown by mutableStateOf<FakeLayout?>(null)

    @Test
    public fun testFocusInEmbeddedViewScrollsToFocusedView() {
        val first = FakeLayout("first")
        show(first)

        focus(first.bottomView)
        assertEquals(BOTTOM_VIEW_SCROLL, scrollState.value)
    }

    @Test
    public fun testFocusAfterViewReuseScrollsToFocusedView() {
        val first = FakeLayout("first")
        val second = FakeLayout("second")
        show(first)

        // A new instance under a new reuse key resets and reuses the same AndroidView.
        composeRule.runOnIdle { shown = second }
        composeRule.waitForIdle()

        focus(second.bottomView)
        assertEquals(BOTTOM_VIEW_SCROLL, scrollState.value)
    }

    private fun show(layout: FakeLayout) {
        shown = layout
        composeRule.setContent {
            scrollState = rememberScrollState()
            val density = LocalDensity.current
            Column(
                modifier = Modifier
                    .height(with(density) { VIEWPORT_PX.toDp() })
                    .verticalScroll(scrollState)
            ) {
                Spacer(Modifier.height(with(density) { ABOVE_VIEW_PX.toDp() }))
                val current = shown ?: return@Column
                ReusableContent(current.layout.viewInstanceId) {
                    EmbeddedViewWrapper(
                        embeddedId = EMBEDDED_ID,
                        embeddedLayout = current.layout,
                        embeddedSize = EmbeddedSize(
                            width = EmbeddedDimension(MATCH_PARENT, fill = true),
                            height = EmbeddedDimension(WRAP_CONTENT, fill = false)
                        ),
                        placeholder = null
                    )
                }
            }
        }
        composeRule.waitForIdle()
    }

    private fun focus(view: View) {
        composeRule.runOnUiThread { view.requestFocus() }
        composeRule.waitForIdle()
    }

    /** An [EmbeddedLayout] whose view is two focusable views, [GAP_PX] apart. */
    private inner class FakeLayout(instanceId: String) {
        lateinit var bottomView: View
        val layout: EmbeddedLayout = mockk {
            every { viewInstanceId } returns instanceId
            every { makeView(any(), any()) } answers { stackedViews(ApplicationProvider.getApplicationContext()) }
        }

        private fun stackedViews(context: Context): View {
            bottomView = focusableView(context)
            return LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(focusableView(context), LinearLayout.LayoutParams(MATCH_PARENT, ITEM_PX))
                addView(View(context), LinearLayout.LayoutParams(MATCH_PARENT, GAP_PX))
                addView(bottomView, LinearLayout.LayoutParams(MATCH_PARENT, ITEM_PX))
            }
        }
    }

    private fun focusableView(context: Context) = View(context).apply {
        isFocusable = true
        isFocusableInTouchMode = true
    }

    private companion object {
        const val EMBEDDED_ID = "test"
        const val VIEWPORT_PX = 300
        const val ABOVE_VIEW_PX = 1000
        const val ITEM_PX = 100
        const val GAP_PX = 400
        const val BOTTOM_VIEW_SCROLL = ABOVE_VIEW_PX + 2 * ITEM_PX + GAP_PX - VIEWPORT_PX
    }
}
