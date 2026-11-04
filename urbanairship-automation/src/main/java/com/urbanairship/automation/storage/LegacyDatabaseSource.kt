/* Copyright Airship and Contributors */
package com.urbanairship.automation.storage

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.urbanairship.UALog
import com.urbanairship.config.AirshipRuntimeConfig
import java.io.File

/** Access to the pre-rewrite automation database that [AutomationStoreMigrator] drains. */
internal interface LegacyDatabaseSource {

    /**
     * Returns the legacy database, or `null` when there is none to migrate.
     *
     * @return The opened database, or `null`.
     */
    fun open(): AutomationDatabase?

    /** Closes the database if open and removes its files. */
    fun delete()
}

/**
 * Opens the legacy database only when its file exists, so it is never created on fresh installs.
 *
 * @param file The legacy database file.
 * @param create Opens the database; called only when [file] exists.
 */
internal class FileLegacyDatabaseSource(
    private val file: File,
    private val create: () -> AutomationDatabase
) : LegacyDatabaseSource {

    constructor(context: Context, config: AirshipRuntimeConfig) : this(
        file = AutomationDatabase.databaseFile(context, config),
        create = { AutomationDatabase.createDatabase(context, config) }
    )

    private var database: AutomationDatabase? = null

    @Synchronized
    override fun open(): AutomationDatabase? {
        database?.let { return it }
        if (!file.exists()) return null
        return create().also { database = it }
    }

    @Synchronized
    override fun delete() {
        database?.close()
        database = null
        // Also removes the -journal, -wal and -shm siblings.
        if (!SQLiteDatabase.deleteDatabase(file) && file.exists()) {
            UALog.w { "Failed to delete legacy automation database" }
        }
    }
}
