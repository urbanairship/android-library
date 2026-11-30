/* Copyright Airship and Contributors */

package com.urbanairship.automation.engine

import android.content.Context
import android.database.SQLException
import android.database.sqlite.SQLiteException
import androidx.annotation.RestrictTo
import androidx.core.content.ContextCompat
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.Room.databaseBuilder
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.TypeConverters
import androidx.room.Update
import androidx.room.Upsert
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import com.urbanairship.UALog
import com.urbanairship.automation.AutomationSchedule
import com.urbanairship.automation.engine.triggerprocessor.TriggerData
import com.urbanairship.config.AirshipRuntimeConfig
import com.urbanairship.db.RetryingSQLiteOpenHelper
import com.urbanairship.db.SuspendingBatchedQueryHelper.collectBatched
import com.urbanairship.db.SuspendingBatchedQueryHelper.runBatched
import com.urbanairship.json.JsonException
import com.urbanairship.json.JsonTypeConverters
import com.urbanairship.json.JsonValue
import com.urbanairship.util.Clock
import com.urbanairship.util.SerialQueue
import com.urbanairship.util.TimeTypeConverters
import java.time.Instant
import org.jetbrains.annotations.VisibleForTesting
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

internal interface AutomationStoreInterface: ScheduleStoreInterface, TriggerStoreInterface {

    /**
     * Writes migrated schedules and their triggers in one transaction, or nothing when any of
     * the schedules is already stored, since that batch was written by an earlier call.
     *
     * Skipping the whole batch keeps a schedule deleted since that earlier call from coming back.
     *
     * @param schedules The schedules to write.
     * @param triggers The trigger state of [schedules].
     */
    suspend fun insertMigratedSchedules(
        schedules: List<AutomationScheduleData>,
        triggers: List<TriggerData>
    )
}

internal interface ScheduleStoreInterface {
    suspend fun getSchedules(): List<AutomationScheduleData>
    suspend fun updateSchedule(
        id: String,
        closure: (AutomationScheduleData) -> AutomationScheduleData
    ): AutomationScheduleData?

    suspend fun upsertSchedules(
        ids: List<String>,
        closure: (String, AutomationScheduleData?) -> AutomationScheduleData
    ): List<AutomationScheduleData>

    suspend fun deleteSchedules(ids: List<String>)
    suspend fun deleteSchedules(group: String)

    suspend fun getSchedule(id: String): AutomationScheduleData?
    suspend fun getSchedules(group: String): List<AutomationScheduleData>
    suspend fun getSchedules(ids: List<String>): List<AutomationScheduleData>
}

internal interface TriggerStoreInterface {
    @Throws(JsonException::class)
    suspend fun getTrigger(scheduleID: String, triggerID: String): TriggerData?
    suspend fun upsertTriggers(triggers: List<TriggerData>)
    suspend fun deleteTriggersExcluding(scheduleIDs: List<String>)
    suspend fun deleteTriggers(scheduleIDs: List<String>)
    suspend fun deleteTriggers(scheduleID: String, triggerIDs: Set<String>)
}

internal class SerialAccessAutomationStore(private val store: AutomationStoreInterface):
    AutomationStoreInterface {

    private val queue = SerialQueue()
    override suspend fun getSchedules(): List<AutomationScheduleData> = queue.run { store.getSchedules() }

    override suspend fun getSchedules(group: String): List<AutomationScheduleData> = queue.run { store.getSchedules(group) }

    override suspend fun getSchedules(ids: List<String>): List<AutomationScheduleData> = queue.run { store.getSchedules(ids) }

    override suspend fun updateSchedule(
        id: String, closure: (AutomationScheduleData) -> AutomationScheduleData
    ): AutomationScheduleData? = queue.run { store.updateSchedule(id, closure) }

    override suspend fun upsertSchedules(
        ids: List<String>, closure: (String, AutomationScheduleData?) -> AutomationScheduleData
    ): List<AutomationScheduleData> = queue.run { store.upsertSchedules(ids, closure) }

    override suspend fun deleteSchedules(ids: List<String>) = queue.run { store.deleteSchedules(ids) }

    override suspend fun deleteSchedules(group: String) = queue.run { store.deleteSchedules(group) }

    override suspend fun getSchedule(id: String): AutomationScheduleData? = queue.run { store.getSchedule(id) }

    override suspend fun getTrigger(scheduleID: String, triggerID: String): TriggerData? = queue.run { store.getTrigger(scheduleID, triggerID) }

    override suspend fun upsertTriggers(triggers: List<TriggerData>) = queue.run { store.upsertTriggers(triggers) }

    override suspend fun deleteTriggersExcluding(scheduleIDs: List<String>) = queue.run { store.deleteTriggersExcluding(scheduleIDs) }

    override suspend fun deleteTriggers(scheduleIDs: List<String>) = queue.run { store.deleteTriggers(scheduleIDs) }

    override suspend fun deleteTriggers(scheduleID: String, triggerIDs: Set<String>) = queue.run { store.deleteTriggers(scheduleID, triggerIDs) }

    override suspend fun insertMigratedSchedules(
        schedules: List<AutomationScheduleData>, triggers: List<TriggerData>
    ) = queue.run { store.insertMigratedSchedules(schedules, triggers) }
}

