/* Copyright Airship and Contributors */
package com.urbanairship.android.layout.view

import android.graphics.Rect
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.urbanairship.android.layout.ModalPresentation
import com.urbanairship.android.layout.environment.LayoutState
import com.urbanairship.android.layout.environment.ModelEnvironment
import com.urbanairship.android.layout.environment.ViewEnvironment
import com.urbanairship.android.layout.info.LayoutInfo
import com.urbanairship.android.layout.ui.LayoutViewModel
import com.urbanairship.android.layout.util.ResourceUtils
import com.urbanairship.android.layout.util.TestActivityRule
import com.urbanairship.android.layout.util.WindowPixels
import com.urbanairship.android.layout.util.insetsWithCutout
import com.urbanairship.json.JsonValue
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkObject
import io.mockk.unmockkStatic
import java.time.Duration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Where a modal placement's frame lands in a 300x800 window, and what it hands its scene. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w300dp-h800dp-mdpi", sdk = [34])
public class ModalSafeAreaTest {

    @get:Rule
    internal val activities = TestActivityRule()

    private val testDispatcher = StandardTestDispatcher()
    private val testScope = TestScope(testDispatcher)

    private val viewEnv: ViewEnvironment = mockk(relaxed = true) {
        every { imageCache() } returns null
    }

    private val bars = Insets.of(20, 50, 10, 34)
    private val windowInsets = WindowInsetsCompat.Builder()
        .setInsets(WindowInsetsCompat.Type.systemBars(), bars)
        .build()

