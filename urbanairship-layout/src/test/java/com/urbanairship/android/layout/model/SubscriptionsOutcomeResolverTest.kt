/* Copyright Airship and Contributors */

package com.urbanairship.android.layout.model

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.urbanairship.android.layout.environment.SubscriptionsEdit
import com.urbanairship.android.layout.environment.SubscriptionsListType
import com.urbanairship.android.layout.environment.SubscriptionsSnapshot
import com.urbanairship.android.layout.property.Outcome
import com.urbanairship.android.layout.property.Outcome.Subscriptions.Command
import com.urbanairship.android.layout.property.Outcome.Subscriptions.Target
import com.urbanairship.contacts.Scope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
public class SubscriptionsOutcomeResolverTest {

    private val snapshot = SubscriptionsSnapshot(
        channelSubscriptions = setOf("alerts"),
        contactSubscriptions = mapOf("news" to setOf(Scope.APP, Scope.SMS))
    )

    private fun channel(id: String = "alerts") = Target.Channel(id)

    private fun contact(scopes: Set<String>, id: String = "news") = Target.Contact(id, scopes)

    private fun resolve(command: Command, snapshot: SubscriptionsSnapshot = this.snapshot) =
        SubscriptionsOutcomeResolver.resolve(Outcome.Subscriptions("outcome", command), snapshot)

    @Test
    public fun testSubscribeAndUnsubscribeBecomeEditsDirectly() {
        assertEquals(SubscriptionsEdit.Channel("promos", true), resolve(Command.Subscribe(channel("promos"))))
        assertEquals(SubscriptionsEdit.Channel("alerts", false), resolve(Command.Unsubscribe(channel())))
        assertEquals(
            SubscriptionsEdit.Contact("news", setOf("web"), true),
            resolve(Command.Subscribe(contact(setOf("web"))))
        )
        assertEquals(
            SubscriptionsEdit.Contact("news", setOf("app"), false),
            resolve(Command.Unsubscribe(contact(setOf("app"))))
        )
    }

    @Test
    public fun testToggleChannelListFlipsMembership() {
        assertEquals(SubscriptionsEdit.Channel("alerts", false), resolve(Command.Toggle(channel("alerts"))))
        assertEquals(SubscriptionsEdit.Channel("promos", true), resolve(Command.Toggle(channel("promos"))))
    }

    @Test
    public fun testToggleContactListNeedsEveryScopeToCountAsSubscribed() {
        // Subscribed with app and sms: unsubscribing both, or just one.
        assertEquals(
            SubscriptionsEdit.Contact("news", setOf("app", "sms"), false),
            resolve(Command.Toggle(contact(setOf("app", "sms"))))
        )
        assertEquals(
            SubscriptionsEdit.Contact("news", setOf("sms"), false),
            resolve(Command.Toggle(contact(setOf("sms"))))
        )
        // Not subscribed with web, so a scope list that includes it subscribes.
        assertEquals(
            SubscriptionsEdit.Contact("news", setOf("app", "web"), true),
            resolve(Command.Toggle(contact(setOf("app", "web"))))
        )
        // A list the user is not subscribed to at all.
        assertEquals(
            SubscriptionsEdit.Contact("other", setOf("app"), true),
            resolve(Command.Toggle(contact(setOf("app"), "other")))
        )
    }

    @Test
    public fun testRefreshHasNoEdit() {
        assertNull(resolve(Command.Refresh))
    }

    @Test
    public fun testAnEmptyListIdIsIgnored() {
        assertNull(resolve(Command.Subscribe(channel(""))))
        assertNull(resolve(Command.Toggle(channel(""))))
        assertNull(resolve(Command.Subscribe(contact(setOf("app"), ""))))
    }

    @Test
    public fun testAContactListWithoutScopesIsIgnored() {
        assertNull(resolve(Command.Subscribe(contact(emptySet()))))
        assertNull(resolve(Command.Toggle(contact(emptySet()))))
    }

    @Test
    public fun testUnknownScopesAreLeftForTheProviderToSkip() {
        assertEquals(
            SubscriptionsEdit.Contact("news", setOf("fax"), true),
            resolve(Command.Subscribe(contact(setOf("fax"))))
        )
    }

    @Test
    public fun testAKindOfListThatIsNotEditableIsIgnored() {
        val channelOnly = snapshot.copy(editableTypes = setOf(SubscriptionsListType.CHANNEL))
        assertNull(resolve(Command.Subscribe(contact(setOf("app"))), channelOnly))
        assertEquals(
            SubscriptionsEdit.Channel("promos", true),
            resolve(Command.Subscribe(channel("promos")), channelOnly)
        )

        val nothing = snapshot.copy(editableTypes = emptySet())
        assertNull(resolve(Command.Toggle(channel()), nothing))
        assertNull(resolve(Command.Toggle(contact(setOf("app"))), nothing))
    }
}
