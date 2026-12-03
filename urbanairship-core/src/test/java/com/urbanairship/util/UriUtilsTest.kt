/* Copyright Airship and Contributors */
package com.urbanairship.util

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
public class UriUtilsTest {

    @Test
    public fun testGetQueryParameters() {
        val uri = Uri.parse("uairship://run-actions?a=1&b=%22two%22&a=3&empty=&flag")

        val expected = mapOf(
            "a" to listOf("1", "3"),
            "b" to listOf("\"two\""),
            "empty" to listOf(null),
            "flag" to listOf(null)
        )
        assertEquals(expected, UriUtils.getQueryParameters(uri))
    }

    @Test
    public fun testGetQueryParametersValueContainsEquals() {
        val uri = Uri.parse(
            "uairship://run-actions?open_external_url_action=%22https://example.com/review?placeid=abc=%22&other=1"
        )

        val expected = mapOf(
            "open_external_url_action" to listOf("\"https://example.com/review?placeid=abc=\""),
            "other" to listOf("1")
        )
        assertEquals(expected, UriUtils.getQueryParameters(uri))
    }
}
