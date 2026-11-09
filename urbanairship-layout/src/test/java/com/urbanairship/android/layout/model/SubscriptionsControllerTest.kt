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
import com.urbanairship.android.layout.environment.ListState
import com.urbanairship.android.layout.environment.SubscriptionsException
import com.urbanairship.android.layout.environment.SubscriptionsListType
import com.urbanairship.android.layout.environment.SubscriptionsProvider
import com.urbanairship.android.layout.environment.SubscriptionsSnapshot
import com.urbanairship.android.layout.environment.SubscriptionsUpdates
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

    /** A session the test feeds and can end, and that records the refreshes it is asked for. */
    private class FakeSession : SubscriptionsUpdates {
        val stream = Channel<Result<SubscriptionsSnapshot>>(Channel.UNLIMITED)
        val refreshes = mutableListOf<Set<SubscriptionsListType>>()

        override val snapshots: Flow<Result<SubscriptionsSnapshot>> = stream.receiveAsFlow()

        override fun refresh(types: Set<SubscriptionsListType>) {
            refreshes += types
        }
    }

    /** Hands out a session per `updates()` call. */
    private class FakeProvider : SubscriptionsProvider {
        val sessions = mutableListOf<FakeSession>()

        override fun updates(): SubscriptionsUpdates = FakeSession().also { sessions += it }

        override fun apply(edit: SubscriptionsEdit) {}
    }

    private val provider = FakeProvider()
    private val state = SharedState<State.Subscriptions>(State.Subscriptions.Loading("sub"))
    private val snapshot = SubscriptionsSnapshot(channel = ListState.Loaded(setOf("alerts")))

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

    private fun refreshEvent(identifier: String, types: Set<SubscriptionsListType>? = null) {
        testScope.runCurrent()
        testScope.launch { events.emit(LayoutEvent.SubscriptionsRefresh(identifier, types)) }
        testScope.runCurrent()
    }

    private val both = SubscriptionsListType.entries.toSet()

    @Test
    public fun testNothingLoadsUntilTheViewIsCreated() {
        assertEquals(0, provider.sessions.size)
        assertEquals(State.Subscriptions.Loading("sub"), state.changes.value)
    }

    @Test
    public fun testCreatingTheViewStartsLoadingAndPublishesSnapshots() {
        createView()

        assertEquals(1, provider.sessions.size)
        assertEquals(State.Subscriptions.Loading("sub"), state.changes.value)

        provider.sessions[0].stream.trySend(Result.success(snapshot))
        testScope.runCurrent()
        assertEquals(State.Subscriptions.Loaded("sub", snapshot), state.changes.value)

        val next = snapshot.copy(channel = ListState.Loaded(setOf("alerts", "promos")))
        provider.sessions[0].stream.trySend(Result.success(next))
        testScope.runCurrent()
        assertEquals(State.Subscriptions.Loaded("sub", next), state.changes.value)
    }

    @Test
    public fun testCreatingTheViewAgainDoesNotStartASecondStream() {
        createView()
        createView()

        provider.sessions[0].stream.trySend(Result.success(snapshot))
        testScope.runCurrent()
        createView()

        assertEquals(1, provider.sessions.size)
        assertEquals(State.Subscriptions.Loaded("sub", snapshot), state.changes.value)
    }

    @Test
    public fun testAFailureSetsTheErrorAndEndsTheStream() {
        createView()
        provider.sessions[0].stream.trySend(Result.success(snapshot))
        provider.sessions[0].stream.trySend(Result.failure(SubscriptionsException(SubscriptionsError.UNAVAILABLE)))
        testScope.runCurrent()
        assertEquals(State.Subscriptions.Error("sub", SubscriptionsError.UNAVAILABLE), state.changes.value)

        // Nothing after the failure is read.
        provider.sessions[0].stream.trySend(Result.success(snapshot))
        testScope.runCurrent()
        assertEquals(State.Subscriptions.Error("sub", SubscriptionsError.UNAVAILABLE), state.changes.value)
    }

    @Test
    public fun testAnyOtherFailureIsFailed() {
        createView()
        provider.sessions[0].stream.trySend(Result.failure(IllegalStateException("boom")))
        testScope.runCurrent()

        assertEquals(State.Subscriptions.Error("sub", SubscriptionsError.FAILED), state.changes.value)
    }

    @Test
    public fun testAStreamThatEndsIsFailed() {
        createView()
        provider.sessions[0].stream.trySend(Result.success(snapshot))
        provider.sessions[0].stream.close()
        testScope.runCurrent()

        assertEquals(State.Subscriptions.Error("sub", SubscriptionsError.FAILED), state.changes.value)
    }

    private fun assertRefreshInErrorRestarts(types: Set<SubscriptionsListType>?) {
        createView()
        provider.sessions[0].stream.trySend(Result.failure(SubscriptionsException(SubscriptionsError.FAILED)))
        testScope.runCurrent()
        assertEquals(State.Subscriptions.Error("sub", SubscriptionsError.FAILED), state.changes.value)

        refreshEvent("sub", types)

        assertEquals(2, provider.sessions.size)
        assertEquals(State.Subscriptions.Loading("sub"), state.changes.value)

        provider.sessions[1].stream.trySend(Result.success(snapshot))
        testScope.runCurrent()
        assertEquals(State.Subscriptions.Loaded("sub", snapshot), state.changes.value)
    }

    @Test
    public fun testRefreshInErrorStartsANewStream() {
        assertRefreshInErrorRestarts(null)
    }

    @Test
    public fun testRefreshInErrorStartsANewStreamWhateverKindsItNames() {
        assertRefreshInErrorRestarts(setOf(SubscriptionsListType.CONTACT))
    }

    @Test
    public fun testRefreshInErrorStartsANewStreamEvenForNoKinds() {
        assertRefreshInErrorRestarts(emptySet())
    }

    @Test
    public fun testRefreshWhileLoadingDoesNothing() {
        createView()

        refreshEvent("sub")
        refreshEvent("sub", setOf(SubscriptionsListType.CHANNEL))

        assertEquals(1, provider.sessions.size)
        assertEquals(emptyList<Set<SubscriptionsListType>>(), provider.sessions[0].refreshes)
        assertEquals(State.Subscriptions.Loading("sub"), state.changes.value)
    }

    @Test
    public fun testRefreshWhileLoadedAsksTheSessionForTheNamedKindsOrEveryKind() {
        createView()
        provider.sessions[0].stream.trySend(Result.success(snapshot))
        testScope.runCurrent()

        refreshEvent("sub")
        refreshEvent("sub", setOf(SubscriptionsListType.CONTACT))
        refreshEvent("sub", setOf(SubscriptionsListType.CHANNEL))

        assertEquals(
            listOf(both, setOf(SubscriptionsListType.CONTACT), setOf(SubscriptionsListType.CHANNEL)),
            provider.sessions[0].refreshes
        )
        // No new stream: the loaded state keeps following its own.
        assertEquals(1, provider.sessions.size)
        assertEquals(State.Subscriptions.Loaded("sub", snapshot), state.changes.value)
    }

    @Test
    public fun testRefreshOfNoKindsDoesNothing() {
        createView()
        provider.sessions[0].stream.trySend(Result.success(snapshot))
        testScope.runCurrent()

        refreshEvent("sub", emptySet())

        assertEquals(emptyList<Set<SubscriptionsListType>>(), provider.sessions[0].refreshes)
        assertEquals(1, provider.sessions.size)
    }

    @Test
    public fun testRefreshForAnotherControllerIsIgnored() {
        createView()
        provider.sessions[0].stream.trySend(Result.success(snapshot))
        testScope.runCurrent()

        refreshEvent("other")

        assertEquals(emptyList<Set<SubscriptionsListType>>(), provider.sessions[0].refreshes)

        provider.sessions[0].stream.trySend(Result.failure(SubscriptionsException(SubscriptionsError.FAILED)))
        testScope.runCurrent()
        refreshEvent("other")

        assertEquals(1, provider.sessions.size)
        assertEquals(State.Subscriptions.Error("sub", SubscriptionsError.FAILED), state.changes.value)
    }

    @Test
    public fun testARefreshAfterARestartReachesTheNewSession() {
        createView()
        provider.sessions[0].stream.trySend(Result.failure(SubscriptionsException(SubscriptionsError.FAILED)))
        testScope.runCurrent()
        refreshEvent("sub")
        provider.sessions[1].stream.trySend(Result.success(snapshot))
        testScope.runCurrent()

        refreshEvent("sub", setOf(SubscriptionsListType.CHANNEL))

        assertEquals(emptyList<Set<SubscriptionsListType>>(), provider.sessions[0].refreshes)
        assertEquals(listOf(setOf(SubscriptionsListType.CHANNEL)), provider.sessions[1].refreshes)
    }
}
