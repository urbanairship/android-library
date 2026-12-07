/* Copyright Airship and Contributors */

package com.urbanairship.iam.actions

import android.os.Bundle
import android.util.Base64
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.urbanairship.TestClock
import com.urbanairship.actions.Action
import com.urbanairship.actions.ActionArguments
import com.urbanairship.actions.ActionResult
import com.urbanairship.actions.ActionValue
import com.urbanairship.automation.AutomationSchedule
import com.urbanairship.automation.AutomationTrigger
import com.urbanairship.automation.EventAutomationTriggerType
import com.urbanairship.iam.InAppMessage
import com.urbanairship.iam.content.AirshipLayout
import com.urbanairship.iam.content.InAppMessageDisplayContent
import com.urbanairship.json.JsonException
import com.urbanairship.json.JsonValue
import com.urbanairship.json.jsonMapOf
import com.urbanairship.push.PushMessage
import java.io.ByteArrayOutputStream
import java.time.Instant
import java.util.UUID
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import junit.framework.TestCase.assertEquals
import junit.framework.TestCase.assertFalse
import junit.framework.TestCase.assertTrue
import kotlinx.coroutines.Job
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
public class SceneActionTest {

    @Test
    public fun testAcceptsArguments() {
        val action = SceneAction()

        val valid = listOf(
            Action.Situation.FOREGROUND_NOTIFICATION_ACTION_BUTTON,
            Action.Situation.PUSH_OPENED,
            Action.Situation.MANUAL_INVOCATION,
            Action.Situation.WEB_VIEW_INVOCATION,
            Action.Situation.AUTOMATION,
        )
        val rejected = listOf(
            Action.Situation.BACKGROUND_NOTIFICATION_ACTION_BUTTON,
            Action.Situation.PUSH_RECEIVED,
        )

        valid.forEach { assertTrue(action.acceptsArguments(ActionArguments(it))) }
        rejected.forEach { assertFalse(action.acceptsArguments(ActionArguments(it))) }
    }

    @Test
    public fun testDefaultNames() {
        assertEquals(setOf("scene_action", "^sc"), SceneAction.DEFAULT_NAMES)
    }

    @Test
    public fun testPerform_schedulesCompressedScene(): TestResult = runTest {
        val scheduleJob = Job()
        val clock = TestClock().apply { currentTime = Instant.ofEpochMilli(9_876_543_210L) }
        val expectedLayout = AirshipLayout(JsonValue.parseString(MINIMAL_LAYOUT_JSON))

        val action = SceneAction(
            clock = clock,
            scheduler = { schedule: AutomationSchedule ->
                assertEquals(schedule.productId, "scene_page")
                assertEquals(schedule.queue, "landing_page")
                assertEquals(schedule.priority, Int.MIN_VALUE)
                assertTrue(schedule.bypassHoldoutGroups == true)
                assertEquals(schedule.triggers.size, 1)
                assertEquals(schedule.triggers[0].type, EventAutomationTriggerType.ACTIVE_SESSION.value)
                assertEquals(schedule.triggers[0].goal, 1.0)
                assertEquals(schedule.created, Instant.ofEpochMilli(9_876_543_210))
                assertEquals(schedule.sendMetadata, null)
                assertEquals(schedule.reportingContext, null)

                val message = (schedule.data as AutomationSchedule.ScheduleData.InAppMessageData).message
                assertEquals(
                    InAppMessage(
                        name = "Scene Landing Page ()",
                        displayContent = InAppMessageDisplayContent.AirshipLayoutContent(expectedLayout),
                        source = InAppMessage.Source.PUSH_ACTION,
                        isReportingEnabled = false,
                        displayBehavior = InAppMessage.DisplayBehavior.IMMEDIATE,
                    ),
                    message,
                )
                UUID.fromString(schedule.identifier)
                scheduleJob.complete()
            },
        )

        val args = actionArgs(encodedScenePayload(MINIMAL_LAYOUT_JSON))
        assertEquals(ActionResult.Status.COMPLETED, action.perform(args).status)
        scheduleJob.join()
    }

