/* Copyright Airship and Contributors */

package com.urbanairship.android.layout.environment

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.urbanairship.contacts.Scope
import com.urbanairship.json.JsonException
import com.urbanairship.json.JsonPredicate
import com.urbanairship.json.JsonValue
import com.urbanairship.json.jsonMapOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
public class StateSubscriptionsTest {

    private val snapshot = SubscriptionsSnapshot(
        channelSubscriptions = setOf("promos", "alerts"),
        contactSubscriptions = mapOf("news" to setOf(Scope.SMS, Scope.APP)),
        editableTypes = setOf(SubscriptionsListType.CONTACT, SubscriptionsListType.CHANNEL)
    )

    private val allStatuses = listOf(
        State.Subscriptions.Loading("sub"),
        State.Subscriptions.Loaded("sub", snapshot),
        State.Subscriptions.Error("sub", SubscriptionsError.FAILED)
    )

    /** What a scene reads. */
    private fun json(state: State.Subscriptions) = state.toSceneJson()

    /** What is saved. */
    private fun saved(state: State.Subscriptions) = state.toJsonValue()

    @Test
    public fun testLoadingPublishesOnlyTheStatus() {
        assertEquals(
            jsonMapOf("status" to "loading").toJsonValue(),
            json(State.Subscriptions.Loading("sub"))
        )
    }

    @Test
    public fun testLoadedPublishesSortedMembershipAndEditableTypes() {
        assertEquals(
            jsonMapOf(
                "status" to "loaded",
                "channel_subscriptions" to listOf("alerts", "promos"),
                "contact_subscriptions" to mapOf("news" to listOf("app", "sms")),
                "editable_subscription_types" to listOf("channel", "contact"),
                "refreshable_subscription_types" to emptyList<String>()
            ).toJsonValue(),
            json(State.Subscriptions.Loaded("sub", snapshot))
        )
    }

    @Test
    public fun testLoadedPublishesRefreshableTypesSortedAndAsAnEmptyArrayWhenThereAreNone() {
        val refreshable = snapshot.copy(
            editableTypes = emptySet(),
            refreshableTypes = setOf(SubscriptionsListType.CONTACT, SubscriptionsListType.CHANNEL)
        )

        assertEquals(
            listOf("channel", "contact").map { JsonValue.wrap(it) },
            json(State.Subscriptions.Loaded("sub", refreshable)).optMap()
                .require("refreshable_subscription_types").requireList().list
        )
        assertEquals(
            emptyList<JsonValue>(),
            json(State.Subscriptions.Loaded("sub", snapshot)).optMap()
                .require("refreshable_subscription_types").requireList().list
        )
    }

    @Test
    public fun testRefreshableTypesArePublishedOnlyWhenLoaded() {
        listOf(
            State.Subscriptions.Loading("sub"),
            State.Subscriptions.Error("sub", SubscriptionsError.FAILED)
        ).forEach {
            assertFalse(json(it).optMap().containsKey("refreshable_subscription_types"))
            assertFalse(json(it).optMap().containsKey("editable_subscription_types"))
        }
    }

    @Test
    public fun testLoadedPublishesNoEditableTypesAsAnEmptyArray() {
        assertEquals(
            jsonMapOf(
                "status" to "loaded",
                "channel_subscriptions" to emptyList<String>(),
                "contact_subscriptions" to emptyMap<String, List<String>>(),
                "editable_subscription_types" to emptyList<String>(),
                "refreshable_subscription_types" to emptyList<String>()
            ).toJsonValue(),
            json(State.Subscriptions.Loaded("sub", SubscriptionsSnapshot(editableTypes = emptySet())))
        )
    }

    @Test
    public fun testErrorPublishesTheTypeAndNoMembership() {
        SubscriptionsError.entries.forEach { error ->
            assertEquals(
                jsonMapOf(
                    "status" to "error",
                    "error" to jsonMapOf("type" to error.jsonValue)
                ).toJsonValue(),
                json(State.Subscriptions.Error("sub", error))
            )
        }
        assertEquals("unavailable", SubscriptionsError.UNAVAILABLE.jsonValue)
        assertEquals("failed", SubscriptionsError.FAILED.jsonValue)
    }

    @Test
    public fun testTheSceneJsonHasNeitherTheTypeNorTheIdentifier() {
        allStatuses.forEach {
            assertFalse(json(it).optMap().containsKey("type"))
            assertFalse(json(it).optMap().containsKey("identifier"))
        }
    }

    @Test
    public fun testTheSavedFormHasOnlyTheTypeAndTheIdentifier() {
        allStatuses.forEach {
            assertEquals(
                jsonMapOf("type" to "subscriptions", "identifier" to "sub").toJsonValue(),
                saved(it)
            )
        }
    }

    @Test
    public fun testASavedCopyIsAlwaysRestoredAsLoading() {
        allStatuses.forEach {
            assertEquals(State.Subscriptions.Loading("sub"), State.fromJson(saved(it)))
        }
    }

    // ThomasState

    private val thomasState = ThomasState(
        layout = State.Layout(identifier = "layout"),
        form = null,
        pager = null,
        video = null,
        asyncView = null,
        capabilities = ThomasCapabilities.NONE
    )

    private fun predicate(json: String) = JsonPredicate.parse(JsonValue.parseString(json))

    @Test
    public fun testSceneStateHasSubscriptionsOnlyUnderAController() {
        assertFalse(thomasState.toJsonValue().optMap().containsKey("\$subscriptions"))

        val withController = thomasState.copy(subscriptions = State.Subscriptions.Loaded("sub", snapshot))
        assertEquals(
            jsonMapOf("current" to json(State.Subscriptions.Loaded("sub", snapshot))).toJsonValue(),
            withController.toJsonValue().optMap().get("\$subscriptions")
        )
    }

    @Test
    public fun testPredicatesReadTheStatusMembershipAndEditableTypes() {
        val state = thomasState.copy(subscriptions = State.Subscriptions.Loaded("sub", snapshot))
        val json = state.toJsonValue()

        assertTrue(
            predicate("""{"scope": ["${'$'}subscriptions", "current", "status"], "value": {"equals": "loaded"}}""").apply(json)
        )
        assertTrue(
            predicate("""{"scope": ["${'$'}subscriptions", "current", "channel_subscriptions"], "value": {"array_contains": {"value": {"equals": "alerts"}}}}""").apply(json)
        )
        assertTrue(
            predicate("""{"scope": ["${'$'}subscriptions", "current", "editable_subscription_types"], "value": {"array_contains": {"value": {"equals": "contact"}}}}""").apply(json)
        )
    }

    @Test
    public fun testTheSharedStateFlowsIntoSceneState() {
        val layout = SharedState<State.Layout>(State.Layout(identifier = "layout"))
        val subscriptions = SharedState<State.Subscriptions>(State.Subscriptions.Loading("sub"))
        val flow = makeThomasState(
            formState = null,
            layoutState = layout,
            pagerState = null,
            videoState = null,
            asyncView = null,
            subscriptions = subscriptions
        )

        assertEquals(
            jsonMapOf("current" to jsonMapOf("status" to "loading")).toJsonValue(),
            flow.value.toJsonValue().optMap().get("\$subscriptions")
        )

        subscriptions.update { State.Subscriptions.Error("sub", SubscriptionsError.UNAVAILABLE) }

        assertEquals(
            jsonMapOf("current" to json(State.Subscriptions.Error("sub", SubscriptionsError.UNAVAILABLE))).toJsonValue(),
            flow.value.toJsonValue().optMap().get("\$subscriptions")
        )
    }
}
