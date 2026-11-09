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
import com.urbanairship.android.layout.environment.SubscriptionsError
import com.urbanairship.android.layout.environment.SubscriptionsListType
import com.urbanairship.android.layout.environment.SubscriptionsProvider
import com.urbanairship.android.layout.environment.SubscriptionsSnapshot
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
        override fun updates(): Flow<Result<SubscriptionsSnapshot>> = emptyFlow()
        override fun apply(edit: SubscriptionsEdit) { applied += edit }
    }

    private val provider = RecordingProvider()
    private val broadcasts = mutableListOf<LayoutEvent>()
    private val snapshot = SubscriptionsSnapshot(channelSubscriptions = setOf("alerts"))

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
    public fun testAKindOfListThatIsNotEditableIsNotApplied(): Unit = runTest {
        val channelOnly = snapshot.copy(editableTypes = setOf(SubscriptionsListType.CHANNEL))

        processor(loaded(channelOnly)).process(
            listOf(
                outcome(Command.Subscribe(Target.Contact("news", setOf("app")))),
                outcome(Command.Subscribe(Target.Channel("promos")))
            )
        )

        assertEquals(listOf<SubscriptionsEdit>(SubscriptionsEdit.Channel("promos", true)), provider.applied)
    }

    @Test
    public fun testRefetchAsksTheNearestControllerToLoadAgainWhateverItsStatus(): Unit = runTest {
        listOf(
            State.Subscriptions.Loading("sub"),
            loaded(),
            State.Subscriptions.Error("sub", SubscriptionsError.FAILED)
        ).forEach {
            processor(it).process(listOf(outcome(Command.Refetch)))
        }

        assertEquals(List(3) { LayoutEvent.SubscriptionsRefetch("sub") }, broadcasts)
        assertTrue(provider.applied.isEmpty())
    }

    @Test
    public fun testWithoutAControllerTheOutcomeIsANoOpAndLaterOutcomesStillRun(): Unit = runTest {
        val handled = mutableListOf<HandlerOutcome>()

        processor(null).process(
            outcomes = listOf(
                outcome(Command.Subscribe(Target.Channel("alerts"))),
                outcome(Command.Refetch),
                Outcome.Dismiss("d")
            ),
            handlerOutcome = { handled += it }
        )

        assertTrue(provider.applied.isEmpty())
        assertTrue(broadcasts.isEmpty())
        assertEquals(listOf<HandlerOutcome>(HandlerOutcome.Dismiss(cancel = false)), handled)
    }
}
