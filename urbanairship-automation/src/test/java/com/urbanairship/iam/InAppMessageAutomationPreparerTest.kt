package com.urbanairship.iam

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.urbanairship.automation.AutomationAudience
import com.urbanairship.automation.engine.DelegatePreparerResult
import com.urbanairship.automation.engine.PreparedScheduleInfo
import com.urbanairship.iam.adapter.DisplayAdapter
import com.urbanairship.iam.adapter.DisplayAdapterFactory
import com.urbanairship.iam.analytics.InAppMessageAnalyticsFactory
import com.urbanairship.android.layout.assets.AirshipCachedAssets
import com.urbanairship.android.layout.assets.AssetCacheManager
import com.urbanairship.iam.content.AirshipLayout
import com.urbanairship.iam.content.Banner
import com.urbanairship.iam.content.InAppMessageDisplayContent
import com.urbanairship.iam.coordinator.DisplayCoordinator
import com.urbanairship.iam.coordinator.DisplayCoordinatorManager
import com.urbanairship.iam.info.InAppMessageMediaInfo
import com.urbanairship.json.JsonValue
import java.util.UUID
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import junit.framework.TestCase.assertEquals
import junit.framework.TestCase.assertNull
import junit.framework.TestCase.assertTrue
import junit.framework.TestCase.fail
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
public class InAppMessageAutomationPreparerTest {
    private val assetsManager: AssetCacheManager = mockk()
    private val adapterFactory: DisplayAdapterFactory = mockk()
    private val coordinatorManager: DisplayCoordinatorManager = mockk()
    private val analyticsFactory: InAppMessageAnalyticsFactory = mockk(relaxed = true)

    private val message = InAppMessage(
        name = "test",
        displayContent = InAppMessageDisplayContent.BannerContent(
            Banner(
                media = InAppMessageMediaInfo("https://banner.url", InAppMessageMediaInfo.MediaType.IMAGE, null),
                placement = Banner.Placement.BOTTOM,
                template = Banner.Template.MEDIA_LEFT
            )
        )
    )
    private val preparedScheduleInfo = PreparedScheduleInfo(
        scheduleId = UUID.randomUUID().toString(),
        campaigns = JsonValue.wrap("campaigns"),
        contactId = UUID.randomUUID().toString(),
        triggerSessionId = UUID.randomUUID().toString(),
        additionalAudienceCheckResult = true
    )

    private val preparer = InAppMessageAutomationPreparer(assetsManager, coordinatorManager, adapterFactory, analyticsFactory)

    @Test
    public fun testPrepare(): TestResult = runTest {
        val cachedAsset: AirshipCachedAssets = mockk()
        coEvery { assetsManager.cacheAsset(any(), any()) } answers {
            assertEquals(preparedScheduleInfo.scheduleId, firstArg())
            assertEquals(listOf("https://banner.url"), secondArg())
            Result.success(cachedAsset)
        }

        val coordinator: DisplayCoordinator = mockk()
        every { coordinatorManager.displayCoordinator(any()) } answers {
            assertEquals(message, firstArg())
            coordinator
        }

        val adapter: DisplayAdapter = mockk()
        every { adapterFactory.makeAdapter(any(), any(), any(), any()) } answers {
            assertEquals(message, firstArg())
            assertEquals(cachedAsset, thirdArg())
            Result.success(adapter)
        }

        val result = (preparer.prepare(message, preparedScheduleInfo).getOrThrow() as DelegatePreparerResult.Prepared).data
        assertEquals(message, result.message)
        assertEquals(coordinator, result.displayCoordinator)
        assertEquals(adapter, result.displayAdapter)
    }

    @Test
    public fun testPrepareFailedAssets(): TestResult = runTest {
        val coordinator: DisplayCoordinator = mockk()
        every { coordinatorManager.displayCoordinator(any()) } returns coordinator

        val adapter: DisplayAdapter = mockk()
        every { adapterFactory.makeAdapter(any(), any(), any(), any()) } returns Result.success(adapter)

        coEvery { assetsManager.cacheAsset(any(), any()) } answers  {
            throw IllegalArgumentException()
        }

        try {
            preparer.prepare(message, preparedScheduleInfo)
            fail()
        } catch (_: IllegalArgumentException) {}
    }

