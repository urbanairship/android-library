/* Copyright Airship and Contributors */
package com.urbanairship.android.layout.view

import android.content.Context
import android.content.pm.ApplicationInfo
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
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
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** How a container item's safe area handling places it against the insets it is handed. */
@OptIn(ExperimentalCoroutinesApi::class)
@Config(qualifiers = "mdpi", sdk = [34])
@RunWith(RobolectricTestRunner::class)
public class ContainerSafeAreaInsetsTest {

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
    }

    @After
    public fun tearDown() {
        Dispatchers.resetMain()
    }

    /** A full-width, 48pt-tall item pinned to the top, with [extra] item properties. */
    private fun item(extra: String = "") = """
        {
          "position": {"horizontal": "center", "vertical": "top"},
          "size": {"width": "100%", "height": 48}
          $extra,
          "view": {"type": "empty_view"}
        }
    """.trimIndent()

    private class Rig(val view: ContainerLayoutView, val model: ContainerLayoutModel)

    private fun rig(itemJson: String, rtl: Boolean = false): Rig {
        // A view only resolves a right-to-left direction in an app that declares RTL support.
        if (rtl) context.applicationInfo.flags = context.applicationInfo.flags or ApplicationInfo.FLAG_SUPPORTS_RTL
        val json = JsonValue.parseString("""{"type":"container","items":[$itemJson]}""").requireMap()
        val model = LayoutViewModel().getOrCreateModel(ViewInfo.viewInfoFromJson(json), mockEnv) as ContainerLayoutModel
        val view = model.createView(context, viewEnv, null) as ContainerLayoutView
        if (rtl) view.layoutDirection = View.LAYOUT_DIRECTION_RTL
        return Rig(view, model)
    }

    private fun Rig.dispatch(insets: Insets) {
        val windowInsets = WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.systemBars(), insets)
            .build()
        ViewCompat.dispatchApplyWindowInsets(view, windowInsets)
        layout()
    }

    private fun Rig.layout() {
        view.measure(
            View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(500, View.MeasureSpec.EXACTLY)
        )
        view.layout(0, 0, 300, 500)
    }

    private val insets = Insets.of(20, 50, 10, 34)

    @Test
    public fun testTheBooleanAloneRespectsEveryEdgeWhenFalse() {
        val rig = rig(item())
        rig.dispatch(insets)

        val frame = rig.view.getChildAt(0)
        assertEquals(50, frame.top)
        assertEquals(20, frame.left)
        assertEquals(290, frame.right)
    }

    @Test
    public fun testTheBooleanAlonePassesOnEveryEdgeWhenTrue() {
        val rig = rig(item(""","ignore_safe_area": true"""))
        rig.dispatch(insets)

        val frame = rig.view.getChildAt(0)
        assertEquals(0, frame.top)
        assertEquals(0, frame.left)
        assertEquals(300, frame.right)
    }

    @Test
    public fun testPerEdgeExtendsOnlyTheEdgesNotRespected() {
        val rig = rig(item(""","ignore_safe_area": false, "safe_area_insets": {"type": "per_edge", "top": "pass_on", "end": "pass_on"}"""))
        rig.dispatch(insets)

        val frame = rig.view.getChildAt(0)
        assertEquals(0, frame.top)
        assertEquals(20, frame.left)
        assertEquals(300, frame.right)
    }

    @Test
    public fun testSafeAreaInsetsWinOverTheBoolean() {
        val rig = rig(item(""","ignore_safe_area": true, "safe_area_insets": {"type": "per_edge", "bottom": "pass_on"}"""))
        rig.dispatch(insets)

        val frame = rig.view.getChildAt(0)
        assertEquals(50, frame.top)
        assertEquals(20, frame.left)
        assertEquals(290, frame.right)
    }

    @Test
    public fun testStartAndEndAreTheLeadingAndTrailingEdgesRightToLeft() {
        // The right edge leads in right-to-left, so ignoring `start` frees the right inset.
        val rig = rig(item(""","safe_area_insets": {"type": "per_edge", "start": "pass_on"}"""), rtl = true)
        rig.dispatch(insets)

        val frame = rig.view.getChildAt(0)
        assertEquals(20, frame.left)
        assertEquals(300, frame.right)
    }

    @Test
    public fun testTheTrailingEdgeIsTheLeftOneRightToLeft() {
        val rig = rig(item(""","safe_area_insets": {"type": "per_edge", "end": "ignore"}"""), rtl = true)
        rig.dispatch(insets)

        val frame = rig.view.getChildAt(0)
        assertEquals(0, frame.left)
        assertEquals(290, frame.right)
    }

    @Test
    public fun testTheBooleanRespectsTheSameEdgesAsAllRespectRightToLeft() {
        val boolean = rig(item(""","margin": {"start": 5}, "ignore_safe_area": false"""), rtl = true)
        val setting = rig(item(""","margin": {"start": 5}, "safe_area_insets": {"type": "all", "mode": "respect"}"""), rtl = true)
        boolean.dispatch(insets)
        setting.dispatch(insets)

        // The start margin sits on the right, inside the right inset.
        val frame = boolean.view.getChildAt(0)
        assertEquals(20, frame.left)
        assertEquals(285, frame.right)
        assertEquals(setting.view.getChildAt(0).left, frame.left)
        assertEquals(setting.view.getChildAt(0).right, frame.right)
    }

    /** A full-size item with [insets] or [ignoreSafeArea], holding a container whose own item respects the safe area. */
    private fun nested(insets: String?, ignoreSafeArea: Boolean = false) = """
        {
          "position": {"horizontal": "center", "vertical": "center"},
          "size": {"width": "100%", "height": "100%"},
          "ignore_safe_area": $ignoreSafeArea,
          ${insets?.let { """"safe_area_insets": $it,""" } ?: ""}
          "view": {
            "type": "container",
            "items": [{
              "position": {"horizontal": "center", "vertical": "top"},
              "size": {"width": "100%", "height": 48},
              "view": {"type": "empty_view"}
            }]
          }
        }
    """.trimIndent()

    private fun innerFrame(rig: Rig): View {
        val frame = rig.view.getChildAt(0) as ViewGroup
        val inner = frame.getChildAt(0) as ViewGroup
        return inner.getChildAt(0)
    }

    private fun innerTop(rig: Rig): Int = innerFrame(rig).top

    @Test
    public fun testPassOnAndIgnoreBothExtendTheFrameButOnlyPassOnHandsTheInsetToChildren() {
        val passOn = rig(nested("""{"type": "all", "mode": "pass_on"}"""))
        passOn.dispatch(insets)
        assertEquals(0, passOn.view.getChildAt(0).top)
        assertEquals(50, innerTop(passOn))

        val ignore = rig(nested("""{"type": "all", "mode": "ignore"}"""))
        ignore.dispatch(insets)
        assertEquals(0, ignore.view.getChildAt(0).top)
        assertEquals(0, innerTop(ignore))
    }

    /** A full-size item with [parentTop] on top, holding a `pass_on` item that holds a respecting one. */
    private fun threeLevels(parentTop: String) = """
        {
          "position": {"horizontal": "center", "vertical": "center"},
          "size": {"width": "100%", "height": "100%"},
          "safe_area_insets": {"type": "per_edge", "top": "$parentTop"},
          "view": {
            "type": "container",
            "items": [{
              "position": {"horizontal": "center", "vertical": "center"},
              "size": {"width": "100%", "height": "100%"},
              "safe_area_insets": {"type": "all", "mode": "pass_on"},
              "view": {
                "type": "container",
                "items": [{
                  "position": {"horizontal": "center", "vertical": "top"},
                  "size": {"width": "100%", "height": 48},
                  "view": {"type": "empty_view"}
                }]
              }
            }]
          }
        }
    """.trimIndent()

    private fun grandchildTop(rig: Rig): Int {
        val frame = rig.view.getChildAt(0) as ViewGroup
        val child = (frame.getChildAt(0) as ViewGroup).getChildAt(0) as ViewGroup
        val inner = child.getChildAt(0) as ViewGroup
        return inner.getChildAt(0).top
    }

    @Test
    public fun testPassOnCannotHandDownAnEdgeAnAncestorIgnored() {
        val rig = rig(threeLevels("ignore"))
        rig.dispatch(insets)

        assertEquals(0, rig.view.getChildAt(0).top)
        assertEquals(0, grandchildTop(rig))
    }

    @Test
    public fun testPassOnCannotHandDownAnEdgeAnAncestorRespected() {
        val rig = rig(threeLevels("respect"))
        rig.dispatch(insets)

        assertEquals(50, rig.view.getChildAt(0).top)
        assertEquals(0, grandchildTop(rig))
    }

    @Test
    public fun testPassOnBelowAPassOnAncestorHandsDownTheInset() {
        val rig = rig(threeLevels("pass_on"))
        rig.dispatch(insets)

        assertEquals(0, rig.view.getChildAt(0).top)
        assertEquals(50, grandchildTop(rig))
    }

    @Test
    public fun testRespectKeepsTheFrameInsideAndHandsChildrenNothing() {
        val respect = rig(nested("""{"type": "all", "mode": "respect"}"""))
        respect.dispatch(insets)

        assertEquals(50, respect.view.getChildAt(0).top)
        assertEquals(0, innerTop(respect))
    }

    @Test
    public fun testAnUnknownModeFallsBackToTheBoolean() {
        val rig = rig(item(""","ignore_safe_area": true, "safe_area_insets": {"type": "all", "mode": "bleed"}"""))
        rig.dispatch(insets)

        assertEquals(0, rig.view.getChildAt(0).top)
    }

    @Test
    public fun testAnUnknownTypeFallsBackToTheBoolean() {
        val rig = rig(item(""","ignore_safe_area": false, "safe_area_insets": {"type": "diagonal"}"""))
        rig.dispatch(insets)

        assertEquals(50, rig.view.getChildAt(0).top)
    }

    @Test
    public fun testAutoOnAnItemIsAbsentSoTheBooleanApplies() {
        val respect = rig(item(""","safe_area_insets": {"type": "auto"}"""))
        val passOn = rig(item(""","ignore_safe_area": true, "safe_area_insets": {"type": "auto"}"""))
        respect.dispatch(insets)
        passOn.dispatch(insets)

        assertEquals(50, respect.view.getChildAt(0).top)
        assertEquals(0, passOn.view.getChildAt(0).top)
    }

    @Test
    public fun testTheBooleanPassesOnLikeAllPassOnRightToLeft() {
        val boolean = rig(nested(null, ignoreSafeArea = true), rtl = true)
        val setting = rig(nested("""{"type": "all", "mode": "pass_on"}"""), rtl = true)
        boolean.dispatch(insets)
        setting.dispatch(insets)

        assertEquals(innerFrame(setting).left, innerFrame(boolean).left)
        assertEquals(innerFrame(setting).right, innerFrame(boolean).right)
        assertEquals(innerFrame(setting).top, innerFrame(boolean).top)
    }

    @Test
    public fun testAnItemReceivesInsetsOnce() {
        val rig = rig(item(""","ignore_safe_area": true"""))
        val itemView = (rig.view.getChildAt(0) as ViewGroup).getChildAt(0)
        val received = mutableListOf<Insets>()
        ViewCompat.setOnApplyWindowInsetsListener(itemView) { _, windowInsets ->
            received.add(windowInsets.getInsets(WindowInsetsCompat.Type.systemBars()))
            windowInsets
        }

        // Through a parent, as the window dispatches, so the container's own return value is forwarded too.
        val parent = FrameLayout(context).apply { addView(rig.view) }
        ViewCompat.dispatchApplyWindowInsets(
            parent,
            WindowInsetsCompat.Builder().setInsets(WindowInsetsCompat.Type.systemBars(), insets).build()
        )

        assertEquals(listOf(insets), received)
    }

    /** Bars on the top and bottom only, with a display cutout on the left. */
    private fun Rig.dispatchWithCutout() {
        val windowInsets = WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.systemBars(), Insets.of(0, 50, 0, 34))
            .setInsets(WindowInsetsCompat.Type.displayCutout(), Insets.of(30, 0, 0, 0))
            .build()
        ViewCompat.dispatchApplyWindowInsets(view, windowInsets)
        layout()
    }

    private fun innerLeft(rig: Rig): Int {
        val frame = rig.view.getChildAt(0) as ViewGroup
        val inner = frame.getChildAt(0) as ViewGroup
        return inner.getChildAt(0).left
    }

    @Test
    public fun testARespectingItemClearsTheDisplayCutout() {
        val rig = rig(item())
        rig.dispatchWithCutout()

        assertEquals(30, rig.view.getChildAt(0).left)
    }

    @Test
    public fun testPassOnHandsTheDisplayCutoutDown() {
        val passOn = rig(nested("""{"type": "all", "mode": "pass_on"}"""))
        passOn.dispatchWithCutout()
        assertEquals(0, passOn.view.getChildAt(0).left)
        assertEquals(30, innerLeft(passOn))

        val ignore = rig(nested("""{"type": "all", "mode": "ignore"}"""))
        ignore.dispatchWithCutout()
        assertEquals(0, innerLeft(ignore))
    }

    @Test
    public fun testInsetsThatArriveEmptyClearTheMarginsEarlierInsetsAdded() {
        val rig = rig(item())
        rig.dispatch(insets)
        assertEquals(50, rig.view.getChildAt(0).top)

        rig.dispatch(Insets.NONE)
        assertEquals(0, rig.view.getChildAt(0).top)
        assertEquals(0, rig.view.getChildAt(0).left)
    }

    @Test
    public fun testInsetsThatArriveConsumedClearNestedMarginsToo() {
        val rig = rig(nested("""{"type": "all", "mode": "pass_on"}"""))
        rig.dispatch(insets)
        assertEquals(50, innerTop(rig))

        ViewCompat.dispatchApplyWindowInsets(rig.view, WindowInsetsCompat.CONSUMED)
        rig.layout()
        assertEquals(0, innerTop(rig))
    }
}
