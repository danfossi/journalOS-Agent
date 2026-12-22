package io.journalos.mobile.core.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

object SyncState {
    const val PENDING = "PENDING"
    const val SYNCED = "SYNCED"
    const val QUARANTINED = "QUARANTINED"
}

@Entity(
    tableName = "pending_evidence",
    indices = [
        Index(value = ["sync_state", "created_at_ms"]),
        Index(value = ["collector_id", "content_hash"]),
    ],
)
data class PendingEvidenceEntity(
    @PrimaryKey
    @ColumnInfo(name = "event_id")
    val eventId: String,

    @ColumnInfo(name = "collector_id")
    val collectorId: String,

    @ColumnInfo(name = "source_type")
    val sourceType: String,

    @ColumnInfo(name = "source_id")
    val sourceId: String,

    @ColumnInfo(name = "acquisition_method")
    val acquisitionMethod: String,

    @ColumnInfo(name = "completeness_level")
    val completenessLevel: String = "complete",

    @ColumnInfo(name = "inference_level")
    val inferenceLevel: String = "observed",

    @ColumnInfo(name = "verification_status")
    val verificationStatus: String = "unverified",

    @ColumnInfo(name = "confidence")
    val confidence: Double = 0.95,

    @ColumnInfo(name = "occurred_at")
    val occurredAt: String?,

    @ColumnInfo(name = "source_timestamp")
    val sourceTimestamp: String?,

    @ColumnInfo(name = "recorded_at")
    val recordedAt: String,

    @ColumnInfo(name = "timezone")
    val timezone: String,

    @ColumnInfo(name = "payload_json")
    val payloadJson: String,

    @ColumnInfo(name = "content_hash")
    val contentHash: String,

    @ColumnInfo(name = "sync_state")
    val syncState: String = SyncState.PENDING,

    @ColumnInfo(name = "retry_count")
    val retryCount: Int = 0,

    @ColumnInfo(name = "last_error")
    val lastError: String? = null,

    @ColumnInfo(name = "created_at_ms")
    val createdAtMs: Long = System.currentTimeMillis(),
)

@Entity(tableName = "collector_checkpoints")
data class CollectorCheckpointEntity(
    @PrimaryKey
    @ColumnInfo(name = "collector_id")
    val collectorId: String,

    @ColumnInfo(name = "cursor_token")
    val cursorToken: String? = null,

    @ColumnInfo(name = "last_event_id")
    val lastEventId: String? = null,

    @ColumnInfo(name = "last_occurred_at")
    val lastOccurredAt: String? = null,

    @ColumnInfo(name = "last_run_at_ms")
    val lastRunAtMs: Long? = null,

    @ColumnInfo(name = "total_collected")
    val totalCollected: Long = 0L,

    @ColumnInfo(name = "total_synced")
    val totalSynced: Long = 0L,

    @ColumnInfo(name = "last_status")
    val lastStatus: String = "IDLE",
)

@Entity(
    tableName = "sync_logs",
    indices = [Index(value = ["timestamp_ms"])],
)
data class SyncLogEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,

    @ColumnInfo(name = "timestamp_ms")
    val timestampMs: Long = System.currentTimeMillis(),

    @ColumnInfo(name = "level")
    val level: String = "INFO",

    @ColumnInfo(name = "category")
    val category: String = "SYNC",

    @ColumnInfo(name = "collector_id")
    val collectorId: String? = null,

    @ColumnInfo(name = "message")
    val message: String,

    @ColumnInfo(name = "details")
    val details: String? = null,
)

data class QueueStatusCounts(
    @ColumnInfo(name = "pending_count")
    val pendingCount: Int = 0,
    @ColumnInfo(name = "synced_count")
    val syncedCount: Int = 0,
    @ColumnInfo(name = "quarantined_count")
    val quarantinedCount: Int = 0,
)
