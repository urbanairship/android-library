/* Copyright Airship and Contributors */

package com.urbanairship.contacts

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.cash.turbine.test
import com.urbanairship.preferences.PreferenceStore
import com.urbanairship.preferences.SyncPrefKey
import com.urbanairship.TestClock
import com.urbanairship.audience.AudienceOverrides
import com.urbanairship.audience.AudienceOverridesProvider
import com.urbanairship.channel.AirshipChannel
import com.urbanairship.channel.AttributeMutation
import com.urbanairship.channel.TagGroupsMutation
import com.urbanairship.http.RequestResult
import com.urbanairship.job.JobDispatcher
import com.urbanairship.json.JsonValue
import com.urbanairship.locale.LocaleManager
import com.urbanairship.util.minus
import com.urbanairship.util.plus
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.runs
import io.mockk.slot
import io.mockk.verify
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
public class ContactManagerTest {

    private val testDispatcher = StandardTestDispatcher()

    private val channelIdFlow = MutableStateFlow<String?>(null)
    private val mockChannel = mockk<AirshipChannel>(relaxed = true) {
        every { this@mockk.id } returns "some channel id"
        every { this@mockk.channelIdFlow } returns this@ContactManagerTest.channelIdFlow
    }

    private val mockApiClient = mockk<ContactApiClient>()
    private val mockJobDispatcher = mockk<JobDispatcher>(relaxed = true)
    private val mockLocaleManager = mockk<LocaleManager>() {
        every { locale } returns Locale.ENGLISH
    }

    private val testClock = TestClock()

    private val audienceOverrideSlot = slot<(String) -> AudienceOverrides.Contact>()
    private val mockAudienceOverridesProvider = mockk<AudienceOverridesProvider>(relaxed = true) {
        every { this@mockk.pendingContactOverridesDelegate = capture(audienceOverrideSlot) } just runs
    }
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val preferenceStore = PreferenceStore.inMemoryStore(context)

    private val contactManager = ContactManager(
        preferenceStore,
        mockChannel,
        mockJobDispatcher,
        mockApiClient,
        mockLocaleManager,
        mockAudienceOverridesProvider,
        testClock,
        testDispatcher
    ).also {
        it.isEnabled = true
    }

    private val anonIdentityResult = ContactApiClient.IdentityResult(
        contactId = "anon contact",
        isAnonymous = true,
        channelAssociatedDate = testClock.currentTime,
        token = "some token",
        tokenExpiryDate = testClock.currentTime + 36000.milliseconds
    )

    private val nonAnonIdentifyResult = ContactApiClient.IdentityResult(
        contactId = "non anon contact",
        isAnonymous = false,
        channelAssociatedDate = testClock.currentTime,
        token = "some token",
        tokenExpiryDate = testClock.currentTime + 36000.milliseconds
    )

    @Before
    public fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    public fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    public fun testEnableEnqueuesJob(): TestResult = runTest {
        contactManager.isEnabled = false
        contactManager.addOperation(ContactOperation.Resolve)
        verify(exactly = 0) { mockJobDispatcher.dispatch(any()) }

        contactManager.isEnabled = true
        verify(exactly = 1) { mockJobDispatcher.dispatch(any()) }
    }

    @Test
    public fun testChannelIdUpdateEnqueuesJob(): TestResult = runTest {
        contactManager.addOperation(ContactOperation.Resolve)
        verify(exactly = 1) { mockJobDispatcher.dispatch(any()) }

        testDispatcher.scheduler.advanceUntilIdle()
        channelIdFlow.emit("some channel")
        testDispatcher.scheduler.advanceUntilIdle()
        verify(exactly = 2){ mockJobDispatcher.dispatch(any()) }
    }

    @Test
    public fun testAddOperationEnqueuesJob(): TestResult = runTest {
        verify(exactly = 0) { mockJobDispatcher.dispatch(any()) }
        contactManager.addOperation(ContactOperation.Resolve)
        verify(exactly = 1) { mockJobDispatcher.dispatch(any()) }
    }

    @Test
    public fun testGenerateDefaultIdEnqueuesJob(): TestResult = runTest {
        contactManager.generateDefaultContactIdIfNotSet()
        verify(exactly = 1) { mockJobDispatcher.dispatch(any()) }

        contactManager.generateDefaultContactIdIfNotSet()
        verify(exactly = 1) { mockJobDispatcher.dispatch(any()) }
    }

    @Test
    public fun testAddOperationEnqueuesJobIfSkippable(): TestResult = runTest {
        contactManager.generateDefaultContactIdIfNotSet()
        verify(exactly = 1) { mockJobDispatcher.dispatch(any()) }
        contactManager.addOperation(ContactOperation.Reset)
        verify(exactly = 2) { mockJobDispatcher.dispatch(any()) }
    }

    @Test
    public fun testJobRateLimits(): TestResult = runTest {
        verify {
            mockJobDispatcher.setRateLimit(
                ContactManager.IDENTITY_RATE_LIMIT, 1, 5.seconds
            )
        }
        verify {
            mockJobDispatcher.setRateLimit(
                ContactManager.UPDATE_RATE_LIMIT, 1, 500.milliseconds
            )
        }
    }

    @Test
    public fun testResolve(): TestResult = runTest {
        assertNull(contactManager.lastContactId)
        contactManager.addOperation(ContactOperation.Resolve)
        coEvery { mockApiClient.resolve("some channel id", null, null) } returns RequestResult(
            status = 200, value = anonIdentityResult, body = null, headers = emptyMap()
        )

        val result = contactManager.performNextOperation()
        assertEquals(true, result)
        assertEquals(anonIdentityResult.contactId, contactManager.lastContactId)

        contactManager.contactIdUpdates.test {
            assertEquals(anonIdentityResult.contactId, this.awaitItem()?.contactId)
        }
    }

    @Test
    public fun testResolveFailsClientError(): TestResult = runTest {
        assertNull(contactManager.lastContactId)
        contactManager.addOperation(ContactOperation.Resolve)
        coEvery { mockApiClient.resolve("some channel id", null, null) } returns RequestResult(
            status = 400, value = null, body = null, headers = emptyMap()
        )

        val result = contactManager.performNextOperation()
        assertEquals(true, result)
        assertNull(contactManager.lastContactId)
    }

    @Test
    public fun testResolveFailsServerError(): TestResult = runTest {
        assertNull(contactManager.lastContactId)
        contactManager.addOperation(ContactOperation.Resolve)
        coEvery { mockApiClient.resolve("some channel id", null, null) } returns RequestResult(
            status = 500, value = null, body = null, headers = emptyMap()
        )

        val result = contactManager.performNextOperation()
        assertEquals(false, result)
        assertNull(contactManager.lastContactId)
    }

    @Test
    public fun testResolveFailsException(): TestResult = runTest {
        assertNull(contactManager.lastContactId)
        contactManager.addOperation(ContactOperation.Resolve)
        coEvery { mockApiClient.resolve("some channel id", null, null) } returns RequestResult(
            IllegalArgumentException("neat")
        )

        val result = contactManager.performNextOperation()
        assertEquals(false, result)
        assertNull(contactManager.lastContactId)
    }

