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
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

object HealthConnectSyncStatus {
    const val PENDING = "PENDING"
    const val WRITTEN = "WRITTEN"
    const val PERMISSION_REQUIRED = "PERMISSION_REQUIRED"
    const val FEATURE_UNSUPPORTED = "FEATURE_UNSUPPORTED"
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

@Entity(tableName = "synced_vitals")
data class SyncedVitalEntity(
    @PrimaryKey val readingId: String,
    val batchId: String,
    val deviceModel: String,
    val metricType: String,
    val timestampEpochMs: Long,
    val endTimestampEpochMs: Long?,
    val primaryValue: Double,
    val secondaryValue: Double?,
    val sourceLabel: String,
    val healthConnectStatus: String,
    val errorMessage: String? = null
)

@Dao
interface PhoneHeartRateDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertBatch(batch: SyncedBatchEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSamples(samples: List<StoredSampleEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertVitals(vitals: List<SyncedVitalEntity>)

    @Query("SELECT * FROM synced_batches ORDER BY receivedEpochMs DESC LIMIT 50")
    fun observeRecentBatches(): Flow<List<SyncedBatchEntity>>

    @Query("SELECT * FROM stored_heart_rate_samples ORDER BY timestampEpochMs DESC LIMIT 60")
    fun observeLatestSamples(): Flow<List<StoredSampleEntity>>

    @Query("SELECT * FROM stored_heart_rate_samples ORDER BY timestampEpochMs DESC LIMIT 1")
    fun observeLatestSample(): Flow<StoredSampleEntity?>

    @Query("SELECT * FROM synced_vitals ORDER BY timestampEpochMs DESC LIMIT 100")
    fun observeRecentVitals(): Flow<List<SyncedVitalEntity>>

    @Query("SELECT COALESCE(SUM(sampleCount), 0) FROM synced_batches WHERE healthConnectStatus = 'WRITTEN'")
    fun observeTotalWrittenSamples(): Flow<Int>

    @Query("SELECT COUNT(*) FROM synced_batches WHERE healthConnectStatus != 'WRITTEN'")
    fun observePendingBatchCount(): Flow<Int>

    @Query(
        "SELECT COUNT(*) FROM synced_vitals WHERE healthConnectStatus != 'WRITTEN' AND healthConnectStatus != 'FEATURE_UNSUPPORTED'"
    )
    fun observePendingVitalsCount(): Flow<Int>

    @Query("SELECT * FROM synced_batches WHERE healthConnectStatus != 'WRITTEN' ORDER BY receivedEpochMs ASC")
    suspend fun getUnwrittenBatches(): List<SyncedBatchEntity>

    @Query(
        "SELECT * FROM synced_vitals WHERE healthConnectStatus != 'WRITTEN' AND healthConnectStatus != 'FEATURE_UNSUPPORTED' ORDER BY timestampEpochMs ASC"
    )
    suspend fun getUnwrittenVitals(): List<SyncedVitalEntity>

    @Query(
        "UPDATE synced_batches SET healthConnectStatus = :status, errorMessage = :errorMessage WHERE batchId = :batchId"
    )
    suspend fun updateBatchStatus(batchId: String, status: String, errorMessage: String?)

    @Query(
        "UPDATE synced_vitals SET healthConnectStatus = :status, errorMessage = :errorMessage WHERE readingId = :readingId"
    )
    suspend fun updateVitalStatus(readingId: String, status: String, errorMessage: String?)
}

@Database(
    entities = [SyncedBatchEntity::class, StoredSampleEntity::class, SyncedVitalEntity::class],
    version = 2,
    exportSchema = false
)
abstract class PhoneHeartRateDatabase : RoomDatabase() {
    abstract fun dao(): PhoneHeartRateDao

    companion object {
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS synced_vitals (
                        readingId TEXT NOT NULL PRIMARY KEY,
                        batchId TEXT NOT NULL,
                        deviceModel TEXT NOT NULL,
                        metricType TEXT NOT NULL,
                        timestampEpochMs INTEGER NOT NULL,
                        endTimestampEpochMs INTEGER,
                        primaryValue REAL NOT NULL,
                        secondaryValue REAL,
                        sourceLabel TEXT NOT NULL,
                        healthConnectStatus TEXT NOT NULL,
                        errorMessage TEXT
                    )
                    """.trimIndent()
                )
            }
        }

        @Volatile
        private var instance: PhoneHeartRateDatabase? = null

        fun getInstance(context: Context): PhoneHeartRateDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    PhoneHeartRateDatabase::class.java,
                    "phone_heart_rate.db"
                )
                    .addMigrations(MIGRATION_1_2)
                    .build()
                    .also { instance = it }
            }
        }
    }
}
