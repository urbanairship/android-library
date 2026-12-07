package com.urbanairship.automation.engine

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.urbanairship.analytics.AirshipEventFeed
import com.urbanairship.analytics.EventType
import com.urbanairship.app.ActivityMonitor
import com.urbanairship.automation.EventAutomationTriggerType
import com.urbanairship.json.JsonValue
import java.util.UUID
import app.cash.turbine.test
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import junit.framework.TestCase.assertEquals
import junit.framework.TestCase.assertNotNull
import junit.framework.TestCase.assertNull
import junit.framework.TestCase.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
public class AutomationEventFeedTest {
    private val metrics: ApplicationMetrics = mockk() {
        coEvery { this@mockk.isAppVersionUpdated() } returns true
        every { this@mockk.currentAppVersion } returns 123L
        every { this@mockk.currentAppVersionName } returns "1.2.3"
        every { this@mockk.previousAppVersion } returns 100L
        every { this@mockk.previousAppVersionName } returns "1.1.0"
    }

    private val foregroundState = MutableStateFlow(false)

    private val activityMonitor: ActivityMonitor = mockk() {
        every { this@mockk.foregroundState } returns this@AutomationEventFeedTest.foregroundState
    }

    private val events = MutableSharedFlow<AirshipEventFeed.Event>()
    private val airshipEventFeed: AirshipEventFeed = mockk() {
        every { this@mockk.events } returns this@AutomationEventFeedTest.events
    }
    private val testDispatcher = StandardTestDispatcher()

    private val subject = AutomationEventFeed(metrics, activityMonitor, airshipEventFeed, testDispatcher)

    @Before
    public fun setup() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    public fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    public fun testFirstAttachInBackground(): TestResult = runTest {

        subject.feed.test {
            subject.attach()

            assertEquals(AutomationEvent.Event(EventAutomationTriggerType.APP_INIT), awaitItem())

            val expectedState = TriggerableState(versionUpdated = "123", versionName = "1.2.3", fromVersionCode = 100L, fromVersionName = "1.1.0")
            assertEquals(AutomationEvent.StateChanged(expectedState), awaitItem())

            assertEquals(AutomationEvent.Event(EventAutomationTriggerType.BACKGROUND), awaitItem())
        }
    }

    @Test
    public fun testFirstAttachInForeground(): TestResult = runTest {
        foregroundState.value = true
        subject.attach()
        subject.feed.test {
            assertEquals(AutomationEvent.Event(EventAutomationTriggerType.APP_INIT), awaitItem())
            assertEquals(AutomationEvent.StateChanged(TriggerableState(versionUpdated = "123", versionName = "1.2.3", fromVersionCode = 100L, fromVersionName = "1.1.0")), awaitItem())
            assertEquals(AutomationEvent.Event(EventAutomationTriggerType.FOREGROUND), awaitItem())
        }
    }

    @Test
    public fun testSubsequentAttach(): TestResult = runTest {
        subject.attach()
        subject.feed.test {
            skipItems(3)
        }

        subject.attach()
        subject.detach()
        subject.attach()

        // Expect get state and background events again
        subject.feed.test {
            val expectedState = TriggerableState(versionUpdated = "123", versionName = "1.2.3", fromVersionCode = 100L, fromVersionName = "1.1.0")
            assertEquals(AutomationEvent.StateChanged(expectedState), awaitItem())
            assertEquals(AutomationEvent.Event(EventAutomationTriggerType.BACKGROUND), awaitItem())
        }
    }

    @Test
    public fun testForegroundEvents(): TestResult = runTest {
        subject.attach()

        subject.feed.test {
            /// First attach events
            skipItems(3)

            // Foreground - foreground and app state
            foregroundState.value = true
            assertEquals(AutomationEvent.Event(EventAutomationTriggerType.FOREGROUND), awaitItem())
            var stateEvent = awaitItem() as AutomationEvent.StateChanged
            assertNotNull(stateEvent.state.appSessionID)

            // Background - background and app state
            foregroundState.value = false
            assertEquals(AutomationEvent.Event(EventAutomationTriggerType.BACKGROUND), awaitItem())
            stateEvent = awaitItem() as AutomationEvent.StateChanged
            assertNull(stateEvent.state.appSessionID)
        }
    }

