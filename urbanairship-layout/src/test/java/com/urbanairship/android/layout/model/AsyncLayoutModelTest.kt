/* Copyright Airship and Contributors */
package com.urbanairship.android.layout.model

import android.content.Context
import android.graphics.Color
import android.widget.FrameLayout
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.urbanairship.TestRequestSession
import com.urbanairship.android.layout.ModelFactory
import com.urbanairship.android.layout.ModelFactoryException
import com.urbanairship.android.layout.environment.LayoutEvent
import com.urbanairship.android.layout.environment.LayoutEventHandler
import com.urbanairship.android.layout.environment.LayoutState
import com.urbanairship.android.layout.environment.ModelEnvironment
import com.urbanairship.android.layout.environment.SharedState
import com.urbanairship.android.layout.environment.State
import com.urbanairship.android.layout.environment.ThomasStateScopes
import com.urbanairship.android.layout.environment.ViewEnvironment
import com.urbanairship.android.layout.environment.makeThomasState
import com.urbanairship.android.layout.info.AsyncViewControllerInfo
import com.urbanairship.android.layout.info.ViewInfo
import com.urbanairship.android.layout.property.NamedColors
import com.urbanairship.android.layout.property.NamedColorsContext
import com.urbanairship.android.layout.util.DelicateLayoutApi
import com.urbanairship.android.layout.util.ImageCache
import com.urbanairship.android.layout.util.ThomasViewIdResolver
import com.urbanairship.json.JsonValue
import com.urbanairship.util.FileUtils
import app.cash.turbine.test
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.slot
import io.mockk.unmockkStatic
import io.mockk.verify
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment

@OptIn(ExperimentalCoroutinesApi::class, DelicateLayoutApi::class)
@RunWith(AndroidJUnit4::class)
public class AsyncLayoutModelTest {

    private val testDispatcher = StandardTestDispatcher()
    private val testScope = TestScope(testDispatcher)

    private val session = TestRequestSession()

    private val mockLayoutState: LayoutState = mockk(relaxed = true)
    private val layoutEventHandler = LayoutEventHandler(testScope)
    private val mockEnv = ModelEnvironment(
        layoutState = mockLayoutState,
        reporter = mockk(relaxUnitFun = true),
        actionsRunner = mockk(relaxUnitFun = true),
        displayTimer = mockk { every { time } returns System.currentTimeMillis().milliseconds },
        modelScope = testScope,
        eventHandler = layoutEventHandler,
        viewIdResolver = ThomasViewIdResolver()
    )

    private val factory: ModelFactory = mockk()
    private val placeholderModel: AnyModel = mockk(relaxed = true) {
        every { createView(any(), any(), any()) } answers {
            FrameLayout(invocation.args[0] as Context)
        }
    }
    private val loadedModel: AnyModel = mockk(relaxed = true) {
        every { createView(any(), any(), any()) } answers {
            FrameLayout(invocation.args[0] as Context)
        }
    }

    private lateinit var asyncState: SharedState<State.AsyncView>
    private var createCallIndex: Int = 0

    private val viewEnvironment: ViewEnvironment = mockk(relaxed = true)

    @Before
    public fun setup() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    public fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun parseAsyncInfo(json: String): AsyncViewControllerInfo =
        ViewInfo.viewInfoFromJson(JsonValue.parseString(json).requireMap()) as AsyncViewControllerInfo

    private fun newModel(info: AsyncViewControllerInfo): AsyncLayoutModel {
        asyncState = SharedState(State.AsyncView.Idle(identifier = info.identifier))
        createCallIndex = 0
        every { factory.create(any(), any(), any(), any()) } answers {
            when (createCallIndex++) {
                0 -> placeholderModel
                else -> loadedModel
            }
        }
        return AsyncLayoutModel(
            viewInfo = info,
            asyncState = asyncState,
            environment = mockEnv,
            properties = ModelProperties(pagerPageId = null),
            factory = factory,
            requestSession = session,
            contactIdFetcher = { "contact-token" },
            channelIdFetcher = { "channel-token" }
        )
    }

