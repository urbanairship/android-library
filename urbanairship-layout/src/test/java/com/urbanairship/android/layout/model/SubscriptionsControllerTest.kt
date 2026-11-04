/* Copyright Airship and Contributors */

package com.urbanairship.android.layout.model

import android.content.Context
import com.urbanairship.android.layout.environment.LayoutEvent
import com.urbanairship.android.layout.environment.LayoutState
import com.urbanairship.android.layout.environment.ModelEnvironment
import com.urbanairship.android.layout.environment.SharedState
import com.urbanairship.android.layout.environment.State
import com.urbanairship.android.layout.environment.SubscriptionsEdit
import com.urbanairship.android.layout.environment.SubscriptionsError
import com.urbanairship.android.layout.environment.SubscriptionsException
import com.urbanairship.android.layout.environment.SubscriptionsProvider
import com.urbanairship.android.layout.environment.SubscriptionsSnapshot
import com.urbanairship.android.layout.environment.ViewEnvironment
import com.urbanairship.android.layout.info.SubscriptionsControllerInfo
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
public class SubscriptionsControllerTest {

    private val testDispatcher = StandardTestDispatcher()
    private val testScope = TestScope(testDispatcher)
    private val events = MutableSharedFlow<LayoutEvent>()
    private val mockView: AnyModel = mockk(relaxed = true)

    /** Hands out a stream per `updates()` call that the test feeds and can end. */
    private class FakeProvider : SubscriptionsProvider {
        val streams = mutableListOf<Channel<Result<SubscriptionsSnapshot>>>()

        override fun updates(): Flow<Result<SubscriptionsSnapshot>> =
            Channel<Result<SubscriptionsSnapshot>>(Channel.UNLIMITED).also { streams += it }.receiveAsFlow()

        override fun apply(edit: SubscriptionsEdit) {}
    }

    private val provider = FakeProvider()
    private val state = SharedState<State.Subscriptions>(State.Subscriptions.Loading("sub"))
    private val snapshot = SubscriptionsSnapshot(channelSubscriptions = setOf("alerts"))

    private lateinit var controller: SubscriptionsController

    @Before
    public fun setUp() {
        Dispatchers.setMain(testDispatcher)

        val environment: ModelEnvironment = mockk(relaxed = true) {
            every { modelScope } returns testScope
            every { layoutState } returns LayoutState.EMPTY
            every { layoutEvents } returns events
            every { subscriptionsProvider } returns provider
        }

        controller = SubscriptionsController(
            viewInfo = mockk<SubscriptionsControllerInfo>(relaxed = true) { every { identifier } returns "sub" },
            view = mockView,
            subscriptionsState = state,
            environment = environment,
            properties = ModelProperties(pagerPageId = null)
        )
        testScope.runCurrent()
    }

    @After
    public fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun createView() {
        controller.createView(mockk<Context>(relaxed = true), mockk<ViewEnvironment>(relaxed = true), ItemProperties(size = null))
        testScope.runCurrent()
    }

    private fun refreshEvent(identifier: String) {
        testScope.runCurrent()
        testScope.launch { events.emit(LayoutEvent.SubscriptionsRefresh(identifier)) }
        testScope.runCurrent()
    }

    @Test
    public fun testNothingLoadsUntilTheViewIsCreated() {
        assertEquals(0, provider.streams.size)
        assertEquals(State.Subscriptions.Loading("sub"), state.changes.value)
    }

    @Test
    public fun testCreatingTheViewStartsLoadingAndPublishesSnapshots() {
        createView()

        assertEquals(1, provider.streams.size)
        assertEquals(State.Subscriptions.Loading("sub"), state.changes.value)

        provider.streams[0].trySend(Result.success(snapshot))
        testScope.runCurrent()
        assertEquals(State.Subscriptions.Loaded("sub", snapshot), state.changes.value)

        val next = snapshot.copy(channelSubscriptions = setOf("alerts", "promos"))
        provider.streams[0].trySend(Result.success(next))
        testScope.runCurrent()
        assertEquals(State.Subscriptions.Loaded("sub", next), state.changes.value)
    }

    @Test
    public fun testCreatingTheViewAgainDoesNotStartASecondStream() {
        createView()
        createView()

        provider.streams[0].trySend(Result.success(snapshot))
        testScope.runCurrent()
        createView()

        assertEquals(1, provider.streams.size)
        assertEquals(State.Subscriptions.Loaded("sub", snapshot), state.changes.value)
    }

    @Test
    public fun testAFailureSetsTheErrorAndEndsTheStream() {
        createView()
        provider.streams[0].trySend(Result.success(snapshot))
        provider.streams[0].trySend(Result.failure(SubscriptionsException(SubscriptionsError.UNAVAILABLE)))
        testScope.runCurrent()
        assertEquals(State.Subscriptions.Error("sub", SubscriptionsError.UNAVAILABLE), state.changes.value)

        // Nothing after the failure is read.
        provider.streams[0].trySend(Result.success(snapshot))
        testScope.runCurrent()
        assertEquals(State.Subscriptions.Error("sub", SubscriptionsError.UNAVAILABLE), state.changes.value)
    }

    @Test
    public fun testAnyOtherFailureIsFailed() {
        createView()
        provider.streams[0].trySend(Result.failure(IllegalStateException("boom")))
        testScope.runCurrent()

        assertEquals(State.Subscriptions.Error("sub", SubscriptionsError.FAILED), state.changes.value)
    }

    @Test
    public fun testAStreamThatEndsIsFailed() {
        createView()
        provider.streams[0].trySend(Result.success(snapshot))
        provider.streams[0].close()
        testScope.runCurrent()

        assertEquals(State.Subscriptions.Error("sub", SubscriptionsError.FAILED), state.changes.value)
    }

    @Test
    public fun testRefreshRestartsAStreamThatFailed() {
        createView()
        provider.streams[0].trySend(Result.failure(SubscriptionsException(SubscriptionsError.FAILED)))
        testScope.runCurrent()

        refreshEvent("sub")

        assertEquals(2, provider.streams.size)
        assertEquals(State.Subscriptions.Loading("sub"), state.changes.value)

        provider.streams[1].trySend(Result.success(snapshot))
        testScope.runCurrent()
        assertEquals(State.Subscriptions.Loaded("sub", snapshot), state.changes.value)
    }

    @Test
    public fun testRefreshDoesNothingWhileAStreamIsActive() {
        createView()
        refreshEvent("sub")
        assertEquals(1, provider.streams.size)

        provider.streams[0].trySend(Result.success(snapshot))
        testScope.runCurrent()
        refreshEvent("sub")

        assertEquals(1, provider.streams.size)
        assertEquals(State.Subscriptions.Loaded("sub", snapshot), state.changes.value)
    }

    @Test
    public fun testRefreshForAnotherControllerIsIgnored() {
        createView()
        provider.streams[0].trySend(Result.failure(SubscriptionsException(SubscriptionsError.FAILED)))
        testScope.runCurrent()

        refreshEvent("other")

        assertEquals(1, provider.streams.size)
        assertEquals(State.Subscriptions.Error("sub", SubscriptionsError.FAILED), state.changes.value)
    }
}
