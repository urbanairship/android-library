/* Copyright Airship and Contributors */

package com.urbanairship.android.layout.environment

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.urbanairship.contacts.Scope
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
public class DefaultSubscriptionsProviderTest {

    /** One kind of list: what a read returns, when it ends, and what following it emits. */
    private class Source<T> {
        var reads = 0
        var ignoreCancellation = false

        private val pending = mutableListOf<CompletableDeferred<Result<T>>>()

        /** The core flow replays its latest value to whoever starts following it. */
        val updates = MutableSharedFlow<Result<T>>(replay = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

        suspend fun fetch(): Result<T> {
            reads++
            val read = CompletableDeferred<Result<T>>()
            pending += read
            return if (ignoreCancellation) withContext(NonCancellable) { read.await() } else read.await()
        }

        /** Ends read number [index], the latest by default. [emit] also tells the core flow. */
        fun finish(result: Result<T>, index: Int = pending.lastIndex, emit: Boolean = index == pending.lastIndex) {
            pending[index].complete(result)
            if (emit) result.onSuccess { updates.tryEmit(result) }
        }

        /** What the core emits when what it follows can no longer be read, such as a new contact. */
        fun fail(error: Throwable = IllegalStateException("boom")) {
            updates.tryEmit(Result.failure(error))
        }

        /** The lists change, as an edit does. */
        fun change(value: T) {
            updates.tryEmit(Result.success(value))
        }
    }

    /** What one collector of a session saw. */
    private class Seen {
        lateinit var job: Job
        val results = mutableListOf<Result<SubscriptionsSnapshot>>()
        val snapshots get() = results.map { it.getOrThrow() }
        val last get() = results.last().getOrThrow()
        val count get() = results.size
    }

    private val everything = SubscriptionsPrivacy(tagsAndAttributes = true, contacts = true)
    private val noContacts = SubscriptionsPrivacy(tagsAndAttributes = true, contacts = false)
    private val nothing = SubscriptionsPrivacy(tagsAndAttributes = false, contacts = false)

    private val privacy = MutableSharedFlow<SubscriptionsPrivacy>(replay = 1)
    private val token = MutableStateFlow<String?>("alice")
    private val channel = Source<Set<String>>()
    private val contact = Source<Map<String, Set<Scope>>>()

    private var flying = true
    private var privacyReads = 0
    private val channelEdits = mutableListOf<SubscriptionsEdit.Channel>()
    private val contactEdits = mutableListOf<SubscriptionsEdit.Contact>()

    private val alerts = setOf("alerts")
    private val news = mapOf("news" to setOf(Scope.APP, Scope.SMS))
    private val both = SubscriptionsListType.entries.toSet()
    private val contactOnly = setOf(SubscriptionsListType.CONTACT)
    private val channelOnly = setOf(SubscriptionsListType.CHANNEL)

    private val failure = Result.failure<Nothing>(IllegalStateException("boom"))

