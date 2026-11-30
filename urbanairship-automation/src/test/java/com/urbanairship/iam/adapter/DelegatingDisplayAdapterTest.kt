package com.urbanairship.iam.adapter

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.urbanairship.TestActivityMonitor
import com.urbanairship.iam.InAppMessage
import com.urbanairship.android.layout.assets.AirshipCachedAssets
import com.urbanairship.iam.content.AirshipLayout
import com.urbanairship.iam.content.Banner
import com.urbanairship.iam.content.HTML
import com.urbanairship.iam.content.InAppMessageDisplayContent
import com.urbanairship.iam.getUrlInfos
import com.urbanairship.iam.info.InAppMessageMediaInfo
import com.urbanairship.automation.utils.NetworkMonitor
import com.urbanairship.json.JsonValue
import app.cash.turbine.test
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import junit.framework.TestCase.assertFalse
import junit.framework.TestCase.assertTrue
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
public class DelegatingDisplayAdapterTest
{
    private val asset: AirshipCachedAssets = mockk()

    private val isNetworkConnected = MutableStateFlow(false)
    private val networkMonitor: NetworkMonitor = mockk() {
        every { isConnected } returns isNetworkConnected
    }

    private val delegate: DelegatingDisplayAdapter.Delegate = mockk(relaxed = true) {
        every { activityPredicate } returns null
    }
    private val activityMonitor = TestActivityMonitor()


    @Test
    public fun testIsReadyActivity(): TestResult = runTest {
        val message = InAppMessage(
            name = "no assets",
            displayContent = InAppMessageDisplayContent.BannerContent(
                Banner(placement = Banner.Placement.BOTTOM, template = Banner.Template.MEDIA_LEFT)
            )
        )
        assertTrue(message.getUrlInfos().isEmpty())

        makeAdapter(message).isReady.test {
            assertFalse(awaitItem())
            activityMonitor.resumeActivity(mockk())
            assertTrue(awaitItem())
        }
    }

    @Test
    public fun testIsReadyNoAssets(): TestResult = runTest {
        activityMonitor.resumeActivity(mockk())

        val message = InAppMessage(
            name = "no assets",
            displayContent = InAppMessageDisplayContent.BannerContent(
                Banner(placement = Banner.Placement.BOTTOM, template = Banner.Template.MEDIA_LEFT)
            )
        )
        assertTrue(message.getUrlInfos().isEmpty())

        makeAdapter(message).isReady.test {
            assertTrue(awaitItem())
        }
    }

    @Test
    public fun testIsReadyImageAssetCached(): TestResult = runTest {
        activityMonitor.resumeActivity(mockk())

        val message = InAppMessage(
            name = "image assets",
            displayContent = InAppMessageDisplayContent.BannerContent(
                Banner(
                    media = InAppMessageMediaInfo(
                        url = "https://image.url",
                        type = InAppMessageMediaInfo.MediaType.IMAGE,
                        description = null),
                    placement = Banner.Placement.BOTTOM,
                    template = Banner.Template.MEDIA_LEFT)
            )
        )

        every { asset.isCached("https://image.url") } returns true

        val adapter = makeAdapter(message)
        assertTrue(adapter.isReady.value)
        adapter.isReady.test {
            assertTrue(awaitItem())
        }

        verify { asset.isCached("https://image.url") }
    }

    @Test
    public fun testIsReadyImageAssetNotCached(): TestResult = runTest {
        activityMonitor.resumeActivity(mockk())

        val message = InAppMessage(
            name = "image assets",
            displayContent = InAppMessageDisplayContent.BannerContent(
                Banner(
                    media = InAppMessageMediaInfo(
                        url = "https://image.url",
                        type = InAppMessageMediaInfo.MediaType.IMAGE,
                        description = null),
                    placement = Banner.Placement.BOTTOM,
                    template = Banner.Template.MEDIA_LEFT)
            )
        )

        every { asset.isCached("https://image.url") } returns false

        makeAdapter(message).isReady.test {
            assertFalse(awaitItem())
            isNetworkConnected.value = true
            assertTrue(awaitItem())
        }

        verify { asset.isCached("https://image.url") }
    }