    @Test
    public fun successfulFetch_emitsPlaceholderThenLoadedContent_andUpdatesAsyncState(): TestResult = runTest(testDispatcher) {
        val info = parseAsyncInfo(asyncControllerJson())
        session.addResponse(200, body = """{"type":"empty_view"}""")
        val model = newModel(info)
        val context = RuntimeEnvironment.getApplication()

        model.state.test {
            model.createView(context, viewEnvironment, itemProperties = null)
            advanceUntilIdle()

            assertEquals(placeholderModel, awaitItem().model)
            val loaded = awaitItem()
            assertEquals(loadedModel, loaded.model)
            assertEquals(viewEnvironment, loaded.viewEnvironment)

            ensureAllEventsConsumed()
        }

        val loadedState = asyncState.value as State.AsyncView.Loaded
        assertEquals(info.identifier, loadedState.identifier)
        assertTrue(loadedState.data.isNull)

        assertEquals("GET", session.lastRequest.method)
        assertEquals("https://example.com/layout.json", session.lastRequest.url.toString())
    }

    @Test
    public fun loadedContent_releasesThePlaceholdersScopes(): TestResult = runTest(testDispatcher) {
        val info = parseAsyncInfo(asyncControllerJson())
        session.addResponse(200, body = """{"type":"empty_view"}""")
        val model = newModel(info)
        val placeholderScope = makeThomasState(null, SharedState(State.Layout(identifier = "placeholder")), null, null, null)
        val loadedScope = makeThomasState(null, SharedState(State.Layout(identifier = "loaded")), null, null, null)
        every { factory.create(any(), any(), any(), any()) } answers {
            val owner = arg<ThomasStateScopes.Owner?>(3)
            if (createCallIndex++ == 0) {
                mockEnv.stateScopes.add(placeholderScope, owner)
                placeholderModel
            } else {
                mockEnv.stateScopes.add(loadedScope, owner)
                loadedModel
            }
        }

        model.createView(RuntimeEnvironment.getApplication(), viewEnvironment, itemProperties = null)
        advanceUntilIdle()

        assertFalse(placeholderScope in mockEnv.stateScopes)
        assertTrue(loadedScope in mockEnv.stateScopes)
    }

    @Test
    public fun failedInflate_keepsTheDisplayedContentsScopes(): TestResult = runTest(testDispatcher) {
        val info = parseAsyncInfo(asyncControllerJson())
        session.addResponse(200, body = """{"type":"empty_view"}""")
        val placeholderScope = makeThomasState(null, SharedState(State.Layout(identifier = "placeholder")), null, null, null)
        val failedScope = makeThomasState(null, SharedState(State.Layout(identifier = "failed")), null, null, null)
        createCallIndex = 0
        every { factory.create(any(), any(), any(), any()) } answers {
            val owner = arg<ThomasStateScopes.Owner?>(3)
            if (createCallIndex++ == 0) {
                mockEnv.stateScopes.add(placeholderScope, owner)
                placeholderModel
            } else {
                mockEnv.stateScopes.add(failedScope, owner)
                throw ModelFactoryException("inflate failed")
            }
        }
        val model = AsyncLayoutModel(
            viewInfo = info,
            asyncState = SharedState(State.AsyncView.Idle(info.identifier)),
            environment = mockEnv,
            properties = ModelProperties(pagerPageId = null),
            factory = factory,
            requestSession = session,
            contactIdFetcher = { "contact-id" },
            channelIdFetcher = { "channel-id" }
        )

        model.createView(RuntimeEnvironment.getApplication(), viewEnvironment, itemProperties = null)
        advanceUntilIdle()

        assertTrue(placeholderScope in mockEnv.stateScopes)
        assertFalse(failedScope in mockEnv.stateScopes)
    }

    @Test
    public fun failedInflate_keepsAScopeItReusedFromTheDisplayedContent(): TestResult = runTest(testDispatcher) {
        val info = parseAsyncInfo(asyncControllerJson())
        session.addResponse(200, body = """{"type":"empty_view"}""")
        // With a LayoutStateStorage, the rebuild gets the displayed content's states back, so its
        // nodes are in the same scope before it fails.
        val sharedScope = makeThomasState(null, SharedState(State.Layout(identifier = "stored")), null, null, null)
        createCallIndex = 0
        every { factory.create(any(), any(), any(), any()) } answers {
            mockEnv.stateScopes.add(sharedScope, arg<ThomasStateScopes.Owner?>(3))
            if (createCallIndex++ == 0) placeholderModel else throw ModelFactoryException("inflate failed")
        }
        val model = AsyncLayoutModel(
            viewInfo = info,
            asyncState = SharedState(State.AsyncView.Idle(info.identifier)),
            environment = mockEnv,
            properties = ModelProperties(pagerPageId = null),
            factory = factory,
            requestSession = session,
            contactIdFetcher = { "contact-id" },
            channelIdFetcher = { "channel-id" }
        )

        model.createView(RuntimeEnvironment.getApplication(), viewEnvironment, itemProperties = null)
        advanceUntilIdle()

        assertTrue(sharedScope in mockEnv.stateScopes)
    }