    @Test
    public fun testPrepareCachesSceneVideoNotEmbeds(): TestResult = runTest {
        val layout = AirshipLayout.fromJson(JsonValue.parseString("""{ "layout": $SCENE_MEDIA_LAYOUT }"""))
        val sceneMessage = InAppMessage(
            name = "scene",
            displayContent = InAppMessageDisplayContent.AirshipLayoutContent(layout)
        )

        val cachedAsset: AirshipCachedAssets = mockk()
        var cachedUrls: List<String>? = null
        coEvery { assetsManager.cacheAsset(any(), any()) } answers {
            cachedUrls = secondArg()
            Result.success(cachedAsset)
        }
        every { coordinatorManager.displayCoordinator(any()) } returns mockk()
        every { adapterFactory.makeAdapter(any(), any(), any(), any()) } returns Result.success(mockk())

        preparer.prepare(sceneMessage, preparedScheduleInfo).getOrThrow()

        assertEquals(
            setOf("https://example.com/video.mp4", "https://example.com/image.png"),
            cachedUrls?.toSet()
        )
    }

    @Test
    public fun testPrepareSkipsMediaNotPrefetched(): TestResult = runTest {
        fun media(type: String, url: String, flag: String = "") = """
            {
              "size": { "width": "100%", "height": "auto" },
              "view": { "type": "media", "media_type": "$type", "media_fit": "center_inside", "url": "$url"$flag }
            }
        """
        val layout = AirshipLayout.fromJson(JsonValue.parseString("""
            { "layout": {
              "version": 1,
              "presentation": {
                "type": "modal",
                "default_placement": { "size": { "width": "100%", "height": "100%" } }
              },
              "view": {
                "type": "linear_layout",
                "direction": "vertical",
                "items": [
                  ${media("video", "https://example.com/default.mp4")},
                  ${media("image", "https://example.com/opted-out.png", ", \"prefetch\": false")},
                  ${media("image", "https://example.com/default.png")}
                ]
              }
            } }
        """))
        val sceneMessage = InAppMessage(
            name = "scene",
            displayContent = InAppMessageDisplayContent.AirshipLayoutContent(layout)
        )

        var cachedUrls: List<String>? = null
        coEvery { assetsManager.cacheAsset(any(), any()) } answers {
            cachedUrls = secondArg()
            Result.success(mockk())
        }
        every { coordinatorManager.displayCoordinator(any()) } returns mockk()
        every { adapterFactory.makeAdapter(any(), any(), any(), any()) } returns Result.success(mockk())

        preparer.prepare(sceneMessage, preparedScheduleInfo).getOrThrow()

        assertEquals(listOf("https://example.com/default.png"), cachedUrls)
    }

    @Test
    public fun testPrepareStreamsVideoWhenCachingItFails(): TestResult = runTest {
        val layout = AirshipLayout.fromJson(JsonValue.parseString("""{ "layout": $SCENE_MEDIA_LAYOUT }"""))
        val sceneMessage = InAppMessage(
            name = "scene",
            displayContent = InAppMessageDisplayContent.AirshipLayoutContent(layout)
        )

        val cachedAsset: AirshipCachedAssets = mockk()
        val requests = mutableListOf<List<String>>()
        coEvery { assetsManager.cacheAsset(any(), any()) } answers {
            requests.add(secondArg())
            if (requests.size == 1) throw IllegalStateException("Failed to download asset")
            Result.success(cachedAsset)
        }
        every { coordinatorManager.displayCoordinator(any()) } returns mockk()
        every { adapterFactory.makeAdapter(any(), any(), any(), any()) } returns Result.success(mockk())

        preparer.prepare(sceneMessage, preparedScheduleInfo).getOrThrow()

        // The message still prepares with its images, without the video that failed
        assertEquals(2, requests.size)
        assertEquals(listOf("https://example.com/image.png"), requests[1])
    }

    @Test
    public fun testPrepareFailedAdapter(): TestResult = runTest {
        val asset: AirshipCachedAssets = mockk()
        coEvery { assetsManager.cacheAsset(any(), any()) } returns Result.success(asset)

        val coordinator: DisplayCoordinator = mockk()
        every { coordinatorManager.displayCoordinator(any()) } returns coordinator

        every { adapterFactory.makeAdapter(any(), any(), any(), any()) } returns Result.failure(IllegalArgumentException("failed"))

        assertTrue(preparer.prepare(message, preparedScheduleInfo).isFailure)
    }