    @Test
    public fun testVerify(): TestResult = runTest {
        assertNull(contactManager.lastContactId)
        contactManager.addOperation(ContactOperation.Verify(testClock.currentTime, true))
        coEvery { mockApiClient.resolve("some channel id", null, null) } returns RequestResult(
            status = 200, value = anonIdentityResult, body = null, headers = emptyMap()
        )

        val result = contactManager.performNextOperation()
        assertEquals(true, result)
        assertEquals(anonIdentityResult.contactId, contactManager.lastContactId)

        contactManager.contactIdUpdates.test {
            assertEquals(anonIdentityResult.contactId, this.awaitItem()?.contactId)
        }
    }

    @Test
    public fun testVerifyFailsClientError(): TestResult = runTest {
        assertNull(contactManager.lastContactId)
        contactManager.addOperation(ContactOperation.Verify(testClock.currentTime, true))
        coEvery { mockApiClient.resolve("some channel id", null, null) } returns RequestResult(
            status = 400, value = null, body = null, headers = emptyMap()
        )

        val result = contactManager.performNextOperation()
        assertEquals(true, result)
        assertNull(contactManager.lastContactId)
    }

    @Test
    public fun testVerifyFailsServerError(): TestResult = runTest {
        assertNull(contactManager.lastContactId)
        contactManager.addOperation(ContactOperation.Verify(testClock.currentTime, true))
        coEvery { mockApiClient.resolve("some channel id", null, null) } returns RequestResult(
            status = 500, value = null, body = null, headers = emptyMap()
        )

        val result = contactManager.performNextOperation()
        assertEquals(false, result)
        assertNull(contactManager.lastContactId)
    }

    @Test
    public fun testVerifyFailsException(): TestResult = runTest {
        assertNull(contactManager.lastContactId)
        contactManager.addOperation(ContactOperation.Verify(testClock.currentTime, true))
        coEvery { mockApiClient.resolve("some channel id", null, null) } returns RequestResult(
            IllegalArgumentException("neat")
        )

        val result = contactManager.performNextOperation()
        assertEquals(false, result)
        assertNull(contactManager.lastContactId)
    }

    @Test
    public fun testIdentify(): TestResult = runTest {
        contactManager.addOperation(ContactOperation.Identify("some named user id"))

        // Resolve is called first
        coEvery { mockApiClient.resolve("some channel id", null, null) } returns RequestResult(
            status = 200, value = anonIdentityResult, body = null, headers = emptyMap()
        )

        coEvery {
            mockApiClient.identify(
                "some channel id", anonIdentityResult.contactId, "some named user id", "anon contact"
            )
        } returns RequestResult(
            status = 200, value = nonAnonIdentifyResult, body = null, headers = emptyMap()
        )

        val result = contactManager.performNextOperation()
        assertEquals(true, result)
        assertEquals(nonAnonIdentifyResult.contactId, contactManager.lastContactId)

        contactManager.contactIdUpdates.test {
            assertEquals(nonAnonIdentifyResult.contactId, this.awaitItem()?.contactId)
        }
    }

    @Test
    public fun testIdentifyAfterContactDeletedServerSide(): TestResult = runTest {
        coEvery { mockApiClient.resolve(any(), any(), any()) } returns RequestResult(
            status = 200, value = anonIdentityResult, body = null, headers = emptyMap()
        )
        coEvery { mockApiClient.identify(any(), any(), "user", any()) } returns RequestResult(
            status = 200,
            value = nonAnonIdentifyResult.copy(contactId = anonIdentityResult.contactId),
            body = null,
            headers = emptyMap()
        )
        contactManager.addOperation(ContactOperation.Identify("user"))
        assertTrue(contactManager.performNextOperation())
        coVerify(exactly = 1) { mockApiClient.identify(any(), any(), "user", any()) }

        // The named user is gone server side, so resolving the same contact ID now reports it as anonymous
        val relaunched = ContactManager(
            preferenceStore, mockChannel, mockJobDispatcher, mockApiClient, mockLocaleManager,
            mockAudienceOverridesProvider, testClock, testDispatcher
        ).also { it.isEnabled = true }

        relaunched.addOperation(ContactOperation.Identify("user"))
        assertTrue(relaunched.performNextOperation())
        coVerify(exactly = 2) { mockApiClient.identify(any(), any(), "user", any()) }
    }

    @Test
    public fun testIdentifyClientError(): TestResult = runTest {
        contactManager.addOperation(ContactOperation.Identify("some named user id"))

        // Resolve is called first
        coEvery { mockApiClient.resolve("some channel id", null, null) } returns RequestResult(
            status = 200, value = anonIdentityResult, body = null, headers = emptyMap()
        )

        coEvery {
            mockApiClient.identify(
                "some channel id", anonIdentityResult.contactId, "some named user id", "anon contact"
            )
        } returns RequestResult(
            status = 400, value = null, body = null, headers = emptyMap()
        )

        val result = contactManager.performNextOperation()
        assertEquals(true, result)
        assertEquals(anonIdentityResult.contactId, contactManager.lastContactId)
    }

    @Test
    public fun testIdentifyServerError(): TestResult = runTest {
        contactManager.addOperation(ContactOperation.Identify("some named user id"))

        // Resolve is called first
        coEvery { mockApiClient.resolve("some channel id", null, null) } returns RequestResult(
            status = 200, value = anonIdentityResult, body = null, headers = emptyMap()
        )

        coEvery {
            mockApiClient.identify(
                "some channel id", anonIdentityResult.contactId, "some named user id", "anon contact"
            )
        } returns RequestResult(
            status = 500, value = null, body = null, headers = emptyMap()
        )

        val result = contactManager.performNextOperation()
        assertEquals(false, result)
        assertEquals(anonIdentityResult.contactId, contactManager.lastContactId)
    }

    @Test
    public fun testReset(): TestResult = runTest {
        contactManager.addOperation(ContactOperation.Reset)

        // Resolve is called first
        coEvery { mockApiClient.resolve("some channel id", null, null) } returns RequestResult(
            status = 200, value = nonAnonIdentifyResult, body = null, headers = emptyMap()
        )

        coEvery {
            mockApiClient.reset(
                "some channel id", null
            )
        } returns RequestResult(
            status = 200, value = anonIdentityResult, body = null, headers = emptyMap()
        )

        val result = contactManager.performNextOperation()
        assertEquals(true, result)
        assertEquals(anonIdentityResult.contactId, contactManager.lastContactId)

        contactManager.contactIdUpdates.test {
            assertEquals(anonIdentityResult.contactId, this.awaitItem()?.contactId)
        }
    }

    @Test
    public fun testResetIfNeededNoContactId(): TestResult = runTest {
        assertNull(contactManager.contactIdUpdates.value)
        contactManager.resetIfNeeded()

        // Resolve is called first
        coEvery { mockApiClient.resolve("some channel id", null, null) } returns RequestResult(
            status = 200, value = nonAnonIdentifyResult, body = null, headers = emptyMap()
        )

        coEvery {
            mockApiClient.reset(
                "some channel id", null
            )
        } returns RequestResult(
            status = 200, value = anonIdentityResult, body = null, headers = emptyMap()
        )

        val result = contactManager.performNextOperation()
        assertEquals(true, result)
        assertEquals(anonIdentityResult.contactId, contactManager.lastContactId)

        contactManager.contactIdUpdates.test {
            assertEquals(anonIdentityResult.contactId, this.awaitItem()?.contactId)
        }
    }