/**
 * Recreates the underlying store after a storage failure, so a corrupted or closed connection
 * does not fail every later call. The failure is still thrown: an empty or missing result
 * would be indistinguishable from real data, and callers would act on it (delete triggers,
 * save a sync checkpoint, finish a migration). It is thrown as an [SQLException], wrapping the
 * original when that is not one, so callers can catch a single type.
 *
 * When the rebuilt store fails again, calls throw [AutomationStoreUnavailableException] for a
 * growing interval without touching the database: each reopen can block for seconds in
 * [RetryingSQLiteOpenHelper], and every call waits in line behind it. A failure that starts such
 * an interval carries one as a suppressed exception, so callers can see when to retry.
 *
 * The default corruption handling closes and deletes a corrupt database. Once a store reports
 * corruption, an [IllegalStateException] from it also counts as a storage failure, and
 * [onDataLost] runs at the end of the call that sees the report, even when the report came from
 * Room's own background work.
 *
 * Not thread safe; wrap in [SerialAccessAutomationStore].
 *
 * @param clock Times the fail-fast interval.
 * @param onDataLost Runs once the stored schedules may have been wiped by corruption handling;
 * it runs inside the store's serial queue, so it must not call the store.
 * @param create Builds a fresh store that calls the given function when SQLite reports
 * corruption; called once up front and again after each storage failure.
 */
