package com.urbanairship.iam.analytics

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.urbanairship.android.layout.analytics.DefaultMessageDisplayHistoryStore
import com.urbanairship.android.layout.analytics.LayoutEventRecorderInterface
import com.urbanairship.android.layout.analytics.events.InAppDisplayEvent
import com.urbanairship.automation.engine.PreparedScheduleInfo
import com.urbanairship.iam.InAppMessage
import com.urbanairship.iam.InAppMessageDisplayedEvent
import com.urbanairship.iam.content.Custom
import com.urbanairship.iam.content.InAppMessageDisplayContent
import com.urbanairship.json.JsonValue
import com.urbanairship.json.jsonMapOf
import io.mockk.every
import io.mockk.mockk
import junit.framework.TestCase.assertEquals
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
public class InAppMessageAnalyticsFactoryTest {

    private val impressionRuleProvider: InAppDisplayImpressionRuleInterface = mockk {
        every { impressionRules(any()) } returns InAppDisplayImpressionRule.Once
    }

    private val factory = InAppMessageAnalyticsFactory(
        eventRecorder = mockk<LayoutEventRecorderInterface>(relaxed = true),
        displayHistoryStore = DefaultMessageDisplayHistoryStore(save = { _, _ -> }, load = { null }),
        displayImpressionRuleProvider = impressionRuleProvider
    )

    private val message = InAppMessage(
        name = "name",
        displayContent = InAppMessageDisplayContent.CustomContent(Custom(JsonValue.wrap("custom"))),
        extras = jsonMapOf("key" to "value")
    )

    private fun preparedInfo(scheduleId: String) = PreparedScheduleInfo(
        scheduleId = scheduleId,
        campaigns = jsonMapOf("categories" to listOf("promo")).toJsonValue(),
        triggerSessionId = "trigger-session"
    )

    @Test
    public fun testDisplaysFromEveryAnalyticsReachOneFlow(): TestResult = runTest {
        val received = mutableListOf<InAppMessageDisplayedEvent>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            factory.messageDisplayedEvents.collect { received.add(it) }
        }

        factory.makeAnalytics(message, preparedInfo("first")).recordEvent(InAppDisplayEvent(), null)
        factory.makeAnalytics(message, preparedInfo("second")).recordEvent(InAppDisplayEvent(), null)

        assertEquals(
            listOf(
                InAppMessageDisplayedEvent("first", message, preparedInfo("first").campaigns),
                InAppMessageDisplayedEvent("second", message, preparedInfo("second").campaigns)
            ),
            received
        )
    }
}
