/* Copyright Airship and Contributors */

package com.urbanairship.android.layout.property

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.urbanairship.android.layout.environment.SubscriptionsListType
import com.urbanairship.android.layout.property.Outcome.Subscriptions.Command
import com.urbanairship.android.layout.property.Outcome.Subscriptions.Target
import com.urbanairship.json.JsonException
import com.urbanairship.json.JsonValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
public class OutcomeSubscriptionsTest {

    private fun parse(json: String): Outcome = Outcome.fromJson(JsonValue.parseString(json))

    private fun parseSubscriptions(json: String): Outcome.Subscriptions = parse(json) as Outcome.Subscriptions

    @Test
    public fun testChannelCommands() {
        val commands: Map<String, (Target) -> Command> = mapOf(
            "subscribe" to Command::Subscribe,
            "unsubscribe" to Command::Unsubscribe,
            "toggle" to Command::Toggle
        )

        commands.forEach { (name, command) ->
            val outcome = parseSubscriptions(
                """{ "type": "subscriptions", "identifier": "o-1", "command": "$name",
                    "subscription_type": "channel", "subscription_id": "alerts" }"""
            )

            assertEquals("o-1", outcome.identifier)
            assertEquals(Outcome.Type.SUBSCRIPTIONS, outcome.type)
            assertEquals(command(Target.Channel("alerts")), outcome.command)
        }
    }

    @Test
    public fun testAChannelListIgnoresScopes() {
        val outcome = parseSubscriptions(
            """{ "type": "subscriptions", "identifier": "o-1", "command": "subscribe",
                "subscription_type": "channel", "subscription_id": "alerts", "scopes": ["app"] }"""
        )

        assertEquals(Command.Subscribe(Target.Channel("alerts")), outcome.command)
    }

    @Test
    public fun testContactList() {
        val outcome = parseSubscriptions(
            """{ "type": "subscriptions", "identifier": "o-1", "command": "toggle",
                "subscription_type": "contact", "subscription_id": "news", "scopes": ["app", "sms", "app"] }"""
        )

        assertEquals(Command.Toggle(Target.Contact("news", setOf("app", "sms"))), outcome.command)
    }

    @Test
    public fun testRefreshNeedsNothingElseAndMeansEveryKind() {
        val outcome = parseSubscriptions("""{ "type": "subscriptions", "identifier": "o-1", "command": "refresh" }""")

        assertEquals(Command.Refresh(null), outcome.command)
    }

    @Test
    public fun testRefreshWithTypesToRefresh() {
        listOf(
            """["channel"]""" to setOf(SubscriptionsListType.CHANNEL),
            """["contact"]""" to setOf(SubscriptionsListType.CONTACT),
            """["channel", "contact"]""" to setOf(SubscriptionsListType.CHANNEL, SubscriptionsListType.CONTACT),
            // Duplicates collapse.
            """["channel", "channel"]""" to setOf(SubscriptionsListType.CHANNEL),
            // An empty array is kept as nothing to refresh, not as every kind.
            """[]""" to emptySet()
        ).forEach { (types, expected) ->
            val outcome = parseSubscriptions(
                """{ "type": "subscriptions", "identifier": "o-1", "command": "refresh", "types_to_refresh": $types }"""
            )

            assertEquals(types, Command.Refresh(expected), outcome.command)
        }
    }

    @Test
    public fun testRefreshIgnoresAListItIsGiven() {
        val outcome = parseSubscriptions(
            """{ "type": "subscriptions", "identifier": "o-1", "command": "refresh",
                "subscription_type": "nonsense", "subscription_id": "alerts", "scopes": ["app"] }"""
        )

        assertEquals(Command.Refresh(null), outcome.command)
    }

    @Test
    public fun testAnUnknownTypeToRefreshFailsToDecode() {
        listOf(
            """["web"]""",
            """["channel", "web"]""",
            """"channel"""",
            """[1]"""
        ).forEach { types ->
            val json = """{ "type": "subscriptions", "identifier": "o", "command": "refresh", "types_to_refresh": $types }"""
            assertThrows(json, JsonException::class.java) { parse(json) }
        }
    }

    @Test
    public fun testEmptyValuesStillDecode() {
        // They are values rather than structure, so they are ignored when the outcome is handled.
        val outcome = parseSubscriptions(
            """{ "type": "subscriptions", "identifier": "o-1", "command": "subscribe",
                "subscription_type": "contact", "subscription_id": "", "scopes": [] }"""
        )

        assertEquals(Command.Subscribe(Target.Contact("", emptySet())), outcome.command)
    }

    @Test
    public fun testStructuralProblemsFailToDecode() {
        listOf(
            // The command was renamed, so the old value is an unknown command.
            """{ "type": "subscriptions", "identifier": "o", "command": "refetch" }""",
            // Unknown command.
            """{ "type": "subscriptions", "identifier": "o", "command": "toggle_all", "subscription_type": "channel", "subscription_id": "a" }""",
            // Missing command.
            """{ "type": "subscriptions", "identifier": "o", "subscription_type": "channel", "subscription_id": "a" }""",
            // Unknown subscription type.
            """{ "type": "subscriptions", "identifier": "o", "command": "subscribe", "subscription_type": "web", "subscription_id": "a" }""",
            // Missing subscription type.
            """{ "type": "subscriptions", "identifier": "o", "command": "subscribe", "subscription_id": "a" }""",
            // Missing list id.
            """{ "type": "subscriptions", "identifier": "o", "command": "subscribe", "subscription_type": "channel" }""",
            // A contact list without scopes.
            """{ "type": "subscriptions", "identifier": "o", "command": "subscribe", "subscription_type": "contact", "subscription_id": "a" }""",
            // Missing identifier.
            """{ "type": "subscriptions", "command": "refresh" }"""
        ).forEach { json ->
            assertThrows(json, JsonException::class.java) { parse(json) }
        }
    }
}
