/* Copyright Airship and Contributors */
package com.urbanairship.android.layout.ui

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.urbanairship.android.layout.BannerPresentation
import com.urbanairship.android.layout.environment.LayoutState
import com.urbanairship.android.layout.environment.ModelEnvironment
import com.urbanairship.android.layout.environment.ViewEnvironment
import com.urbanairship.android.layout.info.LayoutInfo
import com.urbanairship.android.layout.util.ResourceUtils
import com.urbanairship.android.layout.util.TestActivityRule
import com.urbanairship.android.layout.util.WindowPixels
import com.urbanairship.android.layout.util.insetsWithCutout
import com.urbanairship.android.layout.view.ContainerLayoutView
import com.urbanairship.android.layout.widget.ConstrainedFrameLayout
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** How a banner placement keeps clear of the safe area, sizes itself, and what it hands its scene. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "mdpi", sdk = [34])
public class ThomasBannerSafeAreaTest {

    @get:Rule
    internal val activities = TestActivityRule()

    private val testDispatcher = StandardTestDispatcher()
    private val testScope = TestScope(testDispatcher)

    private val viewEnv: ViewEnvironment = mockk(relaxed = true) {
        every { isIgnoringSafeAreas } returns false
        every { imageCache() } returns null
    }

    private val bars = Insets.of(20, 50, 10, 34)
    private val windowInsets = WindowInsetsCompat.Builder()
        .setInsets(WindowInsetsCompat.Type.systemBars(), bars)
        .build()

