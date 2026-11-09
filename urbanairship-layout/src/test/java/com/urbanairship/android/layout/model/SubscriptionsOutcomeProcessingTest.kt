/* Copyright Airship and Contributors */

package com.urbanairship.android.layout.model

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.urbanairship.android.layout.environment.LayoutEvent
import com.urbanairship.android.layout.environment.LayoutEventHandler
import com.urbanairship.android.layout.environment.LayoutState
import com.urbanairship.android.layout.environment.ModelEnvironment
import com.urbanairship.android.layout.environment.SharedState
import com.urbanairship.android.layout.environment.State
import com.urbanairship.android.layout.environment.SubscriptionsEdit
import com.urbanairship.android.layout.environment.ListState
import com.urbanairship.android.layout.environment.SubscriptionsError
import com.urbanairship.android.layout.environment.SubscriptionsListError
import com.urbanairship.android.layout.environment.SubscriptionsListType
import com.urbanairship.android.layout.environment.SubscriptionsProvider
import com.urbanairship.android.layout.environment.SubscriptionsSnapshot
import com.urbanairship.android.layout.environment.SubscriptionsUpdates
import com.urbanairship.android.layout.property.Outcome
import com.urbanairship.android.layout.property.Outcome.Subscriptions.Command
import com.urbanairship.android.layout.property.Outcome.Subscriptions.Target
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
public class SubscriptionsOutcomeProcessingTest {

    private class RecordingProvider : SubscriptionsProvider {
        val applied = mutableListOf<SubscriptionsEdit>()
        override fun updates(): SubscriptionsUpdates = object : SubscriptionsUpdates {
            override val snapshots: Flow<Result<SubscriptionsSnapshot>> = emptyFlow()
            override fun refresh(types: Set<SubscriptionsListType>) {}
        }
        override fun apply(edit: SubscriptionsEdit) { applied += edit }
    }

    private val provider = RecordingProvider()
    private val broadcasts = mutableListOf<LayoutEvent>()
    private val snapshot = SubscriptionsSnapshot(
        channel = ListState.Loaded(setOf("alerts")),
        contact = ListState.Loaded(emptyMap())
    )

    private val eventHandler: LayoutEventHandler = mockk {
        coEvery { broadcast(any()) } coAnswers { broadcasts += firstArg<LayoutEvent>() }
    }

    private fun processor(subscriptions: State.Subscriptions?): ThomasOutcomeProcessor {
        val layoutState: LayoutState = mockk(relaxed = true) {
            every { this@mockk.subscriptions } returns subscriptions?.let { SharedState(it) }
        }
        val environment: ModelEnvironment = mockk(relaxed = true) {
            every { this@mockk.layoutState } returns layoutState
            every { eventHandler } returns this@SubscriptionsOutcomeProcessingTest.eventHandler
            every { subscriptionsProvider } returns provider
        }
        return ThomasOutcomeProcessor(environment, layoutState)
    }

    private fun loaded(snapshot: SubscriptionsSnapshot = this.snapshot) = State.Subscriptions.Loaded("sub", snapshot)

    private fun outcome(command: Command) = Outcome.Subscriptions("o", command)

    @Test
    public fun testChannelEditsAreAppliedWhenLoaded(): Unit = runTest {
        processor(loaded()).process(
            listOf(
                outcome(Command.Subscribe(Target.Channel("promos"))),
                outcome(Command.Toggle(Target.Channel("alerts"))),
                outcome(Command.Unsubscribe(Target.Contact("news", setOf("sms"))))
            )
        )

        assertEquals(
            listOf(
                SubscriptionsEdit.Channel("promos", true),
                SubscriptionsEdit.Channel("alerts", false),
                SubscriptionsEdit.Contact("news", setOf("sms"), false)
            ),
            provider.applied
        )
    }

    @Test
    public fun testEditsAreIgnoredUnlessLoaded(): Unit = runTest {
        listOf(
            State.Subscriptions.Loading("sub"),
            State.Subscriptions.Error("sub", SubscriptionsError.FAILED)
        ).forEach {
            processor(it).process(listOf(outcome(Command.Subscribe(Target.Channel("promos")))))
        }

        assertTrue(provider.applied.isEmpty())
    }

    @Test
    public fun testAKindThatIsNotLoadedIsNotEditedButTheOtherIs(): Unit = runTest {
        listOf(
            ListState.Loading,
            ListState.Error(SubscriptionsListError.FAILED),
            ListState.Error(SubscriptionsListError.PRIVACY_DISABLED)
        ).forEach { state ->
            provider.applied.clear()

            processor(loaded(snapshot.copy(contact = state))).process(
                listOf(
                    outcome(Command.Subscribe(Target.Contact("news", setOf("app")))),
                    outcome(Command.Subscribe(Target.Channel("promos")))
                )
            )

            assertEquals(listOf<SubscriptionsEdit>(SubscriptionsEdit.Channel("promos", true)), provider.applied)
        }
    }

    @Test
    public fun testNothingIsEditedWhileTheRootIsNotLoaded(): Unit = runTest {
        listOf(
            State.Subscriptions.Loading("sub"),
            State.Subscriptions.Error("sub", SubscriptionsError.UNAVAILABLE)
        ).forEach {
            processor(it).process(listOf(outcome(Command.Toggle(Target.Channel("alerts")))))
        }

        assertTrue(provider.applied.isEmpty())
    }

    @Test
    public fun testRefreshAsksTheNearestControllerWhateverItsStatus(): Unit = runTest {
        listOf(
            State.Subscriptions.Loading("sub"),
            loaded(),
            State.Subscriptions.Error("sub", SubscriptionsError.FAILED)
        ).forEach {
            processor(it).process(listOf(outcome(Command.Refresh(null))))
        }
        processor(loaded()).process(
            listOf(outcome(Command.Refresh(setOf(SubscriptionsListType.CONTACT))))
        )

        assertEquals(
            List(3) { LayoutEvent.SubscriptionsRefresh("sub", null) } +
                LayoutEvent.SubscriptionsRefresh("sub", setOf(SubscriptionsListType.CONTACT)),
            broadcasts
        )
        assertTrue(provider.applied.isEmpty())
    }

    @Test
    public fun testWithoutAControllerTheOutcomeIsANoOpAndLaterOutcomesStillRun(): Unit = runTest {
        val handled = mutableListOf<HandlerOutcome>()

        processor(null).process(
            outcomes = listOf(
                outcome(Command.Subscribe(Target.Channel("alerts"))),
                outcome(Command.Refresh(null)),
                Outcome.Dismiss("d")
            ),
            handlerOutcome = { handled += it }
        )

        assertTrue(provider.applied.isEmpty())
        assertTrue(broadcasts.isEmpty())
        assertEquals(listOf<HandlerOutcome>(HandlerOutcome.Dismiss(cancel = false)), handled)
    }
}
