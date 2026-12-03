/* Copyright Airship and Contributors */
package com.urbanairship.android.layout.view

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import androidx.test.core.app.ApplicationProvider
import com.urbanairship.android.layout.environment.ModelEnvironment
import com.urbanairship.android.layout.environment.State
import com.urbanairship.android.layout.environment.ThomasCapabilities
import com.urbanairship.android.layout.environment.ThomasState
import com.urbanairship.android.layout.environment.ViewEnvironment
import com.urbanairship.android.layout.info.StackImageViewInfo
import com.urbanairship.android.layout.model.ModelProperties
import com.urbanairship.android.layout.model.StackImageViewModel
import com.urbanairship.json.JsonValue
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

/** A `stack_image_view` applies its `view_overrides` for the scene's current state. */
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
public class StackImageViewOverridesTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val viewEnvironment: ViewEnvironment = mockk(relaxed = true) {
        every { imageCache() } returns null
    }

    @Test
    public fun testItemsFollowTheMatchingOverride() {
        val (view, model) = stackImage()
        assertEquals(Color.RED, view.centerPixel())

        model.listener!!.onStateUpdated(stateWhere(THEME to "dark"))
        assertEquals(Color.BLUE, view.centerPixel())

        model.listener!!.onStateUpdated(stateWhere(THEME to "light"))
        assertEquals(Color.RED, view.centerPixel())
    }

    @Test
    public fun testALaterItemsOverrideAppliesWhenOnlyItsConditionMatches() {
        val (view, model) = stackImage(
            itemsOverrides = """
                { "when_state_matches": $DARK_PREDICATE, "value": [ ${shapeItem("#0000FF")} ] },
                { "when_state_matches": $SEPIA_PREDICATE, "value": [ ${shapeItem("#00FF00")} ] }
            """
        )

        model.listener!!.onStateUpdated(stateWhere(THEME to "sepia"))
        assertEquals(Color.GREEN, view.centerPixel())

        model.listener!!.onStateUpdated(stateWhere(THEME to "dark"))
        assertEquals(Color.BLUE, view.centerPixel())
    }

    @Test
    public fun testContentDescriptionFollowsTheMatchingOverride() {
        val (view, model) = stackImage()
        assertEquals("Declared", view.contentDescription)

        model.listener!!.onStateUpdated(stateWhere(THEME to "dark"))
        assertEquals("Dark", view.contentDescription)

        model.listener!!.onStateUpdated(stateWhere(THEME to "light"))
        assertEquals("Declared", view.contentDescription)
    }

    @Test
    public fun testLocalizedContentDescriptionOverrideFallsBackWhenItsRefIsMissing() {
        val (view, model) = stackImage(
            contentDescription = """ "localized_content_description": { "ref": "missing_ref", "fallback": "Declared" } """,
            contentDescriptionOverride = """
                "localized_content_description": [{
                  "when_state_matches": $DARK_PREDICATE,
                  "value": { "ref": "missing_ref", "fallback": "Dark" }
                }]
            """
        )
        assertEquals("Declared", view.contentDescription)

        model.listener!!.onStateUpdated(stateWhere(THEME to "dark"))
        assertEquals("Dark", view.contentDescription)
    }

    @Test
    public fun testALocalizedOverrideReplacesADeclaredPlainDescription() {
        val (view, model) = stackImage(
            contentDescriptionOverride = """
                "localized_content_description": [{
                  "when_state_matches": $DARK_PREDICATE,
                  "value": { "ref": "missing_ref", "fallback": "Dark" }
                }]
            """
        )
        assertEquals("Declared", view.contentDescription)

        model.listener!!.onStateUpdated(stateWhere(THEME to "dark"))
        assertEquals("Dark", view.contentDescription)

        model.listener!!.onStateUpdated(stateWhere(THEME to "light"))
        assertEquals("Declared", view.contentDescription)
    }

    private fun stackImage(
        itemsOverrides: String = """
            { "when_state_matches": $DARK_PREDICATE, "value": [ ${shapeItem("#0000FF")} ] }
        """,
        contentDescription: String = """ "content_description": "Declared" """,
        contentDescriptionOverride: String = """
            "content_description": [{ "when_state_matches": $DARK_PREDICATE, "value": "Dark" }]
        """
    ): Pair<StackImageView, StackImageViewModel> {
        val json = """
            {
              "type": "stack_image_view",
              "identifier": "stack",
              $contentDescription,
              "items": [ ${shapeItem("#FF0000")} ],
              "view_overrides": {
                "items": [ $itemsOverrides ],
                $contentDescriptionOverride
              }
            }
        """
        val info = StackImageViewInfo(JsonValue.parseString(json).requireMap())
        val environment: ModelEnvironment = mockk(relaxed = true)
        val model = StackImageViewModel(info, environment, ModelProperties(pagerPageId = null))
        val view = StackImageView(context, model, viewEnvironment, itemProperties = null).apply {
            layout(0, 0, BOX, BOX)
        }
        return view to model
    }

    private fun StackImageView.centerPixel(): Int {
        measure(
            View.MeasureSpec.makeMeasureSpec(BOX, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(BOX, View.MeasureSpec.EXACTLY)
        )
        layout(0, 0, BOX, BOX)
        val bitmap = Bitmap.createBitmap(BOX, BOX, Bitmap.Config.ARGB_8888)
        draw(Canvas(bitmap))
        return bitmap.getPixel(BOX / 2, BOX / 2)
    }

    /**
     * A state whose layout scope holds [entry], which is what an override matches against.
     *
     * @param entry the key and value to hold.
     * @return the state.
     */
    private fun stateWhere(entry: Pair<String, String>): ThomasState = ThomasState(
        layout = State.Layout(identifier = "test-layout").apply {
            state = mapOf(entry.first to JsonValue.wrap(entry.second))
        },
        form = null,
        pager = null,
        video = null,
        asyncView = null,
        capabilities = ThomasCapabilities.NONE
    )

    private companion object {
        private const val BOX = 100
        private const val THEME = "theme"
        private const val DARK_PREDICATE = """{ "scope": ["$THEME"], "value": { "equals": "dark" } }"""
        private const val SEPIA_PREDICATE = """{ "scope": ["$THEME"], "value": { "equals": "sepia" } }"""

        private fun shapeItem(hex: String) = """
            {
              "type": "shape",
              "shape": {
                "type": "rectangle",
                "color": { "default": { "type": "hex", "hex": "$hex", "alpha": 1 } }
              }
            }
        """
    }
}