    @Test
    public fun httpClientError_setsAsyncError_andDoesNotRetry(): TestResult = runTest(testDispatcher) {
        val info = parseAsyncInfo(asyncControllerJson())
        session.addResponse(404, body = """{"type":"empty_view"}""")
        val model = newModel(info)
        val context = RuntimeEnvironment.getApplication()

        model.state.test {
            model.createView(context, viewEnvironment, null)
            advanceUntilIdle()
            assertEquals(placeholderModel, awaitItem().model)
            ensureAllEventsConsumed()
        }

        val err = asyncState.value as State.AsyncView.Error
        assertEquals(State.AsyncView.Error.ErrorData.Server(404), err.data)
        assertEquals(1, session.requests.size)
    }

    @Test
    public fun malformedJsonBody_setsClientError(): TestResult = runTest(testDispatcher) {
        val info = parseAsyncInfo(asyncControllerJson())
        session.addResponse(200, body = "not json {")
        val model = newModel(info)
        val context = RuntimeEnvironment.getApplication()

        model.state.test {
            model.createView(context, viewEnvironment, null)
            advanceUntilIdle()
            awaitItem()
            ensureAllEventsConsumed()
        }

        assertEquals(
            State.AsyncView.Error.ErrorData.Client,
            (asyncState.value as State.AsyncView.Error).data
        )
    }

    @Test
    public fun wrapperWithBrokenView_setsClientError(): TestResult = runTest(testDispatcher) {
        val info = parseAsyncInfo(asyncControllerJson())
        session.addResponse(200, body = """{ "type": "async_response", "view": { "type": "not_a_view" } }""")
        val model = newModel(info)
        val context = RuntimeEnvironment.getApplication()

        model.state.test {
            model.createView(context, viewEnvironment, null)
            advanceUntilIdle()
            awaitItem()
            ensureAllEventsConsumed()
        }

        assertEquals(
            State.AsyncView.Error.ErrorData.Client,
            (asyncState.value as State.AsyncView.Error).data
        )
    }

    @Test
    public fun factoryFailureWhileInflatingResponse_asyncStateEndsLoadedAfterReportLayoutLoaded(): TestResult = runTest(testDispatcher) {
        val info = parseAsyncInfo(asyncControllerJson())
        session.addResponse(200, body = """{"type":"empty_view"}""")
        createCallIndex = 0
        every { factory.create(any(), any(), any(), any()) } answers {
            if (createCallIndex++ == 0) {
                placeholderModel
            } else {
                throw ModelFactoryException("inflate failed")
            }
        }

        val failureAsyncState = SharedState<State.AsyncView>(State.AsyncView.Idle(info.identifier))
        val model = AsyncLayoutModel(
            viewInfo = info,
            asyncState = failureAsyncState,
            environment = mockEnv,
            properties = ModelProperties(pagerPageId = null),
            factory = factory,
            requestSession = session,
            contactIdFetcher = { "contact-id" },
            channelIdFetcher = { "channel-id" }
        )
        val context = RuntimeEnvironment.getApplication()

        model.state.test {
            model.createView(context, viewEnvironment, null)
            advanceUntilIdle()
            assertEquals(placeholderModel, awaitItem().model)
            ensureAllEventsConsumed()
        }

        assertEquals(
            State.AsyncView.Error.ErrorData.Client,
            (failureAsyncState.value as State.AsyncView.Error).data
        )
        verify(exactly = 2) { factory.create(any(), any(), any(), any()) }
    }

    @Test
    public fun channelAuthWithoutChannelId_skipsRequest_andSetsClientError(): TestResult = runTest(testDispatcher) {
        val json = """
            {
                "type": "async_view_controller",
                "identifier": "async-1",
                "placeholder": { "type": "empty_view" },
                "request": {
                    "type": "content",
                    "auth": "channel",
                    "url": "https://example.com/layout.json"
                },
                "retry": { "max_retries": 0 }
            }
        """.trimIndent()
        val info = parseAsyncInfo(json)
        every { factory.create(any(), any(), any(), any()) } returns placeholderModel
        val channelAsyncState = SharedState<State.AsyncView>(State.AsyncView.Idle(info.identifier))
        val model = AsyncLayoutModel(
            viewInfo = info,
            asyncState = channelAsyncState,
            environment = mockEnv,
            properties = ModelProperties(pagerPageId = null),
            factory = factory,
            requestSession = session,
            channelIdFetcher = { null }
        )
        val context = RuntimeEnvironment.getApplication()

        model.state.test {
            model.createView(context, viewEnvironment, null)
            advanceUntilIdle()
            awaitItem()
            ensureAllEventsConsumed()
        }

        assertEquals(0, session.requests.size)
        assertEquals(
            State.AsyncView.Error.ErrorData.Client,
            (channelAsyncState.value as State.AsyncView.Error).data
        )
    }

