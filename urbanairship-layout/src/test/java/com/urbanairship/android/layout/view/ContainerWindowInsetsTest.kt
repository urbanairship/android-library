/* Copyright Airship and Contributors */
package com.urbanairship.android.layout.view

import android.content.Context
import android.content.pm.ApplicationInfo
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ApplicationProvider
import com.urbanairship.android.layout.environment.LayoutState
import com.urbanairship.android.layout.environment.ModelEnvironment
import com.urbanairship.android.layout.environment.ViewEnvironment
import com.urbanairship.android.layout.info.ViewInfo
import com.urbanairship.android.layout.model.ContainerLayoutModel
import com.urbanairship.android.layout.ui.LayoutViewModel
import com.urbanairship.json.JsonValue
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A container item's margins and children under window insets. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34]) // WindowInsetsCompat drops IME insets below API 30.
public class ContainerWindowInsetsTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    private val testDispatcher = StandardTestDispatcher()
    private val testScope = TestScope(testDispatcher)

    private val mockEnv: ModelEnvironment = mockk(relaxed = true) {
        every { layoutState } returns LayoutState.EMPTY
        every { layoutEvents } returns emptyFlow()
        every { modelScope } returns testScope
    }
    private val viewEnv: ViewEnvironment = mockk(relaxed = true) {
        every { isIgnoringSafeAreas } returns false
    }

    @Before
    public fun setUp() {
        Dispatchers.setMain(testDispatcher)
        // RTL never resolves unless the host app declares android:supportsRtl.
        context.applicationInfo.flags = context.applicationInfo.flags or ApplicationInfo.FLAG_SUPPORTS_RTL
    }

    @After
    public fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    public fun testSideInsetsLandOnTheirPhysicalEdgeInLtr() {
        val view = container()
        view.layoutDirection = View.LAYOUT_DIRECTION_LTR
        view.applyInsets(systemBars = Insets.of(LEFT_INSET, 0, RIGHT_INSET, 0))
        layout(view)

        val frame = view.getChildAt(0)
        assertEquals(MARGIN_START + LEFT_INSET, frame.left)
        assertEquals(SIZE - MARGIN_END - RIGHT_INSET, frame.right)
    }

    @Test
    public fun testSideInsetsLandOnTheirPhysicalEdgeInRtl() {
        val view = container()
        view.layoutDirection = View.LAYOUT_DIRECTION_RTL
        view.applyInsets(systemBars = Insets.of(LEFT_INSET, 0, RIGHT_INSET, 0))
        layout(view)

        val frame = view.getChildAt(0)
        assertEquals(MARGIN_END + LEFT_INSET, frame.left)
        assertEquals(SIZE - MARGIN_START - RIGHT_INSET, frame.right)
    }

    @Test
    public fun testSideInsetsFollowADirectionChange() {
        val view = container()
        val window = FakeWindow(context).apply {
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            addView(view)
        }
        window.applyInsets(systemBars = Insets.of(LEFT_INSET, 0, RIGHT_INSET, 0))
        layout(window)
        assertEquals(0, window.insetRequests)

        window.layoutDirection = View.LAYOUT_DIRECTION_RTL
        layout(window)
        // The platform resolves RTL properties in steps, each calling onRtlPropertiesChanged.
        assertTrue(window.insetRequests > 0)
        window.applyInsets(systemBars = Insets.of(LEFT_INSET, 0, RIGHT_INSET, 0))
        layout(window)

        val frame = view.getChildAt(0)
        assertEquals(MARGIN_END + LEFT_INSET, frame.left)
        assertEquals(SIZE - MARGIN_START - RIGHT_INSET, frame.right)
    }

    @Test
    public fun testItemsGetImeInsetsWithoutSystemBars() {
        val view = container()
        var received: WindowInsetsCompat? = null
        ViewCompat.setOnApplyWindowInsetsListener(view.getChildAt(0)) { _, insets ->
            received = insets
            insets
        }

        view.applyInsets(systemBars = Insets.NONE, ime = Insets.of(0, 0, 0, IME_HEIGHT))

        val insets = requireNotNull(received) { "the item frame got no insets" }
        assertEquals(IME_HEIGHT, insets.getInsets(WindowInsetsCompat.Type.ime()).bottom)
    }

    @Test
    public fun testMarginsResetWhenSystemBarsGoToZero() {
        val view = container()
        view.layoutDirection = View.LAYOUT_DIRECTION_LTR
        view.applyInsets(systemBars = Insets.of(LEFT_INSET, TOP_INSET, RIGHT_INSET, 0))
        layout(view)
        view.applyInsets(systemBars = Insets.NONE)
        layout(view)

        val lp = view.getChildAt(0).layoutParams as ConstraintLayout.LayoutParams
        assertEquals(MARGIN_START, lp.leftMargin)
        assertEquals(MARGIN_END, lp.rightMargin)
        assertEquals(0, lp.topMargin)
    }

    @Test
    public fun testNestedItemKeepsInsetsUnderAnIgnoringItem() {
        val outer = build(
            """
            {
              "type": "container",
              "items": [
                {
                  "position": {"horizontal": "center", "vertical": "center"},
                  "size": {"width": "100%", "height": "100%"},
                  "ignore_safe_area": true,
                  "view": {
                    "type": "container",
                    "items": [
                      {
                        "position": {"horizontal": "center", "vertical": "top"},
                        "size": {"width": "100%", "height": 50},
                        "view": {"type": "empty_view"}
                      }
                    ]
                  }
                }
              ]
            }
            """.trimIndent()
        )
        outer.applyInsets(systemBars = Insets.of(0, TOP_INSET, 0, 0))
        layout(outer)

        val inner = (outer.getChildAt(0) as ViewGroup).getChildAt(0) as ContainerLayoutView
        val lp = inner.getChildAt(0).layoutParams as ConstraintLayout.LayoutParams
        assertEquals(TOP_INSET, lp.topMargin)
    }

    @Test
    public fun testIgnoringItemGetsFullInsets() {
        val view = build(
            """
            {
              "type": "container",
              "items": [
                {
                  "position": {"horizontal": "center", "vertical": "center"},
                  "size": {"width": "100%", "height": "100%"},
                  "ignore_safe_area": true,
                  "view": {"type": "empty_view"}
                }
              ]
            }
            """.trimIndent()
        )
        val received = mutableListOf<WindowInsetsCompat>()
        ViewCompat.setOnApplyWindowInsetsListener(view.getChildAt(0)) { _, insets ->
            received.add(insets)
            insets
        }

        view.applyInsets(systemBars = Insets.of(0, TOP_INSET, 0, 0))

        assertEquals(1, received.size)
        assertEquals(TOP_INSET, received[0].getInsets(WindowInsetsCompat.Type.systemBars()).top)
    }

    private fun View.applyInsets(systemBars: Insets, ime: Insets = Insets.NONE) {
        val insets = WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.systemBars(), systemBars)
            .setInsets(WindowInsetsCompat.Type.ime(), ime)
            .build()
        ViewCompat.dispatchApplyWindowInsets(this, insets)
    }

    private fun layout(view: View) {
        val spec = View.MeasureSpec.makeMeasureSpec(SIZE, View.MeasureSpec.EXACTLY)
        view.measure(spec, spec)
        view.layout(0, 0, SIZE, SIZE)
    }

    private fun build(json: String): ContainerLayoutView {
        val info = ViewInfo.viewInfoFromJson(JsonValue.parseString(json).requireMap())
        val model = LayoutViewModel().getOrCreateModel(info, mockEnv) as ContainerLayoutModel
        return model.createView(context, viewEnv, null) as ContainerLayoutView
    }

    private fun container(): ContainerLayoutView {
        val json = JsonValue.parseString(
            """
            {
              "type": "container",
              "items": [
                {
                  "position": {"horizontal": "center", "vertical": "top"},
                  "size": {"width": "100%", "height": 50},
                  "margin": {"start": $MARGIN_START, "end": $MARGIN_END},
                  "view": {"type": "empty_view"}
                }
              ]
            }
            """.trimIndent()
        ).requireMap()
        val info = ViewInfo.viewInfoFromJson(json)
        val model = LayoutViewModel().getOrCreateModel(info, mockEnv) as ContainerLayoutModel
        return model.createView(context, viewEnv, null) as ContainerLayoutView
    }

    /** Counts `requestApplyInsets` calls from below, which a real window answers with a dispatch. */
    private class FakeWindow(context: Context) : FrameLayout(context) {
        var insetRequests = 0
            private set

        @Deprecated("Deprecated in Java")
        override fun requestFitSystemWindows() {
            insetRequests++
        }
    }

    private companion object {
        private const val SIZE = 400
        private const val MARGIN_START = 10
        private const val MARGIN_END = 20
        private const val LEFT_INSET = 40
        private const val RIGHT_INSET = 8
        private const val TOP_INSET = 24
        private const val IME_HEIGHT = 300
    }
}
