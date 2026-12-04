/* Copyright Airship and Contributors */
package com.urbanairship.android.layout.ui

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import com.urbanairship.Airship
import com.urbanairship.android.layout.BannerPresentation
import com.urbanairship.android.layout.ModalPresentation
import com.urbanairship.android.layout.environment.LayoutState
import com.urbanairship.android.layout.environment.ModelEnvironment
import com.urbanairship.android.layout.environment.ViewEnvironment
import com.urbanairship.android.layout.info.LayoutInfo
import com.urbanairship.android.layout.util.TestActivityRule
import com.urbanairship.android.layout.view.ModalView
import com.urbanairship.android.layout.widget.ConstrainedFrameLayout
import com.urbanairship.images.ImageLoader
import com.urbanairship.json.JsonValue
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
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
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A modal or banner placement's `box_shadow` is drawn around its frame. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "mdpi")
public class PlacementBoxShadowTest {

    @get:Rule
    internal val activities = TestActivityRule()

    private val testDispatcher = StandardTestDispatcher()
    private val testScope = TestScope(testDispatcher)

    private val viewEnv: ViewEnvironment = mockk(relaxed = true) {
        every { isIgnoringSafeAreas } returns false
        every { imageCache() } returns null
    }

    @Before
    public fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher(testDispatcher.scheduler))
        mockkObject(Airship)
        every { Airship.imageLoader } returns mockk<ImageLoader>(relaxed = true)
    }

    @After
    public fun tearDown() {
        unmockkObject(Airship)
        Dispatchers.resetMain()
    }

    @Test
    public fun aModalDrawsItsBoxShadowBelowTheFrame() {
        val modal = modal(BOX_SHADOW)
        val frame = frame(modal)

        val drawn = render(modal)
        assertNotEquals(0, drawn.alphaAt(frame.centerX(), frame.bottom + OFFSET / 2))
        assertEquals("nothing past the offset", 0, drawn.alphaAt(frame.centerX(), frame.bottom + OFFSET * 2))
    }

    @Test
    public fun aModalRedrawsTheShadowWhileTheFrameSlides() {
        val modal = modal(BOX_SHADOW)
        val frame = frame(modal)
        shadowOf(modal).clearWasInvalidated()

        frame.translationY = 50f
        frame.viewTreeObserver.dispatchOnPreDraw()

        assertTrue("the shadow is drawn by the modal, so it has to redraw", shadowOf(modal).wasInvalidated())
    }

    @Test
    public fun aModalsShadowFadesWithTheFrame() {
        val modal = modal(BOX_SHADOW)
        val frame = frame(modal)

        frame.transitionAlpha = 0f
        assertEquals("a Fade animates transitionAlpha", 0, render(modal).alphaAt(frame.centerX(), frame.bottom + OFFSET / 2))
    }

    @Test
    @Config(sdk = [28])
    public fun aModalsShadowFadesWithTheFrameBeforeTransitionAlphaIsPublic() {
        aModalsShadowFadesWithTheFrame()
    }

    @Test
    public fun aModalRedrawsTheShadowWhileTheFrameFades() {
        val modal = modal(BOX_SHADOW)
        val frame = frame(modal)
        shadowOf(modal).clearWasInvalidated()

        frame.transitionAlpha = 0.5f
        frame.viewTreeObserver.dispatchOnPreDraw()

        assertTrue(shadowOf(modal).wasInvalidated())
    }

    @Test
    public fun aBannerDrawsItsBoxShadowBelowTheFrame() {
        val banner = banner(BOX_SHADOW)
        val frame = frame(banner)

        assertNotEquals(0, render(banner).alphaAt(frame.centerX(), frame.bottom + OFFSET / 2))
    }

    @Test
    public fun aBannersShadowFadesWithTheFrame() {
        val banner = banner(BOX_SHADOW)
        val frame = frame(banner)

        frame.transitionAlpha = 0f
        assertEquals(0, render(banner).alphaAt(frame.centerX(), frame.bottom + OFFSET / 2))
    }

    @Test
    public fun aBannerWithoutAShadowDrawsNone() {
        val banner = banner(shadow = null)
        val frame = frame(banner)

        assertEquals(0f, frame.elevation)
        assertEquals(0, render(banner).alphaAt(frame.centerX(), frame.bottom + OFFSET / 2))
    }

    private fun modal(shadow: String): ModalView {
        val layout = LayoutInfo(JsonValue.parseString(MODAL.replace("\$SHADOW", shadow)).optMap())
        val activity = activities.start()
        val model = LayoutViewModel().getOrCreateModel(layout.view, environment(layout))
        val view = ModalView(activity, model, layout.presentation as ModalPresentation, viewEnv)
        host(activity, view)
        return view
    }

    private fun banner(shadow: String?): ThomasBannerView {
        val json = BANNER.replace("\$SHADOW", shadow?.let { ", $it" } ?: "")
        val layout = LayoutInfo(JsonValue.parseString(json).optMap())
        val activity = activities.start()
        val model = LayoutViewModel().getOrCreateModel(layout.view, environment(layout))
        val view = ThomasBannerView(activity, model, layout.presentation as BannerPresentation, viewEnv)
        host(activity, view)
        return view
    }

    /** Puts [view] in a 300 by 600 host and lays it out. */
    private fun host(activity: Activity, view: View) {
        val host = FrameLayout(activity).apply {
            layoutParams = FrameLayout.LayoutParams(WIDTH, HEIGHT)
            addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        activity.setContentView(FrameLayout(activity).apply { addView(host) })
        repeat(4) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20))
            testDispatcher.scheduler.advanceUntilIdle()
        }
    }

    private fun environment(layout: LayoutInfo) = ModelEnvironment(
        layoutState = LayoutState.EMPTY,
        reporter = mockk(relaxUnitFun = true),
        actionsRunner = mockk(relaxUnitFun = true),
        displayTimer = mockk(relaxed = true),
        modelScope = testScope,
        environmentConditions = layout.environmentConditions,
        selectsOnEnvironmentConditions = layout.selectsOnEnvironmentConditions
    )

    private fun frame(view: ViewGroup): ConstrainedFrameLayout =
        (0 until view.childCount).map(view::getChildAt).filterIsInstance<ConstrainedFrameLayout>().single()

    private fun View.centerX(): Int = (left + right) / 2

    private fun render(view: View): Bitmap =
        Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }

    private fun Bitmap.alphaAt(x: Int, y: Int): Int = android.graphics.Color.alpha(getPixel(x, y))

    private companion object {
        const val WIDTH = 300
        const val HEIGHT = 600
        const val OFFSET = 20

        const val BLACK = """{"default": {"type": "hex", "hex": "#000000", "alpha": 1}}"""

        const val BOX = """"box_shadow": {"color": $BLACK, "radius": 0, "blur_radius": 0, "offset_y": $OFFSET}"""

        const val BOX_SHADOW = """"shadow": {"selectors": [{"platform": "android", "shadow": {$BOX}}]}"""

        const val VIEW = """{"type": "empty_view", "background_color": $BLACK}"""

        val MODAL = """
            {"version": 1,
             "presentation": {"type": "modal",
               "default_placement": {"size": {"width": "50%", "height": "50%"}, ${'$'}SHADOW}},
             "view": $VIEW}
        """.trimIndent()

        val BANNER = """
            {"version": 1,
             "presentation": {"type": "banner",
               "default_placement": {"size": {"width": "50%", "height": 100},
                 "position": {"horizontal": "center", "vertical": "top"}${'$'}SHADOW}},
             "view": $VIEW}
        """.trimIndent()
    }
}
