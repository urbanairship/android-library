/* Copyright Airship and Contributors */
package com.urbanairship.android.layout.info

import com.urbanairship.android.layout.property.MediaFit
import com.urbanairship.android.layout.property.Position
import com.urbanairship.json.JsonValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
public class StackImageViewInfoTest {

    @Test
    public fun testParsesViewOverrides() {
        val info = ViewInfo.viewInfoFromJson(
            JsonValue.parseString(
                """
                {
                  "type": "stack_image_view",
                  "identifier": "stack",
                  "items": [{ "type": "image_url", "url": "https://example.com/declared.png", "media_fit": "center_inside" }],
                  "view_overrides": {
                    "items": [{
                      "when_state_matches": { "scope": ["theme"], "value": { "equals": "dark" } },
                      "value": [{ "type": "image_url", "url": "https://example.com/dark.png", "media_fit": "center_inside" }]
                    }],
                    "content_description": [{ "value": "Dark" }],
                    "localized_content_description": [{ "value": { "ref": "dark_ref", "fallback": "Dark" } }]
                  }
                }
                """.trimIndent()
            ).requireMap()
        ) as StackImageViewInfo

        val overrides = requireNotNull(info.viewOverrides)
        assertEquals(
            listOf(StackItemInfo.ImageItem("https://example.com/dark.png", MediaFit.CENTER_INSIDE, Position.CENTER)),
            overrides.items?.single()?.value
        )
        assertEquals("Dark", overrides.contentDescription?.single()?.value)
        assertEquals("Dark", overrides.localizedContentDescription?.single()?.value?.fallback)
    }

    @Test
    public fun testParsesImageItemScale() {
        val item = StackItemInfo.fromJson(
            JsonValue.parseString(
                """{ "type": "image_url", "url": "https://example.com/a.png", "media_fit": "center_inside", "scale": 0.4 }"""
            )
        ) as StackItemInfo.ImageItem

        assertEquals(0.4f, item.scale)
    }

    @Test
    public fun testImageItemScaleDefaultsToFullSize() {
        val item = StackItemInfo.fromJson(
            JsonValue.parseString(
                """{ "type": "image_url", "url": "https://example.com/a.png", "media_fit": "center_inside" }"""
            )
        ) as StackItemInfo.ImageItem

        assertEquals(1f, item.scale)
    }

    @Test
    public fun testImageItemScaleIsClampedToFullSize() {
        assertEquals(1f, imageItemScale("1.5"))
        assertEquals(0f, imageItemScale("-0.5"))
    }

    @Test
    public fun testImageItemScaleThatIsNotANumberIsFullSize() {
        assertEquals(1f, imageItemScale("\"half\""))
    }

    private fun imageItemScale(scale: String): Float = (StackItemInfo.fromJson(
        JsonValue.parseString(
            """{ "type": "image_url", "url": "https://example.com/a.png", "media_fit": "center_inside", "scale": $scale }"""
        )
    ) as StackItemInfo.ImageItem).scale

    @Test
    public fun testViewOverridesAreOptional() {
        val info = ViewInfo.viewInfoFromJson(
            JsonValue.parseString(
                """{ "type": "stack_image_view", "identifier": "stack", "items": [] }"""
            ).requireMap()
        ) as StackImageViewInfo

        assertNull(info.viewOverrides)
    }
}
