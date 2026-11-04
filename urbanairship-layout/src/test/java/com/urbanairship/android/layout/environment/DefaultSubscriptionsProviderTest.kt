/* Copyright Airship and Contributors */

package com.urbanairship.android.layout.environment

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.cash.turbine.test
import com.urbanairship.contacts.Scope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
public class DefaultSubscriptionsProviderTest {

    private val everything = SubscriptionsPrivacy(tagsAndAttributes = true, contacts = true)
    private val privacy = MutableStateFlow(everything)
    private val channelLists = MutableSharedFlow<Result<Set<String>>>(replay = 1)
    private val contactLists = MutableSharedFlow<Result<Map<String, Set<Scope>>>>(replay = 1)

    private var flying = true
    private var privacyReads = 0
    private var channelReads = 0
    private var contactReads = 0
    private val channelEdits = mutableListOf<SubscriptionsEdit.Channel>()
    private val contactEdits = mutableListOf<SubscriptionsEdit.Contact>()

    private val provider = DefaultSubscriptionsProvider(
        isFlying = { flying },
        privacy = { privacyReads++; privacy },
        channelLists = { channelReads++; channelLists },
        contactLists = { contactReads++; contactLists },
        editChannel = { channelEdits += it },
        editContact = { contactEdits += it }
    )

    private val news = mapOf("news" to setOf(Scope.APP, Scope.SMS))

    private fun loadBoth() {
        channelLists.tryEmit(Result.success(setOf("alerts")))
        contactLists.tryEmit(Result.success(news))
    }

    @Test
    public fun testNotFlyingIsUnavailableAndReadsNothing(): Unit = runTest {
        flying = false

        provider.updates().test {
            val error = awaitItem().exceptionOrNull() as SubscriptionsException
            assertEquals(SubscriptionsError.UNAVAILABLE, error.error)
            awaitComplete()
        }

        assertEquals(0, privacyReads)
        assertEquals(0, channelReads)
        assertEquals(0, contactReads)
    }

    @Test
    public fun testTheFirstSnapshotWaitsForBothLists(): Unit = runTest {
        provider.updates().test {
            expectNoEvents()

            channelLists.emit(Result.success(setOf("alerts")))
            expectNoEvents()

            contactLists.emit(Result.success(news))
            assertEquals(
                SubscriptionsSnapshot(
                    channelSubscriptions = setOf("alerts"),
                    contactSubscriptions = news,
                    editableTypes = setOf(SubscriptionsListType.CHANNEL, SubscriptionsListType.CONTACT)
                ),
                awaitItem().getOrThrow()
            )
            expectNoEvents()
        }
    }

    @Test
    public fun testEitherListEmittingGivesANewSnapshotFromTheLatestOfBoth(): Unit = runTest {
        loadBoth()

        provider.updates().test {
            awaitItem()

            channelLists.emit(Result.success(setOf("alerts", "promos")))
            awaitItem().getOrThrow().let {
                assertEquals(setOf("alerts", "promos"), it.channelSubscriptions)
                assertEquals(news, it.contactSubscriptions)
            }

            contactLists.emit(Result.success(emptyMap()))
            awaitItem().getOrThrow().let {
                assertEquals(setOf("alerts", "promos"), it.channelSubscriptions)
                assertEquals(emptyMap<String, Set<Scope>>(), it.contactSubscriptions)
            }
        }
    }

    @Test
    public fun testEditableTypesFollowThePrivacySettings(): Unit = runTest {
        loadBoth()

        provider.updates().test {
            assertEquals(
                setOf(SubscriptionsListType.CHANNEL, SubscriptionsListType.CONTACT),
                awaitItem().getOrThrow().editableTypes
            )

            // Contacts off: contact lists are not read, so they are empty.
            privacy.value = SubscriptionsPrivacy(tagsAndAttributes = true, contacts = false)
            awaitItem().getOrThrow().let {
                assertEquals(setOf(SubscriptionsListType.CHANNEL), it.editableTypes)
                assertEquals(setOf("alerts"), it.channelSubscriptions)
                assertEquals(emptyMap<String, Set<Scope>>(), it.contactSubscriptions)
            }

            // Tags and attributes off: neither can be read or changed.
            privacy.value = SubscriptionsPrivacy(tagsAndAttributes = false, contacts = true)
            awaitItem().getOrThrow().let {
                assertEquals(emptySet<SubscriptionsListType>(), it.editableTypes)
                assertEquals(emptySet<String>(), it.channelSubscriptions)
                assertEquals(emptyMap<String, Set<Scope>>(), it.contactSubscriptions)
            }

            // Back on: the lists come back from what the flows last said.
            privacy.value = everything
            awaitItem().getOrThrow().let {
                assertEquals(setOf("alerts"), it.channelSubscriptions)
                assertEquals(news, it.contactSubscriptions)
            }
        }
    }

    @Test
    public fun testAListThePrivacySettingsDoNotAllowIsEmptyWhateverTheFlowSays(): Unit = runTest {
        privacy.value = SubscriptionsPrivacy(tagsAndAttributes = true, contacts = false)
        channelLists.tryEmit(Result.success(setOf("alerts")))
        // Core reports a failed result when it may not read, rather than throwing.
        contactLists.tryEmit(Result.failure(IllegalStateException("contacts are disabled")))

        provider.updates().test {
            assertEquals(
                SubscriptionsSnapshot(
                    channelSubscriptions = setOf("alerts"),
                    contactSubscriptions = emptyMap(),
                    editableTypes = setOf(SubscriptionsListType.CHANNEL)
                ),
                awaitItem().getOrThrow()
            )
        }
    }

    @Test
    public fun testNothingAllowedIsAnEmptySnapshotWithNothingEditable(): Unit = runTest {
        privacy.value = SubscriptionsPrivacy(tagsAndAttributes = false, contacts = false)
        channelLists.tryEmit(Result.failure(IllegalStateException("disabled")))
        contactLists.tryEmit(Result.failure(IllegalStateException("disabled")))

        provider.updates().test {
            assertEquals(
                SubscriptionsSnapshot(emptySet(), emptyMap(), emptySet()),
                awaitItem().getOrThrow()
            )
        }
    }

    @Test
    public fun testAFailedReadOfAListThatIsAllowedIsAFailure(): Unit = runTest {
        val cause = IllegalStateException("offline")
        channelLists.tryEmit(Result.failure(cause))
        contactLists.tryEmit(Result.success(news))

        provider.updates().test {
            val error = awaitItem().exceptionOrNull() as SubscriptionsException
            assertEquals(SubscriptionsError.FAILED, error.error)
            assertSame(cause, error.cause)
        }
    }

    @Test
    public fun testAFailedReadOfAllowedContactListsIsAFailure(): Unit = runTest {
        channelLists.tryEmit(Result.success(setOf("alerts")))
        contactLists.tryEmit(Result.failure(IllegalStateException("offline")))

        provider.updates().test {
            val error = awaitItem().exceptionOrNull() as SubscriptionsException
            assertEquals(SubscriptionsError.FAILED, error.error)
        }
    }

    @Test
    public fun testApplyGoesToTheEditorForTheKindOfList() {
        val channel = SubscriptionsEdit.Channel("alerts", subscribe = false)
        val contact = SubscriptionsEdit.Contact("news", setOf("app"), subscribe = true)

        provider.apply(channel)
        provider.apply(contact)

        assertEquals(listOf(channel), channelEdits)
        assertEquals(listOf(contact), contactEdits)
    }
}
