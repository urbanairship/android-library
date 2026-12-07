/* Copyright Airship and Contributors */

package com.urbanairship.automation

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.urbanairship.PrivacyManager
import com.urbanairship.TestAirshipRuntimeConfig
import com.urbanairship.automation.engine.AutomationEngine
import com.urbanairship.preferences.PreferenceStore
import io.mockk.mockk
import io.mockk.verify
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
public class InAppAutomationTest {
    private val dataStore = PreferenceStore.inMemoryStore(ApplicationProvider.getApplicationContext())
    private val privacyManager = PrivacyManager(dataStore, PrivacyManager.Feature.ALL)
    private val engine: AutomationEngine = mockk(relaxed = true)

    private val automation = InAppAutomation(
        engine = engine,
        inAppMessaging = mockk(relaxed = true),
        legacyInAppMessaging = mockk(relaxed = true),
        remoteDataSubscriber = mockk(relaxed = true),
        dataStore = dataStore,
        privacyManager = privacyManager,
        config = TestAirshipRuntimeConfig()
    )

    @Test
    public fun testIncrementManualTrigger() {
        automation.incrementManualTrigger("level-up")
        automation.incrementManualTrigger("level-up", 2.5)

        verify { engine.incrementManualTrigger("level-up", 1.0) }
        verify { engine.incrementManualTrigger("level-up", 2.5) }
    }

    @Test
    public fun testIncrementManualTriggerIgnoresInvalidValues() {
        automation.incrementManualTrigger("level-up", 0.0)
        automation.incrementManualTrigger("level-up", -1.0)
        automation.incrementManualTrigger("level-up", Double.NaN)
        automation.incrementManualTrigger("level-up", Double.POSITIVE_INFINITY)

        verify(exactly = 0) { engine.incrementManualTrigger(any(), any()) }
    }

    @Test
    public fun testIncrementManualTriggerIgnoredWhenInAppAutomationDisabled() {
        privacyManager.disable(PrivacyManager.Feature.IN_APP_AUTOMATION)
        automation.incrementManualTrigger("level-up")

        verify(exactly = 0) { engine.incrementManualTrigger(any(), any()) }
    }
}