    @Test
    public fun testResetServerError(): TestResult = runTest {
        contactManager.addOperation(ContactOperation.Reset)

        // Resolve is called first
        coEvery { mockApiClient.resolve("some channel id", null, null) } returns RequestResult(
            status = 200, value = nonAnonIdentifyResult, body = null, headers = emptyMap()
        )

        coEvery {
            mockApiClient.reset(
                "some channel id", null
            )
        } returns RequestResult(
            status = 500, value = anonIdentityResult, body = null, headers = emptyMap()
        )

        val result = contactManager.performNextOperation()
        assertEquals(false, result)
        assertEquals(nonAnonIdentifyResult.contactId, contactManager.lastContactId)
    }

    @Test
    public fun testResetClientError(): TestResult = runTest {
        contactManager.addOperation(ContactOperation.Reset)

        // Resolve is called first
        coEvery { mockApiClient.resolve("some channel id", null, null) } returns RequestResult(
            status = 200, value = nonAnonIdentifyResult, body = null, headers = emptyMap()
        )

        coEvery {
            mockApiClient.reset(
                "some channel id", null
            )
        } returns RequestResult(
            status = 400, value = anonIdentityResult, body = null, headers = emptyMap()
        )

        val result = contactManager.performNextOperation()
        assertEquals(true, result)
        assertEquals(nonAnonIdentifyResult.contactId, contactManager.lastContactId)
    }

    @Test
    public fun testAuthTokenNoContact(): TestResult = runTest {
        coEvery { mockApiClient.resolve("some channel id", null, null) } returns RequestResult(
            status = 200, value = anonIdentityResult, body = null, headers = emptyMap()
        )

        val result = contactManager.fetchToken(anonIdentityResult.contactId)
        assertEquals(Result.success(anonIdentityResult.token), result)
        assertEquals(anonIdentityResult.contactId, contactManager.lastContactId)

        contactManager.contactIdUpdates.test {
            assertEquals(anonIdentityResult.contactId, this.awaitItem()?.contactId)
        }
    }

    @Test
    public fun testAuthTokenMismatchContactId(): TestResult = runTest {
        coEvery { mockApiClient.resolve("some channel id", null, null) } returns RequestResult(
            status = 200, value = anonIdentityResult, body = null, headers = emptyMap()
        )

        val result = contactManager.fetchToken("some other contact id")
        assertTrue(result.isFailure)
        assertEquals(anonIdentityResult.contactId, contactManager.lastContactId)
    }

    @Test
    public fun testExpireAuthToken(): TestResult = runTest {
        coEvery { mockApiClient.resolve(any(), any(), any()) } returns RequestResult(
            status = 200, value = anonIdentityResult, body = null, headers = emptyMap()
        )

        assertEquals(
            Result.success(anonIdentityResult.token),
            contactManager.fetchToken(anonIdentityResult.contactId)
        )
        assertEquals(
            Result.success(anonIdentityResult.token),
            contactManager.fetchToken(anonIdentityResult.contactId)
        )

        coVerify(exactly = 1) { mockApiClient.resolve(any(), any(), any()) }

        contactManager.expireToken(anonIdentityResult.token)
        assertEquals(
            Result.success(anonIdentityResult.token),
            contactManager.fetchToken(anonIdentityResult.contactId)
        )
        coVerify(exactly = 2) { mockApiClient.resolve(any(), any(), any()) }
    }

    @Test
    public fun testAuthTokenFailed(): TestResult = runTest {
        coEvery { mockApiClient.resolve("some channel id", null, null) } returns RequestResult(
            status = 400, value = anonIdentityResult, body = null, headers = emptyMap()
        )

        val result = contactManager.fetchToken(anonIdentityResult.contactId)
        assertTrue(result.isFailure)
    }

    @Test
    public fun testGenerateDefaultContactId(): TestResult = runTest {
        assertNull(contactManager.lastContactId)
        contactManager.generateDefaultContactIdIfNotSet()
        assertNotNull(contactManager.lastContactId)

        contactManager.contactIdUpdates.test {
            assertNotNull(anonIdentityResult.contactId, this.awaitItem()?.contactId)
        }
    }

    @Test
    public fun testGenerateDefaultContactIdAlreadySet(): TestResult = runTest {
        contactManager.addOperation(ContactOperation.Resolve)
        coEvery { mockApiClient.resolve("some channel id", null, null) } returns RequestResult(
            status = 200, value = anonIdentityResult, body = null, headers = emptyMap()
        )
        assertEquals(true, contactManager.performNextOperation())
        assertEquals(anonIdentityResult.contactId, contactManager.lastContactId)

        contactManager.generateDefaultContactIdIfNotSet()
        assertEquals(anonIdentityResult.contactId, contactManager.lastContactId)
    }

    @Test
    public fun testContactUnstablePendingReset(): TestResult = runTest {
        contactManager.generateDefaultContactIdIfNotSet()
        contactManager.contactIdUpdates.test {
            assertEquals(true, awaitItem()?.isStable)
        }

        contactManager.addOperation(ContactOperation.Reset)
        contactManager.contactIdUpdates.test {
            assertEquals(false, awaitItem()?.isStable)
        }
    }

    @Test
    public fun testContactUnstablePendingIdentify(): TestResult = runTest {
        contactManager.generateDefaultContactIdIfNotSet()
        contactManager.contactIdUpdates.test {
            assertEquals(true, awaitItem()?.isStable)
        }

        contactManager.addOperation(ContactOperation.Identify("some named user"))
        contactManager.contactIdUpdates.test {
            assertEquals(false, awaitItem()?.isStable)
        }
    }

    @Test
    public fun testContactUnstablePendingRequiredVerify(): TestResult = runTest {
        contactManager.generateDefaultContactIdIfNotSet()
        contactManager.contactIdUpdates.test {
            assertEquals(true, awaitItem()?.isStable)
        }

        contactManager.addOperation(ContactOperation.Verify(testClock.currentTime, true))
        contactManager.contactIdUpdates.test {
            assertEquals(false, awaitItem()?.isStable)
        }
    }

    @Test
    public fun testContactStablePendingNonRequiredVerify(): TestResult = runTest {
        contactManager.generateDefaultContactIdIfNotSet()
        contactManager.contactIdUpdates.test {
            assertEquals(true, awaitItem()?.isStable)
        }

        contactManager.addOperation(ContactOperation.Verify(testClock.currentTime, false))
        contactManager.contactIdUpdates.test {
            assertEquals(true, awaitItem()?.isStable)
        }
    }

