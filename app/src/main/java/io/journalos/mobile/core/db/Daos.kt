package io.journalos.mobile.core.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface PendingEvidenceDao {

    @Query(
        """
        SELECT
            COALESCE(SUM(CASE WHEN sync_state = 'PENDING' THEN 1 ELSE 0 END), 0) AS pending_count,
            COALESCE(SUM(CASE WHEN sync_state = 'SYNCED' THEN 1 ELSE 0 END), 0) AS synced_count,
            COALESCE(SUM(CASE WHEN sync_state = 'QUARANTINED' THEN 1 ELSE 0 END), 0) AS quarantined_count
        FROM pending_evidence
        """,
    )
    fun observeCounts(): Flow<QueueStatusCounts>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnore(item: PendingEvidenceEntity): Long

    @Query("SELECT EXISTS(SELECT 1 FROM pending_evidence WHERE collector_id = :collectorId AND content_hash = :contentHash)")
    suspend fun existsByContentHash(collectorId: String, contentHash: String): Boolean

    @Query(
        """
        SELECT * FROM pending_evidence
        WHERE sync_state = 'PENDING'
        ORDER BY created_at_ms ASC
        LIMIT :limit
        """,
    )
    suspend fun nextPendingBatch(limit: Int): List<PendingEvidenceEntity>

    @Query("UPDATE pending_evidence SET sync_state = 'SYNCED', last_error = NULL WHERE event_id IN (:eventIds)")
    suspend fun markSynced(eventIds: List<String>)

    @Query("UPDATE pending_evidence SET sync_state = 'QUARANTINED', last_error = :errorMessage WHERE event_id = :eventId")
    suspend fun markQuarantined(eventId: String, errorMessage: String)

    @Query("UPDATE pending_evidence SET retry_count = retry_count + 1, last_error = :errorMessage WHERE event_id IN (:eventIds)")
    suspend fun recordRetry(eventIds: List<String>, errorMessage: String)

    @Query("DELETE FROM pending_evidence WHERE sync_state = 'SYNCED' AND created_at_ms < :olderThanMs")
    suspend fun pruneSyncedBefore(olderThanMs: Long): Int

    @Query("DELETE FROM pending_evidence WHERE sync_state = 'SYNCED'")
    suspend fun clearAllSynced(): Int
}

@Dao
interface CheckpointDao {

    @Query("SELECT * FROM collector_checkpoints ORDER BY collector_id ASC")
    fun observeAll(): Flow<List<CollectorCheckpointEntity>>

    @Query("SELECT * FROM collector_checkpoints WHERE collector_id = :collectorId LIMIT 1")
    suspend fun getByCollector(collectorId: String): CollectorCheckpointEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(checkpoint: CollectorCheckpointEntity)

    @Query(
        """
        UPDATE collector_checkpoints
        SET total_synced = total_synced + :delta
        WHERE collector_id = :collectorId
        """,
    )
    suspend fun incrementSynced(collectorId: String, delta: Int)

    @Query("DELETE FROM collector_checkpoints WHERE collector_id = :collectorId")
    suspend fun resetCollector(collectorId: String)
}

@Dao
interface SyncLogDao {

    @Query("SELECT * FROM sync_logs ORDER BY timestamp_ms DESC, id DESC LIMIT :limit")
    fun observeRecent(limit: Int = 150): Flow<List<SyncLogEntity>>

    @Insert
    suspend fun insert(entry: SyncLogEntity)

    @Query(
        """
        DELETE FROM sync_logs
        WHERE id NOT IN (
            SELECT id FROM sync_logs ORDER BY timestamp_ms DESC, id DESC LIMIT :keepCount
        )
        """,
    )
    suspend fun trimToLatest(keepCount: Int = 500)

    @Query("DELETE FROM sync_logs")
    suspend fun clearAll()
}
