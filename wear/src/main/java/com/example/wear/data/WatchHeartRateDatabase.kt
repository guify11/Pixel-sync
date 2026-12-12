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
    suspend fun getPendingSamples(limit: Int = 250): List<QueuedSampleEntity>

    @Query("SELECT COUNT(*) FROM queued_heart_rate_samples WHERE synced = 0")
    suspend fun getPendingCount(): Int

    @Query("SELECT COUNT(*) FROM queued_heart_rate_samples WHERE synced = 0")
    fun observePendingCount(): Flow<Int>

    @Query("SELECT * FROM queued_heart_rate_samples ORDER BY timestampEpochMs DESC LIMIT 1")
    fun observeLatestSample(): Flow<QueuedSampleEntity?>

    @Query("UPDATE queued_heart_rate_samples SET synced = 1, batchId = :batchId WHERE id IN (:ids)")
    suspend fun markSamplesBatched(ids: List<Long>, batchId: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSyncLog(log: WearSyncLogEntity)

    @Query("UPDATE wear_sync_logs SET acknowledged = 1 WHERE batchId = :batchId")
    suspend fun markBatchAcknowledged(batchId: String)

    @Query("DELETE FROM queued_heart_rate_samples WHERE synced = 1 AND batchId = :batchId")
    suspend fun deleteAcknowledgedSamples(batchId: String)

    @Query("SELECT * FROM wear_sync_logs ORDER BY sentEpochMs DESC LIMIT 10")
    fun observeRecentSyncLogs(): Flow<List<WearSyncLogEntity>>
}

@Database(
    entities = [QueuedSampleEntity::class, WearSyncLogEntity::class],
    version = 1,
    exportSchema = false
)
abstract class WatchHeartRateDatabase : RoomDatabase() {
    abstract fun dao(): WatchHeartRateDao

    companion object {
        @Volatile
        private var instance: WatchHeartRateDatabase? = null

        fun getInstance(context: Context): WatchHeartRateDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    WatchHeartRateDatabase::class.java,
                    "wear_heart_rate.db"
                ).build().also { instance = it }
            }
        }
    }
}
