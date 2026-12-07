/* Copyright Airship and Contributors */

package com.urbanairship.automation.engine

import androidx.annotation.RestrictTo
import com.urbanairship.AirshipDispatchers
import com.urbanairship.analytics.AirshipEventFeed
import com.urbanairship.analytics.EventType
import com.urbanairship.app.ActivityMonitor
import com.urbanairship.automation.EventAutomationTriggerType
import com.urbanairship.json.JsonException
import com.urbanairship.json.JsonSerializable
import com.urbanairship.json.JsonValue
import com.urbanairship.json.jsonMapOf
import com.urbanairship.json.optionalField
import java.util.UUID
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal data class TriggerableState(
    val appSessionID: String? = null,
    val versionUpdated: String? = null,
    val versionName: String? = null,
    val fromVersionCode: Long? = null,
    val fromVersionName: String? = null
) : JsonSerializable {
    internal companion object {
        private const val APP_SESSION_ID = "appSessionID"
        private const val VERSION_UPDATED = "versionUpdated"
        private const val VERSION_NAME = "versionName"
        private const val FROM_VERSION_CODE = "fromVersionCode"
        private const val FROM_VERSION_NAME = "fromVersionName"

        @Throws(JsonException::class)
        fun fromJson(value: JsonValue): TriggerableState {
            val content = value.requireMap()
            return TriggerableState(
                appSessionID = content.optionalField(APP_SESSION_ID),
                versionUpdated = content.optionalField(VERSION_UPDATED),
                versionName = content.optionalField(VERSION_NAME),
                fromVersionCode = content.optionalField(FROM_VERSION_CODE),
                fromVersionName = content.optionalField(FROM_VERSION_NAME)
            )
        }
    }

    override fun toJsonValue(): JsonValue = jsonMapOf(
        APP_SESSION_ID to appSessionID,
        VERSION_UPDATED to versionUpdated,
        VERSION_NAME to versionName,
        FROM_VERSION_CODE to fromVersionCode,
        FROM_VERSION_NAME to fromVersionName
    ).toJsonValue()

}

/** @hide */
@RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
internal sealed class AutomationEvent {

    internal data class Event(
        val triggerType: EventAutomationTriggerType,
        val data: JsonValue? = null,
        val value: Double = 1.0
    ) : AutomationEvent()

    internal data class StateChanged(
        val state: TriggerableState
    ) : AutomationEvent()

    internal data class ManualTriggerIncrement(
        val name: String,
        val value: Double
    ) : AutomationEvent()

    internal val isStateEvent: Boolean
        get() = when(this) {
            is StateChanged -> true
            else -> false
        }

    internal val eventData: JsonValue?
        get() = when(this) {
            is StateChanged -> null
            is Event -> this.data
            is ManualTriggerIncrement -> JsonValue.wrap(this.name)
        }
}

internal class AutomationEventFeed(
    private val applicationMetrics: ApplicationMetrics,
    private val activityMonitor: ActivityMonitor,
    private val eventFeed: AirshipEventFeed,
    dispatcher: CoroutineDispatcher = AirshipDispatchers.IO
) {

    private val scope = CoroutineScope(dispatcher + SupervisorJob())

    private val stream = MutableSharedFlow<AutomationEvent>()
    private val manualTriggerIncrements = Channel<AutomationEvent>(Channel.UNLIMITED)
    private val appSessionState = MutableStateFlow(TriggerableState())
    private var subscription: Job? = null
    private var hasAttachedBefore = false


    internal val feed: Flow<AutomationEvent> = stream
        .onSubscription { attach() }

    internal fun attach() {
        if (subscription?.isActive == true) { return }

        subscription = scope.launch {
            if (!hasAttachedBefore) {
                hasAttachedBefore = true

                stream.emit(AutomationEvent.Event(EventAutomationTriggerType.APP_INIT))

                if (applicationMetrics.isAppVersionUpdated()) {
                    appSessionState.update {
                        it.copy(
                            versionUpdated = applicationMetrics.currentAppVersion.toString(),
                            versionName = applicationMetrics.currentAppVersionName.ifEmpty { null },
                            fromVersionCode = applicationMetrics.previousAppVersion,
                            fromVersionName = applicationMetrics.previousAppVersionName
                        )
                    }
                }
            }

            merge(
                appSessionState.map { listOf(AutomationEvent.StateChanged(it)) },

                activityMonitor.foregroundState.map {
                    val event = if (it) {
                        AutomationEvent.Event(EventAutomationTriggerType.FOREGROUND)
                    } else {
                        AutomationEvent.Event(EventAutomationTriggerType.BACKGROUND)
                    }
                    listOf(event)
                },

                eventFeed.events.map {
                    it.toAutomationEvents
                },

                manualTriggerIncrements.receiveAsFlow().map { listOf(it) }
            ).collect { events ->
                events?.forEach { event ->
                    stream.emit(event)

                    if (event is AutomationEvent.Event) {
                        when (event.triggerType) {
                            EventAutomationTriggerType.FOREGROUND -> appSessionState.update { it.copy(appSessionID = UUID.randomUUID().toString()) }
                            EventAutomationTriggerType.BACKGROUND -> appSessionState.update { it.copy(appSessionID = null) }
                            else -> {}
                        }
                    }

                }
            }
        }
    }

    /**
     * Queues a [AutomationEvent.ManualTriggerIncrement] for the feed, in call order.
     *
     * Increments queued before [attach] are emitted once it runs.
     *
     * @param name The manual trigger name to match.
     * @param value The amount to add to each matching trigger's count.
     */
    internal fun incrementManualTrigger(name: String, value: Double) {
        manualTriggerIncrements.trySend(AutomationEvent.ManualTriggerIncrement(name, value))
    }

    internal fun detach() {
        subscription?.cancel()
    }
}