    @Before
    public fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher(testDispatcher.scheduler))
        mockkStatic(ViewCompat::class)
        every { ViewCompat.getRootWindowInsets(any()) } returns windowInsets
        mockkObject(ResourceUtils)
        every { ResourceUtils.getWindowPixels(any(), any()) } returns WindowPixels.of(300, 800, bars)
    }

    @After
    public fun tearDown() {
        unmockkObject(ResourceUtils)
        unmockkStatic(ViewCompat::class)
        Dispatchers.resetMain()
    }

    /**
     * A banner at [horizontal] and [vertical] whose placement has [fields], holding a container
     * whose one item respects every edge, that the host dispatches [received] to.
     *
     * The banner sits in a host that starts [hostTopInset] pixels below the window's top and
     * [hostLeftInset] from its left, and ends [hostBottomInset] pixels above the window's bottom.
     * Unless [dispatchAfterLayout] is false, the host dispatches [received] again once laid out.
     */
    private fun banner(
        fields: String,
        received: WindowInsetsCompat = windowInsets,
        horizontal: String = "center",
        vertical: String = "top",
        size: String = """{"width": "100%", "height": "auto"}""",
        rtl: Boolean = false,
        hostBottomInset: Int = 0,
        hostTopInset: Int = 0,
        hostLeftInset: Int = 0,
        dispatchAfterLayout: Boolean = true
    ): ThomasBannerView {
        val scene = """
            {"version": 1,
             "presentation": {"type": "banner",
               "default_placement": {"size": $size,
                 "position": {"horizontal": "$horizontal", "vertical": "$vertical"}
                 ${if (fields.isEmpty()) "" else ", $fields"}}},
             "view": {"type": "container", "items": [{
               "position": {"horizontal": "center", "vertical": "top"},
               "size": {"width": "100%", "height": 48},
               "view": {"type": "empty_view"}
             }]}}
        """.trimIndent()
        val layout = LayoutInfo(JsonValue.parseString(scene).optMap())
        val activity = activities.start { it.setTheme(android.R.style.Theme_Material_Light_NoActionBar) }
        // A view only resolves a right-to-left direction in an app that declares RTL support.
        if (rtl) activity.applicationInfo.flags = activity.applicationInfo.flags or ApplicationInfo.FLAG_SUPPORTS_RTL
        val environment = ModelEnvironment(
            layoutState = LayoutState.EMPTY,
            reporter = mockk(relaxUnitFun = true),
            actionsRunner = mockk(relaxUnitFun = true),
            displayTimer = mockk(relaxed = true),
            modelScope = testScope
        )
        val model = LayoutViewModel().getOrCreateModel(layout.view, environment)
        val banner = ThomasBannerView(activity, model, layout.presentation as BannerPresentation, viewEnv)
        activity.setContentView(FrameLayout(activity).apply {
            if (rtl) layoutDirection = View.LAYOUT_DIRECTION_RTL
            setPadding(hostLeftInset, hostTopInset, 0, hostBottomInset)
            val gravity = if (vertical == "top") Gravity.TOP else Gravity.BOTTOM
            addView(banner, FrameLayout.LayoutParams(300, ViewGroup.LayoutParams.WRAP_CONTENT, gravity))
        })
        settle()
        if (dispatchAfterLayout) {
            ViewCompat.dispatchApplyWindowInsets(banner, received)
            settle()
        }
        return banner
    }

    /** Slides or drags the banner by [x] and [y] pixels the way `AirshipBannerHost` does: told first, then moved. */
    private fun moveHost(banner: ThomasBannerView, x: Float = 0f, y: Float = 0f) {
        banner.setBannerHostTranslation(x, y)
        (banner.parent as View).translationX = x
        (banner.parent as View).translationY = y
        banner.viewTreeObserver.dispatchOnGlobalLayout()
        settle()
    }

    private fun padding(banner: View) =
        Insets.of(banner.paddingLeft, banner.paddingTop, banner.paddingRight, banner.paddingBottom)

    private fun settle() {
        repeat(4) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20))
            testDispatcher.scheduler.advanceUntilIdle()
        }
    }

    private fun frame(banner: ThomasBannerView): View =
        banner.descendants().filterIsInstance<ConstrainedFrameLayout>().first()

    /** Returns the frame of the container's one item. */
    private fun item(banner: ThomasBannerView): View {
        val container = banner.descendants().filterIsInstance<ContainerLayoutView>().single()
        return container.getChildAt(0)
    }

    private fun View.descendants(): Sequence<View> = sequence {
        yield(this@descendants)
        if (this@descendants is ViewGroup) (0 until childCount).forEach { yieldAll(getChildAt(it).descendants()) }
    }

    @Test
    public fun testTheBooleanKeepsAFullWidthTopBannerClearOfTheTopAndSidesButNotTheBottom() {
        val banner = banner(""""ignore_safe_area": false""")

        assertEquals(Insets.of(20, 50, 10, 0), padding(banner))
        assertEquals("respect hands the scene nothing", 0, item(banner).top)
        assertEquals(0, item(banner).left)
        assertEquals(270, item(banner).right)
    }

    @Test
    public fun testTheBooleanKeepsAStartBannerClearOfItsOwnSide() {
        val banner = banner(""""ignore_safe_area": false""", horizontal = "start", size = """{"width": "50%", "height": "auto"}""")

        assertEquals(Insets.of(20, 50, 0, 0), padding(banner))
    }

    @Test
    public fun testTheBooleanKeepsAStartBannerClearOfTheRightRightToLeft() {
        val banner = banner(
            """"ignore_safe_area": false""", horizontal = "start", size = """{"width": "50%", "height": "auto"}""", rtl = true
        )

        assertEquals(Insets.of(0, 50, 10, 0), padding(banner))
    }

    @Test
    public fun testTheBooleanPlacesABannerLikeTheMatchingSettingRightToLeft() {
        for ((boolean, mode) in listOf(false to "respect", true to "cascade")) {
            val size = """{"width": "50%", "height": "auto"}"""
            val fromBoolean = banner(""""ignore_safe_area": $boolean""", horizontal = "start", size = size, rtl = true)
            val fromSetting = banner(
                """"ignore_safe_area": $boolean, "safe_area_insets": {"type": "all", "mode": "$mode"}""",
                horizontal = "start", size = size, rtl = true
            )

            assertEquals(padding(fromSetting), padding(fromBoolean))
            assertEquals(frame(fromSetting).left, frame(fromBoolean).left)
            assertEquals(frame(fromSetting).right, frame(fromBoolean).right)
            assertEquals(item(fromSetting).left, item(fromBoolean).left)
            assertEquals(item(fromSetting).right, item(fromBoolean).right)
        }
    }

    @Test
    public fun testAFullWidthBannerKeepsClearOfBothSides() {
        val banner = banner(""""ignore_safe_area": false""", vertical = "bottom")

        assertEquals(Insets.of(20, 0, 10, 34), padding(banner))
        assertEquals(20, frame(banner).left)
        assertEquals(290, frame(banner).right)
    }

    @Test
    public fun testACentredBannerThatDoesNotFillTheWidthKeepsClearOfNeitherSide() {
        val banner = banner(""""ignore_safe_area": false""", vertical = "bottom", size = """{"width": "80%", "height": "auto"}""")

        assertEquals(Insets.of(0, 0, 0, 34), padding(banner))
    }

    @Test
    public fun testAMaxWidthBelowTheFullWidthKeepsABannerOffTheSides() {
        val size = """{"width": "100%", "height": "auto", "max_width": 200}"""

        assertEquals(Insets.of(0, 50, 0, 0), padding(banner(""""ignore_safe_area": false""", size = size)))
    }

    @Test
    public fun testAFullWidthBannerKeepsClearOfOnlyTheRespectedSides() {
        val banner = banner(
            """"safe_area_insets": {"type": "per_edge", "top": "respect", "bottom": "respect", "start": "respect", "end": "cascade"},
               "size_relative_to": {"type": "window"}"""
        )

        assertEquals(Insets.of(20, 50, 0, 0), padding(banner))
    }

    @Test
    public fun testAFullWidthBannerMapsItsRespectedStartToTheRightRightToLeft() {
        val banner = banner(
            """"safe_area_insets": {"type": "per_edge", "top": "respect", "bottom": "respect", "start": "respect", "end": "cascade"},
               "size_relative_to": {"type": "window"}""",
            rtl = true
        )

        assertEquals(Insets.of(0, 50, 10, 0), padding(banner))
    }

    @Test
    public fun testTheBooleanTruePassesEveryInsetOnFromTheWindowEdge() {
        val banner = banner(""""ignore_safe_area": true""")

        assertEquals(Insets.NONE, padding(banner))
        assertEquals(50, item(banner).top)
        assertEquals(20, item(banner).left)
        assertEquals(290, item(banner).right)
    }

    @Test
    public fun testTheSceneReceivesInsetsOnce() {
        var dispatches = 0
        val banner = banner(""""ignore_safe_area": true""")
        val itemView = (item(banner) as ViewGroup).getChildAt(0)
        ViewCompat.setOnApplyWindowInsetsListener(itemView) { _, insets ->
            dispatches++
            insets
        }

        ViewCompat.dispatchApplyWindowInsets(banner, windowInsets)

        assertEquals(1, dispatches)
    }

    @Test
    public fun testMixedModesInTheWindowHandTheSceneOnlyTheCascadedEdges() {
        val banner = banner(
            """"safe_area_insets": {"type": "per_edge", "top": "cascade", "bottom": "respect", "start": "ignore", "end": "respect"},
               "size_relative_to": {"type": "window"}"""
        )

        assertEquals("only the respected end is kept clear", Insets.of(0, 0, 10, 0), padding(banner))
        assertEquals("the passed-on top reaches the item", 50, item(banner).top)
        assertEquals("the ignored start doesn't", 0, item(banner).left)
        assertEquals("the respected end reaches neither", frame(banner).width, item(banner).right)
    }

    @Test
    public fun testRespectInTheWindowStillKeepsTheReachedEdgesClear() {
        val banner = banner(""""safe_area_insets": {"type": "all", "mode": "respect"}, "size_relative_to": {"type": "window"}""")

        assertEquals(Insets.of(20, 50, 10, 0), padding(banner))
    }

    @Test
    public fun testAMarginCountsTowardARespectedInsetInTheWindow() {
        val banner = banner(
            """"safe_area_insets": {"type": "all", "mode": "respect"}, "size_relative_to": {"type": "window"},
               "margin": {"top": 10, "bottom": 0, "start": 30, "end": 5}"""
        )

        assertEquals("a margin inside the inset ends at the inset", 50, frame(banner).top)
        assertEquals("a margin past the inset is the margin alone", 30, frame(banner).left)
        assertEquals(290, frame(banner).right)
    }

    @Test
    public fun testAMarginCountsTowardTheRespectedInsetOnItsPhysicalSideRightToLeft() {
        val banner = banner(
            """"safe_area_insets": {"type": "all", "mode": "respect"}, "size_relative_to": {"type": "window"},
               "margin": {"top": 0, "bottom": 0, "start": 30, "end": 5}""",
            rtl = true
        )

        assertEquals("the end margin sits inside the left inset", 20, frame(banner).left)
        assertEquals("the start margin is past the right inset", 270, frame(banner).right)
    }

    @Test
    public fun testABottomBannerKeepsItsMarginAboveTheKeyboard() {
        val withKeyboard = WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.systemBars(), bars)
            .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, 300))
            .build()
        every { ViewCompat.getRootWindowInsets(any()) } returns withKeyboard

        val banner = banner(
            """"safe_area_insets": {"type": "all", "mode": "respect"}, "size_relative_to": {"type": "window"},
               "margin": {"top": 0, "bottom": 16, "start": 0, "end": 0}""",
            withKeyboard,
            vertical = "bottom"
        )

        assertEquals(316, banner.height - frame(banner).bottom)
    }

    @Test
    public fun testAMarginIsAddedToTheInsetInTheSafeArea() {
        val banner = banner(
            """"safe_area_insets": {"type": "all", "mode": "respect"}, "size_relative_to": {"type": "safe_area"},
               "margin": {"top": 10, "bottom": 0, "start": 30, "end": 5}"""
        )

        assertEquals(60, frame(banner).top)
        assertEquals(50, frame(banner).left)
        assertEquals(285, frame(banner).right)
    }

    @Test
    public fun testCascadeInTheSafeAreaIsPlacedInsideItAndHandsNothingThere() {
        val banner = banner(""""safe_area_insets": {"type": "per_edge", "top": "cascade", "bottom": "respect", "start": "respect", "end": "respect"}""")

        assertEquals(Insets.of(20, 50, 10, 0), padding(banner))
        assertEquals(0, item(banner).top)
    }

    @Test
    @Config(qualifiers = "w300dp-h800dp-mdpi")
    public fun testAutoOnAFullWidthTopBannerHandsTheInsetsPastItsMargin() {
        val banner = banner(
            """"safe_area_insets": {"type": "auto"}, "size_relative_to": {"type": "window"},
               "margin": {"top": 10, "start": 0, "end": 0, "bottom": 0}"""
        )

        assertEquals(Insets.NONE, padding(banner))
        assertEquals(40, item(banner).top)
        assertEquals(20, item(banner).left)
        assertEquals(290, item(banner).right)
    }

    @Test
    @Config(qualifiers = "w300dp-h800dp-mdpi")
    public fun testAutoHandsTheSameInsetsWhileTheHostSlidesTheBanner() {
        val banner = banner(
            """"safe_area_insets": {"type": "auto"}, "size_relative_to": {"type": "window"},
               "margin": {"top": 10, "start": 0, "end": 0, "bottom": 0}"""
        )

        moveHost(banner, y = -100f)

        assertEquals(40, item(banner).top)
    }

    @Test
    @Config(qualifiers = "w300dp-h800dp-mdpi")
    public fun testAutoHandsTheSameInsetsWhileTheHostSwipesTheBannerSideways() {
        val banner = banner(
            """"safe_area_insets": {"type": "auto"}, "size_relative_to": {"type": "window"},
               "margin": {"top": 10, "start": 0, "end": 0, "bottom": 0}"""
        )

        moveHost(banner, x = -100f)

        assertEquals(20, item(banner).left)
        assertEquals(290, item(banner).right)
    }

    @Test
    @Config(qualifiers = "w300dp-h800dp-mdpi")
    public fun testAutoHandsABottomBannerTheSameInsetsWhileTheHostDragsItUp() {
        val banner = banner(
            """"safe_area_insets": {"type": "auto"}, "size_relative_to": {"type": "window"},
               "margin": {"top": 0, "start": 0, "end": 0, "bottom": 0}""",
            vertical = "bottom"
        )
        assertEquals(82, frame(banner).height)

        moveHost(banner, y = -20f)

        assertEquals(82, frame(banner).height)
    }

    @Test
    @Config(qualifiers = "w300dp-h800dp-mdpi")
    public fun testAutoHandsABottomBannerOnlyTheInsetBelowAHostThatEndsAboveTheWindowBottom() {
        val banner = banner(
            """"safe_area_insets": {"type": "auto"}, "size_relative_to": {"type": "window"},
               "margin": {"top": 0, "start": 0, "end": 0, "bottom": 0}""",
            vertical = "bottom",
            hostBottomInset = 20
        )
        assertEquals(62, frame(banner).height)

        moveHost(banner, y = -20f)

        assertEquals(62, frame(banner).height)
    }

    @Test
    @Config(qualifiers = "w300dp-h800dp-mdpi")
    public fun testAutoHandsATopBannerNothingAtTheTopWhenItsHostStartsBelowTheStatusBar() {
        val banner = banner(
            """"safe_area_insets": {"type": "auto"}, "size_relative_to": {"type": "window"},
               "margin": {"top": 10, "start": 0, "end": 0, "bottom": 0}""",
            hostTopInset = 200
        )

        assertEquals(0, item(banner).top)
        assertEquals(20, item(banner).left)
    }

    @Test
    @Config(qualifiers = "w300dp-h800dp-mdpi")
    public fun testAutoHandsNothingOnASideItsHostKeepsTheBannerAwayFrom() {
        val banner = banner(
            """"safe_area_insets": {"type": "auto"}, "size_relative_to": {"type": "window"},
               "margin": {"top": 10, "start": 0, "end": 0, "bottom": 0}""",
            hostLeftInset = 40
        )

        assertEquals(0, item(banner).left)
        assertEquals(40, item(banner).top)
    }

    @Test
    public fun testABottomBannerClearsTheKeyboardWhetherOrNotItsBottomIsKeptClear() {
        val withKeyboard = WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.systemBars(), bars)
            .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, 300))
            .build()
        every { ViewCompat.getRootWindowInsets(any()) } returns withKeyboard

        assertEquals(300, padding(banner(""""ignore_safe_area": false""", withKeyboard, vertical = "bottom")).bottom)
        // Passing the bottom on extends the banner under the navigation bar, not under the keyboard.
        assertEquals(300, padding(banner(""""ignore_safe_area": true""", withKeyboard, vertical = "bottom")).bottom)
        assertEquals(
            300,
            padding(banner(""""safe_area_insets": {"type": "auto"}, "size_relative_to": {"type": "window"}""", withKeyboard, vertical = "bottom")).bottom
        )
    }

    @Test
    public fun testABottomBannerClearsTheKeyboardWhenNoBarSitsAtTheBottom() {
        // Landscape with the navigation bar at the side.
        val withKeyboard = WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.systemBars(), Insets.of(0, 24, 48, 0))
            .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, 200))
            .build()
        every { ViewCompat.getRootWindowInsets(any()) } returns withKeyboard

        assertEquals(200, padding(banner(""""ignore_safe_area": false""", withKeyboard, vertical = "bottom")).bottom)
        assertEquals(200, padding(banner(""""ignore_safe_area": true""", withKeyboard, vertical = "bottom")).bottom)
    }

    @Test
    @Config(sdk = [29])
    public fun testABottomBannerFollowsAKeyboardShownWithoutAnInsetsDispatchBelowApi30() {
        // Below API 30 androidx reads any system-window bottom above the stable one as the IME.
        @Suppress("DEPRECATION")
        fun barsWith(ime: Insets) = WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.systemBars(), bars)
            .setStableInsets(bars)
            .setInsets(WindowInsetsCompat.Type.ime(), ime)
            .build()
        every { ViewCompat.getRootWindowInsets(any()) } returns barsWith(Insets.NONE)
        val banner = banner(""""ignore_safe_area": true""", barsWith(Insets.NONE), vertical = "bottom")
        assertEquals(Insets.NONE, padding(banner))

        // adjustPan below API 30 shows the IME without dispatching insets; only the root insets see it.
        every { ViewCompat.getRootWindowInsets(any()) } returns barsWith(Insets.of(0, 0, 0, 300))
        banner.viewTreeObserver.dispatchOnGlobalLayout()

        assertEquals(Insets.of(0, 0, 0, 300), padding(banner))
    }

    @Test
    @Config(sdk = [29, 34])
    public fun testABottomBannerInAHostThatResizesForTheKeyboardClearsOnlyThePartItOverlaps() {
        // Below API 30 androidx reports the whole IME even when adjustResize already moved the host above it.
        @Suppress("DEPRECATION")
        val withKeyboard = WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.systemBars(), bars)
            .setStableInsets(bars)
            .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, 300))
            .build()
        every { ViewCompat.getRootWindowInsets(any()) } returns withKeyboard

        for ((hostBottomInset, cleared) in listOf(300 to 0, 100 to 200)) {
            val banner = banner(""""ignore_safe_area": true""", withKeyboard, vertical = "bottom", hostBottomInset = hostBottomInset)
            banner.viewTreeObserver.dispatchOnGlobalLayout()
            settle()

            assertEquals("host ends $hostBottomInset px above the window bottom", cleared, padding(banner).bottom)
        }
    }

    @Test
    public fun testABottomBannerAttachedOverAKeyboardClearsOnlyThePartItOverlapsOnceLaidOut() {
        val withKeyboard = WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.systemBars(), bars)
            .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, 300))
            .build()
        every { ViewCompat.getRootWindowInsets(any()) } returns withKeyboard

        val banner = banner(
            """"ignore_safe_area": true""", withKeyboard, vertical = "bottom",
            hostBottomInset = 300, dispatchAfterLayout = false
        )

        assertEquals(0, padding(banner).bottom)
    }

    @Test
    public fun testABottomBannerAboveTheKeyboardHandsItsSceneNoBottomInset() {
        val withKeyboard = WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.systemBars(), bars)
            .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, 300))
            .build()
        every { ViewCompat.getRootWindowInsets(any()) } returns withKeyboard
        val bottomItem = """{"width": "100%", "height": 200}"""

        val banner = banner(""""ignore_safe_area": true""", withKeyboard, vertical = "bottom", size = bottomItem)
        val frame = frame(banner)
        val handed = mutableListOf<Insets>()
        ViewCompat.setOnApplyWindowInsetsListener(frame) { _, insets ->
            handed.add(insets.getInsets(WindowInsetsCompat.Type.systemBars()))
            insets
        }
        ViewCompat.dispatchApplyWindowInsets(banner, withKeyboard)

        assertEquals(0, handed.last().bottom)
        assertEquals(bars.left, handed.last().left)
    }

    @Test
    public fun testABannerHandsTheSceneTheDisplayCutoutOnlyWhereItPassesItOn() {
        val received = WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.systemBars(), Insets.of(0, 50, 0, 34))
            .setInsets(WindowInsetsCompat.Type.displayCutout(), Insets.of(30, 0, 0, 0))
            .build()

        every { ViewCompat.getRootWindowInsets(any()) } returns received

        val respect = banner(""""ignore_safe_area": false""", received)
        assertEquals(0, item(respect).left)

        val cascade = banner(""""ignore_safe_area": true""", received)
        assertEquals(30, item(cascade).left)
    }

    @Test
    @Config(sdk = [28, 29, 30, 34])
    public fun testEveryApiLevelHandsTheSceneTheCutoutOnlyWhereTheBannerPassesItOn() {
        val notched = insetsWithCutout(Insets.of(0, 50, 0, 34), Insets.of(30, 0, 0, 0))
        every { ViewCompat.getRootWindowInsets(any()) } returns notched

        assertEquals(0, item(banner(""""ignore_safe_area": false""", notched)).left)
        assertEquals(30, item(banner(""""ignore_safe_area": true""", notched)).left)
    }

    @Test
    @Config(sdk = [28, 34])
    public fun testCascadeHandsTheSceneTheWindowInsetsWhenTheHostsDispatchArrivesConsumed() {
        every { ViewCompat.getRootWindowInsets(any()) } returns insetsWithCutout(bars, Insets.NONE)

        val banner = banner(""""ignore_safe_area": true""", WindowInsetsCompat.CONSUMED)

        assertEquals(50, item(banner).top)
        assertEquals(20, item(banner).left)
    }

    @Test
    public fun testPercentSizesFollowSizeRelativeTo() {
        val half = """{"width": "50%", "height": "auto"}"""

        assertEquals(150, frame(banner(""""size_relative_to": {"type": "window"}""", size = half)).width)
        assertEquals(135, frame(banner(""""size_relative_to": {"type": "safe_area"}""", size = half)).width)
    }

    @Test
    public fun testPercentSizesDefaultToTheRegionTheBooleanNames() {
        val half = """{"width": "50%", "height": "auto"}"""

        assertEquals(150, frame(banner(""""ignore_safe_area": true""", size = half)).width)
        assertEquals(135, frame(banner(""""ignore_safe_area": false""", size = half)).width)
        assertEquals(
            "size_relative_to wins over the boolean",
            150,
            frame(banner(""""ignore_safe_area": false, "size_relative_to": {"type": "window"}""", size = half)).width
        )
    }

    @Test
    public fun testRemovingABannerHidesTheKeyboardItsInputRaised() {
        val banner = banner(""""ignore_safe_area": false""", vertical = "bottom")
        val input = EditText(banner.context)
        (frame(banner) as ViewGroup).addView(input)
        val imm = showKeyboardFor(input)

        (banner.parent as ViewGroup).removeView(banner)

        assertFalse(shadowOf(imm).isSoftInputVisible)
    }

    @Test
    public fun testRemovingABannerLeavesTheKeyboardOfAnInputOutsideIt() {
        val banner = banner(""""ignore_safe_area": false""", vertical = "bottom")
        val host = banner.parent as ViewGroup
        val input = EditText(banner.context)
        host.addView(input)
        val imm = showKeyboardFor(input)

        host.removeView(banner)

        assertTrue(shadowOf(imm).isSoftInputVisible)
    }

    private fun showKeyboardFor(input: EditText): InputMethodManager {
        settle()
        input.requestFocus()
        val imm = input.context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.showSoftInput(input, 0)
        assertTrue(shadowOf(imm).isSoftInputVisible)
        return imm
    }
}
