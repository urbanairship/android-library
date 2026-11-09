/* Copyright Airship and Contributors */

package com.urbanairship.android.layout.environment

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.cash.turbine.test
import com.urbanairship.contacts.Scope
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
public class DefaultSubscriptionsProviderTest {

    private val everything = SubscriptionsPrivacy(tagsAndAttributes = true, contacts = true)
    private val noContacts = SubscriptionsPrivacy(tagsAndAttributes = true, contacts = false)
    private val privacy = MutableSharedFlow<SubscriptionsPrivacy>(replay = 1).also { it.tryEmit(everything) }
    private val channelLists = MutableSharedFlow<Result<Set<String>>>(replay = 1)
    private val contactLists = MutableSharedFlow<Result<Map<String, Set<Scope>>>>(replay = 1)
    private val token = MutableStateFlow<String?>("alice")

    private var flying = true
    private var privacyReads = 0
    private var channelReads = 0
    private var contactReads = 0
    private val channelEdits = mutableListOf<SubscriptionsEdit.Channel>()
    private val contactEdits = mutableListOf<SubscriptionsEdit.Contact>()

    private fun newProvider(
        channel: () -> Flow<Result<Set<String>>> = { channelLists },
        contact: () -> Flow<Result<Map<String, Set<Scope>>>> = { contactLists },
        contactTimeout: Duration = 30.seconds
    ) = DefaultSubscriptionsProvider(
        isFlying = { flying },
        privacy = { privacyReads++; privacy },
        channelLists = { channelReads++; channel() },
        contactLists = { contactReads++; contact() },
        refreshToken = { token },
        contactTimeout = contactTimeout,
        editChannel = { channelEdits += it },
        editContact = { contactEdits += it }
    )

    private val provider = newProvider()

    private val news = mapOf("news" to setOf(Scope.APP, Scope.SMS))
    private val both = setOf(SubscriptionsListType.CHANNEL, SubscriptionsListType.CONTACT)
    private val channelOnly = setOf(SubscriptionsListType.CHANNEL)
    private val contactRefreshable = setOf(SubscriptionsListType.CONTACT)

    private fun loadBoth() {
        channelLists.tryEmit(Result.success(setOf("alerts")))
        contactLists.tryEmit(Result.success(news))
    }

    private fun setPrivacy(value: SubscriptionsPrivacy) {
        privacy.tryEmit(value)
    }

    /** The snapshot a failed contact read gives: the channel lists, nothing for contacts. */
    private fun contactFailed(channel: Set<String> = setOf("alerts")) = SubscriptionsSnapshot(
        channelSubscriptions = channel,
        contactSubscriptions = emptyMap(),
        editableTypes = channelOnly,
        refreshableTypes = contactRefreshable
    )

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
                    editableTypes = both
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
            assertEquals(both, awaitItem().getOrThrow().editableTypes)

            // Contacts off: contact lists are not read, so they are empty.
            setPrivacy(noContacts)
            awaitItem().getOrThrow().let {
                assertEquals(channelOnly, it.editableTypes)
                assertEquals(setOf("alerts"), it.channelSubscriptions)
                assertEquals(emptyMap<String, Set<Scope>>(), it.contactSubscriptions)
            }

            // Tags and attributes off: neither can be read or changed.
            setPrivacy(SubscriptionsPrivacy(tagsAndAttributes = false, contacts = true))
            awaitItem().getOrThrow().let {
                assertEquals(emptySet<SubscriptionsListType>(), it.editableTypes)
                assertEquals(emptySet<String>(), it.channelSubscriptions)
                assertEquals(emptyMap<String, Set<Scope>>(), it.contactSubscriptions)
            }