    @Test
    public fun testUpdate(): TestResult = runTest {
        val subscriptions = listOf(
            ScopedSubscriptionListMutation.newUnsubscribeMutation(
                "some list", Scope.APP, testClock.currentTime
            ), ScopedSubscriptionListMutation.newSubscribeMutation(
                "some list", Scope.APP, testClock.currentTime
            )
        )

        val tags = listOf(
            TagGroupsMutation.newAddTagsMutation("some group", setOf("some tag")),
            TagGroupsMutation.newRemoveTagsMutation("some group", setOf("some tag"))
        )

        val attributes = listOf(
            AttributeMutation.newRemoveAttributeMutation(
                "some attribute", testClock.currentTime
            ), AttributeMutation.newSetAttributeMutation(
                "some attribute", JsonValue.wrap("some value"), testClock.currentTime
            )
        )

        contactManager.addOperation(ContactOperation.Update(tags = tags))
        contactManager.addOperation(ContactOperation.Update(attributes = attributes))
        contactManager.addOperation(ContactOperation.Update(subscriptions = subscriptions))

        // Resolve is called first
        coEvery { mockApiClient.resolve("some channel id", null, null) } returns RequestResult(
            status = 200, value = anonIdentityResult, body = null, headers = emptyMap()

        )
        coEvery {
            mockApiClient.update(
                anonIdentityResult.contactId,
                TagGroupsMutation.collapseMutations(tags),
                AttributeMutation.collapseMutations(attributes),
                ScopedSubscriptionListMutation.collapseMutations(subscriptions)
            )
        } returns RequestResult(
            status = 200, value = null, body = null, headers = emptyMap()
        )

        val result = contactManager.performNextOperation()
        assertEquals(true, result)

        coVerify {
            mockApiClient.update(
                anonIdentityResult.contactId,
                TagGroupsMutation.collapseMutations(tags),
                AttributeMutation.collapseMutations(attributes),
                ScopedSubscriptionListMutation.collapseMutations(subscriptions)
            )
        }

        verify {
            mockAudienceOverridesProvider.recordContactUpdate(
                anonIdentityResult.contactId,
                TagGroupsMutation.collapseMutations(tags),
                AttributeMutation.collapseMutations(attributes),
                ScopedSubscriptionListMutation.collapseMutations(subscriptions)
            )
        }
    }

    @Test
    public fun testRegisterEmail(): TestResult = runTest {
        val address = "some address"
        val options = EmailRegistrationOptions.options(null, null, true)

        // Resolve
        coEvery { mockApiClient.resolve("some channel id", null, null) } returns RequestResult(
            status = 200, value = anonIdentityResult, body = null, headers = emptyMap()
        )

        // Register
        coEvery {
            mockApiClient.registerEmail(
                anonIdentityResult.contactId, address, options, Locale.ENGLISH
            )
        } returns RequestResult(
            status = 200,
            value = "some channel",
            body = null,
            headers = emptyMap()
        )

        contactManager.addOperation(ContactOperation.RegisterEmail(address, options))
        assertEquals(true, contactManager.performNextOperation())

        coVerify {
            mockApiClient.registerEmail(
                anonIdentityResult.contactId, address, options, Locale.ENGLISH
            )
        }

        verify {
            mockAudienceOverridesProvider.recordContactUpdate(
                anonIdentityResult.contactId,
                channel = ContactChannelMutation.Associate(
                    channel = ContactChannel.Email(
                        ContactChannel.Email.RegistrationInfo.Pending(
                            address = address,
                            options
                        )
                    ),
                    channelId = "some channel"
                )
            )
        }
    }

    @Test
    public fun testRegisterEmailClientError(): TestResult = runTest {
        val address = "some address"
        val options = EmailRegistrationOptions.options(null, null, true)

        // Resolve
        coEvery { mockApiClient.resolve("some channel id", null, null) } returns RequestResult(
            status = 200, value = anonIdentityResult, body = null, headers = emptyMap()
        )

        // Register
        coEvery {
            mockApiClient.registerEmail(
                anonIdentityResult.contactId, address, options, Locale.ENGLISH
            )
        } returns RequestResult(
            status = 400, value = null, body = null, headers = emptyMap()
        )

        contactManager.addOperation(ContactOperation.RegisterEmail(address, options))
        assertEquals(true, contactManager.performNextOperation())
    }

    @Test
    public fun testRegisterEmailServerError(): TestResult = runTest {
        val address = "some address"
        val options = EmailRegistrationOptions.options(null, null, true)

        // Resolve
        coEvery { mockApiClient.resolve("some channel id", null, null) } returns RequestResult(
            status = 200, value = anonIdentityResult, body = null, headers = emptyMap()
        )

        // Register
        coEvery {
            mockApiClient.registerEmail(
                anonIdentityResult.contactId, address, options, Locale.ENGLISH
            )
        } returns RequestResult(
            status = 500, value = null, body = null, headers = emptyMap()
        )

        contactManager.addOperation(ContactOperation.RegisterEmail(address, options))
        assertEquals(false, contactManager.performNextOperation())
    }

    @Test
    public fun testRegisterSms(): TestResult = runTest {
        val address = "some address"
        val options = SmsRegistrationOptions.options("some sender id")

        // Resolve
        coEvery { mockApiClient.resolve("some channel id", null, null) } returns RequestResult(
            status = 200, value = anonIdentityResult, body = null, headers = emptyMap()
        )

        // Register
        coEvery {
            mockApiClient.registerSms(
                anonIdentityResult.contactId, address, options, Locale.ENGLISH
            )
        } returns RequestResult(
            status = 200,
            value = "some channel",
            body = null,
            headers = emptyMap()
        )

        contactManager.addOperation(ContactOperation.RegisterSms(address, options))
        assertEquals(true, contactManager.performNextOperation())

        coVerify {
            mockApiClient.registerSms(
                anonIdentityResult.contactId, address, options, Locale.ENGLISH
            )
        }

        verify {
            mockAudienceOverridesProvider.recordContactUpdate(
                anonIdentityResult.contactId,
                channel = ContactChannelMutation.Associate(
                    channel = ContactChannel.Sms(
                        ContactChannel.Sms.RegistrationInfo.Pending(
                            address = address,
                            options
                        )
                    ),
                    channelId = "some channel"
                )
            )
        }
    }

    @Test
    public fun testRegisterSmsClientError(): TestResult = runTest {
        val address = "some address"
        val options = SmsRegistrationOptions.options("some sender id")

        // Resolve
        coEvery { mockApiClient.resolve("some channel id", null, null) } returns RequestResult(
            status = 200, value = anonIdentityResult, body = null, headers = emptyMap()
        )

        // Register
        coEvery {
            mockApiClient.registerSms(
                anonIdentityResult.contactId, address, options, Locale.ENGLISH
            )
        } returns RequestResult(
            status = 400, value = null, body = null, headers = emptyMap()
        )

        contactManager.addOperation(ContactOperation.RegisterSms(address, options))
        assertEquals(true, contactManager.performNextOperation())
    }

    @Test
    public fun testRegisterSmsServerError(): TestResult = runTest {
        val address = "some address"
        val options = SmsRegistrationOptions.options("some sender id")

        // Resolve
        coEvery { mockApiClient.resolve("some channel id", null, null) } returns RequestResult(
            status = 200, value = anonIdentityResult, body = null, headers = emptyMap()
        )

        // Register
        coEvery {
            mockApiClient.registerSms(
                anonIdentityResult.contactId, address, options, Locale.ENGLISH
            )
        } returns RequestResult(
            status = 500, value = null, body = null, headers = emptyMap()
        )

        contactManager.addOperation(ContactOperation.RegisterSms(address, options))
        assertEquals(false, contactManager.performNextOperation())
    }

