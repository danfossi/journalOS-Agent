package io.journalos.mobile.sync

import android.content.Context
import io.journalos.mobile.collectors.ActivityRecognitionCollector
import io.journalos.mobile.collectors.AppUsageCollector
import io.journalos.mobile.collectors.CalendarCollector
import io.journalos.mobile.collectors.CallLogCollector
import io.journalos.mobile.collectors.DeviceRoutineCollector
import io.journalos.mobile.collectors.EvidenceCollector
import io.journalos.mobile.collectors.HealthConnectCollector
import io.journalos.mobile.collectors.LocationCollector
import io.journalos.mobile.collectors.PersonalMediaCollector
import io.journalos.mobile.collectors.SmsCollector
import io.journalos.mobile.collectors.StepsAndPedometerCollector
import io.journalos.mobile.collectors.WeatherContextCollector
import io.journalos.mobile.collectors.WifiAndBluetoothContextCollector
import io.journalos.mobile.core.auth.CredentialStore
import io.journalos.mobile.core.crypto.HashingUtils
import io.journalos.mobile.core.db.AppDatabase
import io.journalos.mobile.core.db.CollectorCheckpointEntity
import io.journalos.mobile.core.db.PendingEvidenceEntity
import io.journalos.mobile.core.db.SyncLogEntity
import io.journalos.mobile.core.network.ApiResult
import io.journalos.mobile.core.network.BatchSyncRequest
import io.journalos.mobile.core.network.DiagnosticRequest
import io.journalos.mobile.core.network.MobileAgentApiClient
import io.journalos.mobile.core.network.MobileEvidenceRecord
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject

enum class SyncOutcome {
    SUCCESS,
    TRANSIENT_RETRY,
    SKIPPED_UNPAIRED,
    HALTED_REVOKED,
}

