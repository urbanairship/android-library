/* Copyright Airship and Contributors */

package com.urbanairship.automation.storage

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
public class LegacyDatabaseSourceTest {

    private val directory = File(
        ApplicationProvider.getApplicationContext<android.content.Context>().cacheDir,
        "legacy-source-test"
    ).also { it.mkdirs() }
    private val file = File(directory, "legacy-db")
    private val siblings = listOf("-journal", "-wal", "-shm").map { File(directory, "legacy-db$it") }

    private var created = 0
    private val source = FileLegacyDatabaseSource(file) {
        created++
        AutomationDatabase.createInMemoryDatabase(ApplicationProvider.getApplicationContext())
    }

    @After
    public fun tearDown() {
        directory.deleteRecursively()
    }

    @Test
    public fun testOpenSkipsMissingFile() {
        assertNull(source.open())
        assertEquals(0, created)
    }

    @Test
    public fun testOpenReusesDatabaseWhenFileExists() {
        file.writeText("x")

        val database = requireNotNull(source.open())
        assertSame(database, source.open())
        assertEquals(1, created)
    }

    @Test
    public fun testDeleteRemovesFileAndSiblings() {
        file.writeText("x")
        siblings.forEach { it.writeText("x") }
        source.open()

        source.delete()

        assertFalse(file.exists())
        assertTrue(siblings.none { it.exists() })
    }
}
