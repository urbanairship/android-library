package com.urbanairship.iam

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.urbanairship.iam.content.Custom
import com.urbanairship.iam.content.InAppMessageDisplayContent
import com.urbanairship.json.JsonValue
import io.mockk.mockk
import junit.framework.TestCase.assertEquals
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
public class InAppMessagingTest {

    private val displayedEvents = MutableSharedFlow<InAppMessageDisplayedEvent>(
        extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )

    private val event = InAppMessageDisplayedEvent(
        scheduleId = "schedule",
        message = InAppMessage(
            name = "name",
            displayContent = InAppMessageDisplayContent.CustomContent(Custom(JsonValue.wrap("custom")))
        ),
        campaigns = null
    )

    @Test
    public fun testListenerReceivesDisplayRightAfterAdding(): TestResult = runTest {
        val messaging = makeMessaging(StandardTestDispatcher(testScheduler))
        val received = mutableListOf<InAppMessageDisplayedEvent>()

        messaging.addMessageDisplayedListener { received.add(it) }
        displayedEvents.tryEmit(event)
        testScheduler.advanceUntilIdle()

        assertEquals(listOf(event), received)
    }

    @Test
    public fun testListenerAddedTwiceIsCalledOnce(): TestResult = runTest {
        val messaging = makeMessaging(StandardTestDispatcher(testScheduler))
        val received = mutableListOf<InAppMessageDisplayedEvent>()
        val listener = InAppMessagingInterface.MessageDisplayedListener { received.add(it) }

        messaging.addMessageDisplayedListener(listener)
        messaging.addMessageDisplayedListener(listener)
        displayedEvents.tryEmit(event)
        testScheduler.advanceUntilIdle()

        assertEquals(listOf(event), received)
    }

    @Test
    public fun testRemovedListenerIsNotCalled(): TestResult = runTest {
        val messaging = makeMessaging(StandardTestDispatcher(testScheduler))
        val received = mutableListOf<InAppMessageDisplayedEvent>()
        val listener = InAppMessagingInterface.MessageDisplayedListener { received.add(it) }

        messaging.addMessageDisplayedListener(listener)
        messaging.removeMessageDisplayedListener(listener)
        displayedEvents.tryEmit(event)
        testScheduler.advanceUntilIdle()

        assertEquals(emptyList<InAppMessageDisplayedEvent>(), received)
    }

    @Test
    public fun testThrowingListenerDoesNotStopDelivery(): TestResult = runTest {
        val messaging = makeMessaging(StandardTestDispatcher(testScheduler))
        var throwingCalls = 0
        val received = mutableListOf<InAppMessageDisplayedEvent>()

        messaging.addMessageDisplayedListener {
            throwingCalls++
            throw IllegalStateException("listener failure")
        }
        messaging.addMessageDisplayedListener { received.add(it) }
        displayedEvents.tryEmit(event)
        testScheduler.advanceUntilIdle()
        displayedEvents.tryEmit(event)
        testScheduler.advanceUntilIdle()

        assertEquals(2, throwingCalls)
        assertEquals(listOf(event, event), received)
    }

    private fun makeMessaging(dispatcher: TestDispatcher): InAppMessaging {
        return InAppMessaging(
            executor = mockk(relaxed = true),
            preparer = mockk(relaxed = true),
            messageDisplayedEvents = displayedEvents,
            listenerDispatcher = dispatcher
        )
    }
}