class SyncEngine(
    private val appContext: Context,
    private val credentialStore: CredentialStore,
    private val database: AppDatabase,
    private val apiClient: MobileAgentApiClient,
) {
    private val syncMutex = Mutex()

    private val _isSyncing = MutableStateFlow(false)
    val isSyncing: StateFlow<Boolean> = _isSyncing.asStateFlow()

    private val _lastSyncSummary = MutableStateFlow<String?>(null)
    val lastSyncSummary: StateFlow<String?> = _lastSyncSummary.asStateFlow()

    val pollingCollectors: List<EvidenceCollector> = listOf(
        LocationCollector(),
        WeatherContextCollector(),
        StepsAndPedometerCollector(),
        ActivityRecognitionCollector(),
        DeviceRoutineCollector(),
        AppUsageCollector(),
        WifiAndBluetoothContextCollector(),
        HealthConnectCollector(),
        CalendarCollector(),
        SmsCollector(),
        CallLogCollector(),
        PersonalMediaCollector(),
    )

    suspend fun runFullCycle(trigger: String = "manual"): SyncOutcome = syncMutex.withLock {
        if (!credentialStore.isPaired) {
            return@withLock SyncOutcome.SKIPPED_UNPAIRED
        }
        if (credentialStore.isRevoked) {
            return@withLock SyncOutcome.HALTED_REVOKED
        }

        _isSyncing.value = true
        try {
            log("INFO", "SYNC", null, "Avvio ciclo sync (trigger=$trigger)")

            // 1. Refresh server sync policy & collector toggles
            when (val cfgRes = apiClient.fetchSyncConfig()) {
                is ApiResult.Success -> {
                    val data = cfgRes.data
                    if (data.status == "revoked") {
                        handleRevocation("Stato dispositivo revocato dal server")
                        return@withLock SyncOutcome.HALTED_REVOKED
                    }
                    credentialStore.updateSyncPolicy(
                        syncIntervalMinutes = data.syncConfig.syncIntervalMinutes,
                        maxBatchSize = data.syncConfig.maxBatchSize,
                        wifiOnlyMedia = data.syncConfig.wifiOnlyMedia,
                    )
                    if (data.configuredCollectors.isNotEmpty()) {
                        credentialStore.applyServerCollectorMap(
                            data.configuredCollectors.mapValues { it.value.enabled },
                        )
                    }
                }
                is ApiResult.DeviceRevoked -> {
                    handleRevocation(cfgRes.message)
                    return@withLock SyncOutcome.HALTED_REVOKED
                }
                is ApiResult.Unauthorized -> {
                    log("ERROR", "SYNC", null, "Token non autorizzato (${cfgRes.code}): ${cfgRes.message}")
                }
                is ApiResult.NetworkError -> {
                    log("WARN", "SYNC", null, "Server offline durante config check, procedo con raccolta locale offline: ${cfgRes.message}")
                }
                else -> Unit
            }

            // 2. Run incremental local collectors into Room offline queue
            var newlyQueuedTotal = 0
            for (collector in pollingCollectors) {
                val cid = collector.spec.id
                if (!credentialStore.isCollectorEnabled(cid)) continue
                if (!collector.hasPermission(appContext)) continue

                val existingCp = database.checkpointDao().getByCollector(cid)
                runCatching {
                    val result = collector.collectIncremental(appContext, existingCp?.cursorToken)
                    var insertedCount = 0
                    val evidenceDao = database.pendingEvidenceDao()

                    for (item in result.items) {
                        if (!evidenceDao.existsByContentHash(item.collectorId, item.contentHash)) {
                            if (evidenceDao.insertIgnore(item) != -1L) {
                                insertedCount++
                            }
                        }
                    }

                    newlyQueuedTotal += insertedCount
                    val lastItem = result.items.lastOrNull()
                    database.checkpointDao().upsert(
                        CollectorCheckpointEntity(
                            collectorId = cid,
                            cursorToken = result.nextCursor ?: existingCp?.cursorToken,
                            lastEventId = lastItem?.eventId ?: existingCp?.lastEventId,
                            lastOccurredAt = lastItem?.occurredAt ?: existingCp?.lastOccurredAt,
                            lastRunAtMs = System.currentTimeMillis(),
                            totalCollected = (existingCp?.totalCollected ?: 0L) + insertedCount,
                            totalSynced = existingCp?.totalSynced ?: 0L,
                            lastStatus = "OK (+$insertedCount)",
                        ),
                    )
                    if (insertedCount > 0) {
                        log("INFO", "COLLECTOR", cid, "${result.summary} -> +$insertedCount nuovi in coda")
                    }
                }.onFailure { err ->
                    database.checkpointDao().upsert(
                        (existingCp ?: CollectorCheckpointEntity(collectorId = cid)).copy(
                            lastRunAtMs = System.currentTimeMillis(),
                            lastStatus = "ERRORE: ${err.message?.take(60)}",
                        ),
                    )
                    log("ERROR", "COLLECTOR", cid, "Errore raccolta $cid: ${err.message}")
                }
            }

            // 3. Upload pending batches to /api/mobile-agent/v1/sync/batches
            val batchSize = credentialStore.state.value.maxBatchSize.coerceIn(20, 500)
            var totalUploaded = 0
            var totalQuarantined = 0
            var maxLoops = 20

            while (maxLoops-- > 0) {
                val pending = database.pendingEvidenceDao().nextPendingBatch(batchSize)
                if (pending.isEmpty()) break

                val batchUid = buildDeterministicBatchUid(pending)
                val wireRecords = pending.mapNotNull { entityToWireRecord(it) }
                if (wireRecords.isEmpty()) break

                val request = BatchSyncRequest(
                    batchUid = batchUid,
                    schemaVersion = "1.0",
                    records = wireRecords,
                )

                when (val res = apiClient.submitBatch(request)) {
                    is ApiResult.Success -> {
                        val payload = res.data
                        val doneIds = (payload.acceptedEventIds + payload.duplicateEventIds).distinct()
                        if (doneIds.isNotEmpty()) {
                            database.pendingEvidenceDao().markSynced(doneIds)
                            totalUploaded += doneIds.size

                            // Credit per-collector synced totals
                            val doneSet = doneIds.toHashSet()
                            pending.filter { it.eventId in doneSet }
                                .groupingBy { it.collectorId }
                                .eachCount()
                                .forEach { (cid, cnt) ->
                                    database.checkpointDao().incrementSynced(cid, cnt)
                                }
                        }

                        if (payload.rejectedRecords.isNotEmpty()) {
                            payload.rejectedRecords.forEach { rej ->
                                val targetId = rej.eventId
                                    ?: rej.index?.let { pending.getOrNull(it)?.eventId }
                                if (targetId != null) {
                                    database.pendingEvidenceDao().markQuarantined(
                                        targetId,
                                        "${rej.code}: ${rej.message}",
                                    )
                                    totalQuarantined++
                                }
                            }
                            apiClient.reportDiagnostic(
                                DiagnosticRequest(
                                    diagnosticType = "sync_failure",
                                    severity = "warning",
                                    summary = "Batch $batchUid parziale: ${payload.rejectedCount} record rifiutati",
                                ),
                            )
                        }

                        log(
                            level = if (payload.rejectedCount > 0) "WARN" else "INFO",
                            category = "SYNC",
                            collectorId = null,
                            message = "Batch $batchUid: accettati=${payload.acceptedCount}, duplicati=${payload.duplicateCount}, rifiutati=${payload.rejectedCount}",
                        )
                    }
                    is ApiResult.DeviceRevoked -> {
                        handleRevocation(res.message)
                        return@withLock SyncOutcome.HALTED_REVOKED
                    }
                    is ApiResult.RateLimited -> {
                        val ids = pending.map { it.eventId }
                        database.pendingEvidenceDao().recordRetry(ids, "HTTP 429 Retry-After ${res.retryAfterSeconds}s")
                        log("WARN", "SYNC", null, "Rate limit 429 dal server, riprovo al prossimo ciclo")
                        return@withLock SyncOutcome.TRANSIENT_RETRY
                    }
                    is ApiResult.NetworkError -> {
                        val ids = pending.map { it.eventId }
                        database.pendingEvidenceDao().recordRetry(ids, res.message)
                        log("WARN", "SYNC", null, "Rete non raggiungibile (${res.message}); ${pending.size} record restano al sicuro in coda Room")
                        return@withLock SyncOutcome.TRANSIENT_RETRY
                    }
                    is ApiResult.Unauthorized -> {
                        log("ERROR", "SYNC", null, "Autenticazione rifiutata (${res.code}): ${res.message}")
                        return@withLock SyncOutcome.TRANSIENT_RETRY
                    }
                    is ApiResult.HttpError -> {
                        val ids = pending.map { it.eventId }
                        database.pendingEvidenceDao().recordRetry(ids, "${res.code}: ${res.message}")
                        log("ERROR", "SYNC", null, "Errore server HTTP ${res.httpCode} (${res.code}): ${res.message}")
                        return@withLock SyncOutcome.TRANSIENT_RETRY
                    }
                }
            }

            // 4. Prune synced items older than 7 days & trim logs
            val sevenDaysAgo = System.currentTimeMillis() - (7L * 24L * 3600L * 1000L)
            database.pendingEvidenceDao().pruneSyncedBefore(sevenDaysAgo)
            database.syncLogDao().trimToLatest(500)

            val summary = "Raccolti +$newlyQueuedTotal | Inviati $totalUploaded" +
                if (totalQuarantined > 0) " | Quarantena $totalQuarantined" else ""
            _lastSyncSummary.value = summary
            log("INFO", "SYNC", null, "Ciclo completato ($summary)")
            SyncOutcome.SUCCESS
        } finally {
            _isSyncing.value = false
        }
    }

    private suspend fun handleRevocation(reason: String) {
        credentialStore.markRevoked(true)
        SyncScheduler.cancelAll(appContext)
        log("ERROR", "REVOCATION", null, "DISPOSITIVO REVOCATO: $reason. Tutti i worker in background sono stati fermati.")
    }

    private fun buildDeterministicBatchUid(items: List<PendingEvidenceEntity>): String {
        val devSuffix = credentialStore.deviceUid.takeLast(8)
        val joinedIds = items.joinToString(",") { it.eventId }
        val digest = HashingUtils.sha256Hex(joinedIds).take(16)
        return "batch-$devSuffix-$digest"
    }

    private fun entityToWireRecord(entity: PendingEvidenceEntity): MobileEvidenceRecord? {
        val payloadObj = runCatching {
            apiClient.json.decodeFromString<JsonObject>(entity.payloadJson)
        }.getOrNull() ?: return null

        return MobileEvidenceRecord(
            eventId = entity.eventId,
            schemaVersion = "1.0",
            deviceId = credentialStore.deviceUid,
            collectorId = entity.collectorId,
            sourceType = entity.sourceType,
            sourceId = entity.sourceId,
            acquisitionMethod = entity.acquisitionMethod,
            completenessLevel = entity.completenessLevel,
            sourceTimestamp = entity.sourceTimestamp,
            occurredAt = entity.occurredAt,
            recordedAt = entity.recordedAt,
            timezone = entity.timezone,
            payload = payloadObj,
            confidence = entity.confidence,
            inferenceLevel = entity.inferenceLevel,
            verificationStatus = entity.verificationStatus,
            contentHash = entity.contentHash,
        )
    }

    suspend fun log(
        level: String,
        category: String,
        collectorId: String?,
        message: String,
        details: String? = null,
    ) {
        database.syncLogDao().insert(
            SyncLogEntity(
                level = level,
                category = category,
                collectorId = collectorId,
                message = message,
                details = details,
            ),
        )
    }
}
