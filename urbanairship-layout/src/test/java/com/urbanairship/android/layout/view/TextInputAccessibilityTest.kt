/* Copyright Airship and Contributors */
package com.urbanairship.android.layout.view

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.test.core.app.ApplicationProvider
import com.urbanairship.android.layout.environment.LayoutState
import com.urbanairship.android.layout.environment.ModelEnvironment
import com.urbanairship.android.layout.environment.ViewEnvironment
import com.urbanairship.android.layout.info.ViewInfo
import com.urbanairship.android.layout.ui.LayoutViewModel
import com.urbanairship.android.layout.util.TestActivityRule
import com.urbanairship.json.JsonValue
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/** How a text input's own description is read beside its label. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
public class TextInputAccessibilityTest {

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
        Dispatchers.setMain(testDispatcher)
    }

    @After
    public fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    public fun testAnUnlabelledInputIsNamedByItsDescription() {
        assertEquals("Email field", node(label = null).contentDescription?.toString())
    }

    @Test
    public fun testALabelledInputReadsItsDescriptionAfterItsTextAndLabel() {
        val node = node(label = "Your email")
        assertNull(node.contentDescription)
        assertEquals("Email field", node.tooltipText?.toString())
        assertEquals("you@example.com", node.hintText?.toString())
    }

    @Test
    public fun testABlankLabelLeavesAnInputNamedByItsDescription() {
        val node = node(label = "")
        assertEquals("Email field", node.contentDescription?.toString())
        assertNull(node.tooltipText)
    }

    @Test
    public fun testALabelWithAnEmptyDescriptionStillLabelsAnInputByItsText() {
        val node = node(label = "Your email", labelDescription = "")
        assertNull(node.contentDescription)
        assertEquals("Email field", node.tooltipText?.toString())
    }

    @Test
    public fun testAnInputKeepsItsDescriptionOnTheView() {
        for (label in listOf(null, "Your email")) {
            assertEquals("$label", "Email field", input(label).contentDescription?.toString())
        }
    }

    private fun node(label: String?, labelDescription: String? = null): AccessibilityNodeInfoCompat =
        AccessibilityNodeInfoCompat.obtain().also { ViewCompat.onInitializeAccessibilityNodeInfo(input(label, labelDescription), it) }

    private fun input(label: String?, labelDescription: String? = null): EditText {
        val labelItem = label?.let {
            """
            {
              "size": {"width": "100%", "height": "auto"},
              "view": {
                "type": "label", "text": "$it",
                ${labelDescription?.let { d -> """"content_description": "$d",""" } ?: ""}
                "text_appearance": {"font_size": 14, "color": {"default": {"type": "hex", "hex": "#000000", "alpha": 1}}},
                "labels": {"type": "labels", "view_id": "email", "view_type": "text_input"}
              }
            },
            """
        } ?: ""
        val json = """
            {
              "type": "form_controller",
              "identifier": "form",
              "submit": "submit_event",
              "view": {
                "type": "linear_layout",
                "direction": "vertical",
                "items": [
                  $labelItem
                  {
                    "size": {"width": "100%", "height": 44},
                    "view": {
                      "type": "text_input",
                      "identifier": "email",
                      "input_type": "email",
                      "content_description": "Email field",
                      "place_holder": "you@example.com",
                      "text_appearance": {"font_size": 14, "color": {"default": {"type": "hex", "hex": "#000000", "alpha": 1}}}
                    }
                  }
                ]
              }
            }
        """.trimIndent()

        val environment = ModelEnvironment(
            layoutState = LayoutState.EMPTY,
            reporter = mockk(relaxUnitFun = true),
            actionsRunner = mockk(relaxUnitFun = true),
            displayTimer = mockk(relaxed = true),
            modelScope = testScope
        )
        val info = ViewInfo.viewInfoFromJson(JsonValue.parseString(json).requireMap())
        val view = LayoutViewModel().getOrCreateModel(info, environment)
            .createView(ApplicationProvider.getApplicationContext(), viewEnv, null)
        activities.start()
            .setContentView(FrameLayout(view.context).apply { addView(view) })
        repeat(4) {
            shadowOf(Looper.getMainLooper()).idle()
            testScope.testScheduler.advanceUntilIdle()
        }

        return descendants(view).filterIsInstance<EditText>().single()
    }

    private fun descendants(view: View): List<View> =
        listOf(view) + ((view as? ViewGroup)?.let { group ->
            (0 until group.childCount).flatMap { descendants(group.getChildAt(it)) }
        } ?: emptyList())
}