    @Test
    public fun testRegisterOpen(): TestResult = runTest {
        val address = "some address"
        val options = OpenChannelRegistrationOptions.options("some platform")

        // Resolve
        coEvery { mockApiClient.resolve("some channel id", null, null) } returns RequestResult(
            status = 200, value = anonIdentityResult, body = null, headers = emptyMap()
        )

        // Register
        coEvery {
            mockApiClient.registerOpen(
                anonIdentityResult.contactId, address, options, Locale.ENGLISH
            )
        } returns RequestResult(
            status = 200,
            value = "some channel",
            body = null,
            headers = emptyMap()
        )

        contactManager.addOperation(ContactOperation.RegisterOpen(address, options))
        assertEquals(true, contactManager.performNextOperation())

        coVerify {
            mockApiClient.registerOpen(
                anonIdentityResult.contactId, address, options, Locale.ENGLISH
            )
        }

        verify {
            mockAudienceOverridesProvider.recordContactUpdate(
                anonIdentityResult.contactId,
                channel = ContactChannelMutation.AssociateAnon(
                    "some channel",
                    ChannelType.OPEN
                )
            )
        }
    }

    @Test
    public fun testRegisterOpenClientError(): TestResult = runTest {
        val address = "some address"
        val options = OpenChannelRegistrationOptions.options("some platform")

        // Resolve
        coEvery { mockApiClient.resolve("some channel id", null, null) } returns RequestResult(
            status = 200, value = anonIdentityResult, body = null, headers = emptyMap()
        )

        // Register
        coEvery {
            mockApiClient.registerOpen(
                anonIdentityResult.contactId, address, options, Locale.ENGLISH
            )
        } returns RequestResult(
            status = 400,
            value = "some channel",
            body = null,
            headers = emptyMap()
        )

        contactManager.addOperation(ContactOperation.RegisterOpen(address, options))
        assertEquals(true, contactManager.performNextOperation())
    }

    @Test
    public fun testRegisterOpenServerError(): TestResult = runTest {
        val address = "some address"
        val options = OpenChannelRegistrationOptions.options("some platform")

        // Resolve
        coEvery { mockApiClient.resolve("some channel id", null, null) } returns RequestResult(
            status = 200, value = anonIdentityResult, body = null, headers = emptyMap()
        )

        // Register
        coEvery {
            mockApiClient.registerOpen(
                anonIdentityResult.contactId, address, options, Locale.ENGLISH
            )
        } returns RequestResult(
            status = 500,
            value = "some channel",
            body = null,
            headers = emptyMap()
        )

        contactManager.addOperation(ContactOperation.RegisterOpen(address, options))
        assertEquals(false, contactManager.performNextOperation())
    }

    @Test
    public fun testAssociateChannel(): TestResult = runTest {
        val address = "some address"
        val type = ChannelType.SMS

        // Resolve
        coEvery { mockApiClient.resolve("some channel id", null, null) } returns RequestResult(
            status = 200, value = anonIdentityResult, body = null, headers = emptyMap()
        )

        // Register
        coEvery {
            mockApiClient.associatedChannel(
                anonIdentityResult.contactId, address, type
            )
        } returns RequestResult(
            status = 200,
            value = address,
            body = null,
            headers = emptyMap()
        )

        contactManager.addOperation(ContactOperation.AssociateChannel(address, type))
        assertEquals(true, contactManager.performNextOperation())

        coVerify { mockApiClient.associatedChannel(anonIdentityResult.contactId, address, type) }
    }

    @Test
    public fun testAssociateChannelClientError(): TestResult = runTest {
        val address = "some address"
        val type = ChannelType.SMS

        // Resolve
        coEvery { mockApiClient.resolve("some channel id", null, null) } returns RequestResult(
            status = 200, value = anonIdentityResult, body = null, headers = emptyMap()
        )

        // Register
        coEvery {
            mockApiClient.associatedChannel(
                anonIdentityResult.contactId, address, type
            )
        } returns RequestResult(
            status = 400,
            value = null,
            body = null,
            headers = emptyMap()
        )

        contactManager.addOperation(ContactOperation.AssociateChannel(address, type))
        assertEquals(true, contactManager.performNextOperation())
    }

    @Test
    public fun testAssociateChannelServerError(): TestResult = runTest {
        val address = "some address"
        val type = ChannelType.SMS

        // Resolve
        coEvery { mockApiClient.resolve("some channel id", null, null) } returns RequestResult(
            status = 200, value = anonIdentityResult, body = null, headers = emptyMap()
        )

        // Register
        coEvery {
            mockApiClient.associatedChannel(
                anonIdentityResult.contactId, address, type
            )
        } returns RequestResult(
            status = 500,
            value = null,
            body = null,
            headers = emptyMap()
        )

        contactManager.addOperation(ContactOperation.AssociateChannel(address, type))
        assertEquals(false, contactManager.performNextOperation())
    }

    @Test
    public fun testAudienceOverrides(): TestResult = runTest {
        // Resolve
        coEvery { mockApiClient.resolve("some channel id", null, null) } returns RequestResult(
            status = 200, value = anonIdentityResult, body = null, headers = emptyMap()
        )
        contactManager.addOperation(ContactOperation.Resolve)
        assertEquals(true, contactManager.performNextOperation())

        val subscriptions = listOf(
            ScopedSubscriptionListMutation.newUnsubscribeMutation(
                "some list", Scope.APP, testClock.currentTime
            ), ScopedSubscriptionListMutation.newSubscribeMutation(
                "some list", Scope.APP, testClock.currentTime
            )
        )
        val tags = listOf(
            TagGroupsMutation.newAddTagsMutation("some group", setOf("some tag")),
            TagGroupsMutation.newRemoveTagsMutation("some group", setOf("some tag"))
        )
        val attributes = listOf(
            AttributeMutation.newRemoveAttributeMutation(
                "some attribute", testClock.currentTime
            ), AttributeMutation.newSetAttributeMutation(
                "some attribute", JsonValue.wrap("some value"), testClock.currentTime
            )
        )

        contactManager.addOperation(ContactOperation.Update(tags = tags))
        contactManager.addOperation(ContactOperation.Update(attributes = attributes))
        contactManager.addOperation(ContactOperation.Update(subscriptions = subscriptions))
        contactManager.addOperation(
           ContactOperation.RegisterEmail(
               emailAddress = "otheremail@email.email",
               options = EmailRegistrationOptions.options(null, null, true)
           )
        )
        contactManager.addOperation(
            ContactOperation.DisassociateChannel(
                channel = ContactChannel.Email(
                    ContactChannel.Email.RegistrationInfo.Registered(
                        channelId = "some-channel",
                        maskedAddress = "some-masked-email",
                    )
                ),
                optOut = false
            )
        )
        contactManager.addOperation(
            ContactOperation.RegisterSms(
                msisdn = "some sms",
                options = SmsRegistrationOptions.options("some sender id")
            )
        )

        contactManager.addOperation(
            ContactOperation.AssociateChannel(
                channelId = "some email channel id",
                channelType = ChannelType.EMAIL
            )
        )

        val expectedChannels = listOf(
            ContactChannelMutation.Associate(
                ContactChannel.Email(
                    ContactChannel.Email.RegistrationInfo.Pending(
                        address = "otheremail@email.email",
                        registrationOptions = EmailRegistrationOptions.options(null, null, true)
                    )
                )
            ),
            ContactChannelMutation.Disassociated(
                ContactChannel.Email(
                    ContactChannel.Email.RegistrationInfo.Registered(
                        channelId = "some-channel",
                        maskedAddress = "some-masked-email"
                    )
                )
            ),
            ContactChannelMutation.Associate(
                ContactChannel.Sms(
                    ContactChannel.Sms.RegistrationInfo.Pending(
                        address = "some sms",
                        registrationOptions = SmsRegistrationOptions.options("some sender id")
                    )
                )
            ),
            ContactChannelMutation.AssociateAnon(
                channelId = "some email channel id",
                channelType = ChannelType.EMAIL
            )
        )

        assertEquals(
            AudienceOverrides.Contact(
                tags = tags,
                attributes = attributes,
                subscriptions = subscriptions,
                channels = expectedChannels
            ), audienceOverrideSlot.captured(anonIdentityResult.contactId)
        )
    }

