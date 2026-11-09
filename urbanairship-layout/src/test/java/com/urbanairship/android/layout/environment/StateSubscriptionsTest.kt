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
        channel = ListState.Loaded(setOf("promos", "alerts")),
        contact = ListState.Loaded(mapOf("news" to setOf(Scope.SMS, Scope.APP)))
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

    private fun loaded(snapshot: SubscriptionsSnapshot) = json(State.Subscriptions.Loaded("sub", snapshot))

    @Test
    public fun testLoadingPublishesOnlyTheStatusAndNoKinds() {
        assertEquals(
            jsonMapOf("status" to "loading").toJsonValue(),
            json(State.Subscriptions.Loading("sub"))
        )
    }

    @Test
    public fun testLoadedPublishesEachKindWithSortedLists() {
        assertEquals(
            jsonMapOf(
                "status" to "loaded",
                "channel" to jsonMapOf(
                    "status" to "loaded",
                    "subscriptions" to listOf("alerts", "promos")
                ),
                "contact" to jsonMapOf(
                    "status" to "loaded",
                    "subscriptions" to mapOf("news" to listOf("app", "sms"))
                )
            ).toJsonValue(),
            loaded(snapshot)
        )
    }

    @Test
    public fun testALoadedKindWithNothingSubscribedPublishesEmptyCollections() {
        val json = loaded(
            SubscriptionsSnapshot(
                channel = ListState.Loaded(emptySet()),
                contact = ListState.Loaded(emptyMap())
            )
        ).optMap()

        assertEquals(
            jsonMapOf("status" to "loaded", "subscriptions" to emptyList<String>()).toJsonValue(),
            json.require("channel")
        )
        assertEquals(
            jsonMapOf("status" to "loaded", "subscriptions" to emptyMap<String, List<String>>()).toJsonValue(),
            json.require("contact")
        )
    }

    @Test
    public fun testAKindThatIsLoadingPublishesOnlyItsStatus() {
        val json = loaded(SubscriptionsSnapshot()).optMap()

        listOf("channel", "contact").forEach {
            assertEquals(jsonMapOf("status" to "loading").toJsonValue(), json.require(it))
        }
    }

    @Test
    public fun testAKindInErrorPublishesTheStatusAndTheTypeAndNoLists() {
        SubscriptionsListError.entries.forEach { error ->
            val json = loaded(
                SubscriptionsSnapshot(
                    channel = ListState.Error(error),
                    contact = ListState.Loaded(mapOf("news" to setOf(Scope.APP)))
                )
            ).optMap()

            assertEquals(
                jsonMapOf("status" to "error", "error" to jsonMapOf("type" to error.jsonValue)).toJsonValue(),
                json.require("channel")
            )
            // The other kind is untouched.
            assertEquals("loaded", json.require("contact").optMap().require("status").requireString())
        }
        assertEquals("failed", SubscriptionsListError.FAILED.jsonValue)
        assertEquals("privacy_disabled", SubscriptionsListError.PRIVACY_DISABLED.jsonValue)
    }

    @Test
    public fun testTheRootHasNothingBesideTheStatusTheErrorAndTheKinds() {
        assertEquals(
            setOf("status", "channel", "contact"),
            loaded(snapshot).optMap().keySet()
        )
        listOf(
            "channel_subscriptions",
            "contact_subscriptions",
            "editable_subscription_types",
            "refreshable_subscription_types",
            "privacy_status"
        ).forEach {
            assertFalse(loaded(snapshot).optMap().containsKey(it))
        }
    }

    @Test
    public fun testTheRootInErrorHasNoKinds() {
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
    public fun testPredicatesReadTheStatusAndEachKind() {
        val state = thomasState.copy(subscriptions = State.Subscriptions.Loaded("sub", snapshot))
        val json = state.toJsonValue()

        assertTrue(
            predicate("""{"scope": ["${'$'}subscriptions", "current", "status"], "value": {"equals": "loaded"}}""").apply(json)
        )
        assertTrue(
            predicate("""{"scope": ["${'$'}subscriptions", "current", "channel", "status"], "value": {"equals": "loaded"}}""").apply(json)
        )
        assertTrue(
            predicate("""{"scope": ["${'$'}subscriptions", "current", "channel", "subscriptions"], "value": {"array_contains": {"value": {"equals": "alerts"}}}}""").apply(json)
        )
        assertTrue(
            predicate("""{"scope": ["${'$'}subscriptions", "current", "contact", "subscriptions", "news"], "value": {"array_contains": {"value": {"equals": "sms"}}}}""").apply(json)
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