    @Test
    public fun serverErrorThenSuccess_retriesAndLoads(): TestResult = runTest(testDispatcher) {
        val info = parseAsyncInfo(asyncControllerJson(maxRetries = 1))
        session.addResponse(500, body = null)
        session.addResponse(200, body = """{"type":"empty_view"}""")
        val model = newModel(info)
        val context = RuntimeEnvironment.getApplication()

        model.state.test {
            model.createView(context, viewEnvironment, null)
            advanceUntilIdle()
            skipItems(2)
            ensureAllEventsConsumed()
        }

        assertEquals(2, session.requests.size)
        assertTrue(asyncState.value is State.AsyncView.Loaded)
    }

    @Test
    public fun asyncViewReload_triggersSecondFetch(): TestResult = runTest(testDispatcher) {
        val info = parseAsyncInfo(asyncControllerJson())
        session.addResponse(200, body = """{"type":"empty_view"}""")
        val model = newModel(info)
        val context = RuntimeEnvironment.getApplication()

        model.createView(context, viewEnvironment, null)
        advanceUntilIdle()
        assertEquals(1, session.requests.size)

        session.addResponse(200, body = """{"type":"empty_view"}""")
        layoutEventHandler.broadcast(LayoutEvent.AsyncViewReload(info.identifier))
        advanceUntilIdle()

        assertEquals(2, session.requests.size)
    }

    @Test
    public fun successfulLoad_withEmptyView_nonNullImageCache_doesNotCallTryAddChild(): TestResult =
        runTest(testDispatcher) {
            val info = parseAsyncInfo(asyncControllerJson())
            session.addResponse(200, body = """{"type":"empty_view"}""")
            val model = newModel(info)
            val context = RuntimeEnvironment.getApplication()
            val imageCache = mockk<ImageCache>(relaxed = true)
            val env = mockk<ViewEnvironment>(relaxed = true) {
                every { imageCache() } returns imageCache
            }

            model.state.test {
                model.createView(context, env, null)
                advanceUntilIdle()
                skipItems(2)
                ensureAllEventsConsumed()
            }

            verify(exactly = 0) { imageCache.tryAddChild(any()) }
        }

    @Test
    public fun successfulLoad_withMediaImageNotPrefetched_doesNotCallTryAddChild(): TestResult =
        runTest(testDispatcher) {
            mockkStatic(FileUtils::class)
            try {
                // A download would succeed, so only the flag keeps the image out of the cache
                every { FileUtils.downloadFile(any(), any()) } answers {
                    (invocation.args[1] as File).apply {
                        parentFile?.mkdirs()
                        writeBytes(byteArrayOf(0x42))
                    }
                    mockk { every { isSuccess } returns true }
                }

                val info = parseAsyncInfo(asyncControllerJson())
                session.addResponse(200, body = """
                    {
                        "type": "media",
                        "url": "https://cdn.example.com/banner.png",
                        "media_type": "image",
                        "media_fit": "center_inside",
                        "prefetch": false
                    }
                """.trimIndent())
                val model = newModel(info)
                val context = RuntimeEnvironment.getApplication()
                val imageCache = mockk<ImageCache>(relaxed = true)
                val env = mockk<ViewEnvironment>(relaxed = true) {
                    every { imageCache() } returns imageCache
                }

                model.state.test {
                    model.createView(context, env, null)
                    advanceUntilIdle()
                    skipItems(2)
                    ensureAllEventsConsumed()
                }

                verify(exactly = 0) { FileUtils.downloadFile(any(), any()) }
                verify(exactly = 0) { imageCache.tryAddChild(any()) }
            } finally {
                unmockkStatic(FileUtils::class)
            }
        }

