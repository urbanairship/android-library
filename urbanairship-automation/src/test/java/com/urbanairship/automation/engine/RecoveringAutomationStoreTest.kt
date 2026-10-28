/* Copyright Airship and Contributors */

package com.urbanairship.automation.engine

import android.database.SQLException
import android.database.sqlite.SQLiteDatabaseCorruptException
import android.database.sqlite.SQLiteDiskIOException
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.mockk.coEvery
import io.mockk.mockk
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

    private val store = RecoveringAutomationStore {
        (if (stores.isEmpty()) firstStore else secondStore).also { stores.add(it) }
    }

    /** Always hands back [firstStore], so every call in a test reaches the same failing mock. */
    private val failingStore = RecoveringAutomationStore { firstStore }

    @Test
    public fun testReadsReturnEmptyOnStorageFailure(): TestResult = runTest {
        coEvery { firstStore.getSchedules(any<List<String>>()) } throws SQLiteDiskIOException("disk I/O error")
        coEvery { firstStore.getSchedules(any<String>()) } throws SQLiteDiskIOException("disk I/O error")
        coEvery { firstStore.getSchedule(any()) } throws SQLiteDiskIOException("disk I/O error")
        coEvery { firstStore.getTrigger(any(), any()) } throws SQLiteDiskIOException("disk I/O error")

        assertTrue(failingStore.getSchedules(listOf("id")).isEmpty())
        assertTrue(failingStore.getSchedules("group").isEmpty())
        assertNull(failingStore.getSchedule("id"))
        assertNull(failingStore.getTrigger("id", "trigger"))
    }

    @Test
    public fun testFullListReadRethrowsAfterRebuilding(): TestResult = runTest {
        // An empty list here would read as "no schedules" and make callers delete valid data.
        coEvery { firstStore.getSchedules() } throws SQLiteDatabaseCorruptException("malformed")

        try {
            store.getSchedules()
            fail("Expected SQLiteDatabaseCorruptException")
        } catch (e: SQLiteDatabaseCorruptException) {
            assertEquals("malformed", e.message)
        }

        // Recovered for the next call, which reaches the new instance.
        assertEquals(2, stores.size)
        assertTrue(store.getSchedules().isEmpty())
    }

    @Test
    public fun testWritesAreSwallowedOnStorageFailure(): TestResult = runTest {
        coEvery { firstStore.upsertSchedules(any(), any()) } throws SQLiteDiskIOException("disk I/O error")
        coEvery { firstStore.updateSchedule(any(), any()) } throws SQLiteDiskIOException("disk I/O error")
        coEvery { firstStore.deleteSchedules(any<List<String>>()) } throws SQLiteDiskIOException("disk I/O error")
        coEvery { firstStore.upsertTriggers(any()) } throws SQLiteDiskIOException("disk I/O error")

        assertTrue(failingStore.upsertSchedules(listOf("id")) { _, _ -> error("unused") }.isEmpty())
        assertNull(failingStore.updateSchedule("id") { it })
        failingStore.deleteSchedules(listOf("id"))
        failingStore.upsertTriggers(emptyList())
    }

    @Test
    public fun testRetryExhaustionIsTreatedAsStorageFailure(): TestResult = runTest {
        // RetryingSQLiteOpenHelper throws a plain RuntimeException carrying the SQLite error.
        coEvery { firstStore.getSchedule(any()) } throws RuntimeException(SQLiteDiskIOException("disk I/O error"))

        assertNull(store.getSchedule("id"))
        assertEquals(2, stores.size)
    }

    @Test
    public fun testClosedConnectionIsTreatedAsStorageFailure(): TestResult = runTest {
        coEvery { firstStore.getSchedule(any()) } throws SQLException("connection is closed")

        assertNull(store.getSchedule("id"))
        assertEquals(2, stores.size)
    }

    @Test
    public fun testStoreIsRebuiltAfterFailure(): TestResult = runTest {
        coEvery { firstStore.getSchedule("id") } throws SQLiteDatabaseCorruptException("malformed")

        assertNull(store.getSchedule("id"))
        assertEquals(2, stores.size)

        // Later calls reach the new instance instead of the failed one.
        assertTrue(store.getSchedules().isEmpty())
        assertEquals(2, stores.size)
    }

    @Test
    public fun testOtherFailuresAreRethrown(): TestResult = runTest {
        coEvery { firstStore.getSchedules() } throws IllegalStateException("not storage")

        try {
            store.getSchedules()
            fail("Expected IllegalStateException")
        } catch (e: IllegalStateException) {
            assertEquals("not storage", e.message)
        }
        assertEquals(1, stores.size)
    }
}
