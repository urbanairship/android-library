/* Copyright Airship and Contributors */

package com.urbanairship.automation

import androidx.annotation.RestrictTo
import com.urbanairship.preferences.PreferenceStore
import com.urbanairship.preferences.SyncPrefKey
import com.urbanairship.PrivacyManager
import com.urbanairship.Airship
import com.urbanairship.UALog
import com.urbanairship.automation.engine.AutomationEngine
import com.urbanairship.automation.remotedata.AutomationRemoteDataSubscriber
import com.urbanairship.config.AirshipRuntimeConfig
import com.urbanairship.iam.InAppMessagingInterface
import com.urbanairship.iam.legacy.LegacyInAppMessagingInterface
import kotlinx.coroutines.flow.Flow

/**
 * Provides a control interface for creating, canceling and executing in-app automations.
 * @hide
 */
public class InAppAutomation
@RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
internal constructor(
    private val engine: AutomationEngine,
    public val inAppMessaging: InAppMessagingInterface,
    public val legacyInAppMessaging: LegacyInAppMessagingInterface,
    private val remoteDataSubscriber: AutomationRemoteDataSubscriber,
    private val dataStore: PreferenceStore,
    private val privacyManager: PrivacyManager,
    private val config: AirshipRuntimeConfig
) {

    private val subscriptions = mutableListOf<() -> Unit>()

    /** Paused state of in-app automation. */
    @Suppress("MemberVisibilityCanBePrivate") // Public API
    public var isPaused: Boolean
        get() {
            synchronized(this) {
                return dataStore.get(PAUSED_STORE_KEY) ?: config.configOptions.autoPauseInAppAutomationOnLaunch
            }
        }

        set(value) {
            synchronized(this) {
                dataStore.put(PAUSED_STORE_KEY, value)
                engine.setExecutionPaused(value)
            }
        }

    /**
     * Status for in-app automation data
     */
    public val status: InAppAutomationRemoteDataStatus = remoteDataSubscriber.status

    /**
     * Flow of status updates of the in-app automation data
     */
    public val statusUpdates: Flow<InAppAutomationRemoteDataStatus> = remoteDataSubscriber.statusUpdates

    /**
     * Creates the provided schedules or updates them if they already exist.
     * @param schedules: The schedules to create or update.
     * @throws android.database.SQLException When the automation store fails.
     */
    public suspend fun upsertSchedules(schedules: List<AutomationSchedule>) {
        engine.upsertSchedules(schedules)
    }

    /**
     * Cancels an in-app automation via its schedule identifier.
     * @param identifier: The schedule identifier to cancel.
     * @throws android.database.SQLException When the automation store fails.
     */
    public suspend fun cancelSchedule(identifier: String) {
        engine.cancelSchedules(listOf(identifier))
    }

    /**
     * Cancels multiple in-app automations via their schedule identifiers.
     * @param identifiers: The schedule identifiers to cancel.
     * @throws android.database.SQLException When the automation store fails.
     */
    public suspend fun cancelSchedules(identifiers: List<String>) {
        engine.cancelSchedules(identifiers)
    }

    /**
     * Cancels multiple in-app automations via their group.
     * @param group: The group to cancel.
     * @throws android.database.SQLException When the automation store fails.
     */
    public suspend fun cancelSchedules(group: String) {
        engine.cancelSchedules(group)
    }

    /**
     * Adds [value] to the count of every manual trigger named [name], firing any that reach their goal.
     *
     * Ignored when [value] is not a positive finite number or in-app automation is disabled by the
     * privacy manager.
     *
     * @param name The manual trigger name.
     * @param value The amount to add. Defaults to 1.
     */
    @JvmOverloads
    public fun incrementManualTrigger(name: String, value: Double = 1.0) {
        if (!value.isFinite() || value <= 0) {
            UALog.w { "Ignoring manual trigger increment for $name with invalid value $value" }
            return
        }

        if (!privacyManager.isEnabled(PrivacyManager.Feature.IN_APP_AUTOMATION)) {
            return
        }

        engine.incrementManualTrigger(name, value)
    }

    internal suspend fun cancelSchedulesWith(type: AutomationSchedule.ScheduleType) {
        engine.cancelSchedulesWith(type)
    }

    /**
     * Gets the in-app automation with the provided schedule identifier.
     * @param identifier: The schedule identifier.
     * @return The in-app automation corresponding to the provided schedule identifier.
     * @throws android.database.SQLException When the automation store can't be read.
     */
    public suspend fun getSchedules(identifier: String): AutomationSchedule? {
        return engine.getSchedule(identifier)
    }

    /**
     * Gets the in-app automation with the provided group.
     * @param group: The group to get.
     * @return The in-app automation corresponding to the provided group.
     * @throws android.database.SQLException When the automation store can't be read.
     */
    public suspend fun getSchedulesForGroup(group: String): List<AutomationSchedule> {
        return engine.getSchedules(group)
    }

    internal fun airshipReady() {
        engine.setExecutionPaused(isPaused)
        engine.start()

        val listener = object : PrivacyManager.Listener {
            override fun onEnabledFeaturesChanged() = privacyManagerUpdated()
        }

        privacyManager.addListener(listener)

        subscriptions.add { privacyManager.removeListener(listener) }

        privacyManagerUpdated()
    }

    internal fun tearDown() {
        subscriptions.forEach { it.invoke() }
    }

    private fun privacyManagerUpdated() {
        if (privacyManager.isEnabled(PrivacyManager.Feature.IN_APP_AUTOMATION)) {
            engine.setEnginePaused(false)
            remoteDataSubscriber.subscribe()
        } else {
            engine.setEnginePaused(true)
            remoteDataSubscriber.unsubscribe()
        }
    }

    public companion object {
        private val PAUSED_STORE_KEY = SyncPrefKey.boolean("com.urbanairship.iam.paused")

        /**
         * The shared InAppAutomation instance.
         *
         * This method is the static entry point for Java clients. It delegates
         * access to the primary [Airship] singleton, ensuring the component is available
         * and fully initialized before returning.
         *
         * @return The InAppAutomation instance.
         * @throws IllegalStateException if [Airship.takeOff] has not been called.
         *
         * @see Airship.inAppAutomation For the corresponding Kotlin extension property.
         */
        @JvmStatic
        public fun shared(): InAppAutomation = Airship.inAppAutomation
    }
}

/**
 * Provides access to the [InAppAutomation] module features via the main [Airship] singleton.
 *
 *
 * Access is thread-safe. Calling this property before Airship is finished taking off
 * will block the calling thread until initialization is complete.
 *
 * @return The InAppAutomation instance.
 * @throws IllegalStateException if [Airship.takeOff] has not been called.
 *
 * @see InAppAutomation.shared For the corresponding Java static access pattern.
 */
public val Airship.inAppAutomation: InAppAutomation
    get() {
        return this.requireComponent(InAppAutomationComponent::class.java).automation
    }

/**
 * InAppAutomation remote data status
 */
public enum class InAppAutomationRemoteDataStatus {
    UP_TO_DATE, STALE, OUT_OF_DATE;

    internal companion object {
        fun reduce(statuses: List<InAppAutomationRemoteDataStatus>): InAppAutomationRemoteDataStatus {
            return if (statuses.contains(OUT_OF_DATE)) {
                OUT_OF_DATE
            } else if (statuses.contains(STALE)) {
                STALE
            } else {
                UP_TO_DATE
            }
        }
    }
}
