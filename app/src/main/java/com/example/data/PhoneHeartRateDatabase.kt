package com.example.data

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

object HealthConnectSyncStatus {
    const val PENDING = "PENDING"
    const val WRITTEN = "WRITTEN"
    const val PERMISSION_REQUIRED = "PERMISSION_REQUIRED"
    const val FAILED = "FAILED"
}

@Entity(tableName = "synced_batches")
data class SyncedBatchEntity(
    @PrimaryKey val batchId: String,
    val deviceModel: String,
    val sourceNodeId: String,
    val receivedEpochMs: Long,
    val startEpochMs: Long,
    val endEpochMs: Long,
    val sampleCount: Int,
    val minBpm: Long,
    val maxBpm: Long,
    val avgBpm: Long,
    val powerMode: String,
    val healthConnectStatus: String,
    val errorMessage: String? = null,
    val payloadJson: String
)

@Entity(tableName = "stored_heart_rate_samples")
data class StoredSampleEntity(
    @PrimaryKey val timestampEpochMs: Long,
    val batchId: String,
    val bpm: Double,
    val accuracyStatus: Int
)

@Dao
interface PhoneHeartRateDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertBatch(batch: SyncedBatchEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSamples(samples: List<StoredSampleEntity>)

    @Query("SELECT * FROM synced_batches ORDER BY receivedEpochMs DESC LIMIT 50")
    fun observeRecentBatches(): Flow<List<SyncedBatchEntity>>

    @Query("SELECT * FROM stored_heart_rate_samples ORDER BY timestampEpochMs DESC LIMIT 60")
    fun observeLatestSamples(): Flow<List<StoredSampleEntity>>

    @Query("SELECT * FROM stored_heart_rate_samples ORDER BY timestampEpochMs DESC LIMIT 1")
    fun observeLatestSample(): Flow<StoredSampleEntity?>

    @Query("SELECT COALESCE(SUM(sampleCount), 0) FROM synced_batches WHERE healthConnectStatus = 'WRITTEN'")
    fun observeTotalWrittenSamples(): Flow<Int>

    @Query("SELECT COUNT(*) FROM synced_batches WHERE healthConnectStatus != 'WRITTEN'")
    fun observePendingBatchCount(): Flow<Int>

    @Query("SELECT * FROM synced_batches WHERE healthConnectStatus != 'WRITTEN' ORDER BY receivedEpochMs ASC")
    suspend fun getUnwrittenBatches(): List<SyncedBatchEntity>

    @Query(
        "UPDATE synced_batches SET healthConnectStatus = :status, errorMessage = :errorMessage WHERE batchId = :batchId"
    )
    suspend fun updateBatchStatus(batchId: String, status: String, errorMessage: String?)
}

@Database(
    entities = [SyncedBatchEntity::class, StoredSampleEntity::class],
    version = 1,
    exportSchema = false
)
abstract class PhoneHeartRateDatabase : RoomDatabase() {
    abstract fun dao(): PhoneHeartRateDao

    companion object {
        @Volatile
        private var instance: PhoneHeartRateDatabase? = null

        fun getInstance(context: Context): PhoneHeartRateDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    PhoneHeartRateDatabase::class.java,
                    "phone_heart_rate.db"
                ).build().also { instance = it }
            }
        }
    }
}