internal class RecoveringAutomationStore(
    private val clock: Clock = Clock.DEFAULT_CLOCK,
    private val onDataLost: suspend () -> Unit = {},
    private val create: (onCorruption: () -> Unit) -> AutomationStoreInterface
) : AutomationStoreInterface {

    // Set from whichever thread SQLite reports corruption on.
    private val dataLossPending = AtomicBoolean(false)
    private lateinit var closedByCorruption: AtomicBoolean
    private var store = open()
    private var consecutiveFailures = 0
    private var unavailableUntil = Duration.ZERO

    override suspend fun getSchedules(): List<AutomationScheduleData> =
        recovering("getSchedules") { it.getSchedules() }

    override suspend fun getSchedules(group: String): List<AutomationScheduleData> =
        recovering("getSchedules") { it.getSchedules(group) }

    override suspend fun getSchedules(ids: List<String>): List<AutomationScheduleData> =
        recovering("getSchedules") { it.getSchedules(ids) }

    override suspend fun updateSchedule(
        id: String, closure: (AutomationScheduleData) -> AutomationScheduleData
    ): AutomationScheduleData? = recovering("updateSchedule") { it.updateSchedule(id, closure) }

    override suspend fun upsertSchedules(
        ids: List<String>, closure: (String, AutomationScheduleData?) -> AutomationScheduleData
    ): List<AutomationScheduleData> = recovering("upsertSchedules") { it.upsertSchedules(ids, closure) }

    override suspend fun deleteSchedules(ids: List<String>) =
        recovering("deleteSchedules") { it.deleteSchedules(ids) }

    override suspend fun deleteSchedules(group: String) =
        recovering("deleteSchedules") { it.deleteSchedules(group) }

    override suspend fun getSchedule(id: String): AutomationScheduleData? =
        recovering("getSchedule") { it.getSchedule(id) }

    override suspend fun getTrigger(scheduleID: String, triggerID: String): TriggerData? =
        recovering("getTrigger") { it.getTrigger(scheduleID, triggerID) }

    override suspend fun upsertTriggers(triggers: List<TriggerData>) =
        recovering("upsertTriggers") { it.upsertTriggers(triggers) }

    override suspend fun deleteTriggersExcluding(scheduleIDs: List<String>) =
        recovering("deleteTriggersExcluding") { it.deleteTriggersExcluding(scheduleIDs) }

    override suspend fun deleteTriggers(scheduleIDs: List<String>) =
        recovering("deleteTriggers") { it.deleteTriggers(scheduleIDs) }

    override suspend fun deleteTriggers(scheduleID: String, triggerIDs: Set<String>) =
        recovering("deleteTriggers") { it.deleteTriggers(scheduleID, triggerIDs) }

    override suspend fun insertMigratedSchedules(
        schedules: List<AutomationScheduleData>, triggers: List<TriggerData>
    ) = recovering("insertMigratedSchedules") { it.insertMigratedSchedules(schedules, triggers) }

    private suspend fun <T> recovering(
        operation: String,
        block: suspend (AutomationStoreInterface) -> T
    ): T {
        try {
            val now = clock.elapsedRealtime()
            if (now < unavailableUntil) {
                throw AutomationStoreUnavailableException(retryAfter = unavailableUntil - now)
            }

            try {
                return block(store).also { consecutiveFailures = 0 }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Write paths on a connection closed by corruption handling throw IllegalStateException.
                val isClosedConnection = closedByCorruption.get() && e is IllegalStateException
                if (!e.isStorageFailure() && !isClosedConnection) throw e

                UALog.e(e) { "Automation store $operation failed" }
                val failure = e as? SQLException ?: SQLiteException("Automation store $operation failed", e)
                val backoff = recordFailure()
                if (backoff > Duration.ZERO) failure.addSuppressed(AutomationStoreUnavailableException(backoff))
                throw failure
            }
        } finally {
            notifyDataLostIfPending()
        }
    }

    /** Runs [onDataLost] if corruption was reported since it last ran, keeping it pending if it fails. */
    private suspend fun notifyDataLostIfPending() {
        if (!dataLossPending.getAndSet(false)) return
        try {
            // A cancelled caller must not drop it: nothing else would run it again.
            withContext(NonCancellable) { onDataLost() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            UALog.e(e) { "Failed to handle lost automation data" }
            dataLossPending.set(true)
        }
    }

    /**
     * Counts a storage failure and rebuilds the store.
     *
     * @return The fail-fast interval this failure starts, or zero when the next call may go straight through.
     */
    private fun recordFailure(): Duration {
        consecutiveFailures++
        rebuild()

        // The first failure gets an immediate retry on the rebuilt store; later ones back off.
        if (consecutiveFailures <= 1) return Duration.ZERO
        val backoff = (MIN_BACKOFF * (1 shl (consecutiveFailures - 2).coerceAtMost(6))).coerceAtMost(MAX_BACKOFF)
        unavailableUntil = clock.elapsedRealtime() + backoff
        return backoff
    }

    private fun rebuild() {
        try {
            (store as? RoomDatabase)?.close()
        } catch (e: Exception) {
            UALog.w(e) { "Failed to close automation store" }
        }
        store = open()
    }

    /**
     * Creates a store whose corruption report marks only that store as closed.
     *
     * @return The new store.
     */
    private fun open(): AutomationStoreInterface {
        val closed = AtomicBoolean(false)
        closedByCorruption = closed
        return create {
            closed.set(true)
            dataLossPending.set(true)
        }
    }

    private companion object {
        val MIN_BACKOFF = 1.seconds
        val MAX_BACKOFF = 60.seconds
    }
}

/**
 * Thrown by [RecoveringAutomationStore] while it fails fast after repeated storage failures.
 *
 * @param retryAfter How long until the store reaches the database again.
 */
internal class AutomationStoreUnavailableException(
    val retryAfter: Duration
) : SQLiteException("Automation store unavailable after repeated failures")

/**
 * True for SQLite errors, including the plain [RuntimeException] that
 * [RetryingSQLiteOpenHelper] throws once its retries run out, which only carries the
 * SQLite error as its cause. Covers androidx's `SQLiteException`, an alias of [SQLException].
 *
 * @return True when this or any of its causes is an [SQLException].
 */
internal fun Throwable.isStorageFailure(): Boolean =
    generateSequence(this) { it.cause }.any { it is SQLException }

/**
 * How long the store said it will keep failing fast, or zero when it gave no interval.
 *
 * @return The wait before the store reaches the database again.
 */
internal fun Throwable.storeUnavailableFor(): Duration =
    generateSequence(this) { it.cause }
        .flatMap { sequenceOf(it) + it.suppressed.asSequence() }
        .filterIsInstance<AutomationStoreUnavailableException>()
        .firstOrNull()
        ?.retryAfter
        ?: Duration.ZERO

/**
 * Wraps an open-helper factory so [onCorruption] runs whenever SQLite reports the database
 * corrupt, before the default handling closes and deletes it.
 *
 * @param delegate The factory that opens the database.
 * @param onCorruption Called on the thread that detected the corruption.
 */
internal class CorruptionReportingOpenHelperFactory(
    private val delegate: SupportSQLiteOpenHelper.Factory,
    private val onCorruption: () -> Unit
) : SupportSQLiteOpenHelper.Factory {

    override fun create(configuration: SupportSQLiteOpenHelper.Configuration): SupportSQLiteOpenHelper {
        val callback = configuration.callback
        val reporting = object : SupportSQLiteOpenHelper.Callback(callback.version) {
            override fun onConfigure(db: SupportSQLiteDatabase) = callback.onConfigure(db)
            override fun onCreate(db: SupportSQLiteDatabase) = callback.onCreate(db)
            override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) =
                callback.onUpgrade(db, oldVersion, newVersion)
            override fun onDowngrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) =
                callback.onDowngrade(db, oldVersion, newVersion)
            override fun onOpen(db: SupportSQLiteDatabase) = callback.onOpen(db)
            override fun onCorruption(db: SupportSQLiteDatabase) {
                onCorruption()
                callback.onCorruption(db)
            }
        }
        return delegate.create(
            SupportSQLiteOpenHelper.Configuration(
                context = configuration.context,
                name = configuration.name,
                callback = reporting,
                useNoBackupDirectory = configuration.useNoBackupDirectory,
                allowDataLossOnRecovery = configuration.allowDataLossOnRecovery
            )
        )
    }
}

