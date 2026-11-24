/* Copyright Airship and Contributors */

package com.urbanairship.android.layout.util

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import junit.framework.TestCase.assertEquals
import junit.framework.TestCase.assertFalse
import junit.framework.TestCase.assertNull
import junit.framework.TestCase.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
public class CachedVideoResponseTest {

    private lateinit var file: File
    private val bytes = ByteArray(100) { it.toByte() }

    @Before
    public fun setUp() {
        file = File.createTempFile("cached-video", null).apply { writeBytes(bytes) }
    }

    @After
    public fun tearDown() {
        file.delete()
    }

    @Test
    public fun testNoRangeServesWholeFile() {
        val response = CachedVideoResponse.create(file, URL, emptyMap())!!

        assertEquals(200, response.statusCode)
        assertEquals("100", response.responseHeaders["Content-Length"])
        assertEquals("bytes", response.responseHeaders["Accept-Ranges"])
        assertEquals(bytes.toList(), response.data.readBytes().toList())
    }

    @Test
    public fun testRangeServesPartialContent() {
        val response = CachedVideoResponse.create(file, URL, mapOf("Range" to "bytes=10-19"))!!

        assertEquals(206, response.statusCode)
        assertEquals("bytes 10-19/100", response.responseHeaders["Content-Range"])
        assertEquals("10", response.responseHeaders["Content-Length"])
        assertEquals(bytes.copyOfRange(10, 20).toList(), response.data.readBytes().toList())
    }

    @Test
    public fun testOpenEndedRangeServesToEnd() {
        val response = CachedVideoResponse.create(file, URL, mapOf("range" to "bytes=90-"))!!

        assertEquals(206, response.statusCode)
        assertEquals("bytes 90-99/100", response.responseHeaders["Content-Range"])
        assertEquals(bytes.copyOfRange(90, 100).toList(), response.data.readBytes().toList())
    }

    @Test
    public fun testRangeOutsideFileIsNotSatisfiable() {
        val response = CachedVideoResponse.create(file, URL, mapOf("Range" to "bytes=100-"))!!

        assertEquals(416, response.statusCode)
        assertEquals("bytes */100", response.responseHeaders["Content-Range"])
        assertEquals(0, response.data.readBytes().size)
    }

    @Test
    public fun testMissingFileStreamsInstead() {
        file.delete()
        assertNull(CachedVideoResponse.create(file, URL, emptyMap()))
    }

    @Test
    public fun testMatchesCanonicalRequestUrl() {
        fun matches(request: String, cached: String) = CachedVideoResponse.matches(Uri.parse(request), cached)

        assertTrue(matches(URL, URL))
        assertTrue(matches("https://example.com/my%20video.mp4?a=1", "https://Example.COM/my video.mp4?a=1"))
        assertTrue(matches("https://example.com/", "https://example.com"))

        assertFalse(matches("https://example.com/other.mp4", URL))
        assertFalse(matches("https://other.com/video.mp4", URL))
        assertFalse(matches("http://example.com/video.mp4", URL))
        assertFalse(matches("https://example.com/video.mp4?lang=fr", "https://example.com/video.mp4?lang=en"))
    }

    @Test
    public fun testParseRange() {
        assertEquals(0L to 99L, CachedVideoResponse.parseRange("bytes=0-", 100))
        assertEquals(0L to 99L, CachedVideoResponse.parseRange("bytes=0-500", 100))
        assertEquals(80L to 99L, CachedVideoResponse.parseRange("bytes=-20", 100))
        assertEquals(0L to 99L, CachedVideoResponse.parseRange("bytes=-500", 100))
        assertNull(CachedVideoResponse.parseRange("bytes=20-10", 100))
        assertNull(CachedVideoResponse.parseRange("bytes=-0", 100))
        assertNull(CachedVideoResponse.parseRange("bytes=0-1,5-6", 100))
        assertNull(CachedVideoResponse.parseRange("items=0-1", 100))
    }

    private companion object {
        private const val URL = "https://example.com/video.mp4"
    }
}
