/* Copyright Airship and Contributors */

package com.urbanairship.android.layout.property

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.urbanairship.android.layout.info.ViewInfo
import com.urbanairship.json.JsonValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
public class ShadowTest {

    private fun boxShadow(blur: Int, extra: String = "") = """
        "box_shadow": {
          "color": { "default": { "hex": "#000000", "alpha": 0.5 } },
          "radius": 2,
          "blur_radius": $blur
          $extra
        }
    """

    @Test
    public fun testParsesBoxShadowWithOffsets() {
        val shadow = Shadow.fromJson(JsonValue.parseString(
            "{ ${boxShadow(8, ", \"offset_x\": 3, \"offset_y\": 4.5")} }"
        ))

        val box = requireNotNull(shadow.boxShadow)
        assertEquals(2f, box.radius)
        assertEquals(8f, box.blurRadius)
        assertEquals(3f, box.offsetX)
        assertEquals(4.5f, box.offsetY)
        assertNull(shadow.androidShadow)
    }

    @Test
    public fun testBoxShadowOffsetsDefaultToZero() {
        val box = requireNotNull(Shadow.fromJson(JsonValue.parseString("{ ${boxShadow(8)} }")).boxShadow)
        assertEquals(0f, box.offsetX)
        assertEquals(0f, box.offsetY)
    }

    @Test
    public fun testSelectorsSkipOtherPlatforms() {
        val shadow = Shadow.fromSelectorsJson(JsonValue.parseString("""
            {
              "selectors": [
                { "platform": "ios", "shadow": { ${boxShadow(1)} } },
                { "platform": "android", "shadow": { ${boxShadow(2)} } },
                { "shadow": { ${boxShadow(3)} } }
              ]
            }
        """))

        assertEquals(2f, shadow?.boxShadow?.blurRadius)
    }

    @Test
    public fun testSelectorsWithNoMatchResolveToNull() {
        val shadow = Shadow.fromSelectorsJson(JsonValue.parseString("""
            { "selectors": [ { "platform": "web", "shadow": { ${boxShadow(1)} } } ] }
        """))

        assertNull(shadow)
    }

    @Test
    public fun testViewParsesShadowAndOverride() {
        val info = ViewInfo.viewInfoFromJson(JsonValue.parseString("""
            {
              "type": "empty_view",
              "shadow": { "selectors": [ { "shadow": { ${boxShadow(4)} } } ] },
              "view_overrides": {
                "shadow": [
                  {
                    "when_state_matches": { "scope": ["pressed"], "value": { "equals": true } },
                    "value": { "selectors": [ { "shadow": { ${boxShadow(12)} } } ] }
                  }
                ]
              }
            }
        """).requireMap())

        assertEquals(4f, info.shadow?.boxShadow?.blurRadius)
        val override = info.commonViewOverrides?.shadow?.single()
        assertNotNull(override?.whenStateMatcher)
        assertEquals(12f, override?.value?.boxShadow?.blurRadius)
    }
}