    @Test
    public fun testConflict(): TestResult = runTest {
        val subscriptions = listOf(
            ScopedSubscriptionListMutation.newUnsubscribeMutation(
                "some list", Scope.APP, testClock.currentTime
            ), ScopedSubscriptionListMutation.newSubscribeMutation(
                "some list", Scope.APP, testClock.currentTime
            )
        )
        val tags = listOf(
            TagGroupsMutation.newAddTagsMutation("some group", setOf("some tag")),
            TagGroupsMutation.newRemoveTagsMutation("some group", setOf("some tag"))
        )
        val attributes = listOf(
            AttributeMutation.newRemoveAttributeMutation(
                "some attribute", testClock.currentTime
            ), AttributeMutation.newSetAttributeMutation(
                "some attribute", JsonValue.wrap("some value"), testClock.currentTime
            )
        )

        // Resolve
        coEvery { mockApiClient.resolve("some channel id", null, null) } returns RequestResult(
            status = 200, value = anonIdentityResult, body = null, headers = emptyMap()
        )

        // Identify
        coEvery {
            mockApiClient.identify(
                "some channel id", anonIdentityResult.contactId, "some named user id", null
            )
        } returns RequestResult(
            status = 200, value = nonAnonIdentifyResult, body = null, headers = emptyMap()
        )

        // Register
        coEvery {
            mockApiClient.associatedChannel(
                anonIdentityResult.contactId, "some address", ChannelType.SMS
            )
        } returns RequestResult(
            status = 200,
            value = "some address",
            body = null,
            headers = emptyMap()
        )

        // Update
        coEvery {
            mockApiClient.update(
                anonIdentityResult.contactId,
                TagGroupsMutation.collapseMutations(tags),
                AttributeMutation.collapseMutations(attributes),
                ScopedSubscriptionListMutation.collapseMutations(subscriptions)
            )
        } returns RequestResult(
            status = 200, value = null, body = null, headers = emptyMap()
        )

        contactManager.addOperation(ContactOperation.Update(tags = tags))
        contactManager.addOperation(ContactOperation.Update(attributes = attributes))
        contactManager.addOperation(ContactOperation.Update(subscriptions = subscriptions))
        contactManager.addOperation(ContactOperation.AssociateChannel("some address", ChannelType.SMS))

        contactManager.addOperation(ContactOperation.Identify("some named user id"))

        // Resolve & Update
        assertEquals(true, contactManager.performNextOperation())

        // Associate
        assertEquals(true, contactManager.performNextOperation())

        // Identify
        assertEquals(true, contactManager.performNextOperation())

        val expectedConflictEvent = ConflictEvent(
            attributes = mapOf(
                "some attribute" to JsonValue.wrapOpt("some value")
            ),
            subscriptionLists = mapOf(
                "some list" to setOf(Scope.APP)
            ),
            associatedChannels = listOf(ConflictEvent.ChannelInfo("some address", ChannelType.SMS)),
            conflictingNameUserId = "some named user id"
        )

        contactManager.conflictEvents.receiveAsFlow().test {
           assertEquals(expectedConflictEvent, this.awaitItem())
        }
    }

    @Test
    public fun testDisassociateRegisteredEmailChannel(): TestResult = runTest {
        // Resolve
        coEvery { mockApiClient.resolve("some channel id", null, null) } returns RequestResult(
            status = 200, value = anonIdentityResult, body = null, headers = emptyMap()
        )

        // Disassociate
        coEvery {
            mockApiClient.disassociateChannel(
                anonIdentityResult.contactId, "some-channel", ChannelType.EMAIL, false
            )
        } returns RequestResult(
            status = 200,
            value = "contact channel id",
            body = null,
            headers = emptyMap()
        )

        contactManager.addOperation(
            ContactOperation.DisassociateChannel(
                ContactChannel.Email(
                    ContactChannel.Email.RegistrationInfo.Registered(
                        channelId = "some-channel",
                        maskedAddress = "some-masked-email"
                    )
                ),
                false
            )
        )

        assertEquals(true, contactManager.performNextOperation())
        coVerify {
            mockApiClient.disassociateChannel(
                anonIdentityResult.contactId,
                "some-channel",
                ChannelType.EMAIL,
                false
            )
        }

        verify {
            mockAudienceOverridesProvider.recordContactUpdate(
                anonIdentityResult.contactId,
                channel = ContactChannelMutation.Disassociated(
                    ContactChannel.Email(
                        ContactChannel.Email.RegistrationInfo.Registered(
                            channelId = "some-channel",
                            maskedAddress = "some-masked-email"
                        )
                    ),
                    channelId = "contact channel id"
                )
            )
        }
    }

    @Test
    public fun testDisassociateRegisteredSmsChannel(): TestResult = runTest {
        // Resolve
        coEvery { mockApiClient.resolve("some channel id", null, null) } returns RequestResult(
            status = 200, value = anonIdentityResult, body = null, headers = emptyMap()
        )

        // Disassociate
        coEvery {
            mockApiClient.disassociateChannel(
                anonIdentityResult.contactId, "some-channel", ChannelType.SMS, true
            )
        } returns RequestResult(
            status = 200,
            value = "contact channel id",
            body = null,
            headers = emptyMap()
        )

        contactManager.addOperation(
            ContactOperation.DisassociateChannel(
                ContactChannel.Sms(
                    ContactChannel.Sms.RegistrationInfo.Registered(
                        channelId = "some-channel",
                        maskedAddress = "some-masked-sms",
                        isOptIn = true,
                        senderId = "some-sender"
                    )
                ),
                true
            )
        )

        assertEquals(true, contactManager.performNextOperation())
        coVerify {
            mockApiClient.disassociateChannel(
                anonIdentityResult.contactId,
                "some-channel",
                ChannelType.SMS,
                true
            )
        }

        verify {
            mockAudienceOverridesProvider.recordContactUpdate(
                anonIdentityResult.contactId,
                channel = ContactChannelMutation.Disassociated(
                    ContactChannel.Sms(
                        ContactChannel.Sms.RegistrationInfo.Registered(
                            channelId = "some-channel",
                            maskedAddress = "some-masked-sms",
                            isOptIn = true,
                            senderId = "some-sender"
                        )
                    ),
                    channelId = "contact channel id"
                )
            )
        }
    }

