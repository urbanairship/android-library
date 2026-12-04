/* Copyright Airship and Contributors */
package com.urbanairship.android.layout.ui

import android.graphics.drawable.ColorDrawable
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import com.urbanairship.Airship
import com.urbanairship.android.layout.BannerPresentation
import com.urbanairship.android.layout.environment.LayoutState
import com.urbanairship.android.layout.environment.ModelEnvironment
import com.urbanairship.android.layout.environment.ViewEnvironment
import com.urbanairship.android.layout.info.LayoutInfo
import com.urbanairship.android.layout.util.TestActivityRule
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
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** A configuration change that selects another banner placement while the banner view survives it. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "mdpi")
public class ThomasBannerConfigurationTest {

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
    public fun testADarkModeChangeShowsTheDarkPlacement() {
        val layout = LayoutInfo(JsonValue.parseString(BANNER).optMap())
        val activity = activities.start()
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
            addView(banner, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        })
        settle()
        assertEquals(WHITE, frameColor(banner))

        RuntimeEnvironment.setQualifiers("+night")
        banner.dispatchConfigurationChanged(activity.resources.configuration)
        settle()

        assertEquals(BLACK, frameColor(banner))
    }

    private fun frameColor(banner: View): Int =
        ((banner as ViewGroup).descendants().filterIsInstance<ConstrainedFrameLayout>().single().background as ColorDrawable).color

    private fun settle() {
        repeat(4) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20))
            testDispatcher.scheduler.advanceUntilIdle()
        }
    }

    private fun View.descendants(): Sequence<View> = sequence {
        yield(this@descendants)
        if (this@descendants is ViewGroup) (0 until childCount).forEach { yieldAll(getChildAt(it).descendants()) }
    }

    private companion object {
        const val WHITE = 0xFFFFFFFF.toInt()
        const val BLACK = 0xFF000000.toInt()

        val BANNER = """
            {"version": 1,
             "presentation": {"type": "banner",
               "default_placement": {"size": {"width": "100%", "height": "auto"},
                 "position": {"horizontal": "center", "vertical": "top"},
                 "background_color": {"default": {"type": "hex", "hex": "#FFFFFF", "alpha": 1}}},
               "placement_selectors": [{"dark_mode": true,
                 "placement": {"size": {"width": "50%", "height": "auto"},
                   "position": {"horizontal": "center", "vertical": "bottom"},
                   "background_color": {"default": {"type": "hex", "hex": "#000000", "alpha": 1}}}}]},
             "view": {"type": "empty_view"}}
        """.trimIndent()
    }
}