    private fun TestScope.newProvider(): DefaultSubscriptionsProvider = DefaultSubscriptionsProvider(
        isFlying = { flying },
        privacy = { privacyReads++; privacy },
        channelLists = { channel.updates },
        contactLists = { contact.updates },
        fetchChannel = { channel.fetch() },
        fetchContact = { contact.fetch() },
        refreshToken = { token },
        loadTimeout = 30.seconds,
        readScope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)),
        editChannel = { channelEdits += it },
        editContact = { contactEdits += it }
    )

    private fun TestScope.collect(updates: SubscriptionsUpdates): Seen {
        val seen = Seen()
        seen.job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            updates.snapshots.collect { seen.results += it }
        }
        runCurrent()
        return seen
    }

    /** Starts a session with the privacy settings [initial], or unknown when `null`. */
    private fun TestScope.begin(initial: SubscriptionsPrivacy? = everything): Pair<SubscriptionsUpdates, Seen> {
        initial?.let { privacy.tryEmit(it) }
        val session = newProvider().updates()
        return session to collect(session)
    }

    private fun TestScope.loadBoth(): Pair<SubscriptionsUpdates, Seen> {
        val started = begin()
        channel.finish(Result.success(alerts))
        contact.finish(Result.success(news))
        runCurrent()
        return started
    }

    private fun snapshot(
        channel: ListState<Set<String>>,
        contact: ListState<Map<String, Set<Scope>>>
    ) = SubscriptionsSnapshot(channel, contact)

    private val loading = SubscriptionsSnapshot()
    private val loadedBoth = snapshot(ListState.Loaded(alerts), ListState.Loaded(news))
    private val failed = ListState.Error(SubscriptionsListError.FAILED)
    private val disabled = ListState.Error(SubscriptionsListError.PRIVACY_DISABLED)

    // First snapshot and loading

    @Test
    public fun testTheFirstSnapshotHasBothKindsLoadingAndEachKindLoadsOnItsOwn(): Unit = runTest {
        val (_, seen) = begin()

        assertEquals(listOf(loading), seen.snapshots)

        channel.finish(Result.success(alerts))
        runCurrent()
        assertEquals(snapshot(ListState.Loaded(alerts), ListState.Loading), seen.last)

        contact.finish(Result.success(news))
        runCurrent()
        assertEquals(loadedBoth, seen.last)
        assertEquals(3, seen.count)
    }

    @Test
    public fun testTheContactLoadsFirstWithoutWaitingForTheChannel(): Unit = runTest {
        val (_, seen) = begin()

        contact.finish(Result.success(news))
        runCurrent()

        assertEquals(snapshot(ListState.Loading, ListState.Loaded(news)), seen.last)
    }

    @Test
    public fun testNotFlyingIsUnavailableAndReadsNothing(): Unit = runTest {
        flying = false
        val (session, seen) = begin(nothing)

        val error = seen.results.single().exceptionOrNull() as SubscriptionsException
        assertEquals(SubscriptionsError.UNAVAILABLE, error.error)
        assertTrue(seen.job.isCompleted)
        assertEquals(0, privacyReads)
        assertEquals(0, channel.reads)
        assertEquals(0, contact.reads)

        // A refresh on that session does nothing.
        session.refresh(both)
        runCurrent()
        assertEquals(1, seen.count)
        assertEquals(0, channel.reads)
    }

    // One session, one collector

    @Test
    public fun testASessionCanBeCollectedOnlyOnce(): Unit = runTest {
        privacy.tryEmit(everything)
        val session = newProvider().updates()
        val first = collect(session)

        var thrown: Throwable? = null
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            try {
                session.snapshots.collect { }
            } catch (e: IllegalStateException) {
                thrown = e
            }
        }
        runCurrent()

        assertTrue(thrown is IllegalStateException)
        // The first collector is not disturbed.
        assertTrue(first.job.isActive)
        assertEquals(1, channel.reads)
        channel.finish(Result.success(alerts))
        runCurrent()
        assertEquals(ListState.Loaded(alerts), first.last.channel)

        // A finished session cannot be collected again either.
        first.job.cancel()
        runCurrent()
        var again: Throwable? = null
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            try {
                session.snapshots.collect { }
            } catch (e: IllegalStateException) {
                again = e
            }
        }
        runCurrent()
        assertTrue(again is IllegalStateException)
    }

    @Test
    public fun testRefreshBeforeAnythingCollectsDoesNothing(): Unit = runTest {
        privacy.tryEmit(everything)
        val session = newProvider().updates()

        session.refresh(both)
        runCurrent()

        assertEquals(0, channel.reads)
        assertEquals(0, contact.reads)

        // It is not remembered for when the collection starts.
        val seen = collect(session)
        assertEquals(1, channel.reads)
        assertEquals(1, contact.reads)
        assertEquals(listOf(loading), seen.snapshots)
    }

    @Test
    public fun testASlowCollectorGetsTheLatestSnapshotAndNotTheOnesBetween(): Unit = runTest {
        privacy.tryEmit(everything)
        val session = newProvider().updates()
        val slow = ArrayList<SubscriptionsSnapshot>()
        backgroundScope.launch(StandardTestDispatcher(testScheduler)) {
            session.snapshots.collect { slow += it.getOrThrow() }
        }
        runCurrent()
        assertEquals(listOf(loading), slow)

        // The reads end and the lists change again before the collector runs.
        channel.finish(Result.success(alerts))
        contact.finish(Result.success(news))
        channel.change(setOf("promos"))
        runCurrent()

        val latest = snapshot(ListState.Loaded(setOf("promos")), ListState.Loaded(news))
        assertEquals(latest, slow.last())
        // Both kinds loaded with the lists they were read with was a snapshot, but not one it took.
        assertFalse(loadedBoth in slow)
    }

    // Failures

    @Test
    public fun testAFailedChannelReadIsAnErrorOfTheChannelOnly(): Unit = runTest {
        val (_, seen) = begin()

        channel.finish(failure)
        contact.finish(Result.success(news))
        runCurrent()

        assertEquals(snapshot(failed, ListState.Loaded(news)), seen.last)
        assertTrue(seen.job.isActive)
    }

    @Test
    public fun testAFailedContactReadIsAnErrorOfTheContactOnly(): Unit = runTest {
        val (_, seen) = begin()

        channel.finish(Result.success(alerts))
        contact.finish(failure)
        runCurrent()

        assertEquals(snapshot(ListState.Loaded(alerts), failed), seen.last)
        assertTrue(seen.job.isActive)
    }

    @Test
    public fun testBothKindsFailingKeepsTheStreamUp(): Unit = runTest {
        val (_, seen) = begin()

        channel.finish(failure)
        contact.finish(failure)
        runCurrent()

        assertEquals(snapshot(failed, failed), seen.last)
        assertTrue(seen.results.all { it.isSuccess })
        assertTrue(seen.job.isActive)
    }

    @Test
    public fun testAReadThatThrowsIsAFailure(): Unit = runTest {
        val provider = DefaultSubscriptionsProvider(
            isFlying = { true },
            privacy = { privacy },
            channelLists = { channel.updates },
            contactLists = { contact.updates },
            fetchChannel = { throw IllegalStateException("boom") },
            fetchContact = { contact.fetch() },
            refreshToken = { token },
            readScope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        )
        privacy.tryEmit(everything)

        val seen = collect(provider.updates())

        assertEquals(failed, seen.last.channel)
        assertTrue(seen.job.isActive)
    }

    @Test
    public fun testAChannelReadThatTakesTooLongIsFailed(): Unit = runTest {
        val (_, seen) = begin()
        contact.finish(Result.success(news))
        runCurrent()

        advanceTimeBy(29.seconds)
        runCurrent()
        assertEquals(snapshot(ListState.Loading, ListState.Loaded(news)), seen.last)

        advanceTimeBy(2.seconds)
        runCurrent()
        assertEquals(snapshot(failed, ListState.Loaded(news)), seen.last)
        assertTrue(seen.job.isActive)
    }

    @Test
    public fun testAContactReadThatTakesTooLongIsFailed(): Unit = runTest {
        val (_, seen) = begin()
        channel.finish(Result.success(alerts))
        runCurrent()

        advanceTimeBy(31.seconds)
        runCurrent()

        assertEquals(snapshot(ListState.Loaded(alerts), failed), seen.last)
        assertTrue(seen.job.isActive)
    }

    @Test
    public fun testTheLimitDoesNotDependOnTheReadHonouringCancellation(): Unit = runTest {
        contact.ignoreCancellation = true
        val (_, seen) = begin()
        channel.finish(Result.success(alerts))
        runCurrent()

        advanceTimeBy(31.seconds)
        runCurrent()
        assertEquals(snapshot(ListState.Loaded(alerts), failed), seen.last)

        // It ends later, and nothing shows it.
        val count = seen.count
        contact.finish(Result.success(news), index = 0, emit = false)
        runCurrent()
        assertEquals(count, seen.count)
    }

    @Test
    public fun testCancellingTheConsumerDuringAHungReadEndsTheLoadWithNothingMore(): Unit = runTest {
        contact.ignoreCancellation = true
        val (_, seen) = begin()
        channel.finish(Result.success(alerts))
        runCurrent()
        val count = seen.count

        seen.job.cancel()
        runCurrent()
        assertTrue(seen.job.isCancelled)

        advanceTimeBy(31.seconds)
        runCurrent()
        contact.finish(Result.success(news), index = 0, emit = false)
        runCurrent()

        assertEquals(count, seen.count)
        assertTrue(seen.results.all { it.isSuccess })
    }

    // Privacy

    @Test
    public fun testPrivacyRules() {
        assertEquals(emptySet<SubscriptionsListType>(), SubscriptionsPrivacy(false, false).allowedTypes)
        assertEquals(emptySet<SubscriptionsListType>(), SubscriptionsPrivacy(tagsAndAttributes = false, contacts = true).allowedTypes)
        assertEquals(channelOnly, SubscriptionsPrivacy(tagsAndAttributes = true, contacts = false).allowedTypes)
        assertEquals(both, SubscriptionsPrivacy(tagsAndAttributes = true, contacts = true).allowedTypes)
    }

    @Test
    public fun testFeaturesOffBlockBothKindsAndNothingIsRead(): Unit = runTest {
        val (_, seen) = begin(nothing)

        assertEquals(snapshot(disabled, disabled), seen.last)
        assertEquals(0, channel.reads)
        assertEquals(0, contact.reads)
    }

    @Test
    public fun testContactsOffBlocksOnlyTheContactAndItIsNeverRead(): Unit = runTest {
        val (_, seen) = begin(noContacts)

        channel.finish(Result.success(alerts))
        runCurrent()

        assertEquals(snapshot(ListState.Loaded(alerts), disabled), seen.last)
        assertEquals(0, contact.reads)
    }

    @Test
    public fun testContactsTurnedOffWhileLoadedChangesOnlyTheContact(): Unit = runTest {
        val (_, seen) = loadBoth()

        privacy.tryEmit(noContacts)
        runCurrent()

        assertEquals(snapshot(ListState.Loaded(alerts), disabled), seen.last)
        assertEquals(1, channel.reads)
    }

    @Test
    public fun testContactsTurnedOnAgainAreReadAgainAndTheChannelIsNot(): Unit = runTest {
        val (_, seen) = loadBoth()
        privacy.tryEmit(noContacts)
        runCurrent()

        privacy.tryEmit(everything)
        runCurrent()
        assertEquals(snapshot(ListState.Loaded(alerts), ListState.Loading), seen.last)

        contact.finish(Result.success(mapOf("news" to setOf(Scope.WEB))))
        runCurrent()

        assertEquals(snapshot(ListState.Loaded(alerts), ListState.Loaded(mapOf("news" to setOf(Scope.WEB)))), seen.last)
        assertEquals(1, channel.reads)
        assertEquals(2, contact.reads)
    }

    @Test
    public fun testContactsTurnedOnAndTheReadFailingIsAFailedKindNotAStreamError(): Unit = runTest {
        val (_, seen) = begin(noContacts)
        channel.finish(Result.success(alerts))
        runCurrent()

        privacy.tryEmit(everything)
        runCurrent()
        contact.finish(failure)
        runCurrent()

        assertEquals(snapshot(ListState.Loaded(alerts), failed), seen.last)
        assertTrue(seen.results.all { it.isSuccess })
        assertTrue(seen.job.isActive)
    }

    @Test
    public fun testTurningTagsAndAttributesOnReadsEveryKindItAllows(): Unit = runTest {
        val (_, seen) = begin(nothing)
        assertEquals(snapshot(disabled, disabled), seen.last)

        privacy.tryEmit(everything)
        runCurrent()
        assertEquals(loading, seen.last)
        assertEquals(1, channel.reads)
        assertEquals(1, contact.reads)

        channel.finish(Result.success(alerts))
        contact.finish(Result.success(news))
        runCurrent()
        assertEquals(loadedBoth, seen.last)
    }

    @Test
    public fun testAPrivacyChangeThatChangesNothingEmitsNothingAndReadsNothing(): Unit = runTest {
        val (_, seen) = loadBoth()
        val count = seen.count

        privacy.tryEmit(everything)
        runCurrent()

        assertEquals(count, seen.count)
        assertEquals(1, channel.reads)
        assertEquals(1, contact.reads)
    }

    @Test
    public fun testAFailedKindStaysFailedOnAPrivacyChangeThatLeavesItAllowed(): Unit = runTest {
        val (_, seen) = begin()
        channel.finish(failure)
        contact.finish(Result.success(news))
        runCurrent()
        val count = seen.count

        privacy.tryEmit(everything)
        runCurrent()

        assertEquals(count, seen.count)
        assertEquals(snapshot(failed, ListState.Loaded(news)), seen.last)
        assertEquals(1, channel.reads)
    }

    @Test
    public fun testAKindTurnedOffWhileLoadingDropsWhatTheReadReturns(): Unit = runTest {
        val (_, seen) = begin()
        channel.finish(Result.success(alerts))
        runCurrent()

        privacy.tryEmit(noContacts)
        runCurrent()
        assertEquals(snapshot(ListState.Loaded(alerts), disabled), seen.last)

        val count = seen.count
        contact.finish(Result.success(news), index = 0, emit = false)
        runCurrent()

        assertEquals(count, seen.count)
    }

    // Refresh

    @Test
    public fun testRefreshReadsOnlyTheNamedKindAndTheOtherKeepsItsLists(): Unit = runTest {
        val (session, seen) = loadBoth()

        session.refresh(contactOnly)
        runCurrent()

        assertEquals(snapshot(ListState.Loaded(alerts), ListState.Loading), seen.last)
        assertEquals(1, channel.reads)
        assertEquals(2, contact.reads)

        val newNews = mapOf("news" to setOf(Scope.APP))
        contact.finish(Result.success(newNews))
        runCurrent()

        assertEquals(snapshot(ListState.Loaded(alerts), ListState.Loaded(newNews)), seen.last)
    }

    @Test
    public fun testRefreshReadsBothKindsWhenListedTogether(): Unit = runTest {
        val (session, seen) = loadBoth()

        session.refresh(both)
        runCurrent()

        assertEquals(loading, seen.last)
        assertEquals(2, channel.reads)
        assertEquals(2, contact.reads)
    }

    @Test
    public fun testRefreshOfAKindThatIsAlreadyBeingReadReadsOnce(): Unit = runTest {
        val (session, _) = loadBoth()

        session.refresh(contactOnly)
        session.refresh(contactOnly)
        runCurrent()

        assertEquals(2, contact.reads)
    }

    @Test
    public fun testRefreshOfAKindStillBeingReadForTheFirstTimeDoesNothing(): Unit = runTest {
        val (session, seen) = begin()

        session.refresh(both)
        runCurrent()

        assertEquals(1, channel.reads)
        assertEquals(1, contact.reads)
        assertEquals(1, seen.count)
    }

    @Test
    public fun testRefreshReadsAFailedKindAgainAndItRecovers(): Unit = runTest {
        val (session, seen) = begin()
        channel.finish(failure)
        contact.finish(Result.success(news))
        runCurrent()

        session.refresh(channelOnly)
        runCurrent()
        assertEquals(snapshot(ListState.Loading, ListState.Loaded(news)), seen.last)

        channel.finish(Result.success(alerts))
        runCurrent()
        assertEquals(loadedBoth, seen.last)
    }

    @Test
    public fun testAKindThatFailsAgainStaysInError(): Unit = runTest {
        val (session, seen) = begin()
        channel.finish(failure)
        contact.finish(Result.success(news))
        runCurrent()

        session.refresh(channelOnly)
        runCurrent()
        channel.finish(failure)
        runCurrent()

        assertEquals(snapshot(failed, ListState.Loaded(news)), seen.last)
        assertEquals(2, channel.reads)
    }

    @Test
    public fun testRefreshLeavesAPrivacyDisabledKindAloneAndReadsTheAllowedOne(): Unit = runTest {
        val (session, seen) = begin(noContacts)
        channel.finish(Result.success(alerts))
        runCurrent()

        session.refresh(both)
        runCurrent()

        assertEquals(snapshot(ListState.Loading, disabled), seen.last)
        assertEquals(2, channel.reads)
        assertEquals(0, contact.reads)
    }

    @Test
    public fun testRefreshBeforeThePrivacySettingsAreKnownDoesNothing(): Unit = runTest {
        val (session, seen) = begin(initial = null)

        session.refresh(both)
        runCurrent()

        assertEquals(0, channel.reads)
        assertEquals(0, contact.reads)
        assertEquals(listOf(loading), seen.snapshots)

        privacy.tryEmit(everything)
        runCurrent()
        assertEquals(1, channel.reads)
        assertEquals(1, contact.reads)
    }

    @Test
    public fun testRefreshReachesOnlyItsOwnSession(): Unit = runTest {
        privacy.tryEmit(everything)
        val provider = newProvider()
        val first = provider.updates()
        val second = provider.updates()
        val firstSeen = collect(first)
        val secondSeen = collect(second)

        // One read of each kind for each session.
        channel.finish(Result.success(alerts), index = 0)
        channel.finish(Result.success(alerts), index = 1)
        contact.finish(Result.success(news), index = 0)
        contact.finish(Result.success(news), index = 1)
        runCurrent()
        val secondCount = secondSeen.count
        assertEquals(loadedBoth, firstSeen.last)
        assertEquals(loadedBoth, secondSeen.last)

        first.refresh(contactOnly)
        runCurrent()

        assertEquals(snapshot(ListState.Loaded(alerts), ListState.Loading), firstSeen.last)
        assertEquals(secondCount, secondSeen.count)
        assertEquals(loadedBoth, secondSeen.last)
    }

    @Test
    public fun testRefreshAfterTheConsumerCancelledDoesNothing(): Unit = runTest {
        val (session, seen) = loadBoth()
        val count = seen.count

        seen.job.cancel()
        runCurrent()
        session.refresh(both)
        runCurrent()

        assertEquals(count, seen.count)
        assertEquals(1, channel.reads)
        assertEquals(1, contact.reads)
    }

    // Edits

    @Test
    public fun testAnEditToEachKindGivesANewSnapshotAndTheLastEditWins(): Unit = runTest {
        val (_, seen) = loadBoth()

        channel.change(setOf("alerts", "promos"))
        runCurrent()
        assertEquals(snapshot(ListState.Loaded(setOf("alerts", "promos")), ListState.Loaded(news)), seen.last)

        contact.change(emptyMap())
        runCurrent()
        assertEquals(snapshot(ListState.Loaded(setOf("alerts", "promos")), ListState.Loaded(emptyMap())), seen.last)

        channel.change(setOf("alerts"))
        channel.change(setOf("promos"))
        runCurrent()
        assertEquals(ListState.Loaded(setOf("promos")), seen.last.channel)
    }

    @Test
    public fun testAnEditThatChangesNothingEmitsNothing(): Unit = runTest {
        val (_, seen) = loadBoth()
        val count = seen.count

        channel.change(alerts)
        contact.change(news)
        runCurrent()

        assertEquals(count, seen.count)
    }

    @Test
    public fun testAnEditWhileAKindIsInErrorIsDroppedAndALaterRefreshReturnsWhatWasRead(): Unit = runTest {
        val (session, seen) = begin()
        channel.finish(failure)
        contact.finish(Result.success(news))
        runCurrent()
        val count = seen.count

        channel.change(setOf("promos"))
        runCurrent()
        assertEquals(count, seen.count)
        assertEquals(failed, seen.last.channel)

        session.refresh(channelOnly)
        runCurrent()
        channel.finish(Result.success(alerts))
        runCurrent()

        assertEquals(ListState.Loaded(alerts), seen.last.channel)
    }

    @Test
    public fun testAnEditWhileAKindIsLoadingIsDroppedAndTheReadWins(): Unit = runTest {
        val (session, seen) = loadBoth()

        session.refresh(channelOnly)
        runCurrent()
        assertEquals(ListState.Loading, seen.last.channel)

        channel.change(setOf("promos"))
        runCurrent()
        assertEquals(ListState.Loading, seen.last.channel)

        channel.finish(Result.success(alerts))
        runCurrent()
        assertEquals(ListState.Loaded(alerts), seen.last.channel)
    }

    @Test
    public fun testCancellingTheConsumerStopsFollowingEdits(): Unit = runTest {
        val (_, seen) = loadBoth()
        val count = seen.count

        seen.job.cancel()
        runCurrent()
        channel.change(setOf("promos"))
        contact.change(emptyMap())
        runCurrent()

        assertEquals(count, seen.count)
    }

    @Test
    public fun testAFailureWhileFollowingALoadedKindIsAnErrorOfThatKindOnly(): Unit = runTest {
        val (session, seen) = loadBoth()

        contact.fail()
        runCurrent()

        assertEquals(snapshot(ListState.Loaded(alerts), failed), seen.last)
        assertTrue(seen.results.all { it.isSuccess })
        assertTrue(seen.job.isActive)

        // It is no longer followed: an edit is dropped, and a refresh recovers it.
        val count = seen.count
        contact.change(emptyMap())
        runCurrent()
        assertEquals(count, seen.count)

        session.refresh(contactOnly)
        runCurrent()
        contact.finish(Result.success(news))
        runCurrent()
        assertEquals(loadedBoth, seen.last)
    }

    @Test
    public fun testAFollowedFlowThatThrowsIsAFailedKindNotACrash(): Unit = runTest {
        privacy.tryEmit(everything)
        val provider = DefaultSubscriptionsProvider(
            isFlying = { true },
            privacy = { privacy },
            channelLists = { flow { throw IllegalStateException("boom") } },
            contactLists = { contact.updates },
            fetchChannel = { Result.success(alerts) },
            fetchContact = { contact.fetch() },
            refreshToken = { token },
            readScope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        )

        val seen = collect(provider.updates())

        assertEquals(failed, seen.last.channel)
        assertTrue(seen.job.isActive)
    }

    // The contact changing

    @Test
    public fun testANewTokenReadsOnlyTheContactListsAndTheChannelIsReadOnce(): Unit = runTest {
        val (_, seen) = loadBoth()

        token.value = "bob"
        runCurrent()
        assertEquals(snapshot(ListState.Loaded(alerts), ListState.Loading), seen.last)

        val bobs = mapOf("bobs" to setOf(Scope.EMAIL))
        contact.finish(Result.success(bobs))
        runCurrent()

        assertEquals(snapshot(ListState.Loaded(alerts), ListState.Loaded(bobs)), seen.last)
        assertEquals(1, channel.reads)
        assertEquals(2, contact.reads)
    }

    @Test
    public fun testTheBaselineTokenAndTheSameTokenAgainDoNotReload(): Unit = runTest {
        val (_, seen) = loadBoth()
        val count = seen.count

        token.value = "alice"
        runCurrent()

        assertEquals(count, seen.count)
        assertEquals(1, contact.reads)
    }

    @Test
    public fun testANullTokenIsATokenAndTheSameNullAgainDoesNothing(): Unit = runTest {
        val (_, seen) = loadBoth()

        token.value = null
        runCurrent()
        assertEquals(ListState.Loading, seen.last.contact)
        assertEquals(2, contact.reads)

        contact.finish(Result.success(emptyMap()))
        runCurrent()
        val count = seen.count

        token.value = null
        runCurrent()
        assertEquals(count, seen.count)
        assertEquals(2, contact.reads)
    }

    @Test
    public fun testANewTokenWhileReadingRestartsTheReadAndTheOldResultIsNeverShown(): Unit = runTest {
        val (_, seen) = begin()
        channel.finish(Result.success(alerts))
        runCurrent()

        token.value = "bob"
        runCurrent()
        assertEquals(2, contact.reads)

        val old = mapOf("old" to setOf(Scope.APP))
        val bobs = mapOf("bobs" to setOf(Scope.APP))
        contact.finish(Result.success(old), index = 0, emit = false)
        runCurrent()
        assertEquals(ListState.Loading, seen.last.contact)

        contact.finish(Result.success(bobs), index = 1)
        runCurrent()

        assertEquals(ListState.Loaded(bobs), seen.last.contact)
        assertFalse(seen.snapshots.any { it.contact == ListState.Loaded(old) })
    }

    @Test
    public fun testANewTokenWhileContactsArePrivacyDisabledReadsNothing(): Unit = runTest {
        val (_, seen) = begin(noContacts)
        channel.finish(Result.success(alerts))
        runCurrent()
        val count = seen.count

        token.value = "bob"
        runCurrent()

        assertEquals(0, contact.reads)
        assertEquals(count, seen.count)
        assertEquals(disabled, seen.last.contact)
    }

    @Test
    public fun testANewTokenAfterAFailedContactReadClearsIt(): Unit = runTest {
        val (_, seen) = begin()
        channel.finish(Result.success(alerts))
        contact.finish(failure)
        runCurrent()
        assertEquals(failed, seen.last.contact)

        token.value = "bob"
        runCurrent()
        assertEquals(ListState.Loading, seen.last.contact)

        contact.finish(Result.success(news))
        runCurrent()
        assertEquals(ListState.Loaded(news), seen.last.contact)
    }

    @Test
    public fun testAFailedReadAfterANewTokenIsAnErrorOfTheContactNotOfTheStream(): Unit = runTest {
        val (_, seen) = loadBoth()

        token.value = "bob"
        runCurrent()
        contact.finish(failure)
        runCurrent()

        assertEquals(snapshot(ListState.Loaded(alerts), failed), seen.last)
        assertTrue(seen.results.all { it.isSuccess })
        assertTrue(seen.job.isActive)
    }

    // Edits go to the SDK

    @Test
    public fun testApplyEditsTheChannelOrTheContact(): Unit = runTest {
        val provider = newProvider()
        val channelEdit = SubscriptionsEdit.Channel("alerts", subscribe = true)
        val contactEdit = SubscriptionsEdit.Contact("news", setOf("app", "fax"), subscribe = false)

        provider.apply(channelEdit)
        provider.apply(contactEdit)

        assertEquals(listOf(channelEdit), channelEdits)
        assertEquals(listOf(contactEdit), contactEdits)
    }
}