    @Test
    public fun testDisassociatePendingSmsChannel(): TestResult = runTest {
        // Resolve
        coEvery { mockApiClient.resolve("some channel id", null, null) } returns RequestResult(
            status = 200, value = anonIdentityResult, body = null, headers = emptyMap()
        )

        // Disassociate
        coEvery {
            mockApiClient.disassociateSms(
                anonIdentityResult.contactId, "some-msisdn", "some-sender", false
            )
        } returns RequestResult(
            status = 200,
            value = "contact channel id",
            body = null,
            headers = emptyMap()
        )

        contactManager.addOperation(
            ContactOperation.DisassociateChannel(
                ContactChannel.Sms(
                    ContactChannel.Sms.RegistrationInfo.Pending(
                        address = "some-msisdn",
                        registrationOptions = SmsRegistrationOptions.options("some-sender")
                    )
                ),
                false
            )
        )

        assertEquals(true, contactManager.performNextOperation())
        coVerify {
            mockApiClient.disassociateSms(
                anonIdentityResult.contactId,
                "some-msisdn",
                "some-sender",
                false
            )
        }

        verify {
            mockAudienceOverridesProvider.recordContactUpdate(
                anonIdentityResult.contactId,
                channel = ContactChannelMutation.Disassociated(
                    ContactChannel.Sms(
                        ContactChannel.Sms.RegistrationInfo.Pending(
                            address = "some-msisdn",
                            registrationOptions = SmsRegistrationOptions.options("some-sender")
                        )
                    ),
                    channelId = "contact channel id"
                )
            )
        }
    }

    @Test
    public fun testDisassociatePendingEmailChannel(): TestResult = runTest {
        // Resolve
        coEvery { mockApiClient.resolve("some channel id", null, null) } returns RequestResult(
            status = 200, value = anonIdentityResult, body = null, headers = emptyMap()
        )

        // Disassociate
        coEvery {
            mockApiClient.disassociateEmail(
                anonIdentityResult.contactId, "email@email.email", false
            )
        } returns RequestResult(
            status = 200,
            value = "contact channel id",
            body = null,
            headers = emptyMap()
        )

        contactManager.addOperation(
            ContactOperation.DisassociateChannel(
                ContactChannel.Email(
                    ContactChannel.Email.RegistrationInfo.Pending(
                        address = "email@email.email",
                        registrationOptions = EmailRegistrationOptions.options(null, null, true)
                    )
                ),
                false
            )
        )

        assertEquals(true, contactManager.performNextOperation())
        coVerify {
            mockApiClient.disassociateEmail(
                anonIdentityResult.contactId,
                "email@email.email",
                false
            )
        }

        verify {
            mockAudienceOverridesProvider.recordContactUpdate(
                anonIdentityResult.contactId,
                channel = ContactChannelMutation.Disassociated(
                    ContactChannel.Email(
                        ContactChannel.Email.RegistrationInfo.Pending(
                            address = "email@email.email",
                            registrationOptions = EmailRegistrationOptions.options(null, null, true)
                        )
                    ),
                    channelId = "contact channel id"
                )
            )
        }
    }

    @Test
    public fun testDisassociateClientError(): TestResult = runTest {
        // Resolve
        coEvery { mockApiClient.resolve("some channel id", null, null) } returns RequestResult(
            status = 200, value = anonIdentityResult, body = null, headers = emptyMap()
        )

        // Disassociate
        coEvery {
            mockApiClient.disassociateEmail(
                anonIdentityResult.contactId, "email@email.email", true
            )
        } returns RequestResult(
            status = 400,
            value = null,
            body = null,
            headers = emptyMap()
        )

        contactManager.addOperation(
            ContactOperation.DisassociateChannel(
                ContactChannel.Email(
                    ContactChannel.Email.RegistrationInfo.Pending(
                        address = "email@email.email",
                        registrationOptions = EmailRegistrationOptions.options(null, null, true)
                    )
                ),
                true
            )
        )

        assertEquals(true, contactManager.performNextOperation())
    }

    @Test
    public fun testDisassociateServerError(): TestResult = runTest {
        // Resolve
        coEvery { mockApiClient.resolve("some channel id", null, null) } returns RequestResult(
            status = 200, value = anonIdentityResult, body = null, headers = emptyMap()
        )

        // Disassociate
        coEvery {
            mockApiClient.disassociateEmail(
                anonIdentityResult.contactId, "email@email.email", false
            )
        } returns RequestResult(
            status = 500,
            value = null,
            body = null,
            headers = emptyMap()
        )

        contactManager.addOperation(
            ContactOperation.DisassociateChannel(
                ContactChannel.Email(
                    ContactChannel.Email.RegistrationInfo.Pending(
                        address = "email@email.email",
                        registrationOptions = EmailRegistrationOptions.options(null, null, true)
                    )
                ),
                false
            )
        )

        assertEquals(false, contactManager.performNextOperation())
    }

    @Test
    public fun testResendOptInRegisteredEmailChannel(): TestResult = runTest {
        // Resolve
        coEvery { mockApiClient.resolve("some channel id", null, null) } returns RequestResult(
            status = 200, value = anonIdentityResult, body = null, headers = emptyMap()
        )

        // Disassociate
        coEvery {
            mockApiClient.resendChannelOptIn(
                "some-channel", ChannelType.EMAIL
            )
        } returns RequestResult(
            status = 200,
            value = Unit,
            body = null,
            headers = emptyMap()
        )

        contactManager.addOperation(
            ContactOperation.Resend(
                ContactChannel.Email(
                    ContactChannel.Email.RegistrationInfo.Registered(
                        channelId = "some-channel",
                        maskedAddress = "some-masked-email"
                    )
                )
            )
        )

        assertEquals(true, contactManager.performNextOperation())
        coVerify {
            mockApiClient.resendChannelOptIn(
                "some-channel",
                ChannelType.EMAIL
            )
        }
    }

    @Test
    public fun testResendOptInRegisteredSmsChannel(): TestResult = runTest {
        // Resolve
        coEvery { mockApiClient.resolve("some channel id", null, null) } returns RequestResult(
            status = 200, value = anonIdentityResult, body = null, headers = emptyMap()
        )

        // Disassociate
        coEvery {
            mockApiClient.resendChannelOptIn(
                "some-channel", ChannelType.SMS
            )
        } returns RequestResult(
            status = 200,
            value = Unit,
            body = null,
            headers = emptyMap()
        )

        contactManager.addOperation(
            ContactOperation.Resend(
                ContactChannel.Sms(
                    ContactChannel.Sms.RegistrationInfo.Registered(
                        channelId = "some-channel",
                        maskedAddress = "some-masked-email",
                        senderId = "some-sender",
                        isOptIn = true
                    )
                )
            )
        )

        assertEquals(true, contactManager.performNextOperation())
        coVerify {
            mockApiClient.resendChannelOptIn(
                "some-channel",
                ChannelType.SMS
            )
        }
    }