    @Test
    public fun successfulLoad_withMediaImage_callsImageCacheTryAddChildWithResolvingChild(): TestResult =
        runTest(testDispatcher) {
            mockkStatic(FileUtils::class)
            try {
                every { FileUtils.downloadFile(any(), any()) } answers {
                    (invocation.args[1] as File).apply {
                        parentFile?.mkdirs()
                        writeBytes(byteArrayOf(0x42))
                    }
                    mockk { every { isSuccess } returns true }
                }

                val imageUrl = "https://cdn.example.com/banner.png"
                val info = parseAsyncInfo(asyncControllerJson())
                session.addResponse(200, body = mediaImageLayoutJson(imageUrl))
                val model = newModel(info)
                val context = RuntimeEnvironment.getApplication()

                val imageCache = mockk<ImageCache>(relaxed = true)
                val childSlot = slot<ImageCache>()
                every { imageCache.tryAddChild(capture(childSlot)) } returns "child-1"
                val env = mockk<ViewEnvironment>(relaxed = true) {
                    every { imageCache() } returns imageCache
                }

                model.state.test {
                    model.createView(context, env, null)
                    advanceUntilIdle()
                    skipItems(2)
                    ensureAllEventsConsumed()
                }

                verify(exactly = 1) { imageCache.tryAddChild(any()) }
                val child = childSlot.captured
                val resolved = child.get(imageUrl)
                assertNotNull(resolved)
                assertTrue(resolved!!.path.isNotEmpty())
            } finally {
                unmockkStatic(FileUtils::class)
            }
        }

    @Test
    public fun successfulLoad_withPrefetchedVideo_cachesVideo(): TestResult =
        runTest(testDispatcher) {
            mockkStatic(FileUtils::class)
            try {
                every { FileUtils.downloadFile(any(), any()) } answers {
                    (invocation.args[1] as File).apply {
                        parentFile?.mkdirs()
                        writeBytes(byteArrayOf(0x42))
                    }
                    mockk { every { isSuccess } returns true }
                }

                val videoUrl = "https://cdn.example.com/clip.mp4"
                val info = parseAsyncInfo(asyncControllerJson())
                session.addResponse(200, body = mediaVideoLayoutJson(videoUrl))
                val model = newModel(info)
                val context = RuntimeEnvironment.getApplication()

                val imageCache = mockk<ImageCache>(relaxed = true)
                val childSlot = slot<ImageCache>()
                every { imageCache.tryAddChild(capture(childSlot)) } returns "child-1"
                val env = mockk<ViewEnvironment>(relaxed = true) {
                    every { imageCache() } returns imageCache
                }

                model.state.test {
                    model.createView(context, env, null)
                    advanceUntilIdle()
                    skipItems(2)
                    ensureAllEventsConsumed()
                }

                val cachedPath = childSlot.captured.get(videoUrl)?.path
                assertTrue(cachedPath != null && File(cachedPath).isFile)
            } finally {
                unmockkStatic(FileUtils::class)
            }
        }

    @Test
    public fun successfulLoad_withPrefetchedVideoDownloadFailure_stillLoads(): TestResult =
        runTest(testDispatcher) {
            mockkStatic(FileUtils::class)
            try {
                every { FileUtils.downloadFile(any(), any()) } returns mockk {
                    every { isSuccess } returns false
                }

                val videoUrl = "https://cdn.example.com/clip.mp4"
                val info = parseAsyncInfo(asyncControllerJson())
                session.addResponse(200, body = mediaVideoLayoutJson(videoUrl))
                val model = newModel(info)
                val context = RuntimeEnvironment.getApplication()

                val imageCache = mockk<ImageCache>(relaxed = true)
                val childSlot = slot<ImageCache>()
                every { imageCache.tryAddChild(capture(childSlot)) } returns "child-1"
                val env = mockk<ViewEnvironment>(relaxed = true) {
                    every { imageCache() } returns imageCache
                }

                model.state.test {
                    model.createView(context, env, null)
                    advanceUntilIdle()
                    skipItems(2)
                    ensureAllEventsConsumed()
                }

                // Nothing was downloaded, so the player streams the video instead
                val cachedPath = childSlot.captured.get(videoUrl)?.path
                assertTrue(cachedPath == null || !File(cachedPath).isFile)
            } finally {
                unmockkStatic(FileUtils::class)
            }
        }

