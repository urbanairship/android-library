/* Copyright Airship and Contributors */

package com.urbanairship.android.layout.util

import android.net.Uri
import android.webkit.MimeTypeMap
import android.webkit.WebResourceResponse
import com.urbanairship.UALog
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream

/**
 * Builds the response a media WebView gets for a video that was downloaded before display, so
 * the `<video>` element plays the local file instead of streaming the remote one. The WebView
 * keeps file access off, so the file is handed over by intercepting the request for the remote
 * URL rather than by loading a `file://` URL.
 *
 * The media player asks for byte ranges (to seek, loop, and read the index at the end of an
 * MP4), so a `Range` header gets a 206 with just that range.
 */
internal object CachedVideoResponse {

    private val RANGE_RE = Regex("""bytes=(\d*)-(\d*)""")

    fun create(file: File, url: String, requestHeaders: Map<String, String>?): WebResourceResponse? {
        val length = file.length()
        if (!file.isFile || length <= 0) {
            return null
        }

        val mimeType = MimeTypeMap.getFileExtensionFromUrl(url)
            .takeIf { it.isNotEmpty() }
            ?.let { MimeTypeMap.getSingleton().getMimeTypeFromExtension(it.lowercase()) }
            ?: "video/mp4"

        val rangeHeader = requestHeaders?.entries
            ?.firstOrNull { it.key.equals("Range", ignoreCase = true) }
            ?.value

        val range = rangeHeader?.let { parseRange(it, length) }
        if (rangeHeader != null && range == null) {
            return WebResourceResponse(
                mimeType, null, 416, "Range Not Satisfiable",
                mapOf("Content-Range" to "bytes */$length"),
                ByteArrayInputStream(ByteArray(0))
            )
        }

        return try {
            if (range == null) {
                WebResourceResponse(
                    mimeType, null, 200, "OK",
                    mapOf(
                        "Accept-Ranges" to "bytes",
                        "Content-Length" to length.toString()
                    ),
                    FileInputStream(file)
                )
            } else {
                val (start, end) = range
                val stream = FileInputStream(file)
                try {
                    stream.skipFully(start)
                } catch (e: IOException) {
                    stream.close()
                    throw e
                }
                WebResourceResponse(
                    mimeType, null, 206, "Partial Content",
                    mapOf(
                        "Accept-Ranges" to "bytes",
                        "Content-Range" to "bytes $start-$end/$length",
                        "Content-Length" to (end - start + 1).toString()
                    ),
                    BoundedInputStream(stream, end - start + 1)
                )
            }
        } catch (e: IOException) {
            UALog.w(e) { "Unable to serve cached video $url, streaming instead" }
            null
        }
    }

    /**
     * Whether a WebView request is for the cached video's url. The WebView hands back a
     * canonical form of the authored url (lowercased host, escaped path, `/` for an empty
     * path), so the two are compared by their parts rather than as strings.
     */
    fun matches(request: Uri, cachedUrl: String): Boolean {
        val cached = Uri.parse(cachedUrl)
        return request.scheme.equals(cached.scheme, ignoreCase = true)
                && request.host.equals(cached.host, ignoreCase = true)
                && request.port == cached.port
                && request.path.orEmpty().ifEmpty { "/" } == cached.path.orEmpty().ifEmpty { "/" }
                && request.query == cached.query
    }

    /** Returns the inclusive byte range a `Range` header asks for, or null if it can't be served. */
    internal fun parseRange(header: String, length: Long): Pair<Long, Long>? {
        val match = RANGE_RE.matchEntire(header.trim()) ?: return null
        val (startText, endText) = match.destructured

        val (start, end) = when {
            // `bytes=-N`: the last N bytes.
            startText.isEmpty() -> {
                val suffix = endText.toLongOrNull() ?: return null
                if (suffix <= 0) return null
                maxOf(0, length - suffix) to length - 1
            }
            else -> {
                val start = startText.toLongOrNull() ?: return null
                val end = endText.toLongOrNull()?.coerceAtMost(length - 1) ?: (length - 1)
                start to end
            }
        }

        return if (start in 0..end && start < length) start to end else null
    }

    private fun InputStream.skipFully(count: Long) {
        var remaining = count
        while (remaining > 0) {
            val skipped = skip(remaining)
            if (skipped <= 0) throw IOException("Unable to skip to $count")
            remaining -= skipped
        }
    }

    private class BoundedInputStream(stream: InputStream, private var remaining: Long) : FilterInputStream(stream) {
        override fun read(): Int {
            if (remaining <= 0) return -1
            val result = super.read()
            if (result >= 0) remaining--
            return result
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (remaining <= 0) return -1
            val result = super.read(b, off, minOf(len.toLong(), remaining).toInt())
            if (result > 0) remaining -= result
            return result
        }

        override fun available(): Int = minOf(super.available().toLong(), remaining).toInt()
    }
}
