/* Copyright Airship and Contributors */
package com.urbanairship.contacts

import com.urbanairship.json.JsonException
import com.urbanairship.json.JsonValue
import com.urbanairship.json.JsonValue.Companion.parseString
import com.urbanairship.json.jsonListOf
import com.urbanairship.util.DateUtils
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
public class ScopedSubscriptionListMutationTest {

    @Test
    public fun testFromJson() {
        val jsonString =
            "{ \"scope\": \"app\", \"action\": \"subscribe\", \"list_id\": \"listId\", \"timestamp\": \"$EPOCH\" }"
        val mutation = ScopedSubscriptionListMutation.fromJsonValue(parseString(jsonString))

        assertEquals(Scope.APP, mutation.scope)
        assertEquals(ScopedSubscriptionListMutation.ACTION_SUBSCRIBE, mutation.action)
        assertEquals(EPOCH, mutation.timestamp)
        assertEquals("listId", mutation.listId)
    }

    @Test(expected = JsonException::class)
    public fun testFromJsonInvalidScope() {
        val jsonString =
            "{ \"scope\": \"nope\", \"action\": \"subscribe\", \"list_id\": \"listId\" }"
        ScopedSubscriptionListMutation.fromJsonValue(parseString(jsonString))
    }

    @Test
    public fun testRoundTrip() {
        val mutations = Scope.entries.map {
            ScopedSubscriptionListMutation.newSubscribeMutation("someList", it, Instant.ofEpochMilli(10))
        } + ScopedSubscriptionListMutation.newUnsubscribeMutation("someList", Scope.APP, Instant.ofEpochMilli(20))

        val json = JsonValue.wrap(mutations).requireList()
        assertEquals(mutations, ScopedSubscriptionListMutation.fromJsonList(json))
    }

    @Test
    public fun testFromJsonListSkipsInvalidEntries() {
        val valid = ScopedSubscriptionListMutation.newSubscribeMutation("someList", Scope.SMS, Instant.EPOCH)
        val json = jsonListOf(valid, "not a mutation")

        assertEquals(listOf(valid), ScopedSubscriptionListMutation.fromJsonList(json))
    }

    @Test
    public fun testToJsonSubscribe() {
        val mutation = ScopedSubscriptionListMutation.newSubscribeMutation("someList", Scope.SMS, Instant.EPOCH)

        val expected =
            "{ \"scope\": \"sms\", \"action\": \"subscribe\", \"list_id\": \"someList\", \"timestamp\": \"$EPOCH\" }"
        assertEquals(parseString(expected), mutation.toJsonValue())
    }

    @Test
    public fun testToJsonUnsubscribe() {
        val mutation = ScopedSubscriptionListMutation.newUnsubscribeMutation("someList", Scope.SMS, Instant.EPOCH)

        val expected =
            "{ \"scope\": \"sms\", \"action\": \"unsubscribe\", \"list_id\": \"someList\", \"timestamp\": \"$EPOCH\" }"
        assertEquals(parseString(expected), mutation.toJsonValue())
    }

    @Test
    public fun testCollapse() {
        val mutations = listOf(
            subscribe("foo", Scope.SMS, 10L),
            subscribe("foo", Scope.APP, 20L),
            subscribe("bar", Scope.WEB, 30L),
            subscribe("foo", Scope.SMS, 30L),
            subscribe("foo", Scope.APP, 40L),
            subscribe("bar", Scope.APP, 30L),
            unsubscribe("bar", Scope.APP, 30L)
        )

        val expected = listOf(
            subscribe("bar", Scope.WEB, 30L),
            subscribe("foo", Scope.SMS, 30L),
            subscribe("foo", Scope.APP, 40L),
            unsubscribe("bar", Scope.APP, 30L)
        )

        assertEquals(expected, ScopedSubscriptionListMutation.collapseMutations(mutations))
    }

    private fun subscribe(listId: String, scope: Scope, millis: Long) =
        ScopedSubscriptionListMutation.newSubscribeMutation(listId, scope, Instant.ofEpochMilli(millis))

    private fun unsubscribe(listId: String, scope: Scope, millis: Long) =
        ScopedSubscriptionListMutation.newUnsubscribeMutation(listId, scope, Instant.ofEpochMilli(millis))

    private companion object {
        private val EPOCH = DateUtils.createIso8601TimeStamp(Instant.EPOCH)
    }
}