/** @hide */
@RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
@Database(entities = [ScheduleEntity::class, TriggerEntity::class], version = 4)
internal abstract class AutomationStore : RoomDatabase(), AutomationStoreInterface {
    internal abstract val dao: AutomationDao

    internal companion object {

        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE schedules ADD COLUMN triggerSessionId TEXT")
                db.execSQL("ALTER TABLE schedules ADD COLUMN associatedData TEXT")
            }
        }

        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("DROP TABLE automation_trigger_data")
                db.execSQL("CREATE TABLE IF NOT EXISTS automation_trigger_data (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `triggerId` TEXT NOT NULL, `scheduleId` TEXT NOT NULL, `state` TEXT NOT NULL)")
            }
        }

        /**
         * This migration cleans up any schedules that may have been created with an empty
         * or null fields that shouldn't be nullable and ensures that we have the desired schema,
         * regardless of migration path.
         */
        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                val newTable = "schedules_new"
                val oldTable = "schedules"

                // Create new schedules table (no schema changes from v3).
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS `$newTable` (
                    `scheduleId` TEXT NOT NULL,
                    `group` TEXT,
                    `executionCount` INTEGER NOT NULL,
                    `preparedScheduleInfo` TEXT,
                    `schedule` TEXT NOT NULL,
                    `scheduleState` TEXT NOT NULL,
                    `scheduleStateChangeDate` INTEGER NOT NULL,
                    `triggerInfo` TEXT,
                    `triggerSessionId` TEXT,
                    `associatedData` TEXT,
                    PRIMARY KEY(`scheduleId`))
                """.trimIndent())

                // Copy existing rows to the new table, where we have values for all non-null fields.
                db.execSQL("""
                    INSERT INTO `$newTable` (scheduleId, `group`, executionCount, preparedScheduleInfo, schedule, scheduleState, scheduleStateChangeDate, triggerInfo, triggerSessionId, associatedData)
                    SELECT scheduleId, `group`, executionCount, preparedScheduleInfo, schedule, scheduleState, scheduleStateChangeDate, triggerInfo, triggerSessionId, associatedData
                    FROM `$oldTable`
                    WHERE scheduleId IS NOT NULL AND scheduleId != ''
                    AND executionCount IS NOT NULL
                    AND schedule IS NOT NULL AND schedule != ''
                    AND scheduleState IS NOT NULL AND scheduleState != ''
                    AND scheduleStateChangeDate IS NOT NULL
                """.trimIndent())

                // Drop the old schedules table and rename the new one in its place.
                db.execSQL("DROP TABLE IF EXISTS `$oldTable`")
                db.execSQL("ALTER TABLE `$newTable` RENAME TO `$oldTable`")
            }
        }

        /**
         * Builds the store for [config]'s app key.
         *
         * @param context The application context.
         * @param config The runtime config, whose app key names the database file.
         * @param onCorruption Called when SQLite reports the database corrupt.
         * @return The store.
         */
        fun createDatabase(
            context: Context,
            config: AirshipRuntimeConfig,
            onCorruption: () -> Unit = {}
        ): AutomationStore {
            val name = config.configOptions.appKey + "_automation_store"
            val path = File(ContextCompat.getNoBackupFilesDir(context), name).absolutePath
            return createDatabase(context, path, onCorruption)
        }

        /**
         * Builds the store at [path].
         *
         * @param context The application context.
         * @param path The database file.
         * @param onCorruption Called when SQLite reports the database corrupt.
         * @return The store.
         */
        internal fun createDatabase(context: Context, path: String, onCorruption: () -> Unit): AutomationStore {
            val factory = CorruptionReportingOpenHelperFactory(FrameworkSQLiteOpenHelperFactory(), onCorruption)
            return databaseBuilder(context, AutomationStore::class.java, path)
                .openHelperFactory(RetryingSQLiteOpenHelper.Factory(factory, false))
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)
                .fallbackToDestructiveMigrationOnDowngrade(true)
                .build()
        }

        @VisibleForTesting
        internal fun createInMemoryDatabase(context: Context): AutomationStore =
            Room.inMemoryDatabaseBuilder(context, AutomationStore::class.java)
                .allowMainThreadQueries()
                .build()
    }

    override suspend fun getSchedules(): List<AutomationScheduleData> {
        val allScheduleEntities = dao.getAllSchedules()
        val validScheduleData = mutableListOf<AutomationScheduleData>()
        val schedulesToDelete = mutableListOf<String>()

        allScheduleEntities.forEach { entity ->
            val scheduleData = entity.toScheduleData()
            if (scheduleData != null) {
                validScheduleData.add(scheduleData)
            } else {
                schedulesToDelete.add(entity.scheduleId)
            }
        }

        if (schedulesToDelete.isNotEmpty()) {
            UALog.e("Deleting schedules due to parse exceptions: $schedulesToDelete")
            dao.deleteSchedules(schedulesToDelete)
        }

        return validScheduleData
    }

    override suspend fun getSchedules(group: String): List<AutomationScheduleData> {
        return dao.getSchedules(group).mapNotNull { it.toScheduleData() }
    }

    @Transaction
    override suspend fun getSchedules(ids: List<String>): List<AutomationScheduleData> {
        return dao.getSchedules(ids).mapNotNull { it.toScheduleData() }
    }

    override suspend fun updateSchedule(
        id: String, closure: (AutomationScheduleData) -> AutomationScheduleData
    ): AutomationScheduleData? {
        return dao.updateSchedule(id, closure)
    }

    override suspend fun upsertSchedules(
        ids: List<String>, closure: (String, AutomationScheduleData?) -> AutomationScheduleData
    ): List<AutomationScheduleData> {
        return dao.upsertSchedules(ids, closure)
    }

    override suspend fun deleteSchedules(ids: List<String>) {
        dao.deleteSchedules(ids)
    }

    override suspend fun deleteSchedules(group: String) {
        dao.deleteSchedules(group)
    }

    override suspend fun getSchedule(id: String): AutomationScheduleData? {
        return dao.getSchedule(id)?.toScheduleData()
    }

    override suspend fun getTrigger(scheduleID: String, triggerID: String): TriggerData? {
        val entity = dao.getTrigger(scheduleID, triggerID) ?: return null
        // An unparsable row starts fresh; only a failed read should fail the caller.
        return try {
            entity.toTriggerData()
        } catch (e: JsonException) {
            UALog.w(e) { "Failed to get trigger: $triggerID for schedule: $scheduleID" }
            null
        }
    }

    override suspend fun upsertTriggers(triggers: List<TriggerData>) {
        dao.upsertTriggers(triggers.map { TriggerEntity(it) })
    }

    override suspend fun deleteTriggersExcluding(scheduleIDs: List<String>) {
        dao.deleteTriggersExcluding(scheduleIDs)
    }

    override suspend fun deleteTriggers(scheduleIDs: List<String>) {
        dao.deleteTriggers(scheduleIDs)
    }

    override suspend fun deleteTriggers(scheduleID: String, triggerIDs: Set<String>) {
        dao.deleteTriggers(scheduleID, triggerIDs)
    }

    override suspend fun insertMigratedSchedules(
        schedules: List<AutomationScheduleData>, triggers: List<TriggerData>
    ) {
        dao.insertMigratedSchedules(
            schedules.map { ScheduleEntity.fromScheduleData(it) },
            triggers.map { TriggerEntity(it) }
        )
    }
}

@Dao
internal interface AutomationDao {

    @Transaction
    suspend fun upsertSchedules(
        ids: List<String>, closure: (String, AutomationScheduleData?) -> AutomationScheduleData
    ): List<AutomationScheduleData> {
        val current = getSchedules(ids)
            .mapNotNull { it.toScheduleData() }
            .associateBy { it.schedule.identifier }

        val result = mutableListOf<AutomationScheduleData>()

        upsertSchedulesInternal(ids.map { id ->
            val updated = closure(id, current[id])
            ScheduleEntity.fromScheduleData(updated)
                .also { result.add(updated) }
        })

        return result
    }

    /**
     * This query is only for internal use, with batched queries
     * to avoid the max query params limit of 999.
     */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSchedulesInternal(schedules: List<ScheduleEntity>)

    @Query("SELECT * FROM schedules")
    suspend fun getAllSchedules(): List<ScheduleEntity>

    @Query("SELECT * FROM schedules WHERE (`group` = :group)")
    suspend fun getSchedules(group: String): List<ScheduleEntity>

    @Transaction
    suspend fun getSchedules(ids: List<String>): List<ScheduleEntity> =
        collectBatched(ids) { batch -> getSchedulesBatchInternal(batch) }

    /**
     * This query is only for internal use, with batched queries
     * to avoid the max query params limit of 999.
     */
    @Query("SELECT * FROM schedules WHERE (scheduleId IN (:ids))")
    suspend fun getSchedulesBatchInternal(ids: List<String>): List<ScheduleEntity>

    @Transaction
    suspend fun updateSchedule(
        id: String, closure: (AutomationScheduleData) -> AutomationScheduleData
    ): AutomationScheduleData? {
        val current = getSchedule(id)?.toScheduleData() ?: return null
        val updated = closure(current)

        updateScheduleInternal(ScheduleEntity.fromScheduleData(updated))

        return updated
    }

    @Update
    suspend fun updateScheduleInternal(schedule: ScheduleEntity)

    @Query("SELECT * FROM schedules WHERE scheduleId = :id")
    suspend fun getSchedule(id: String): ScheduleEntity?

    @Transaction
    suspend fun deleteSchedules(ids: List<String>) {
        runBatched(ids) { deleteSchedulesBatchInternal(it) }
    }

    /**
     * This query is only for internal use, with batched queries
     * to avoid the max query params limit of 999.
     */
    @Query("DELETE FROM schedules WHERE (scheduleId IN (:ids))")
    suspend fun deleteSchedulesBatchInternal(ids: List<String>)

    @Query("DELETE FROM schedules WHERE `group` = :group")
    suspend fun deleteSchedules(group: String)

    @Query("SELECT scheduleId FROM automation_trigger_data")
    suspend fun getTriggersScheduleIds(): List<String>

    @Transaction
    suspend fun upsertTriggers(triggers: List<TriggerEntity>) {
        runBatched(triggers) { upsertTriggersInternal(it) }
    }

    /**
     * This query is only for internal use, with batched queries
     * to avoid the max query params limit of 999.
     */
    @Upsert
    suspend fun upsertTriggersInternal(triggers: List<TriggerEntity>)

    @Transaction
    @Query("SELECT * FROM automation_trigger_data WHERE scheduleId = :scheduleId AND triggerId = :triggerId LIMIT 1")
    suspend fun getTrigger(scheduleId: String, triggerId: String): TriggerEntity?

    @Transaction
    @Query("DELETE FROM automation_trigger_data WHERE scheduleId = :scheduleId AND triggerId = :triggerId")
    suspend fun deleteTrigger(scheduleId: String, triggerId: String)

    @Transaction
    suspend fun deleteTriggers(scheduleIds: List<String>) {
        runBatched(scheduleIds) { deleteTriggersInternal(it) }
    }

    /**
     * This query is only for internal use, with batched queries
     * to avoid the max query params limit of 999.
     */
    @Query("DELETE FROM automation_trigger_data WHERE scheduleId IN (:scheduleIds)")
    suspend fun deleteTriggersInternal(scheduleIds: List<String>)

    /**
     * Deletes all triggers for schedules not in the provided list.
     *
     * In order to avoid the max query params limit of 999, this method will
     * fetch all existing schedule IDs, remove the provided schedule IDs, and
     * then batch-delete the remaining schedule IDs.
     */
    @Transaction
    suspend fun deleteTriggersExcluding(scheduleIds: List<String>) {
        val allScheduleIds = getTriggersScheduleIds()
        val idsToDelete = allScheduleIds - scheduleIds.toSet()
        runBatched(idsToDelete) { deleteTriggersInternal(it) }
    }

    @Transaction
    suspend fun deleteTriggers(scheduleIds: String, triggerIds: Set<String>) {
        runBatched(triggerIds) { deleteTriggersInternal(scheduleIds, it) }
    }

    /**
     * This query is only for internal use, with batched queries
     * to avoid the max query params limit of 999.
     */
    @Query("DELETE FROM automation_trigger_data WHERE scheduleId = :scheduleIds AND triggerId IN (:triggerIds) ")
    suspend fun deleteTriggersInternal(scheduleIds: String, triggerIds: Set<String>)

    /** Inserts [schedules] and [triggers] unless any of the schedules already exists. */
    @Transaction
    suspend fun insertMigratedSchedules(schedules: List<ScheduleEntity>, triggers: List<TriggerEntity>) {
        if (getSchedules(schedules.map { it.scheduleId }).isNotEmpty()) return
        upsertSchedulesInternal(schedules)
        upsertTriggers(triggers)
    }
}

@Entity(tableName = "schedules")
@TypeConverters(JsonTypeConverters::class, TimeTypeConverters::class)
internal class ScheduleEntity(
    @PrimaryKey
    var scheduleId: String,
    var group: String?,
    var executionCount: Int,
    var preparedScheduleInfo: JsonValue?,
    var schedule: JsonValue,
    var scheduleState: String,
    var scheduleStateChangeDate: Instant,
    var triggerInfo: JsonValue?,
    var triggerSessionId: String?,
    var associatedData: JsonValue?
) {

    companion object {
        fun fromScheduleData(data: AutomationScheduleData): ScheduleEntity {
            return ScheduleEntity(
                scheduleId = data.schedule.identifier,
                group = data.schedule.group,
                executionCount = data.executionCount,
                preparedScheduleInfo = data.preparedScheduleInfo?.toJsonValue(),
                schedule = data.schedule.toJsonValue(),
                scheduleState = data.scheduleState.toString(),
                scheduleStateChangeDate = data.scheduleStateChangeDate,
                triggerInfo = data.triggerInfo?.toJsonValue(),
                triggerSessionId = data.triggerSessionId,
                associatedData = data.associatedData
            )
        }
    }

    fun toScheduleData(): AutomationScheduleData? {
        return try {
            AutomationScheduleData(
                schedule = AutomationSchedule.fromJson(schedule),
                scheduleState = AutomationScheduleState.fromString(scheduleState),
                scheduleStateChangeDate = scheduleStateChangeDate,
                executionCount = executionCount,
                triggerInfo = triggerInfo?.let(TriggeringInfo::fromJson),
                preparedScheduleInfo = preparedScheduleInfo?.let(PreparedScheduleInfo::fromJson),
                triggerSessionId = this.triggerSessionId ?: UUID.randomUUID().toString(),
                associatedData = associatedData
            )
        } catch (ex: Exception) {
            UALog.e(ex) { "Failed to convert schedule entity to schedule data $this" }
            null
        }
    }
}

/** @hide */
@Entity(tableName = "automation_trigger_data")
@RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
@TypeConverters(JsonTypeConverters::class, TimeTypeConverters::class)
internal data class TriggerEntity(
    @PrimaryKey(autoGenerate = true)
    var id: Int = 0,
    val triggerId: String,
    val scheduleId: String,
    val state: JsonValue
) {

    constructor(triggerData: TriggerData) : this(
        triggerId = triggerData.triggerId,
        scheduleId = triggerData.scheduleId,
        state = triggerData.toJsonValue()
    )

    @Throws(JsonException::class)
    fun toTriggerData(): TriggerData = TriggerData.fromJson(state)
}
