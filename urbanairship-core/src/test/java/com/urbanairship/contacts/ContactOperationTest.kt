/* Copyright Airship and Contributors */

package com.urbanairship.contacts

import com.urbanairship.channel.AttributeMutation
import com.urbanairship.channel.TagGroupsMutation
import com.urbanairship.json.JsonException
import com.urbanairship.json.JsonValue
import com.urbanairship.json.jsonMapOf
import com.urbanairship.json.requireField
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
public class ContactOperationTest {

    private val date = Instant.ofEpochMilli(1000)

    private val operations: List<ContactOperation> = listOf(
        ContactOperation.Resolve,
        ContactOperation.Reset,
        ContactOperation.Verify(date, required = true),
        ContactOperation.Identify("some named user"),
        ContactOperation.Update(
            tags = listOf(TagGroupsMutation.newAddTagsMutation("some group", setOf("some tag"))),
            attributes = listOf(
                AttributeMutation.newSetAttributeMutation("some attribute", JsonValue.wrap("some value"), date)
            ),
            subscriptions = listOf(
                ScopedSubscriptionListMutation.newSubscribeMutation("some list", Scope.APP, date)
            )
        ),
        ContactOperation.AssociateChannel("some channel", ChannelType.SMS),
        ContactOperation.RegisterEmail(
            "some email", EmailRegistrationOptions.options(transactionalOptedIn = date, doubleOptIn = true)
        ),
        ContactOperation.RegisterSms("some msisdn", SmsRegistrationOptions.options("some sender")),
        ContactOperation.RegisterOpen(
            "some address", OpenChannelRegistrationOptions.options("some platform", mapOf("a" to "b"))
        ),
        ContactOperation.Resend(
            ContactChannel.Sms(
                ContactChannel.Sms.RegistrationInfo.Pending(
                    "some msisdn", SmsRegistrationOptions.options("some sender")
                )
            )
        ),
        ContactOperation.DisassociateChannel(
            ContactChannel.Email(
                ContactChannel.Email.RegistrationInfo.Registered(
                    channelId = "some channel", maskedAddress = "s***@example.com"
                )
            ),
            optOut = true
        ),
    )

    @Test
    public fun testRoundTripsEveryType() {
        assertEquals(
            ContactOperation.Type.entries.toSet(),
            operations.map { it.toJsonValue().requireMap().requireField<String>(ContactOperation.TYPE_KEY) }
                .map { ContactOperation.Type.valueOf(it) }
                .toSet()
        )

        operations.forEach { operation ->
            assertEquals(operation, ContactOperation.fromJson(operation.toJsonValue()))
        }
    }

    @Test
    public fun testRoundTripsThroughJsonString() {
        operations.forEach { operation ->
            val parsed = JsonValue.parseString(operation.toJsonValue().toString())
            assertEquals(operation, ContactOperation.fromJson(parsed))
        }
    }

    @Test(expected = JsonException::class)
    public fun testUnknownTypeThrows() {
        ContactOperation.fromJson(jsonMapOf(ContactOperation.TYPE_KEY to "NOT_A_TYPE").toJsonValue())
    }
}