    @Test
    public fun testAnalyticFeedEvents(): TestResult = runTest {
        subject.attach()

        val eventMap = mapOf(
            EventType.CUSTOM_EVENT to listOf(
                EventAutomationTriggerType.CUSTOM_EVENT_COUNT,
                EventAutomationTriggerType.CUSTOM_EVENT_VALUE
            ),
            EventType.REGION_EXIT to listOf(EventAutomationTriggerType.REGION_EXIT),
            EventType.REGION_ENTER to listOf(EventAutomationTriggerType.REGION_ENTER),
            EventType.FEATURE_FLAG_INTERACTION to listOf(EventAutomationTriggerType.FEATURE_FLAG_INTERACTION),
            EventType.IN_APP_DISPLAY to listOf(EventAutomationTriggerType.IN_APP_DISPLAY),
            EventType.IN_APP_RESOLUTION to listOf(EventAutomationTriggerType.IN_APP_RESOLUTION),
            EventType.LAYOUT_BUTTON_TAP to listOf(EventAutomationTriggerType.LAYOUT_BUTTON_TAP),
            EventType.LAYOUT_PERMISSION_RESULT to listOf(EventAutomationTriggerType.LAYOUT_PERMISSION_RESULT),
            EventType.LAYOUT_FORM_DISPLAY to listOf(EventAutomationTriggerType.LAYOUT_FORM_DISPLAY),
            EventType.LAYOUT_FORM_RESULT to listOf(EventAutomationTriggerType.LAYOUT_FORM_RESULT),
            EventType.LAYOUT_GESTURE to listOf(EventAutomationTriggerType.LAYOUT_GESTURE),
            EventType.LAYOUT_PAGER_COMPLETED to listOf(EventAutomationTriggerType.LAYOUT_PAGER_COMPLETED),
            EventType.LAYOUT_PAGER_SUMMARY to listOf(EventAutomationTriggerType.LAYOUT_PAGER_SUMMARY),
            EventType.LAYOUT_PAGE_SWIPE to listOf(EventAutomationTriggerType.LAYOUT_PAGE_SWIPE),
            EventType.LAYOUT_PAGE_VIEW to listOf(EventAutomationTriggerType.LAYOUT_PAGE_VIEW),
            EventType.LAYOUT_PAGE_ACTION to listOf(EventAutomationTriggerType.LAYOUT_PAGE_ACTION)
        )

        subject.feed.test {
            /// First attach events
            skipItems(3)

            EventType.entries.forEach {
                val data = JsonValue.wrap(UUID.randomUUID().toString())
                events.emit(AirshipEventFeed.Event.Analytics(it, data))

                eventMap[it]?.forEach { triggerType ->
                    assertEquals(AutomationEvent.Event(triggerType, data, 1.0), awaitItem())
                }
            }

            ensureAllEventsConsumed()
        }
    }

    @Test
    public fun testScreenEvent(): TestResult = runTest {
        subject.attach()

        subject.feed.test {
            /// First attach events
            skipItems(3)

            events.emit(AirshipEventFeed.Event.Screen("foo"))
            assertEquals(AutomationEvent.Event(EventAutomationTriggerType.SCREEN, JsonValue.wrap("foo"), 1.0), awaitItem())
            ensureAllEventsConsumed()
        }
    }

    @Test
    public fun testCustomEventValues(): TestResult = runTest {
        subject.attach()

        subject.feed.test {
            /// First attach events
            skipItems(3)

            events.emit(AirshipEventFeed.Event.Analytics(EventType.CUSTOM_EVENT, JsonValue.NULL, 10.0))
            assertEquals(AutomationEvent.Event(EventAutomationTriggerType.CUSTOM_EVENT_COUNT, JsonValue.NULL, 1.0), awaitItem())
            assertEquals(AutomationEvent.Event(EventAutomationTriggerType.CUSTOM_EVENT_VALUE, JsonValue.NULL, 10.0), awaitItem())

            ensureAllEventsConsumed()
        }
    }

    @Test
    public fun testIncrementManualTrigger(): TestResult = runTest {
        subject.attach()

        subject.feed.test {
            /// First attach events
            skipItems(3)

            subject.incrementManualTrigger("level-up", 2.0)
            subject.incrementManualTrigger("level-down", 1.0)
            assertEquals(AutomationEvent.ManualTriggerIncrement("level-up", 2.0), awaitItem())
            assertEquals(AutomationEvent.ManualTriggerIncrement("level-down", 1.0), awaitItem())
            ensureAllEventsConsumed()
        }
    }

    @Test
    public fun testManualTriggerIncrementBeforeAttach(): TestResult = runTest {
        subject.incrementManualTrigger("level-up", 1.0)

        subject.feed.test {
            val events = List(4) { awaitItem() }
            assertTrue(events.contains(AutomationEvent.ManualTriggerIncrement("level-up", 1.0)))
            ensureAllEventsConsumed()
        }
    }

    @Test
    public fun testNoEventsIfNotAttached(): TestResult = runTest {
        events.emit(AirshipEventFeed.Event.Screen("test-screen"))
        subject.feed.test {
            expectNoEvents()
        }
    }

    @Test
    public fun testNoEventsAfterDetach(): TestResult = runTest {
        subject.attach()
        subject.feed.test {
            skipItems(3)
        }
        subject.detach()
        events.emit(AirshipEventFeed.Event.Screen("test-screen"))
        subject.feed.test {
            expectNoEvents()
        }
    }

}