    @Before
    public fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher(testDispatcher.scheduler))
        mockkObject(ResourceUtils)
        every { ResourceUtils.getWindowPixels(any(), any()) } returns WindowPixels.of(300, 800, bars)
    }

    @After
    public fun tearDown() {
        unmockkObject(ResourceUtils)
        Dispatchers.resetMain()
    }

    /**
     * A modal whose placement has [fields], holding a container with one item that respects every
     * edge, [itemHeight] tall (or sized by [itemSize]) and pinned to [itemVertical], laid out under
     * [insets], which arrive after a first layout unless [insetsFirst].
     */
    private fun modal(
        fields: String,
        insets: WindowInsetsCompat = windowInsets,
        itemVertical: String = "top",
        itemHeight: Int = 48,
        itemSize: String = """"width": "100%", "height": $itemHeight""",
        insetsFirst: Boolean = false
    ): ModalView {
        val scene = """
            {"version": 1,
             "presentation": {"type": "modal", "default_placement": {$fields}},
             "view": {"type": "container", "items": [{
               "position": {"horizontal": "center", "vertical": "$itemVertical"},
               "size": {$itemSize},
               "view": {"type": "empty_view"}
             }]}}
        """.trimIndent()
        val layout = LayoutInfo(JsonValue.parseString(scene).optMap())
        val activity = activities.start()
        val environment = ModelEnvironment(
            layoutState = LayoutState.EMPTY,
            reporter = mockk(relaxUnitFun = true),
            actionsRunner = mockk(relaxUnitFun = true),
            displayTimer = mockk(relaxed = true),
            modelScope = testScope
        )
        val model = LayoutViewModel().getOrCreateModel(layout.view, environment)
        val view = ModalView(activity, model, layout.presentation as ModalPresentation, viewEnv)
        ViewCompat.setOnApplyWindowInsetsListener(view) { _, received -> view.applySafeArea(received, fitsDecor = false) }
        if (insetsFirst) ViewCompat.dispatchApplyWindowInsets(view, insets)
        activity.setContentView(FrameLayout(activity).apply {
            addView(view, FrameLayout.LayoutParams(300, 800))
        })
        settle()
        if (!insetsFirst) ViewCompat.dispatchApplyWindowInsets(view, insets)
        settle()
        return view
    }

    private fun settle() {
        repeat(4) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20))
            testDispatcher.scheduler.advanceUntilIdle()
        }
    }

    private fun bounds(view: View) = Rect(view.left, view.top, view.right, view.bottom)

    /** Returns the frame of the scene's one item, relative to the scene's container. */
    private fun item(modal: ModalView): View =
        (modal.descendants().filterIsInstance<ContainerLayoutView>().single()).getChildAt(0)

    private fun View.descendants(): Sequence<View> = sequence {
        yield(this@descendants)
        if (this@descendants is ViewGroup) (0 until childCount).forEach { yieldAll(getChildAt(it).descendants()) }
    }

    private val fullscreen = """"size": {"width": "100%", "height": "100%"}"""

    @Test
    public fun testTheBooleanFalseKeepsTheFrameInTheSafeAreaAndHandsNothing() {
        val modal = modal("""$fullscreen, "ignore_safe_area": false""")

        assertEquals(Rect(20, 50, 290, 766), bounds(modal.frameView))
        assertEquals(0, item(modal).top)
        assertEquals(Rect(0, 0, 300, 800), bounds(modal.shadeView))
    }

    @Test
    public fun testTheBooleanTrueFillsTheWindowAndHandsEveryInset() {
        val modal = modal("""$fullscreen, "ignore_safe_area": true""")

        assertEquals(Rect(0, 0, 300, 800), bounds(modal.frameView))
        assertEquals(50, item(modal).top)
        assertEquals(20, item(modal).left)
        assertEquals(290, item(modal).right)
    }

    @Test
    public fun testRespectInTheWindowMovesInOnlyTheSidesThatReachAnInset() {
        val fills = modal("""$fullscreen, "safe_area_insets": {"type": "all"}, "size_relative_to": {"type": "window"}""")
        assertEquals(Rect(20, 50, 290, 766), bounds(fills.frameView))
        assertEquals("the shade still covers the window", Rect(0, 0, 300, 800), bounds(fills.shadeView))

        val card = modal(""""size": {"width": "50%", "height": "50%"}, "safe_area_insets": {"type": "all"},
            "size_relative_to": {"type": "window"}""")
        assertEquals("centred in the window, clear of every inset", Rect(75, 200, 225, 600), bounds(card.frameView))
    }

    @Test
    public fun testRespectMovesInOnlyTheSideThatCrossesAnInset() {
        val modal = modal(""""size": {"width": "50%", "height": "90%"}, "safe_area_insets": {"type": "all"},
            "size_relative_to": {"type": "window"}""")

        assertEquals("the top moves in, the bottom stays", Rect(75, 50, 225, 760), bounds(modal.frameView))
    }

    @Test
    public fun testExplicitCascadeHandsTheFullInsetInTheWindowAndNothingInTheSafeArea() {
        val inWindow = modal("""$fullscreen, "safe_area_insets": {"type": "all", "mode": "cascade"},
            "size_relative_to": {"type": "window"}""")
        assertEquals(Rect(0, 0, 300, 800), bounds(inWindow.frameView))
        assertEquals(50, item(inWindow).top)

        val inSafeArea = modal("""$fullscreen, "safe_area_insets": {"type": "all", "mode": "cascade"}""")
        assertEquals(Rect(20, 50, 290, 766), bounds(inSafeArea.frameView))
        assertEquals(0, item(inSafeArea).top)
    }

    @Test
    public fun testIgnoreReachesTheWindowEdgesAndHandsNothing() {
        val modal = modal("""$fullscreen, "safe_area_insets": {"type": "all", "mode": "ignore"}, "size_relative_to": {"type": "window"}""")

        assertEquals(Rect(0, 0, 300, 800), bounds(modal.frameView))
        assertEquals(0, item(modal).top)
        assertEquals(0, item(modal).left)
    }

    @Test
    public fun testAnAutoHeightFrameIsCappedAtTheRespectedEdges() {
        for (fields in listOf(
            """"ignore_safe_area": false""",
            """"safe_area_insets": {"type": "all"}, "size_relative_to": {"type": "window"}"""
        )) {
            val modal = modal(""""size": {"width": "100%", "height": "auto"}, $fields""", itemHeight = 2000)

            assertEquals(fields, Rect(20, 50, 290, 766), bounds(modal.frameView))
        }
    }

    @Test
    public fun testAShortAutoHeightCardIsCentredInTheWindowAndKeepsItsDeclaredWidth() {
        val card = """"size": {"width": "90%", "height": "auto"}, "size_relative_to": {"type": "window"}"""

        val auto = modal("""$card, "safe_area_insets": {"type": "auto"}""", itemHeight = 82)
        assertEquals("a declared width isn't clipped for the safe area", Rect(15, 359, 285, 441), bounds(auto.frameView))

        val topRespected = modal("""$card, "safe_area_insets": {"type": "per_edge", "top": "respect",
            "bottom": "cascade", "start": "cascade", "end": "cascade"}""", itemHeight = 82)
        assertEquals("the cascaded bottom inset grows the content", Rect(15, 342, 285, 458), bounds(topRespected.frameView))
    }

    @Test
    public fun testAMinimumThatCrossesARespectedEdgeMovesInOnlyThatSide() {
        val topRespected = """"size_relative_to": {"type": "window"}, "safe_area_insets": {"type": "per_edge",
            "top": "respect", "bottom": "cascade", "start": "cascade", "end": "cascade"}"""

        val fixed = modal(""""size": {"width": "100%", "height": "auto", "min_height": 760}, $topRespected""")
        assertEquals("centred at its minimum, then the top moves in", Rect(0, 50, 300, 780), bounds(fixed.frameView))

        val full = modal(""""size": {"width": "100%", "height": "auto", "min_height": "100%"}, $topRespected""")
        assertEquals(Rect(0, 50, 300, 800), bounds(full.frameView))
    }

    @Test
    public fun testAMinimumNeverPushesTheFrameIntoARespectedInset() {
        val modal = modal(""""size": {"width": "100%", "height": "auto", "min_height": "100%"},
            "safe_area_insets": {"type": "all"}, "size_relative_to": {"type": "window"}""")

        assertEquals(Rect(20, 50, 290, 766), bounds(modal.frameView))
    }

    @Test
    public fun testAMinimumLargerThanTheRoomKeepsTheContentInsideTheFrame() {
        for (fields in listOf(
            """"ignore_safe_area": false""",
            """"safe_area_insets": {"type": "all"}, "size_relative_to": {"type": "window"}"""
        )) {
            val modal = modal(""""size": {"width": "100%", "height": "auto", "min_height": 760}, $fields""")
            val frame = modal.frameView as ViewGroup

            assertEquals(fields, Rect(20, 50, 290, 766), bounds(frame))
            assertEquals(fields, Rect(0, 0, frame.width, frame.height), bounds(frame.getChildAt(0)))
        }
    }

    @Test
    public fun testAutoOnAFullscreenModalInTheWindowHandsEveryInset() {
        val modal = modal("""$fullscreen, "safe_area_insets": {"type": "auto"}, "size_relative_to": {"type": "window"}""")

        assertEquals(Rect(0, 0, 300, 800), bounds(modal.frameView))
        assertEquals(50, item(modal).top)
        assertEquals(20, item(modal).left)
    }

    @Test
    public fun testAutoHandsOnlyTheInsetPastTheMargin() {
        val modal = modal("""$fullscreen, "safe_area_insets": {"type": "auto"}, "size_relative_to": {"type": "window"},
            "margin": {"top": 20, "bottom": 0, "start": 0, "end": 0}""")

        assertEquals(20, modal.frameView.top)
        assertEquals(30, item(modal).top)
    }

    @Test
    public fun testAutoOnACentredCardHandsOnlyHowFarItReachesIntoEachInset() {
        val modal = modal(""""size": {"width": "90%", "height": "auto"}, "safe_area_insets": {"type": "auto"},
            "size_relative_to": {"type": "window"}""")

        assertEquals(0, item(modal).top)
        assertEquals("15 from the left edge, under a 20 inset", 5, item(modal).left)
    }

    @Test
    public fun testAutoOnACentred99PercentModalIsNotClippedAndHandsItsOverlap() {
        val modal = modal(""""size": {"width": "100%", "height": "99%"}, "safe_area_insets": {"type": "auto"},
            "size_relative_to": {"type": "window"}""")

        assertEquals(Rect(0, 4, 300, 796), bounds(modal.frameView))
        assertEquals(46, item(modal).top)
        assertEquals(20, item(modal).left)
    }

    @Test
    public fun testAutoLaysTheSceneOutAgainWhenALayoutMovesTheFrameOutOfTheInset() {
        val modal = modal(""""size": {"width": "100%", "height": "99%"}, "safe_area_insets": {"type": "auto"},
            "size_relative_to": {"type": "window"}""")

        // Taller than the window the frame's size comes from, so the centred frame clears the top inset.
        // One pass by hand, since a later traversal would hide a relayout this pass left undone.
        modal.measure(
            View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(900, View.MeasureSpec.EXACTLY)
        )
        modal.layout(0, 0, 300, 900)

        assertEquals(Rect(0, 54, 300, 846), bounds(modal.frameView))
        assertEquals(0, item(modal).top)
        assertEquals(emptyList<View>(), modal.descendants().filter { it.isLayoutRequested }.toList())
    }

    @Test
    public fun testAutoResizesAnAutoHeightFrameToTheContentItsFirstLayoutsInsetsGive() {
        // A square item, so its height follows the width left after the side inset handed once the frame is placed.
        val modal = modal(
            """"size": {"width": "90%", "height": "auto"}, "safe_area_insets": {"type": "auto"},
               "size_relative_to": {"type": "window"}""",
            itemSize = """"width": "100%", "height": "auto", "aspect_ratio": 1""",
            insetsFirst = true
        )

        val item = item(modal)
        assertEquals(5, item.left)
        assertEquals(265, item.height)
        assertEquals(Rect(15, 268, 285, 533), bounds(modal.frameView))
        assertEquals(emptyList<View>(), modal.descendants().filter { it.isLayoutRequested }.toList())
    }

    @Test
    public fun testAutoOnACentred90PercentModalHandsOnlyThePartOfTheTopInsetItCovers() {
        val modal = modal(""""size": {"width": "100%", "height": "90%"}, "safe_area_insets": {"type": "auto"},
            "size_relative_to": {"type": "window"}""")

        assertEquals(Rect(0, 40, 300, 760), bounds(modal.frameView))
        assertEquals("40 from the top, under a 50 inset", 10, item(modal).top)
    }

    @Test
    public fun testAutoOnATopPinnedModalHandsTheTopOnly() {
        val modal = modal(""""size": {"width": "90%", "height": "auto"}, "position": {"horizontal": "center", "vertical": "top"},
            "safe_area_insets": {"type": "auto"}, "size_relative_to": {"type": "window"}""")

        assertEquals(0, modal.frameView.top)
        assertEquals(50, item(modal).top)
        assertEquals(5, item(modal).left)
    }

    @Test
    public fun testAutoOnABottomAnchoredAutoHeightModalReachesTheBottomAndHandsItDown() {
        val modal = modal(
            """"size": {"width": "80%", "height": "auto"}, "position": {"horizontal": "center", "vertical": "bottom"},
               "safe_area_insets": {"type": "auto"}, "size_relative_to": {"type": "window"}""",
            itemVertical = "bottom"
        )

        assertEquals(800, modal.frameView.bottom)
        val item = item(modal)
        assertEquals(34, (item.parent as View).height - item.bottom)
    }

    @Test
    public fun testPercentSizesFollowSizeRelativeTo() {
        val half = """"size": {"width": "50%", "height": "50%"}"""

        assertEquals(150, modal("""$half, "size_relative_to": {"type": "window"}""").frameView.width)
        assertEquals(135, modal("""$half, "size_relative_to": {"type": "safe_area"}""").frameView.width)
        assertEquals(150, modal("""$half, "ignore_safe_area": true""").frameView.width)
        assertEquals(135, modal(half).frameView.width)
    }

    @Test
    public fun testARespectingModalClearsTheDisplayCutout() {
        val withCutout = WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.systemBars(), Insets.of(0, 50, 0, 34))
            .setInsets(WindowInsetsCompat.Type.displayCutout(), Insets.of(30, 0, 0, 0))
            .build()

        val respect = modal("""$fullscreen, "ignore_safe_area": false""", withCutout)
        assertEquals(30, respect.frameView.left)

        val cascade = modal("""$fullscreen, "ignore_safe_area": true""", withCutout)
        assertEquals(0, cascade.frameView.left)
        assertEquals(30, item(cascade).left)
    }

    @Test
    @Config(sdk = [28, 29, 30, 34])
    public fun testARespectingModalHandsItsItemsNoDisplayCutout() {
        val notched = insetsWithCutout(Insets.of(0, 50, 0, 34), Insets.of(0, 50, 0, 0))
        // Below API 30 a view's insets read the cutout from the window's root insets.
        mockkStatic(ViewCompat::class)
        try {
            every { ViewCompat.getRootWindowInsets(any()) } returns notched
            val modal = modal("""$fullscreen, "ignore_safe_area": false""", notched)

            assertEquals(50, modal.frameView.top)
            assertEquals(0, item(modal).top)
        } finally {
            unmockkStatic(ViewCompat::class)
        }
    }

    @Test
    public fun testTheKeyboardIsClearedButNotHandedDown() {
        val withKeyboard = WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.systemBars(), bars)
            .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, 300))
            .build()
        val modal = modal("""$fullscreen, "ignore_safe_area": true""", withKeyboard, itemVertical = "bottom")

        assertEquals(500, modal.frameView.bottom)
        val item = item(modal)
        assertTrue("the navigation bar is behind the keyboard", (item.parent as View).height == item.bottom)
    }
}
