/* Copyright Airship and Contributors */
package com.urbanairship.android.layout.view

import android.app.Activity
import android.graphics.Rect
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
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
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Where a modal placement's frame lands in a 300x800 window, and what it hands its scene. */
/** Where a bottom-anchored auto-height modal places content that is taller than the screen. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h890dp-mdpi", sdk = [34])
public class ModalAutoHeightContentTest {

    private val testDispatcher = StandardTestDispatcher()
    private val testScope = TestScope(testDispatcher)

    private val viewEnv: ViewEnvironment = mockk(relaxed = true) {
        every { imageCache() } returns null
    }

    private val bars = Insets.of(0, 24, 0, 24)
    private val windowInsets = WindowInsetsCompat.Builder()
        .setInsets(WindowInsetsCompat.Type.systemBars(), bars)
        .build()

    @Before
    public fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher(testDispatcher.scheduler))
        mockkObject(ResourceUtils)
        every { ResourceUtils.getWindowPixels(any(), any()) } returns WindowPixels.of(411, 890, bars)
    }

    @After
    public fun tearDown() {
        unmockkObject(ResourceUtils)
        Dispatchers.resetMain()
    }


    private fun load(): ModalView {
        val scene = javaClass.classLoader!!.getResource("modal_content_taller_than_screen.json")!!.readText()
        val layout = LayoutInfo(JsonValue.parseString(scene).optMap())
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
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
        activity.setContentView(FrameLayout(activity).apply { addView(view, FrameLayout.LayoutParams(411, 890)) })
        settle()
        ViewCompat.dispatchApplyWindowInsets(view, windowInsets)
        settle()
        return view
    }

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

    /** The view's top and bottom in the root's coordinates. */
    private fun View.inRoot(root: View): Pair<Int, Int> {
        var top = 0; var v: View = this
        while (v !== root) { top += v.top; v = v.parent as View }
        return top to top + height
    }

    @Test
    public fun testTallContentKeepsItsMarginsInsideTheRespectedInset() {
        val modal = load()
        val (frameTop, frameBottom) = modal.frameView.inRoot(modal)
        val title = modal.descendants().filterIsInstance<TextView>().first { it.text.toString() == "Taller than the screen" }
        val bar = modal.descendants().filterIsInstance<TextView>().first { it.text.toString() == "bottom bar" }

        // The title keeps its declared 8dp top margin rather than having it eaten by overflow.
        assertEquals(8, title.inRoot(modal).first - frameTop)
        // The bar stands clear of the bottom bar's inset the frame handed down.
        assertEquals(bars.bottom, frameBottom - bar.inRoot(modal).second)
    }
}
