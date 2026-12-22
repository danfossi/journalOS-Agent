package io.journalos.mobile.core.network

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

@Serializable
data class DataEnvelope<T>(
    val data: T,
)

@Serializable
data class ApiErrorEnvelope(
    val error: ApiErrorBody? = null,
    val message: String? = null,
)

@Serializable
data class ApiErrorBody(
    val code: String = "UNKNOWN_ERROR",
    val message: String = "Unexpected server error",
    @SerialName("missing_chunks")
    val missingChunks: List<Int> = emptyList(),
)

@Serializable
data class CompatibilityMeta(
    @SerialName("api_namespace")
    val apiNamespace: String = "/api/mobile-agent/v1",
    @SerialName("api_version")
    val apiVersion: String = "1.0",
    @SerialName("current_schema_version")
    val currentSchemaVersion: String = "1.0",
    @SerialName("supported_schema_versions")
    val supportedSchemaVersions: List<String> = listOf("1.0"),
    @SerialName("min_supported_android_sdk")
    val minSupportedAndroidSdk: Int = 29,
    @SerialName("max_batch_size")
    val maxBatchSize: Int = 500,
    @SerialName("max_media_chunk_bytes")
    val maxMediaChunkBytes: Int = 5_242_880,
    @SerialName("max_media_total_bytes")
    val maxMediaTotalBytes: Int = 104_857_600,
)

@Serializable
data class RegisterDeviceRequest(
    val email: String? = null,
    val password: String? = null,
    @SerialName("journal_id")
    val journalId: Int? = null,
    @SerialName("device_uid")
    val deviceUid: String,
    val name: String,
    val platform: String = "android",
    @SerialName("os_version")
    val osVersion: String? = null,
    @SerialName("app_version")
    val appVersion: String? = null,
    @SerialName("granted_capabilities")
    val grantedCapabilities: List<String> = emptyList(),
    @SerialName("requested_collectors")
    val requestedCollectors: List<String>? = null,
    @SerialName("ai_processing_consent")
    val aiProcessingConsent: Boolean = true,
)

@Serializable
data class RegisterDevicePayload(
    val device: MobileDeviceDto,
    val auth: DeviceAuthDto,
    val compatibility: CompatibilityMeta? = null,
)

@Serializable
data class DeviceAuthDto(
    @SerialName("token_type")
    val tokenType: String = "Bearer",
    @SerialName("device_token")
    val deviceToken: String,
    val abilities: List<String> = emptyList(),
)

@Serializable
data class CollectorRuleDto(
    val enabled: Boolean = true,
    @SerialName("updated_at")
    val updatedAt: String? = null,
)

@Serializable
data class SyncPolicyDto(
    @SerialName("sync_interval_minutes")
    val syncIntervalMinutes: Int = 15,
    @SerialName("wifi_only_media")
    val wifiOnlyMedia: Boolean = true,
    @SerialName("max_batch_size")
    val maxBatchSize: Int = 250,
    @SerialName("retry_backoff_seconds")
    val retryBackoffSeconds: List<Int> = listOf(5, 30, 120, 600),
)

@Serializable
data class MobileDeviceDto(
    val id: Int,
    @SerialName("journal_id")
    val journalId: Int,
    @SerialName("device_uid")
    val deviceUid: String,
    val name: String,
    val platform: String = "android",
    @SerialName("os_version")
    val osVersion: String? = null,
    @SerialName("app_version")
    val appVersion: String? = null,
    val status: String = "active",
    @SerialName("granted_capabilities")
    val grantedCapabilities: List<String> = emptyList(),
    @SerialName("configured_collectors")
    val configuredCollectors: Map<String, CollectorRuleDto> = emptyMap(),
    @SerialName("sync_config")
    val syncConfig: SyncPolicyDto? = null,
    @SerialName("ai_processing_consent")
    val aiProcessingConsent: Boolean = true,
    @SerialName("registered_at")
    val registeredAt: String? = null,
    @SerialName("last_synced_at")
    val lastSyncedAt: String? = null,
)

@Serializable
data class DeviceProfilePayload(
    val device: MobileDeviceDto,
    val compatibility: CompatibilityMeta? = null,
)

