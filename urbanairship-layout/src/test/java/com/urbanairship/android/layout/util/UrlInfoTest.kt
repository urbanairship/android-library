/* Copyright Airship and Contributors */

package com.urbanairship.android.layout.util

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.urbanairship.android.layout.info.LayoutInfo
import com.urbanairship.json.JsonValue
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

    /** Only a plain `video` file is downloaded ahead of time; YouTube and Vimeo are web embeds. */
    @Test
    public fun testOnlyPlainVideoIsPrefetched() {
        fun urls(mediaType: String, url: String = "https://example.com/video.mp4") = UrlInfo.from(
            LayoutInfo(JsonValue.parseString(mediaLayout(mediaType, url)).optMap()).view
        )

        assertTrue(urls("video").single().let { it.type == UrlInfo.UrlType.VIDEO && it.prefetch })
        assertTrue(urls("youtube").single().let { it.type == UrlInfo.UrlType.VIDEO && !it.prefetch })
        assertTrue(urls("vimeo").single().let { it.type == UrlInfo.UrlType.VIDEO && !it.prefetch })
        // A streaming manifest alone can't play from a local copy
        assertTrue(urls("video", "https://example.com/live.m3u8?token=1").single().let { !it.prefetch })
        assertTrue(urls("video", "https://example.com/stream.mpd").single().let { !it.prefetch })
    }

    private companion object {
        private fun mediaLayout(mediaType: String, url: String) = """
            {
              "version": 1,
              "presentation": {
                "type": "modal",
                "default_placement": {
                  "size": { "width": "100%", "height": "100%" }
                }
              },
              "view": {
                "type": "media",
                "media_type": "$mediaType",
                "media_fit": "center_inside",
                "url": "$url"
              }
            }
        """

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