internal val AirshipEventFeed.Event.toAutomationEvents: List<AutomationEvent.Event>?
    get() {
        return when (this) {
            is AirshipEventFeed.Event.Screen -> {
                listOf(
                    AutomationEvent.Event(
                        triggerType = EventAutomationTriggerType.SCREEN,
                        data = JsonValue.wrap(this.screen)
                    )
                )
            }

            is AirshipEventFeed.Event.Analytics -> {
                when (this.eventType) {
                   EventType.REGION_ENTER -> {
                        listOf(
                            AutomationEvent.Event(
                                triggerType = EventAutomationTriggerType.REGION_ENTER,
                                data = this.data
                            )
                        )
                    }

                    EventType.REGION_EXIT -> {
                        listOf(
                            AutomationEvent.Event(
                                triggerType = EventAutomationTriggerType.REGION_EXIT,
                                data = this.data
                            )
                        )
                    }

                    EventType.CUSTOM_EVENT -> {
                        listOf(
                            AutomationEvent.Event(
                                EventAutomationTriggerType.CUSTOM_EVENT_COUNT, data = this.data
                            ), AutomationEvent.Event(
                                triggerType = EventAutomationTriggerType.CUSTOM_EVENT_VALUE,
                                data = this.data,
                                value = this.value ?: 1.0
                            )
                        )
                    }

                    EventType.FEATURE_FLAG_INTERACTION -> {
                        listOf(
                            AutomationEvent.Event(
                                triggerType = EventAutomationTriggerType.FEATURE_FLAG_INTERACTION,
                                data = this.data
                            )
                        )
                    }

                    EventType.IN_APP_DISPLAY -> {
                        listOf(
                            AutomationEvent.Event(
                                triggerType = EventAutomationTriggerType.IN_APP_DISPLAY,
                                data = this.data
                            )
                        )
                    }

                    EventType.IN_APP_RESOLUTION -> {
                        listOf(
                            AutomationEvent.Event(
                                triggerType = EventAutomationTriggerType.IN_APP_RESOLUTION,
                                data = this.data
                            )
                        )
                    }

                    EventType.LAYOUT_BUTTON_TAP -> {
                        listOf(
                            AutomationEvent.Event(
                                triggerType = EventAutomationTriggerType.LAYOUT_BUTTON_TAP,
                                data = this.data
                            )
                        )
                    }

                    EventType.LAYOUT_PERMISSION_RESULT -> {
                        listOf(
                            AutomationEvent.Event(
                                triggerType = EventAutomationTriggerType.LAYOUT_PERMISSION_RESULT,
                                data = this.data
                            )
                        )
                    }

                    EventType.LAYOUT_FORM_DISPLAY -> {
                        listOf(
                            AutomationEvent.Event(
                                triggerType = EventAutomationTriggerType.LAYOUT_FORM_DISPLAY,
                                data = this.data
                            )
                        )
                    }

                    EventType.LAYOUT_FORM_RESULT -> {
                        listOf(
                            AutomationEvent.Event(
                                triggerType = EventAutomationTriggerType.LAYOUT_FORM_RESULT,
                                data = this.data
                            )
                        )
                    }

                    EventType.LAYOUT_GESTURE -> {
                        listOf(
                            AutomationEvent.Event(
                                triggerType = EventAutomationTriggerType.LAYOUT_GESTURE,
                                data = this.data
                            )
                        )
                    }

                    EventType.LAYOUT_PAGER_COMPLETED -> {
                        listOf(
                            AutomationEvent.Event(
                                triggerType =  EventAutomationTriggerType.LAYOUT_PAGER_COMPLETED,
                                data = this.data
                            )
                        )
                    }

                    EventType.LAYOUT_PAGER_SUMMARY -> {
                        listOf(
                            AutomationEvent.Event(
                                triggerType = EventAutomationTriggerType.LAYOUT_PAGER_SUMMARY,
                                data = this.data
                            )
                        )
                    }

                    EventType.LAYOUT_PAGE_SWIPE -> {
                        listOf(
                            AutomationEvent.Event(
                                triggerType = EventAutomationTriggerType.LAYOUT_PAGE_SWIPE,
                                data = this.data
                            )
                        )
                    }

                    EventType.LAYOUT_PAGE_VIEW -> {
                        listOf(
                            AutomationEvent.Event(
                                triggerType = EventAutomationTriggerType.LAYOUT_PAGE_VIEW,
                                data = this.data
                            )
                        )
                    }

                    EventType.LAYOUT_PAGE_ACTION -> {
                        listOf(
                            AutomationEvent.Event(
                                triggerType = EventAutomationTriggerType.LAYOUT_PAGE_ACTION,
                                data = this.data
                            )
                        )
                    }
                    else -> { null }
                }
            }
        }
    }