    @Test
    public fun testResendOptInPendingSmsChannel(): TestResult = runTest {
        // Resolve
        coEvery { mockApiClient.resolve("some channel id", null, null) } returns RequestResult(
            status = 200, value = anonIdentityResult, body = null, headers = emptyMap()
        )

        // Disassociate
        coEvery {
            mockApiClient.resendSmsOptIn(
                "some-msisdn", "some-sender"
            )
        } returns RequestResult(
            status = 200,
            value = Unit,
            body = null,
            headers = emptyMap()
        )

        contactManager.addOperation(
            ContactOperation.Resend(
                ContactChannel.Sms(
                    ContactChannel.Sms.RegistrationInfo.Pending(
                        address = "some-msisdn",
                        registrationOptions = SmsRegistrationOptions.options("some-sender")
                    )
                )
            )
        )

        assertEquals(true, contactManager.performNextOperation())
        coVerify {
            mockApiClient.resendSmsOptIn(
                "some-msisdn",
                "some-sender"
            )
        }
    }

    @Test
    public fun testResendOptInPendingEmailChannel(): TestResult = runTest {
        // Resolve
        coEvery { mockApiClient.resolve("some channel id", null, null) } returns RequestResult(
            status = 200, value = anonIdentityResult, body = null, headers = emptyMap()
        )

        // Disassociate
        coEvery {
            mockApiClient.resendEmailOptIn(
                "email@email.email"
            )
        } returns RequestResult(
            status = 200,
            value = Unit,
            body = null,
            headers = emptyMap()
        )

        contactManager.addOperation(
            ContactOperation.Resend(
                ContactChannel.Email(
                    ContactChannel.Email.RegistrationInfo.Pending(
                        address = "email@email.email",
                        registrationOptions = EmailRegistrationOptions.options(null, null, true)
                    )
                )
            )
        )

        assertEquals(true, contactManager.performNextOperation())
        coVerify {
            mockApiClient.resendEmailOptIn(
                "email@email.email"
            )
        }
    }

    @Test
    public fun testResendOptInClientError(): TestResult = runTest {
        // Resolve
        coEvery { mockApiClient.resolve("some channel id", null, null) } returns RequestResult(
            status = 200, value = anonIdentityResult, body = null, headers = emptyMap()
        )

        // Disassociate
        coEvery {
            mockApiClient.resendEmailOptIn(
                "email@email.email"
            )
        } returns RequestResult(
            status = 400,
            value = Unit,
            body = null,
            headers = emptyMap()
        )

        contactManager.addOperation(
            ContactOperation.Resend(
                ContactChannel.Email(
                    ContactChannel.Email.RegistrationInfo.Pending(
                        address = "email@email.email",
                        registrationOptions = EmailRegistrationOptions.options(null, null, true)
                    )
                )
            )
        )

        assertEquals(true, contactManager.performNextOperation())
    }

    @Test
    public fun testResendOptInServerError(): TestResult = runTest {
        // Resolve
        coEvery { mockApiClient.resolve("some channel id", null, null) } returns RequestResult(
            status = 200, value = anonIdentityResult, body = null, headers = emptyMap()
        )

        // Disassociate
        coEvery {
            mockApiClient.resendEmailOptIn(
                "email@email.email"
            )
        } returns RequestResult(
            status = 500,
            value = Unit,
            body = null,
            headers = emptyMap()
        )

        contactManager.addOperation(
            ContactOperation.Resend(
                ContactChannel.Email(
                    ContactChannel.Email.RegistrationInfo.Pending(
                        address = "email@email.email",
                        registrationOptions = EmailRegistrationOptions.options(null, null, true)
                    )
                )
            )
        )

        assertEquals(false, contactManager.performNextOperation())
    }

    @Test
    public fun testOperationsSurviveRestart(): TestResult = runTest {
        val tags = listOf(TagGroupsMutation.newAddTagsMutation("some group", setOf("some tag")))
        val address = "some address"
        val options = OpenChannelRegistrationOptions.options("some platform")

        contactManager.addOperation(ContactOperation.Identify("some named user id"))
        contactManager.addOperation(ContactOperation.Update(tags = tags))
        contactManager.addOperation(ContactOperation.RegisterOpen(address, options))

        val restarted = newContactManager()
        assertEquals("some named user id", restarted.namedUserId)

        coEvery { mockApiClient.resolve("some channel id", null, null) } returns RequestResult(
            status = 200, value = anonIdentityResult, body = null, headers = emptyMap()
        )
        coEvery {
            mockApiClient.identify("some channel id", any(), "some named user id", any())
        } returns RequestResult(
            status = 200, value = nonAnonIdentifyResult, body = null, headers = emptyMap()
        )
        coEvery { mockApiClient.update(any(), any(), any(), any()) } returns RequestResult(
            status = 200, value = Unit, body = null, headers = emptyMap()
        )
        coEvery { mockApiClient.registerOpen(any(), any(), any(), any()) } returns RequestResult(
            status = 200, value = "some channel", body = null, headers = emptyMap()
        )

        repeat(3) { assertTrue(restarted.performNextOperation()) }

        coVerify(exactly = 1) {
            mockApiClient.identify("some channel id", any(), "some named user id", any())
        }
        coVerify(exactly = 1) {
            mockApiClient.update(
                nonAnonIdentifyResult.contactId, TagGroupsMutation.collapseMutations(tags), any(), any()
            )
        }
        coVerify(exactly = 1) {
            mockApiClient.registerOpen(nonAnonIdentifyResult.contactId, address, options, Locale.ENGLISH)
        }
    }

    @Test
    public fun testUnparseableStoredOperationIsSkipped(): TestResult = runTest {
        contactManager.addOperation(ContactOperation.Identify("first"))
        contactManager.addOperation(ContactOperation.Identify("second"))

        val stored = preferenceStore.get(operationsKey)!!.requireList().list
        preferenceStore.put(
            operationsKey,
            JsonValue.wrap(listOf(stored[0], JsonValue.wrap("not an operation"), stored[1]))
        )

        assertEquals("second", newContactManager().namedUserId)
    }

    @Test
    public fun testLegacyOperationListIsDropped(): TestResult = runTest {
        preferenceStore.put(
            operationsKey,
            JsonValue.wrap(listOf(ContactOperation.Identify("legacy").toJsonValue()))
        )

        assertNull(newContactManager().namedUserId)
    }

    private val operationsKey = SyncPrefKey.json("com.urbanairship.contacts.OPERATIONS")

    private fun newContactManager() = ContactManager(
        preferenceStore,
        mockChannel,
        mockJobDispatcher,
        mockApiClient,
        mockLocaleManager,
        mockAudienceOverridesProvider,
        testClock,
        testDispatcher
    ).also {
        it.isEnabled = true
    }
}