    @Test
    public fun testOnCheckSuppressionNotSet(): TestResult = runTest {
        assertNull(preparer.onCheckSuppression)
    }

    @Test
    public fun testOnCheckSuppressionShow(): TestResult = runTest {
        val cachedAsset: AirshipCachedAssets = mockk()
        coEvery { assetsManager.cacheAsset(any(), any()) } returns Result.success(cachedAsset)
        every { coordinatorManager.displayCoordinator(any()) } returns mockk()
        every { adapterFactory.makeAdapter(any(), any(), any(), any()) } returns Result.success(mockk())

        preparer.onCheckSuppression = { _, _ -> SuppressionResult.Show }

        val result = preparer.prepare(message, preparedScheduleInfo).getOrThrow()
        assertTrue(result is DelegatePreparerResult.Prepared)
    }

    @Test
    public fun testOnCheckSuppressionSkip(): TestResult = runTest {
        preparer.onCheckSuppression = { _, _ -> SuppressionResult.Suppress(AutomationAudience.MissBehavior.SKIP) }

        val result = preparer.prepare(message, preparedScheduleInfo).getOrThrow()
        assertEquals(DelegatePreparerResult.Skip, result)
    }

    @Test
    public fun testOnCheckSuppressionCancel(): TestResult = runTest {
        preparer.onCheckSuppression = { _, _ -> SuppressionResult.Suppress(AutomationAudience.MissBehavior.CANCEL) }

        val result = preparer.prepare(message, preparedScheduleInfo).getOrThrow()
        assertEquals(DelegatePreparerResult.Cancel, result)
    }

    @Test
    public fun testOnCheckSuppressionPenalize(): TestResult = runTest {
        preparer.onCheckSuppression = { _, _ -> SuppressionResult.Suppress(AutomationAudience.MissBehavior.PENALIZE) }

        val result = preparer.prepare(message, preparedScheduleInfo).getOrThrow()
        assertEquals(DelegatePreparerResult.Penalize, result)
    }

    @Test
    public fun testOnCheckSuppressionPassesMessageAndScheduleId(): TestResult = runTest {
        var capturedMessage: InAppMessage? = null
        var capturedScheduleId: String? = null

        preparer.onCheckSuppression = { msg, id ->
            capturedMessage = msg
            capturedScheduleId = id
            SuppressionResult.Suppress(AutomationAudience.MissBehavior.SKIP)
        }

        preparer.prepare(message, preparedScheduleInfo)

        assertEquals(message, capturedMessage)
        assertEquals(preparedScheduleInfo.scheduleId, capturedScheduleId)
    }

    @Test
    public fun testOnCheckSuppressionFiresAnalytics(): TestResult = runTest {
        preparer.onCheckSuppression = { _, _ -> SuppressionResult.Suppress(AutomationAudience.MissBehavior.SKIP) }

        preparer.prepare(message, preparedScheduleInfo)

        coVerify { analyticsFactory.makeAnalytics(message, preparedScheduleInfo) }
    }

    @Test
    public fun testCancelled(): TestResult = runTest {
        val scheduleID = UUID.randomUUID().toString()
        coEvery { assetsManager.clearCache(any()) } answers { }

        preparer.cancelled(scheduleID)
        coVerify { assetsManager.clearCache(eq(scheduleID)) }
    }

    private companion object {
        private const val SCENE_MEDIA_LAYOUT = """
            {
              "version": 1,
              "presentation": {
                "type": "modal",
                "default_placement": {
                  "size": { "width": "100%", "height": "100%" }
                }
              },
              "view": {
                "type": "linear_layout",
                "direction": "vertical",
                "items": [
                  {
                    "size": { "width": "100%", "height": "auto" },
                    "view": {
                      "type": "media",
                      "media_type": "video",
                      "media_fit": "center_inside",
                      "url": "https://example.com/video.mp4",
                      "prefetch": true
                    }
                  },
                  {
                    "size": { "width": "100%", "height": "auto" },
                    "view": {
                      "type": "media",
                      "media_type": "youtube",
                      "media_fit": "center_inside",
                      "url": "https://www.youtube.com/embed/abc"
                    }
                  },
                  {
                    "size": { "width": "100%", "height": "auto" },
                    "view": {
                      "type": "media",
                      "media_type": "image",
                      "media_fit": "center_inside",
                      "url": "https://example.com/image.png"
                    }
                  }
                ]
              }
            }
        """
    }
}
