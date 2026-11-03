/* Copyright Airship and Contributors */

package com.urbanairship.automation.engine

import android.database.SQLException
import android.database.sqlite.SQLiteDatabaseCorruptException
import android.database.sqlite.SQLiteDiskIOException
import android.database.sqlite.SQLiteException
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.urbanairship.TestClock
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
public class RecoveringAutomationStoreTest {

    private val stores = mutableListOf<AutomationStoreInterface>()
    private val firstStore: AutomationStoreInterface = mockk(relaxUnitFun = true)
    private val secondStore: AutomationStoreInterface = mockk(relaxUnitFun = true) {
        coEvery { getSchedules() } returns emptyList()
        coEvery { getSchedule("id") } returns null
    }

    private val clock = TestClock()

    private val store = RecoveringAutomationStore(clock) {
        (if (stores.isEmpty()) firstStore else secondStore).also { stores.add(it) }
    }

    /** Always hands back [firstStore], so every call in a test reaches the same failing mock. */
    private val failingStore = RecoveringAutomationStore(clock) { firstStore }

    @Test
    public fun testStorageFailureIsRethrownAfterRebuilding(): TestResult = runTest {
        // An empty result would read as "no schedules" and make callers delete valid data.
        coEvery { firstStore.getSchedules() } throws SQLiteDatabaseCorruptException("malformed")

        assertThrows<SQLiteDatabaseCorruptException> { store.getSchedules() }

        // The next call reaches the rebuilt instance.
        assertEquals(2, stores.size)
        assertTrue(store.getSchedules().isEmpty())
    }

    @Test
    public fun testEveryOperationRethrows(): TestResult = runTest {
        val error = SQLiteDiskIOException("disk I/O error")
        coEvery { firstStore.getSchedules(any<List<String>>()) } throws error
        coEvery { firstStore.getSchedules(any<String>()) } throws error
        coEvery { firstStore.getSchedule(any()) } throws error
        coEvery { firstStore.getTrigger(any(), any()) } throws error
        coEvery { firstStore.upsertSchedules(any(), any()) } throws error
        coEvery { firstStore.updateSchedule(any(), any()) } throws error
        coEvery { firstStore.deleteSchedules(any<List<String>>()) } throws error
        coEvery { firstStore.upsertTriggers(any()) } throws error
        coEvery { firstStore.insertMigratedSchedules(any(), any()) } throws error

        val calls = listOf<suspend () -> Unit>(
            { failingStore.getSchedules(listOf("id")) },
            { failingStore.getSchedules("group") },
            { failingStore.getSchedule("id") },
            { failingStore.getTrigger("id", "trigger") },
            { failingStore.upsertSchedules(listOf("id")) { _, _ -> error("unused") } },
            { failingStore.updateSchedule("id") { it } },
            { failingStore.deleteSchedules(listOf("id")) },
            { failingStore.upsertTriggers(emptyList()) },
            { failingStore.insertMigratedSchedules(emptyList(), emptyList()) }
        )
        calls.forEach { call ->
            assertThrows<SQLiteDiskIOException> { call() }
            // Past the fail-fast interval, so the next call reaches the failing store.
            clock.advanceBy(10.minutes)
        }
    }

    @Test
    public fun testRetryExhaustionIsTreatedAsStorageFailure(): TestResult = runTest {
        // RetryingSQLiteOpenHelper throws a plain RuntimeException carrying the SQLite error.
        coEvery { firstStore.getSchedule(any()) } throws RuntimeException(SQLiteDiskIOException("disk I/O error"))

        assertThrows<RuntimeException> { store.getSchedule("id") }
        assertEquals(2, stores.size)
    }

    @Test
    public fun testClosedDatabaseIsTreatedAsStorageFailure(): TestResult = runTest {
        // Thrown by every call once the framework's corruption handler has closed the connection.
        coEvery { firstStore.getSchedule(any()) } throws
            IllegalStateException("attempt to re-open an already-closed object: SQLiteDatabase: /data/store")

        assertThrows<IllegalStateException> { store.getSchedule("id") }
        assertEquals(2, stores.size)
        assertNull(store.getSchedule("id"))
    }

    @Test
    public fun testClosedConnectionIsTreatedAsStorageFailure(): TestResult = runTest {
        coEvery { firstStore.getSchedule(any()) } throws SQLException("connection is closed")

        assertThrows<SQLException> { store.getSchedule("id") }
        assertEquals(2, stores.size)
    }

    @Test
    public fun testOtherFailuresAreRethrownWithoutRebuilding(): TestResult = runTest {
        coEvery { firstStore.getSchedules() } throws IllegalStateException("not storage")

        assertThrows<IllegalStateException> { store.getSchedules() }
        assertEquals(1, stores.size)
    }

    @Test
    public fun testRepeatedFailuresFailFastWithGrowingBackoff(): TestResult = runTest {
        coEvery { firstStore.getSchedule(any()) } throws SQLiteDiskIOException("disk I/O error")

        // The first failure is retried straight away on the rebuilt store.
        assertThrows<SQLiteDiskIOException> { failingStore.getSchedule("id") }
        assertThrows<SQLiteDiskIOException> { failingStore.getSchedule("id") }
        coVerify(exactly = 2) { firstStore.getSchedule(any()) }

        // The second one starts a 1s interval that throws without touching the store.
        assertThrows<SQLiteException> { failingStore.getSchedule("id") }
        coVerify(exactly = 2) { firstStore.getSchedule(any()) }

        clock.advanceBy(1.seconds)
        assertThrows<SQLiteDiskIOException> { failingStore.getSchedule("id") }
        coVerify(exactly = 3) { firstStore.getSchedule(any()) }

        // The interval doubles after each further failure.
        clock.advanceBy(1.seconds)
        assertThrows<SQLiteException> { failingStore.getSchedule("id") }
        coVerify(exactly = 3) { firstStore.getSchedule(any()) }
        clock.advanceBy(1.seconds)
        assertThrows<SQLiteDiskIOException> { failingStore.getSchedule("id") }
        coVerify(exactly = 4) { firstStore.getSchedule(any()) }
    }

    @Test
    public fun testSuccessResetsBackoff(): TestResult = runTest {
        var calls = 0
        coEvery { firstStore.getSchedule(any()) } coAnswers {
            calls++
            if (calls == 3) null else throw SQLiteDiskIOException("disk I/O error")
        }

        assertThrows<SQLiteDiskIOException> { failingStore.getSchedule("id") }
        assertThrows<SQLiteDiskIOException> { failingStore.getSchedule("id") }
        clock.advanceBy(1.seconds)
        assertNull(failingStore.getSchedule("id"))

        // After a success, a single failure is retried straight away again.
        assertThrows<SQLiteDiskIOException> { failingStore.getSchedule("id") }
        assertThrows<SQLiteDiskIOException> { failingStore.getSchedule("id") }
        coVerify(exactly = 5) { firstStore.getSchedule(any()) }
    }

    private suspend inline fun <reified T : Throwable> assertThrows(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: Throwable) {
            if (e !is T) throw e
            return
        }
        fail("Expected ${T::class.java.simpleName}")
    }
}