    @Test
    public fun testPerform_messageIdFromRichPush(): TestResult = runTest {
        val scheduleJob = Job()
        val expectedLayout = AirshipLayout(JsonValue.parseString(MINIMAL_LAYOUT_JSON))
        val metadata = Bundle().apply {
            putParcelable(
                ActionArguments.PUSH_MESSAGE_METADATA,
                PushMessage(mapOf(PushMessage.EXTRA_SEND_ID to "rich-msg-id")),
            )
        }

        val action = SceneAction(
            scheduler = { schedule: AutomationSchedule ->
                assertEquals("rich-msg-id", schedule.identifier)
                val message = (schedule.data as AutomationSchedule.ScheduleData.InAppMessageData).message
                assertTrue(message.isReportingEnabled == true)
                assertEquals("Scene Landing Page (rich-msg-id)", message.name)
                assertEquals(
                    InAppMessageDisplayContent.AirshipLayoutContent(expectedLayout),
                    message.displayContent,
                )
                scheduleJob.complete()
            },
        )

        val args = ActionArguments(
            Action.Situation.MANUAL_INVOCATION,
            ActionValue.wrap(jsonMapOf("dsl" to rawDeflateBase64(MINIMAL_LAYOUT_JSON))),
            metadata,
        )
        action.perform(args)
        scheduleJob.join()
    }

    @Test
    public fun testPerform_sendMetadataFromPush(): TestResult = runTest {
        val scheduleJob = Job()
        val metadata = Bundle().apply {
            putParcelable(
                ActionArguments.PUSH_MESSAGE_METADATA,
                PushMessage(mapOf(
                    PushMessage.EXTRA_SEND_ID to "rich-msg-id",
                    PushMessage.EXTRA_METADATA to "base64-send-metadata",
                )),
            )
        }

        val action = SceneAction(
            scheduler = { schedule: AutomationSchedule ->
                assertEquals("rich-msg-id", schedule.identifier)
                assertEquals("base64-send-metadata", schedule.sendMetadata)
                val message = (schedule.data as AutomationSchedule.ScheduleData.InAppMessageData).message
                assertEquals(InAppMessage.Source.PUSH_ACTION, message.source)
                scheduleJob.complete()
            },
        )

        val args = ActionArguments(
            Action.Situation.MANUAL_INVOCATION,
            ActionValue.wrap(jsonMapOf("dsl" to rawDeflateBase64(MINIMAL_LAYOUT_JSON))),
            metadata,
        )
        action.perform(args)
        scheduleJob.join()
    }

    @Test
    public fun testPerform_reportingContextFromPayload(): TestResult = runTest {
        val scheduleJob = Job()
        val reportingContext = jsonMapOf(
            "campaign" to "fall-sale",
            "variant" to 2,
        ).toJsonValue()

        val action = SceneAction(
            scheduler = { schedule: AutomationSchedule ->
                assertEquals(reportingContext, schedule.reportingContext)
                scheduleJob.complete()
            },
        )

        val args = ActionArguments(
            Action.Situation.MANUAL_INVOCATION,
            ActionValue.wrap(
                jsonMapOf(
                    "dsl" to rawDeflateBase64(MINIMAL_LAYOUT_JSON),
                    "reporting_context" to reportingContext,
                )
            ),
            Bundle(),
        )
        assertEquals(ActionResult.Status.COMPLETED, action.perform(args).status)
        scheduleJob.join()
    }

