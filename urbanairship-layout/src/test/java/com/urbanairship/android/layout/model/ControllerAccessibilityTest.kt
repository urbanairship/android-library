/* Copyright Airship and Contributors */
package com.urbanairship.android.layout.model

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.ListView
import android.widget.RadioGroup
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/** How a score, radio or checkbox controller is named for TalkBack. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
public class ControllerAccessibilityTest {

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
    public fun testAnUnnamedScoreControllerReadsAsRating() {
        assertEquals("Rating", node("score_controller").contentDescription?.toString())
    }

    @Test
    public fun testAnUnnamedRadioControllerFallsBackToRadioGroup() {
        assertEquals("Radio group", node("radio_input_controller").contentDescription?.toString())
    }

    @Test
    public fun testAnUnnamedCheckboxControllerIsNotAStop() {
        val node = node("checkbox_controller")
        assertNull(node.contentDescription)
        assertFalse(node.isScreenReaderFocusable)
    }

    @Test
    public fun testAControllerReadsItsOwnDescription() {
        for (type in CONTROLLERS) {
            assertEquals(type, "Rate it", node(type, description = "Rate it").contentDescription?.toString())
        }
    }

    @Test
    public fun testALabelledControllerIsNamedByItsLabel() {
        for (type in CONTROLLERS) {
            assertEquals(type, "How was your stay?", node(type, label = "How was your stay?").contentDescription?.toString())
        }
    }

    @Test
    public fun testALabelledControllerReadsItsDescriptionAfterTheLabel() {
        for (type in CONTROLLERS) {
            val node = node(type, description = "Rate it", label = "How was your stay?")
            assertEquals(type, "How was your stay?", node.contentDescription?.toString())
            assertEquals(type, "Rate it", node.tooltipText?.toString())
        }
    }

    @Test
    public fun testABlankLabelLeavesTheControllersOwnDescription() {
        for (type in CONTROLLERS) {
            val node = node(type, description = "Toppings", label = "")
            assertEquals(type, "Toppings", node.contentDescription?.toString())
            assertNull(type, node.tooltipText)
        }
    }

    @Test
    public fun testALabelWithAnEmptyDescriptionStillNamesTheControllerByItsText() {
        for (type in CONTROLLERS) {
            val node = node(type, description = "Toppings", label = "Pick toppings", labelDescription = "")
            assertEquals(type, "Pick toppings", node.contentDescription?.toString())
            assertEquals(type, "Toppings", node.tooltipText?.toString())
        }
    }

    @Test
    public fun testABlankDescriptionFallsBack() {
        assertEquals("Rating", node("score_controller", description = "").contentDescription?.toString())
        assertEquals("Radio group", node("radio_input_controller", description = "").contentDescription?.toString())
        val checkbox = node("checkbox_controller", description = "")
        assertNull(checkbox.contentDescription)
        assertFalse(checkbox.isScreenReaderFocusable)
    }

    @Test
    public fun testANamedCheckboxControllerIsAStop() {
        assertTrue(node("checkbox_controller", label = "Pick toppings").isScreenReaderFocusable)
        assertTrue(node("checkbox_controller", description = "Toppings").isScreenReaderFocusable)
    }

    @Test
    public fun testANamedCheckboxControllerKeepsItsListChildsRole() {
        for ((name, child) in LIST_CHILDREN) {
            val node = node("checkbox_controller", label = "Pick toppings", child = child)
            assertEquals(name, ListView::class.java.name, node.className)
            assertNotNull(name, node.collectionInfo)
            assertEquals(name, "Pick toppings", node.contentDescription?.toString())
            assertTrue(name, node.isScreenReaderFocusable)
        }
    }

    @Test
    public fun testAnUnnamedCheckboxControllerLeavesItsListChildAStop() {
        for ((name, child) in LIST_CHILDREN) {
            val node = node("checkbox_controller", child = child)
            assertEquals(name, ListView::class.java.name, node.className)
            assertTrue(name, node.isScreenReaderFocusable)
        }
    }

    @Test
    public fun testAnUnnamedCheckboxControllerKeepsItsToggleChildsName() {
        val node = node("checkbox_controller", child = CHECKBOX_TOGGLE_CHILD)
        assertEquals(CheckBox::class.java.name, node.className)
        assertTrue(node.isCheckable)
        assertEquals("I agree", node.contentDescription?.toString())
    }

    @Test
    public fun testALinearLayoutChildKeepsTheRadioGroupRole() {
        for (type in GROUPS) {
            assertEquals(type, RadioGroup::class.java.name, node(type, child = LINEAR_CHILD).className)
        }
    }

    private fun node(
        type: String,
        description: String? = null,
        label: String? = null,
        child: String = GRID_CHILD,
        labelDescription: String? = null
    ): AccessibilityNodeInfoCompat {
        val labelItem = label?.let {
            """
            {
              "size": {"width": "100%", "height": "auto"},
              "view": {
                "type": "label", "text": "$it",
                ${labelDescription?.let { d -> """"content_description": "$d",""" } ?: ""}
                "text_appearance": {"font_size": 14, "color": {"default": {"type": "hex", "hex": "#000000", "alpha": 1}}},
                "labels": {"type": "labels", "view_id": "controller", "view_type": "$type"}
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
                    "size": {"width": "100%", "height": "auto"},
                    "view": {
                      "type": "$type",
                      "identifier": "controller",
                      ${description?.let { """"content_description": "$it",""" } ?: ""}
                      "view": $child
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

        val controller = descendants(view).single { ViewCompat.hasAccessibilityDelegate(it) }
        return AccessibilityNodeInfoCompat.obtain().also { ViewCompat.onInitializeAccessibilityNodeInfo(controller, it) }
    }

    private fun descendants(view: View): List<View> =
        listOf(view) + ((view as? ViewGroup)?.let { group ->
            (0 until group.childCount).flatMap { descendants(group.getChildAt(it)) }
        } ?: emptyList())

    private companion object {
        val GROUPS = listOf("score_controller", "radio_input_controller")
        val CONTROLLERS = GROUPS + "checkbox_controller"
        const val GRID_CHILD =
            """{"type": "grid_layout", "identifier": "grid", "config": {"columns": {"type": "fixed", "count": 1}}, "items": []}"""
        const val LINEAR_CHILD = """{"type": "linear_layout", "direction": "vertical", "items": []}"""
        val LIST_CHILDREN = mapOf(
            "linear" to """{"type": "linear_layout", "direction": "vertical", "accessibility_role": {"type": "list_view"}, "items": []}""",
            "grid" to """{"type": "grid_layout", "identifier": "grid", "accessibility_role": {"type": "list_view"}, "config": {"columns": {"type": "fixed", "count": 1}}, "items": []}"""
        )
        const val CHECKBOX_TOGGLE_CHILD =
            """{"type": "checkbox_toggle_layout", "identifier": "agree", "reporting_value": "yes", "content_description": "I agree", "on_toggle_on": {"state_actions": []}, "on_toggle_off": {"state_actions": []}, "view": {"type": "container", "items": []}}"""
    }
}