    @Test
    public fun testIsReadyVideoAsset(): TestResult = runTest {
        activityMonitor.resumeActivity(mockk())

        val message = InAppMessage(
            name = "video assets",
            displayContent = InAppMessageDisplayContent.BannerContent(
                Banner(
                    media = InAppMessageMediaInfo(
                        url = "https://video.url",
                        type = InAppMessageMediaInfo.MediaType.VIDEO,
                        description = null),
                    placement = Banner.Placement.BOTTOM,
                    template = Banner.Template.MEDIA_LEFT)
            )
        )

        makeAdapter(message).isReady.test {
            assertFalse(awaitItem())
            isNetworkConnected.value = true
            assertTrue(awaitItem())
        }
    }

    @Test
    public fun testIsReadySceneVideoCached(): TestResult = runTest {
        activityMonitor.resumeActivity(mockk())

        every { asset.isCached("https://example.com/video.mp4") } returns true

        makeAdapter(sceneMessage("video", prefetch = true)).isReady.test {
            assertTrue(awaitItem())
        }
    }

    @Test
    public fun testIsReadySceneVideoNotCached(): TestResult = runTest {
        activityMonitor.resumeActivity(mockk())

        every { asset.isCached("https://example.com/video.mp4") } returns false

        makeAdapter(sceneMessage("video", prefetch = true)).isReady.test {
            assertFalse(awaitItem())
            isNetworkConnected.value = true
            assertTrue(awaitItem())
        }
    }

    @Test
    public fun testIsReadySceneYouTubeIgnoresCache(): TestResult = runTest {
        activityMonitor.resumeActivity(mockk())

        // A YouTube embed is never prefetched, so it always needs the network
        every { asset.isCached(any()) } returns true

        makeAdapter(sceneMessage("youtube")).isReady.test {
            assertFalse(awaitItem())
            isNetworkConnected.value = true
            assertTrue(awaitItem())
        }
    }

    @Test
    public fun testIsReadyHTMLAsset(): TestResult = runTest {
        activityMonitor.resumeActivity(mockk())

        val message = InAppMessage(
            name = "video assets",
            displayContent = InAppMessageDisplayContent.HTMLContent(
                HTML("https://html.url", allowFullscreenDisplay = true)
            )
        )

        makeAdapter(message).isReady.test {
            assertFalse(awaitItem())
            isNetworkConnected.value = true
            assertTrue(awaitItem())
        }
    }

    @Test
    public fun testIsReadyHTMLAssetDoesNotRequireConnectivity(): TestResult = runTest {
        activityMonitor.resumeActivity(mockk())

        val message = InAppMessage(
            name = "video assets",
            displayContent = InAppMessageDisplayContent.HTMLContent(
                HTML("https://html.url", allowFullscreenDisplay = true, requiresConnectivity = false)
            )
        )

        makeAdapter(message).isReady.test {
            assertTrue(awaitItem())
        }
    }


    @Test
    public fun testIsReadySceneMediaNotPrefetchedIgnoresCache(): TestResult = runTest {
        activityMonitor.resumeActivity(mockk())

        // Media the layout doesn't prefetch loads on display, so it needs the network
        every { asset.isCached(any()) } returns true

        for (message in listOf(sceneMessage("video"), sceneMessage("image", prefetch = false))) {
            isNetworkConnected.value = false
            makeAdapter(message).isReady.test {
                assertFalse(awaitItem())
                isNetworkConnected.value = true
                assertTrue(awaitItem())
            }
        }
    }

    private fun sceneMessage(mediaType: String, prefetch: Boolean? = null): InAppMessage {
        val flag = prefetch?.let { ", \"prefetch\": $it" } ?: ""
        val layout = AirshipLayout.fromJson(JsonValue.parseString("""
            { "layout": {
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
                "url": "https://example.com/video.mp4"$flag
              }
            } }
        """))
        return InAppMessage(
            name = "scene $mediaType",
            displayContent = InAppMessageDisplayContent.AirshipLayoutContent(layout)
        )
    }

    private fun makeAdapter(message: InAppMessage): DelegatingDisplayAdapter {
        return DelegatingDisplayAdapter(
            message = message,
            assets = asset,
            delegate = delegate,
            networkMonitor = networkMonitor,
            activityMonitor = activityMonitor
        )
    }
}