    @Test
    public fun testPerform_productIdFromArguments(): TestResult = runTest {
        val scheduleJob = Job()
        val action = SceneAction(
            scheduler = { schedule: AutomationSchedule ->
                assertEquals("custom_product", schedule.productId)
                scheduleJob.complete()
            },
        )

        val args = ActionArguments(
            Action.Situation.MANUAL_INVOCATION,
            ActionValue.wrap(
                jsonMapOf(
                    "dsl" to rawDeflateBase64(MINIMAL_LAYOUT_JSON),
                    "product_id" to "custom_product",
                )
            ),
        )
        assertEquals(ActionResult.Status.COMPLETED, action.perform(args).status)
        scheduleJob.join()
    }

    @Test
    public fun testPerform_invalidBase64ReturnsError() {
        val action = SceneAction(scheduler = { throw AssertionError("scheduler must not run") })
        val args = ActionArguments(
            Action.Situation.MANUAL_INVOCATION,
            ActionValue.wrap(jsonMapOf("dsl" to "@@@not-valid-base64@@@")),
        )
        val result = action.perform(args)
        assertTrue(result is ActionResult.Error)
        assertTrue((result as ActionResult.Error).exception is JsonException)
    }

    @Test
    public fun testPerform_invalidDeflateReturnsError() {
        val garbage = Base64.encodeToString(byteArrayOf(0, 1, 2, 3), Base64.DEFAULT)
        val action = SceneAction(scheduler = { throw AssertionError("scheduler must not run") })
        val args = ActionArguments(
            Action.Situation.MANUAL_INVOCATION,
            ActionValue.wrap(jsonMapOf("dsl" to garbage)),
        )
        val result = action.perform(args)
        assertTrue(result is ActionResult.Error)
        assertTrue((result as ActionResult.Error).exception is JsonException)
    }

    @Test
    public fun testPerform_decompressedUtf8NotJsonReturnsError() {
        val action = SceneAction(scheduler = { throw AssertionError("scheduler must not run") })
        val args = actionArgs(encodedScenePayload("not json {{{"))
        val result = action.perform(args)
        assertTrue(result is ActionResult.Error)
        assertTrue((result as ActionResult.Error).exception is JsonException)
    }

    @Test
    public fun testPerform_invalidLayoutJsonReturnsError() {
        val action = SceneAction(scheduler = { throw AssertionError("scheduler must not run") })
        val args = actionArgs(encodedScenePayload("""{"version":1}"""))
        val result = action.perform(args)
        assertTrue(result is ActionResult.Error)
        assertTrue((result as ActionResult.Error).exception is JsonException)
    }

    @Test
    public fun testPerform_missingSceneFieldReturnsError() {
        val action = SceneAction(scheduler = { throw AssertionError("scheduler must not run") })
        val args = ActionArguments(
            Action.Situation.MANUAL_INVOCATION,
            ActionValue.wrap(jsonMapOf("other" to "x")),
        )
        val result = action.perform(args)
        assertTrue(result is ActionResult.Error)
        assertTrue((result as ActionResult.Error).exception is JsonException)
    }

    private fun actionArgs(sceneBase64: String): ActionArguments =
        ActionArguments(
            Action.Situation.MANUAL_INVOCATION,
            ActionValue.wrap(jsonMapOf("dsl" to sceneBase64)),
        )

    private fun encodedScenePayload(layoutJson: String): String = rawDeflateBase64(layoutJson)

    /** Matches backend `encodeRawDeflateBase64` (BEST_COMPRESSION, nowrap, standard Base64). */
    private fun rawDeflateBase64(json: String): String {
        val deflater = Deflater(Deflater.BEST_COMPRESSION, true)
        val baos = ByteArrayOutputStream()
        DeflaterOutputStream(baos, deflater).use { it.write(json.toByteArray(Charsets.UTF_8)) }
        return Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
    }

    private companion object {
        private val MINIMAL_LAYOUT_JSON = """
            {
              "version": 1,
              "presentation": {
                "type": "embedded",
                "embedded_id": "home_banner",
                "default_placement": {
                  "size": { "width": "50%", "height": "50%" }
                }
              },
              "view": { "type": "container", "items": [] }
            }
        """.trimIndent()
    }
}
