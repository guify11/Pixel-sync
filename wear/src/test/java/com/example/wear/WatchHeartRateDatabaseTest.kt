package com.example.wear

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.wear.data.QueuedSampleEntity
import com.example.wear.data.WatchHeartRateDatabase
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class WatchHeartRateDatabaseTest {

    private lateinit var db: WatchHeartRateDatabase

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, WatchHeartRateDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `insert and acknowledge batch removes synced samples from queue`() = runTest {
        val dao = db.dao()
        dao.insertSamples(
            listOf(
                QueuedSampleEntity(timestampEpochMs = 1000L, bpm = 67.0, accuracyStatus = 3),
                QueuedSampleEntity(timestampEpochMs = 2000L, bpm = 69.0, accuracyStatus = 3)
            )
        )

        val pending = dao.getPendingSamples()
        assertEquals(2, pending.size)

        dao.markSamplesBatched(pending.map { it.id }, "batch-xyz")
        assertEquals(0, dao.getPendingCount())

        dao.deleteAcknowledgedSamples("batch-xyz")
        assertEquals(0, dao.getPendingCount())
    }
}