            // Back on: the lists come back from what the flows last said.
            setPrivacy(everything)
            awaitItem().getOrThrow().let {
                assertEquals(setOf("alerts"), it.channelSubscriptions)
                assertEquals(news, it.contactSubscriptions)
            }
        }
    }

    @Test
    public fun testAListThePrivacySettingsDoNotAllowIsEmptyWhateverTheFlowSays(): Unit = runTest {
        setPrivacy(noContacts)
        channelLists.tryEmit(Result.success(setOf("alerts")))
        // Core reports a failed result when it may not read, rather than throwing.
        contactLists.tryEmit(Result.failure(IllegalStateException("contacts are disabled")))

        provider.updates().test {
            // Not allowed is not a failure, so nothing is refreshable and the read is not even made.
            assertEquals(
                SubscriptionsSnapshot(
                    channelSubscriptions = setOf("alerts"),
                    contactSubscriptions = emptyMap(),
                    editableTypes = channelOnly,
                    refreshableTypes = emptySet()
                ),
                awaitItem().getOrThrow()
            )
        }
        assertEquals(0, contactReads)
    }

    @Test
    public fun testNothingAllowedIsAnEmptySnapshotWithNothingEditable(): Unit = runTest {
        setPrivacy(SubscriptionsPrivacy(tagsAndAttributes = false, contacts = false))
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
    public fun testContactsOnWithoutTagsAndAttributesIsNotAFailureEither(): Unit = runTest {
        setPrivacy(SubscriptionsPrivacy(tagsAndAttributes = false, contacts = true))
        channelLists.tryEmit(Result.failure(IllegalStateException("disabled")))
        contactLists.tryEmit(Result.failure(IllegalStateException("disabled")))

        provider.updates().test {
            assertEquals(
                SubscriptionsSnapshot(emptySet(), emptyMap(), emptySet(), emptySet()),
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

    // Contact lists that fail to load

    @Test
    public fun testAFailedContactReadLoadsTheChannelListsAndMakesContactRefreshable(): Unit = runTest {
        channelLists.tryEmit(Result.success(setOf("alerts")))
        contactLists.tryEmit(Result.failure(IllegalStateException("offline")))

        provider.updates().test {
            assertEquals(contactFailed(), awaitItem().getOrThrow())
            expectNoEvents()
        }
    }

    @Test
    public fun testAContactReadThatNeverReturnsIsCutOffByTheLimit(): Unit = runTest {
        channelLists.tryEmit(Result.success(setOf("alerts")))

        newProvider(contactTimeout = 30.seconds).updates().test {
            expectNoEvents()

            advanceTimeBy(29.seconds)
            runCurrent()
            expectNoEvents()

            advanceTimeBy(2.seconds)
            runCurrent()
            assertEquals(contactFailed(), awaitItem().getOrThrow())
        }
    }

    @Test
    public fun testTheTimedOutContactReadIsCancelledNotWaitedFor(): Unit = runTest {
        channelLists.tryEmit(Result.success(setOf("alerts")))

        newProvider(contactTimeout = 5.seconds).updates().test {
            runCurrent()
            assertEquals(1, contactLists.subscriptionCount.value)

            advanceTimeBy(6.seconds)
            runCurrent()
            awaitItem()

            assertEquals(0, contactLists.subscriptionCount.value)
        }
    }

    @Test
    public fun testCancellingDuringAContactReadEndsTheLoadWithNothing(): Unit = runTest {
        channelLists.tryEmit(Result.success(setOf("alerts")))

        newProvider().updates().test {
            runCurrent()
            assertEquals(1, contactLists.subscriptionCount.value)

            cancel()
            runCurrent()

            assertEquals(0, contactLists.subscriptionCount.value)
        }
    }

    @Test
    public fun testAFailedChannelReadFailsEvenWhenTheContactReadFailedToo(): Unit = runTest {
        channelLists.tryEmit(Result.failure(IllegalStateException("offline")))
        contactLists.tryEmit(Result.failure(IllegalStateException("offline")))

        provider.updates().test {
            val error = awaitItem().exceptionOrNull() as SubscriptionsException
            assertEquals(SubscriptionsError.FAILED, error.error)
        }
    }

    @Test
    public fun testContactsEnabledLaterAndTheReadFailsUpdatesTheSnapshotWithoutEndingTheStream(): Unit = runTest {
        setPrivacy(noContacts)
        channelLists.tryEmit(Result.success(setOf("alerts")))
        contactLists.tryEmit(Result.failure(IllegalStateException("offline")))

        provider.updates().test {
            assertEquals(
                SubscriptionsSnapshot(setOf("alerts"), emptyMap(), channelOnly, emptySet()),
                awaitItem().getOrThrow()
            )

            setPrivacy(everything)
            assertEquals(contactFailed(), awaitItem().getOrThrow())
            expectNoEvents()
        }
    }

    @Test
    public fun testAPrivacyChangeThatChangesNothingEmitsNothingAndContactsOffClearsRefreshable(): Unit = runTest {
        channelLists.tryEmit(Result.success(setOf("alerts")))
        contactLists.tryEmit(Result.failure(IllegalStateException("offline")))

        provider.updates().test {
            assertEquals(contactFailed(), awaitItem().getOrThrow())

            // The same settings again, and a contact read that is not repeated.
            setPrivacy(everything)
            expectNoEvents()
            assertEquals(1, contactReads)

            setPrivacy(noContacts)
            assertEquals(
                SubscriptionsSnapshot(setOf("alerts"), emptyMap(), channelOnly, emptySet()),
                awaitItem().getOrThrow()
            )
        }
    }

    @Test
    public fun testContactsOffAndOnAgainReadsTheContactListsAgain(): Unit = runTest {
        var attempt = 0
        val contact = {
            // The first read fails and the second does not.
            flowOf(if (attempt++ == 0) Result.failure(IllegalStateException("offline")) else Result.success(news))
        }
        channelLists.tryEmit(Result.success(setOf("alerts")))

        newProvider(contact = contact).updates().test {
            assertEquals(contactFailed(), awaitItem().getOrThrow())

            setPrivacy(noContacts)
            awaitItem()

            setPrivacy(everything)
            assertEquals(
                SubscriptionsSnapshot(setOf("alerts"), news, both, emptySet()),
                awaitItem().getOrThrow()
            )
        }
    }

    @Test
    public fun testAFailedContactReadIsNotFollowedAnyMore(): Unit = runTest {
        channelLists.tryEmit(Result.success(setOf("alerts")))
        contactLists.tryEmit(Result.failure(IllegalStateException("offline")))

        provider.updates().test {
            awaitItem()

            // Core retries a failed read in the background. The snapshot stays read-only.
            contactLists.emit(Result.success(news))
            expectNoEvents()
            assertEquals(0, contactLists.subscriptionCount.value)
        }
    }

    // The refresh token

    private fun flowsPerRead(count: Int): List<MutableSharedFlow<Result<Set<String>>>> =
        List(count) { MutableSharedFlow(replay = 1) }

    @Test
    public fun testANewTokenReadsEverythingAgainAndReplacesTheSnapshot(): Unit = runTest {
        var lists = setOf("alerts")
        contactLists.tryEmit(Result.success(news))
        val provider = newProvider(channel = { flowOf(Result.success(lists)) })

        provider.updates().test {
            assertEquals(setOf("alerts"), awaitItem().getOrThrow().channelSubscriptions)
            assertEquals(1, channelReads)

            lists = setOf("promos")
            token.value = "bob"
            assertEquals(setOf("promos"), awaitItem().getOrThrow().channelSubscriptions)
            assertEquals(2, channelReads)
        }
    }

    @Test
    public fun testTheSameTokenDoesNotReadAgain(): Unit = runTest {
        loadBoth()

        provider.updates().test {
            awaitItem()
            assertEquals(1, channelReads)

            token.value = "alice"
            expectNoEvents()
            assertEquals(1, channelReads)
        }
    }

    @Test
    public fun testAReplacedSnapshotThatEqualsTheLastOneEmitsNothing(): Unit = runTest {
        loadBoth()

        provider.updates().test {
            awaitItem()

            token.value = "bob"
            expectNoEvents()
            assertEquals(2, channelReads)
        }
    }

    @Test
    public fun testANullTokenCountsAsAToken(): Unit = runTest {
        var lists = setOf("alerts")
        contactLists.tryEmit(Result.success(news))
        val provider = newProvider(channel = { flowOf(Result.success(lists)) })

        provider.updates().test {
            awaitItem()

            lists = setOf("promos")
            token.value = null
            assertEquals(setOf("promos"), awaitItem().getOrThrow().channelSubscriptions)
        }
    }

    @Test
    public fun testTheTokenSeenAtStartIsTheBaselineSoNothingReadsAgain(): Unit = runTest {
        token.value = null
        loadBoth()

        provider.updates().test {
            awaitItem()
            expectNoEvents()
            assertEquals(1, channelReads)
        }
    }

    @Test
    public fun testATokenDuringTheFirstLoadReadsAgainAndOnlyTheLastReadIsShown(): Unit = runTest {
        val flows = flowsPerRead(2)
        contactLists.tryEmit(Result.success(news))
        val provider = newProvider(channel = { flows[channelReads - 1] })

        provider.updates().test {
            expectNoEvents()

            token.value = "bob"
            assertEquals(2, channelReads)

            // The first read is dropped.
            flows[0].emit(Result.success(setOf("stale")))
            expectNoEvents()

            flows[1].emit(Result.success(setOf("fresh")))
            assertEquals(setOf("fresh"), awaitItem().getOrThrow().channelSubscriptions)
            expectNoEvents()
        }
    }

    @Test
    public fun testANewerTokenSupersedesAReloadInFlight(): Unit = runTest {
        val flows = flowsPerRead(3)
        contactLists.tryEmit(Result.success(news))
        val provider = newProvider(channel = { flows[channelReads - 1] })

        provider.updates().test {
            flows[0].emit(Result.success(setOf("a")))
            awaitItem()

            token.value = "bob"
            token.value = "carol"
            assertEquals(3, channelReads)
            assertEquals(0, flows[1].subscriptionCount.value)

            flows[1].emit(Result.success(setOf("bob's")))
            expectNoEvents()

            flows[2].emit(Result.success(setOf("carol's")))
            assertEquals(setOf("carol's"), awaitItem().getOrThrow().channelSubscriptions)
        }
    }

    @Test
    public fun testAFailedReloadEndsInAFailure(): Unit = runTest {
        val flows = flowsPerRead(2)
        contactLists.tryEmit(Result.success(news))
        val provider = newProvider(channel = { flows[channelReads - 1] })

        provider.updates().test {
            flows[0].emit(Result.success(setOf("a")))
            awaitItem()

            token.value = "bob"
            flows[1].emit(Result.failure(IllegalStateException("offline")))

            val error = awaitItem().exceptionOrNull() as SubscriptionsException
            assertEquals(SubscriptionsError.FAILED, error.error)
        }
    }

    @Test
    public fun testAPrivacyChangeDuringAReloadIsReflectedInTheNewSnapshot(): Unit = runTest {
        val flows = flowsPerRead(2)
        contactLists.tryEmit(Result.success(news))
        val provider = newProvider(channel = { flows[channelReads - 1] })

        provider.updates().test {
            flows[0].emit(Result.success(setOf("a")))
            awaitItem()

            token.value = "bob"
            setPrivacy(noContacts)
            flows[1].emit(Result.success(setOf("b")))

            assertEquals(
                SubscriptionsSnapshot(setOf("b"), emptyMap(), channelOnly, emptySet()),
                awaitItem().getOrThrow()
            )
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