@Serializable
data class UpdateDeviceRequest(
    val name: String? = null,
    @SerialName("os_version")
    val osVersion: String? = null,
    @SerialName("app_version")
    val appVersion: String? = null,
    val status: String? = null,
    @SerialName("granted_capabilities")
    val grantedCapabilities: List<String>? = null,
    @SerialName("configured_collectors")
    val configuredCollectors: Map<String, CollectorRuleDto>? = null,
    @SerialName("ai_processing_consent")
    val aiProcessingConsent: Boolean? = null,
)

@Serializable
data class SyncConfigPayload(
    @SerialName("device_uid")
    val deviceUid: String,
    val status: String,
    @SerialName("sync_config")
    val syncConfig: SyncPolicyDto = SyncPolicyDto(),
    @SerialName("configured_collectors")
    val configuredCollectors: Map<String, CollectorRuleDto> = emptyMap(),
    val compatibility: CompatibilityMeta? = null,
)

@Serializable
data class MobileEvidenceRecord(
    @SerialName("event_id")
    val eventId: String,
    @SerialName("schema_version")
    val schemaVersion: String = "1.0",
    @SerialName("device_id")
    val deviceId: String? = null,
    @SerialName("collector_id")
    val collectorId: String,
    @SerialName("source_type")
    val sourceType: String? = null,
    @SerialName("source_id")
    val sourceId: String? = null,
    @SerialName("acquisition_method")
    val acquisitionMethod: String? = null,
    @SerialName("completeness_level")
    val completenessLevel: String = "complete",
    @SerialName("source_timestamp")
    val sourceTimestamp: String? = null,
    @SerialName("occurred_at")
    val occurredAt: String? = null,
    @SerialName("recorded_at")
    val recordedAt: String? = null,
    @SerialName("extracted_at")
    val extractedAt: String? = null,
    val timezone: String? = null,
    val payload: JsonObject,
    val metadata: JsonObject? = null,
    val confidence: Double? = null,
    @SerialName("extraction_method")
    val extractionMethod: String = "mobile_collector",
    @SerialName("evidence_reference")
    val evidenceReference: String? = null,
    @SerialName("inference_level")
    val inferenceLevel: String = "observed",
    @SerialName("verification_status")
    val verificationStatus: String = "unverified",
    @SerialName("content_hash")
    val contentHash: String? = null,
)

@Serializable
data class BatchSyncRequest(
    @SerialName("batch_uid")
    val batchUid: String,
    @SerialName("schema_version")
    val schemaVersion: String = "1.0",
    @SerialName("checkpoint_collector_id")
    val checkpointCollectorId: String? = null,
    @SerialName("checkpoint_cursor")
    val checkpointCursor: String? = null,
    val records: List<MobileEvidenceRecord>,
)

@Serializable
data class RejectedRecordDto(
    val index: Int? = null,
    @SerialName("event_id")
    val eventId: String? = null,
    val code: String = "VALIDATION_ERROR",
    val message: String = "Record rejected",
)

@Serializable
data class BatchSyncPayload(
    @SerialName("batch_uid")
    val batchUid: String,
    @SerialName("idempotent_replay")
    val idempotentReplay: Boolean = false,
    val status: String,
    @SerialName("submitted_count")
    val submittedCount: Int = 0,
    @SerialName("accepted_count")
    val acceptedCount: Int = 0,
    @SerialName("duplicate_count")
    val duplicateCount: Int = 0,
    @SerialName("rejected_count")
    val rejectedCount: Int = 0,
    @SerialName("processed_count")
    val processedCount: Int = 0,
    @SerialName("accepted_event_ids")
    val acceptedEventIds: List<String> = emptyList(),
    @SerialName("duplicate_event_ids")
    val duplicateEventIds: List<String> = emptyList(),
    @SerialName("rejected_records")
    val rejectedRecords: List<RejectedRecordDto> = emptyList(),
)

@Serializable
data class DiagnosticRequest(
    @SerialName("diagnostic_type")
    val diagnosticType: String,
    val severity: String = "info",
    @SerialName("collector_id")
    val collectorId: String? = null,
    val summary: String,
    val payload: JsonObject? = null,
    @SerialName("reported_at")
    val reportedAt: String? = null,
)

@Serializable
data class WebSessionRequest(
    val section: String = "today",
)

@Serializable
data class WebSessionPayload(
    @SerialName("login_url")
    val loginUrl: String,
    @SerialName("target_url")
    val targetUrl: String,
    @SerialName("journal_slug")
    val journalSlug: String,
    @SerialName("expires_at")
    val expiresAt: String? = null,
    val sections: Map<String, String> = emptyMap(),
)