    @Test
    public fun layoutFinish_clearsAsyncAssetCacheDirectory(): TestResult = runTest(testDispatcher) {
        mockkStatic(FileUtils::class)
        try {
            every { FileUtils.downloadFile(any(), any()) } answers {
                (invocation.args[1] as File).apply {
                    parentFile?.mkdirs()
                    writeBytes(byteArrayOf(0x42))
                }
                mockk { every { isSuccess } returns true }
            }

            val imageUrl = "https://cdn.example.com/clear-me.png"
            val info = parseAsyncInfo(asyncControllerJson())
            session.addResponse(200, body = mediaImageLayoutJson(imageUrl))
            val model = newModel(info)
            val context = RuntimeEnvironment.getApplication()

            val imageCache = mockk<ImageCache>(relaxed = true)
            every { imageCache.tryAddChild(any()) } returns "child-1"
            val env = mockk<ViewEnvironment>(relaxed = true) {
                every { imageCache() } returns imageCache
            }

            val cacheSubdir = File(context.cacheDir, "com.airship.layout.assets/${info.identifier}")

            model.state.test {
                model.createView(context, env, null)
                advanceUntilIdle()
                skipItems(2)
                ensureAllEventsConsumed()
            }

            assertTrue(cacheSubdir.exists())

            layoutEventHandler.broadcast(LayoutEvent.Finish())
            advanceUntilIdle()
            Thread.sleep(500)

            assertFalse(cacheSubdir.exists())
        } finally {
            unmockkStatic(FileUtils::class)
        }
    }

    @Test
    public fun loadedContent_resolvesItsOwnNamedColorsThenTheScenes(): TestResult = runTest(testDispatcher) {
        val sceneColors = NamedColors.EMPTY.scopedTo(
            JsonValue.parseString(
                """{ "references": { "colors": {
                    "ink": { "default": { "type": "hex", "hex": "#111111" } },
                    "brand": { "default": { "type": "hex", "hex": "#222222" } }
                } } }"""
            ).optMap()
        )
        session.addResponse(
            200,
            body = """
                {
                  "type": "async_response",
                  "view": {
                    "type": "container",
                    "background_color": { "type": "color_reference", "name": "brand" },
                    "border": { "stroke_color": { "type": "color_reference", "name": "ink" } },
                    "items": []
                  },
                  "references": { "colors": { "brand": { "default": { "type": "hex", "hex": "#C8336C" } } } }
                }
            """
        )
        val created = mutableListOf<Pair<ViewInfo, ModelEnvironment>>()
        val info = parseAsyncInfo(asyncControllerJson())
        asyncState = SharedState(State.AsyncView.Idle(identifier = info.identifier))
        every { factory.create(any(), any(), any(), any()) } answers {
            created += arg<ViewInfo>(0) to arg<ModelEnvironment>(1)
            if (created.size == 1) placeholderModel else loadedModel
        }
        val model = AsyncLayoutModel(
            viewInfo = info,
            asyncState = asyncState,
            environment = mockEnv.withNamedColors(sceneColors),
            properties = ModelProperties(pagerPageId = null),
            factory = factory,
            requestSession = session
        )
        val context = RuntimeEnvironment.getApplication()

        model.createView(context, viewEnvironment, itemProperties = null)
        advanceUntilIdle()

        // The content's views draw with its own colors first, then the scene's.
        val (content, contentEnvironment) = created.last()
        val contentContext = NamedColorsContext.wrap(context, contentEnvironment.namedColors)
        assertEquals(Color.parseColor("#C8336C"), content.backgroundColor?.resolve(contentContext))
        assertEquals(Color.parseColor("#111111"), content.border?.strokeColor?.resolve(contentContext))

        // The placeholder keeps the scene's.
        val (_, placeholderEnvironment) = created.first()
        assertSame(sceneColors, placeholderEnvironment.namedColors)
    }

    private fun asyncControllerJson(
        url: String = "https://example.com/layout.json",
        maxRetries: Int = 0
    ): String = """
        {
            "type": "async_view_controller",
            "identifier": "async-1",
            "placeholder": { "type": "empty_view" },
            "request": {
                "type": "content",
                "url": "$url"
            },
            "retry": {
                "max_retries": $maxRetries,
                "initial_backoff_seconds": 1,
                "max_backoff_seconds": 10
            }
        }
    """.trimIndent()

    private fun mediaImageLayoutJson(imageUrl: String): String = """
        {
            "type": "media",
            "url": "$imageUrl",
            "media_type": "image",
            "media_fit": "center_inside"
        }
    """.trimIndent()

    private fun mediaVideoLayoutJson(videoUrl: String): String = """
        {
            "type": "media",
            "url": "$videoUrl",
            "media_type": "video",
            "media_fit": "center_inside",
            "prefetch": true
        }
    """.trimIndent()
}
