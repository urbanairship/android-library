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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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

        /** Whether the controller stopped collecting, as cancelling its stream does. */
        var collectionEnded = false
            private set

        override val snapshots: Flow<Result<SubscriptionsSnapshot>> = stream
            .receiveAsFlow()
            .onCompletion { collectionEnded = true }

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

    /** Created on first use, so a test that builds its own controllers has no other listening for refreshes. */
    private val controller: SubscriptionsController by lazy { makeController() }

    @Before
    public fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    public fun tearDown() {
        Dispatchers.resetMain()
    }

    /** A controller in [subscriptionsState], inside async content whose release is [isParentReleased]. */
    private fun makeController(
        isParentReleased: StateFlow<Boolean>? = null,
        subscriptionsState: SharedState<State.Subscriptions> = state
    ): SubscriptionsController {
        val environment: ModelEnvironment = mockk(relaxed = true) {
            every { modelScope } returns testScope
            every { layoutState } returns LayoutState.EMPTY
            every { layoutEvents } returns events
            every { subscriptionsProvider } returns provider
        }

        return SubscriptionsController(
            viewInfo = mockk<SubscriptionsControllerInfo>(relaxed = true) { every { identifier } returns "sub" },
            view = mockView,
            subscriptionsState = subscriptionsState,
            isParentReleased = isParentReleased,
            environment = environment,
            properties = ModelProperties(pagerPageId = null)
        ).also { testScope.runCurrent() }
    }

    private fun createView(target: SubscriptionsController = controller) {
        target.createView(mockk<Context>(relaxed = true), mockk<ViewEnvironment>(relaxed = true), ItemProperties(size = null))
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
        controller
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

    // region Release of the async content the controller is in

    @Test
    public fun testReleasingTheParentEndsTheStreamAndLeavesTheStateAlone() {
        val released = MutableStateFlow(false)
        val target = makeController(released)
        createView(target)
        provider.sessions[0].stream.trySend(Result.success(snapshot))
        testScope.runCurrent()
        assertFalse(provider.sessions[0].collectionEnded)

        released.value = true
        testScope.runCurrent()

        assertTrue(provider.sessions[0].collectionEnded)
        // A cancelled stream is not a failure, so it does not write an error.
        assertEquals(State.Subscriptions.Loaded("sub", snapshot), state.changes.value)

        // Nothing sent to the old session reaches the state any more.
        val next = snapshot.copy(channel = ListState.Loaded(setOf("promos")))
        provider.sessions[0].stream.trySend(Result.success(next))
        provider.sessions[0].stream.trySend(Result.failure(SubscriptionsException(SubscriptionsError.FAILED)))
        testScope.runCurrent()
        assertEquals(State.Subscriptions.Loaded("sub", snapshot), state.changes.value)
    }

    @Test
    public fun testReleasingTheParentWhileLoadingEndsTheStream() {
        val released = MutableStateFlow(false)
        createView(makeController(released))

        released.value = true
        testScope.runCurrent()

        assertTrue(provider.sessions[0].collectionEnded)
        assertEquals(State.Subscriptions.Loading("sub"), state.changes.value)
    }

    @Test
    public fun testAReleasedControllerIgnoresRefreshes() {
        val released = MutableStateFlow(false)
        createView(makeController(released))
        provider.sessions[0].stream.trySend(Result.success(snapshot))
        testScope.runCurrent()

        released.value = true
        testScope.runCurrent()
        refreshEvent("sub")
        refreshEvent("sub", setOf(SubscriptionsListType.CHANNEL))

        assertEquals(emptyList<Set<SubscriptionsListType>>(), provider.sessions[0].refreshes)
    }

    @Test
    public fun testAReleasedControllerInErrorDoesNotRestartOnRefresh() {
        val released = MutableStateFlow(false)
        createView(makeController(released))
        provider.sessions[0].stream.trySend(Result.failure(SubscriptionsException(SubscriptionsError.FAILED)))
        testScope.runCurrent()

        released.value = true
        testScope.runCurrent()
        refreshEvent("sub")

        assertEquals(1, provider.sessions.size)
        assertEquals(State.Subscriptions.Error("sub", SubscriptionsError.FAILED), state.changes.value)
    }

    @Test
    public fun testAReleasedControllerDoesNotLoadWhenItsViewIsCreated() {
        // Nested async content can be built after the content around it was replaced.
        val target = makeController(MutableStateFlow(true))

        createView(target)

        assertEquals(0, provider.sessions.size)
        assertEquals(State.Subscriptions.Loading("sub"), state.changes.value)
    }

    @Test
    public fun testAControllerDoesNotLoadOnceItsParentIsReleasedEvenBeforeTheReleaseIsHandled() {
        val released = MutableStateFlow(false)
        val target = makeController(released)

        // The controller reacts to a release a dispatch later; loading must not wait for that.
        released.value = true
        createView(target)

        assertEquals(0, provider.sessions.size)
        assertEquals(State.Subscriptions.Loading("sub"), state.changes.value)
    }

    @Test
    public fun testAControllerInTheStaticTreeKeepsItsStream() {
        createView(makeController(isParentReleased = null))

        refreshEvent("sub")

        assertEquals(1, provider.sessions.size)
        assertFalse(provider.sessions[0].collectionEnded)
    }

    @Test
    public fun testAReplacedControllerCannotTouchTheStateItSharesWithItsReplacement() {
        // Rebuilt content gets the same state back from the layout's state storage.
        val replacedRelease = MutableStateFlow(false)
        val replaced = makeController(replacedRelease)
        createView(replaced)
        provider.sessions[0].stream.trySend(Result.success(snapshot))
        testScope.runCurrent()

        // The content is replaced: the old controller's owner is released, then the new one loads.
        replacedRelease.value = true
        testScope.runCurrent()
        val replacement = makeController(MutableStateFlow(false))
        createView(replacement)
        val fresh = snapshot.copy(channel = ListState.Loaded(setOf("fresh")))
        provider.sessions[1].stream.trySend(Result.success(fresh))
        testScope.runCurrent()
        assertEquals(State.Subscriptions.Loaded("sub", fresh), state.changes.value)

        // Neither a late result nor a failure on the old session overwrites it.
        provider.sessions[0].stream.trySend(Result.success(snapshot))
        provider.sessions[0].stream.trySend(Result.failure(SubscriptionsException(SubscriptionsError.FAILED)))
        testScope.runCurrent()
        assertEquals(State.Subscriptions.Loaded("sub", fresh), state.changes.value)

        // A refresh reaches only the replacement. Both listen for the same identifier.
        refreshEvent("sub", setOf(SubscriptionsListType.CHANNEL))
        assertEquals(emptyList<Set<SubscriptionsListType>>(), provider.sessions[0].refreshes)
        assertEquals(listOf(setOf(SubscriptionsListType.CHANNEL)), provider.sessions[1].refreshes)

        // And when the replacement is in error, one refresh starts one new stream, not two.
        provider.sessions[1].stream.trySend(Result.failure(SubscriptionsException(SubscriptionsError.FAILED)))
        testScope.runCurrent()
        refreshEvent("sub")
        assertEquals(3, provider.sessions.size)
    }

    // endregion
}
