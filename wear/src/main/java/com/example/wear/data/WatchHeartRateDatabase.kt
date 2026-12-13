package com.example.wear.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.example.shared.HeartRateSyncContract
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "queued_heart_rate_samples")
data class QueuedSampleEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val timestampEpochMs: Long,
    val bpm: Double,
    val accuracyStatus: Int,
    val synced: Boolean = false,
    val batchId: String? = null
)

@Entity(tableName = "queued_vitals")
data class QueuedVitalEntity(
    @PrimaryKey val readingId: String,
    val metricType: String,
    val timestampEpochMs: Long,
    val endTimestampEpochMs: Long? = null,
    val primaryValue: Double,
    val secondaryValue: Double? = null,
    val sourceLabel: String,
    val synced: Boolean = false,
    val batchId: String? = null
)

@Entity(tableName = "wear_sync_logs")
data class WearSyncLogEntity(
    @PrimaryKey val batchId: String,
    val sampleCount: Int,
    val sentEpochMs: Long,
    val acknowledged: Boolean,
    val powerMode: String
)

@Dao
interface WatchHeartRateDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertSamples(samples: List<QueuedSampleEntity>)

    @Query("SELECT * FROM queued_heart_rate_samples WHERE synced = 0 ORDER BY timestampEpochMs ASC LIMIT :limit")
    suspend fun getPendingSamples(limit: Int = HeartRateSyncContract.MAX_SAMPLES_PER_TRANSFER_BATCH): List<QueuedSampleEntity>

    @Query("SELECT MAX(timestampEpochMs) FROM queued_heart_rate_samples")
    suspend fun getLatestTimestampEpochMs(): Long?

    @Query("SELECT COUNT(*) FROM queued_heart_rate_samples WHERE synced = 0")
    suspend fun getPendingCount(): Int

    @Query("SELECT COUNT(*) FROM queued_heart_rate_samples WHERE synced = 0")
    fun observePendingCount(): Flow<Int>

    @Query("SELECT * FROM queued_heart_rate_samples ORDER BY timestampEpochMs DESC LIMIT 1")
    fun observeLatestSample(): Flow<QueuedSampleEntity?>

    @Query("UPDATE queued_heart_rate_samples SET synced = 1, batchId = :batchId WHERE id IN (:ids)")
    suspend fun markSamplesBatched(ids: List<Long>, batchId: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertVital(vital: QueuedVitalEntity)

    @Query("SELECT * FROM queued_vitals WHERE synced = 0 ORDER BY timestampEpochMs ASC LIMIT 500")
    suspend fun getPendingVitals(): List<QueuedVitalEntity>

    @Query("SELECT COUNT(*) FROM queued_vitals WHERE synced = 0")
    fun observePendingVitalsCount(): Flow<Int>

    @Query("UPDATE queued_vitals SET synced = 1, batchId = :batchId WHERE readingId IN (:ids)")
    suspend fun markVitalsBatched(ids: List<String>, batchId: String)

    @Query("DELETE FROM queued_vitals WHERE synced = 1 AND batchId = :batchId")
    suspend fun deleteAcknowledgedVitals(batchId: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSyncLog(log: WearSyncLogEntity)

    @Query("UPDATE wear_sync_logs SET acknowledged = 1 WHERE batchId = :batchId")
    suspend fun markBatchAcknowledged(batchId: String)

    @Query("DELETE FROM queued_heart_rate_samples WHERE synced = 1 AND batchId = :batchId")
    suspend fun deleteAcknowledgedSamples(batchId: String)

    @Query("DELETE FROM queued_heart_rate_samples WHERE synced = 1 AND timestampEpochMs < :olderThanEpochMs")
    suspend fun pruneOldSyncedSamples(olderThanEpochMs: Long)

    @Query("SELECT * FROM wear_sync_logs ORDER BY sentEpochMs DESC LIMIT 10")
    fun observeRecentSyncLogs(): Flow<List<WearSyncLogEntity>>
}

@Database(
    entities = [QueuedSampleEntity::class, QueuedVitalEntity::class, WearSyncLogEntity::class],
    version = 2,
    exportSchema = false
)
abstract class WatchHeartRateDatabase : RoomDatabase() {
    abstract fun dao(): WatchHeartRateDao

    companion object {
        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `queued_vitals` (
                        `readingId` TEXT NOT NULL,
                        `metricType` TEXT NOT NULL,
                        `timestampEpochMs` INTEGER NOT NULL,
                        `endTimestampEpochMs` INTEGER,
                        `primaryValue` REAL NOT NULL,
                        `secondaryValue` REAL,
                        `sourceLabel` TEXT NOT NULL,
                        `synced` INTEGER NOT NULL,
                        `batchId` TEXT,
                        PRIMARY KEY(`readingId`)
                    )
                    """.trimIndent()
                )
            }
        }

        @Volatile
        private var instance: WatchHeartRateDatabase? = null

        fun getInstance(context: Context): WatchHeartRateDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    WatchHeartRateDatabase::class.java,
                    "wear_heart_rate.db"
                )
                    .addMigrations(MIGRATION_1_2)
                    .build()
                    .also { instance = it }
            }
        }
    }
}
