/* Copyright Airship and Contributors */
package com.urbanairship.android.layout

import com.urbanairship.json.JsonValue
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
public class ModalPresentationTest {

    @Test
    public fun testDisableBackButtonIsReadFromTheAndroidBlock() {
        val presentation = parse(""""android": {"disable_back_button": true}""")
        assertTrue(presentation.disableBackButton)
    }

    @Test
    public fun testDisableBackButtonDefaultsToFalse() {
        assertFalse(parse(null).disableBackButton)
        assertFalse(parse(""""android": {}""").disableBackButton)
    }

    @Test
    public fun testDisableBackButtonOutsideTheAndroidBlockIsIgnored() {
        val presentation = parse(""""disable_back_button": true""")
        assertFalse(presentation.disableBackButton)
    }

    private fun parse(extra: String?): ModalPresentation = ModalPresentation.fromJson(
        JsonValue.parseString(
            """{"type": "modal", "default_placement": $PLACEMENT${extra?.let { ", $it" } ?: ""}}"""
        )
    )

    private companion object {
        const val PLACEMENT = """{"size": {"width": "80%", "height": "auto"}}"""
    }
}
