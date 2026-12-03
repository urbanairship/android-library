/* Copyright Airship and Contributors */

package com.urbanairship.android.layout.util

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.urbanairship.android.layout.info.LayoutInfo
import com.urbanairship.json.JsonValue
import junit.framework.TestCase.assertEquals
import junit.framework.TestCase.assertFalse
import junit.framework.TestCase.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
public class UrlInfoTest {

    /**
     * Banner nubs are authored as stack_image_view content, so image_url items in a
     * stack_image_view must be included in URL extraction for prefetch.
     */
    @Test
    public fun testBannerStackImageViewImageUrlIsExtracted() {
        val layout = LayoutInfo(JsonValue.parseString(BANNER_NUB_LAYOUT).optMap())

        val urls = UrlInfo.from(layout.view)

        assertTrue(urls.any {
            it.type == UrlInfo.UrlType.IMAGE && it.url == "https://example.com/nub.png"
        })
    }

    /** An image a stack image can switch to on state is prefetched with the one it starts on. */
    @Test
    public fun testStackImageOverrideImageUrlsAreExtracted() {
        for (type in listOf("stack_image_view", "stack_image_button")) {
            val view = """
                {
                  "type": "$type",
                  "identifier": "stack",
                  "items": [{ "type": "image_url", "url": "https://example.com/declared.png", "media_fit": "center_inside" }],
                  "view_overrides": {
                    "items": [{
                      "value": [{
                        "type": "image_url",
                        "url": "https://example.com/override.png",
                        "media_fit": "center_inside",
                        "url_selectors": [{ "url": "https://example.com/override-dark.png", "dark_mode": true }]
                      }]
                    }]
                  }
                }
            """
            val urls = UrlInfo.from(LayoutInfo(JsonValue.parseString(layout(view)).optMap()).view).map { it.url }

            assertEquals(
                type,
                listOf(
                    "https://example.com/declared.png",
                    "https://example.com/override.png",
                    "https://example.com/override-dark.png"
                ),
                urls
            )
        }
    }

    /** Only a plain `video` file is downloaded ahead of time; YouTube and Vimeo are web embeds. */
    @Test
    public fun testOnlyPlainVideoIsPrefetched() {
        fun urls(mediaType: String, url: String = "https://example.com/video.mp4") = UrlInfo.from(
            LayoutInfo(JsonValue.parseString(mediaLayout(mediaType, url, prefetch = true)).optMap()).view
        )

        assertTrue(urls("video").single().let { it.type == UrlInfo.UrlType.VIDEO && it.prefetch })
        assertTrue(urls("youtube").single().let { it.type == UrlInfo.UrlType.VIDEO && !it.prefetch })
        assertTrue(urls("vimeo").single().let { it.type == UrlInfo.UrlType.VIDEO && !it.prefetch })
        // A streaming manifest alone can't play from a local copy
        assertTrue(urls("video", "https://example.com/live.m3u8?token=1").single().let { !it.prefetch })
        assertTrue(urls("video", "https://example.com/stream.mpd").single().let { !it.prefetch })
    }

    /** Images are prefetched unless the layout opts out; video only when it opts in. */
    @Test
    public fun testMediaPrefetchFlag() {
        fun prefetch(mediaType: String, prefetch: Boolean?, background: Boolean): Boolean {
            val media = mediaJson(mediaType, "https://example.com/media", prefetch)
            val view = if (background) """{ "type": "container", "items": [], "backgrounds": [$media] }""" else media
            return UrlInfo.from(LayoutInfo(JsonValue.parseString(layout(view)).optMap()).view).single().prefetch
        }

        for (background in listOf(false, true)) {
            assertTrue(prefetch("image", null, background))
            assertFalse(prefetch("image", false, background))
            assertFalse(prefetch("video", null, background))
            assertTrue(prefetch("video", true, background))
        }
    }

    /** A view's `url_selectors` and `view_overrides` urls follow its flag. */
    @Test
    public fun testPrefetchFlagAppliesToSelectorsAndOverrides() {
        fun prefetch(mediaType: String, flag: Boolean?): List<Boolean> {
            val json = flag?.let { ", \"prefetch\": $it" } ?: ""
            val media = """
                {
                  "type": "media",
                  "media_type": "$mediaType",
                  "media_fit": "center_inside",
                  "url": "https://example.com/media",
                  "url_selectors": [{ "url": "https://example.com/selector", "dark_mode": true }],
                  "view_overrides": {
                    "url": [{ "value": "https://example.com/override" }],
                    "url_selectors": [{ "value": [{ "url": "https://example.com/override-selector", "dark_mode": true }] }]
                  }$json
                }
            """
            val infos = UrlInfo.from(LayoutInfo(JsonValue.parseString(layout(media)).optMap()).view)
            assertEquals(4, infos.size)
            return infos.map { it.prefetch }
        }

        assertTrue(prefetch("image", null).all { it })
        assertTrue(prefetch("image", false).none { it })
        assertTrue(prefetch("video", null).none { it })
        assertTrue(prefetch("video", true).all { it })
    }

    private companion object {
        private fun mediaJson(mediaType: String, url: String, prefetch: Boolean?): String {
            val flag = prefetch?.let { ", \"prefetch\": $it" } ?: ""
            return """
                {
                  "type": "media",
                  "media_type": "$mediaType",
                  "media_fit": "center_inside",
                  "url": "$url"$flag
                }
            """
        }

        private fun layout(view: String) = """
            {
              "version": 1,
              "presentation": {
                "type": "modal",
                "default_placement": {
                  "size": { "width": "100%", "height": "100%" }
                }
              },
              "view": $view
            }
        """

        private fun mediaLayout(mediaType: String, url: String, prefetch: Boolean?) =
            layout(mediaJson(mediaType, url, prefetch))

        // Adapted from the devapp MOBILE-5724-nub-stack-image-view.yaml sample, with an
        // image_url item added alongside the shape item.
        private const val BANNER_NUB_LAYOUT = """
            {
              "version": 1,
              "presentation": {
                "type": "banner",
                "default_placement": {
                  "size": { "width": "100%", "height": "auto" },
                  "position": { "horizontal": "center", "vertical": "bottom" }
                }
              },
              "view": {
                "type": "linear_layout",
                "direction": "vertical",
                "items": [
                  {
                    "size": { "width": 36, "height": 5 },
                    "view": {
                      "type": "stack_image_view",
                      "identifier": "banner_nub",
                      "items": [
                        {
                          "type": "shape",
                          "shape": {
                            "type": "rectangle",
                            "aspect_ratio": 7.2,
                            "scale": 1,
                            "color": { "default": { "type": "hex", "hex": "#B0B3C1", "alpha": 1 } },
                            "border": { "radius": 3 }
                          }
                        },
                        {
                          "type": "image_url",
                          "url": "https://example.com/nub.png",
                          "media_fit": "center_inside"
                        }
                      ]
                    }
                  },
                  {
                    "size": { "width": "100%", "height": "auto" },
                    "view": {
                      "type": "label",
                      "text": "Banner content",
                      "text_appearance": {
                        "font_size": 15,
                        "alignment": "center",
                        "color": { "default": { "type": "hex", "hex": "#1A1A2E", "alpha": 1 } }
                      }
                    }
                  }
                ]
              }
            }
        """
    }
}
