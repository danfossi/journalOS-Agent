package io.journalos.mobile.ui

import android.app.Application
import android.net.Uri
import android.os.Build
import android.webkit.CookieManager
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.journalos.mobile.BuildConfig
import io.journalos.mobile.JournalOsApplication
import io.journalos.mobile.collectors.CollectorCatalog
import io.journalos.mobile.collectors.TodayTelemetryHelper
import io.journalos.mobile.collectors.TodayTelemetrySnapshot
import io.journalos.mobile.collectors.WhatsAppExportImporter
import io.journalos.mobile.core.auth.CredentialStore
import io.journalos.mobile.core.auth.PairingSnapshot
import io.journalos.mobile.core.db.CollectorCheckpointEntity
import io.journalos.mobile.core.db.QueueStatusCounts
import io.journalos.mobile.core.db.SyncLogEntity
import io.journalos.mobile.core.network.ApiResult
import io.journalos.mobile.core.network.CollectorRuleDto
import io.journalos.mobile.core.network.RegisterDeviceRequest
import io.journalos.mobile.core.network.UpdateDeviceRequest
import io.journalos.mobile.core.network.WebSessionPayload
import io.journalos.mobile.sync.SyncScheduler
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class AgentViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as JournalOsApplication

    val pairingState: StateFlow<PairingSnapshot> = app.credentialStore.state

    val queueCounts: StateFlow<QueueStatusCounts> = app.database.pendingEvidenceDao()
        .observeCounts()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), QueueStatusCounts())

    val checkpoints: StateFlow<List<CollectorCheckpointEntity>> = app.database.checkpointDao()
        .observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val logs: StateFlow<List<SyncLogEntity>> = app.database.syncLogDao()
        .observeRecent(150)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val isSyncing: StateFlow<Boolean> = app.syncEngine.isSyncing
    val lastSyncSummary: StateFlow<String?> = app.syncEngine.lastSyncSummary

    private val _isBusyPairing = MutableStateFlow(false)
    val isBusyPairing: StateFlow<Boolean> = _isBusyPairing.asStateFlow()

    private val _bannerMessage = MutableStateFlow<String?>(null)
    val bannerMessage: StateFlow<String?> = _bannerMessage.asStateFlow()

    private val _collectorEnabledVersion = MutableStateFlow(0)
    val collectorEnabledVersion: StateFlow<Int> = _collectorEnabledVersion.asStateFlow()

    private val _todayTelemetry = MutableStateFlow(TodayTelemetryHelper.readSnapshot(application))
    val todayTelemetry: StateFlow<TodayTelemetrySnapshot> = _todayTelemetry.asStateFlow()

    private val _webSession = MutableStateFlow<WebSessionPayload?>(null)
    val webSession: StateFlow<WebSessionPayload?> = _webSession.asStateFlow()

    private val _isLoadingWebSession = MutableStateFlow(false)
    val isLoadingWebSession: StateFlow<Boolean> = _isLoadingWebSession.asStateFlow()

    private val _isTestingServer = MutableStateFlow(false)
    val isTestingServer: StateFlow<Boolean> = _isTestingServer.asStateFlow()

    private val _serverTestMessage = MutableStateFlow<String?>(null)
    val serverTestMessage: StateFlow<String?> = _serverTestMessage.asStateFlow()

    fun refreshTodayTelemetry() {
        _todayTelemetry.value = TodayTelemetryHelper.readSnapshot(app)
    }

    fun requestWebSession(section: String = "today", onLoaded: (String) -> Unit = {}) {
        viewModelScope.launch {
            _isLoadingWebSession.value = true
            try {
                when (val res = app.apiClient.createWebSession(section)) {
                    is ApiResult.Success -> {
                        _webSession.value = res.data
                        onLoaded(res.data.loginUrl)
                    }
                    is ApiResult.DeviceRevoked -> {
                        _bannerMessage.value = "Dispositivo revocato sul server."
                    }
                    is ApiResult.NetworkError -> {
                        _bannerMessage.value = "Server JournalOS non raggiungibile: ${res.message}"
                    }
                    else -> {
                        _bannerMessage.value = "Impossibile aprire la sessione JournalOS."
                    }
                }
            } finally {
                _isLoadingWebSession.value = false
            }
        }
    }

    fun dismissBanner() {
        _bannerMessage.value = null
    }

    fun isCollectorEnabled(collectorId: String): Boolean {
        return app.credentialStore.isCollectorEnabled(collectorId)
    }

    fun pairWithIssuedToken(rawServerUrl: String, token: String) {
        if (rawServerUrl.isBlank() || token.isBlank()) {
            _bannerMessage.value = "Inserisci URL del server JournalOS e Device Token."
            return
        }
        viewModelScope.launch {
            _isBusyPairing.value = true
            _bannerMessage.value = null
            try {
                when (val metaRes = app.apiClient.fetchMeta(rawServerUrl)) {
                    is ApiResult.Success -> {
                        if ("1.0" !in metaRes.data.supportedSchemaVersions &&
                            "mobile-evidence-v1" !in metaRes.data.supportedSchemaVersions
                        ) {
                            _bannerMessage.value = "Versione schema server non compatibile: ${metaRes.data.supportedSchemaVersions}"
                            return@launch
                        }
                    }
                    is ApiResult.NetworkError -> {
                        _bannerMessage.value = "Impossibile contattare il server: ${metaRes.message}"
                        return@launch
                    }
                    else -> Unit
                }

                when (val devRes = app.apiClient.verifyTokenAndFetchDevice(rawServerUrl, token)) {
                    is ApiResult.Success -> {
                        val dev = devRes.data.device
                        app.credentialStore.savePairing(
                            rawServerUrl = rawServerUrl,
                            token = token,
                            resolvedDeviceUid = dev.deviceUid,
                            resolvedDeviceName = dev.name,
                            journalId = dev.journalId,
                            aiConsent = dev.aiProcessingConsent,
                        )
                        if (dev.configuredCollectors.isNotEmpty()) {
                            app.credentialStore.applyServerCollectorMap(
                                dev.configuredCollectors.mapValues { it.value.enabled },
                            )
                        }
                        dev.syncConfig?.let {
                            app.credentialStore.updateSyncPolicy(
                                syncIntervalMinutes = it.syncIntervalMinutes,
                                maxBatchSize = it.maxBatchSize,
                                wifiOnlyMedia = it.wifiOnlyMedia,
                            )
                        }
                        _collectorEnabledVersion.value++
                        SyncScheduler.schedulePeriodic(app, app.credentialStore.state.value.syncIntervalMinutes)
                        app.syncEngine.log("INFO", "PAIRING", null, "Associato dispositivo ${dev.name} (${dev.deviceUid}) via token")
                        app.syncEngine.runFullCycle(trigger = "initial_pairing")
                    }
                    is ApiResult.DeviceRevoked -> {
                        _bannerMessage.value = "Questo token dispositivo risulta revocato sul server."
                    }
                    is ApiResult.Unauthorized -> {
                        _bannerMessage.value = "Token non valido (${devRes.code}): ${devRes.message}"
                    }
                    is ApiResult.HttpError -> {
                        _bannerMessage.value = "Errore HTTP ${devRes.httpCode}: ${devRes.message}"
                    }
                    is ApiResult.NetworkError -> {
                        _bannerMessage.value = "Errore di rete: ${devRes.message}"
                    }
                    is ApiResult.RateLimited -> {
                        _bannerMessage.value = "Troppe richieste (429), riprova tra ${devRes.retryAfterSeconds}s."
                    }
                }
            } finally {
                _isBusyPairing.value = false
            }
        }
    }

    fun pairWithAccountLogin(
        rawServerUrl: String,
        email: String,
        password: String,
        deviceName: String,
    ) {
        if (rawServerUrl.isBlank() || email.isBlank() || password.isBlank()) {
            _bannerMessage.value = "Compila URL server, email e password."
            return
        }
        viewModelScope.launch {
            _isBusyPairing.value = true
            _bannerMessage.value = null
            try {
                val request = RegisterDeviceRequest(
                    email = email.trim(),
                    password = password,
                    deviceUid = app.credentialStore.deviceUid,
                    name = deviceName.ifBlank { app.credentialStore.deviceName },
                    osVersion = "Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})",
                    appVersion = BuildConfig.VERSION_NAME,
                    grantedCapabilities = CollectorCatalog.grantedAndroidPermissions(app),
                    aiProcessingConsent = true,
                )

                when (val regRes = app.apiClient.registerDevice(rawServerUrl, request)) {
                    is ApiResult.Success -> {
                        val dev = regRes.data.device
                        val issuedToken = regRes.data.auth.deviceToken
                        app.credentialStore.savePairing(
                            rawServerUrl = rawServerUrl,
                            token = issuedToken,
                            resolvedDeviceUid = dev.deviceUid,
                            resolvedDeviceName = dev.name,
                            journalId = dev.journalId,
                            aiConsent = dev.aiProcessingConsent,
                        )
                        if (dev.configuredCollectors.isNotEmpty()) {
                            app.credentialStore.applyServerCollectorMap(
                                dev.configuredCollectors.mapValues { it.value.enabled },
                            )
                        }
                        _collectorEnabledVersion.value++
                        SyncScheduler.schedulePeriodic(app, app.credentialStore.state.value.syncIntervalMinutes)
                        app.syncEngine.log("INFO", "PAIRING", null, "Dispositivo registrato (${dev.deviceUid}) tramite login")
                        app.syncEngine.runFullCycle(trigger = "initial_registration")
                    }
                    is ApiResult.Unauthorized -> {
                        _bannerMessage.value = "Credenziali non valide: ${regRes.message}"
                    }
                    is ApiResult.HttpError -> {
                        _bannerMessage.value = "Registrazione fallita (${regRes.code}): ${regRes.message}"
                    }
                    is ApiResult.NetworkError -> {
                        _bannerMessage.value = "Errore di rete: ${regRes.message}"
                    }
                    else -> {
                        _bannerMessage.value = "Impossibile completare la registrazione."
                    }
                }
            } finally {
                _isBusyPairing.value = false
            }
        }
    }

    fun triggerManualSync() {
        viewModelScope.launch {
            app.syncEngine.runFullCycle(trigger = "manual_ui")
            refreshTodayTelemetry()
        }
    }

    fun toggleCollector(collectorId: String, enabled: Boolean) {
        app.credentialStore.setCollectorEnabled(collectorId, enabled)
        _collectorEnabledVersion.value++
        viewModelScope.launch {
            app.apiClient.updateCurrentDevice(
                UpdateDeviceRequest(
                    configuredCollectors = mapOf(collectorId to CollectorRuleDto(enabled = enabled)),
                    grantedCapabilities = CollectorCatalog.grantedAndroidPermissions(app),
                ),
            )
            app.syncEngine.log(
                "INFO",
                "COLLECTOR",
                collectorId,
                "Collector $collectorId ${if (enabled) "abilitato" else "disabilitato"}",
            )
        }
    }

    fun resetCollectorCursor(collectorId: String) {
        viewModelScope.launch {
            app.database.checkpointDao().resetCollector(collectorId)
            app.syncEngine.log("WARN", "COLLECTOR", collectorId, "Cursore checkpoint resettato per $collectorId (prossimo sync rieseguirà il backfill)")
            _bannerMessage.value = "Cursore di $collectorId azzerato."
        }
    }

    fun importWhatsAppUri(uri: Uri) {
        viewModelScope.launch {
            runCatching {
                val count = WhatsAppExportImporter.importFromUri(app, uri, app)
                _bannerMessage.value = "Importati $count messaggi WhatsApp in coda offline."
                if (app.credentialStore.isPaired && !app.credentialStore.isRevoked) {
                    app.syncEngine.runFullCycle(trigger = "whatsapp_export_share")
                }
            }.onFailure { err ->
                _bannerMessage.value = "Errore importazione WhatsApp: ${err.message}"
            }
        }
    }

    fun clearLogs() {
        viewModelScope.launch {
            app.database.syncLogDao().clearAll()
        }
    }

    fun clearSyncedLocalCache() {
        viewModelScope.launch {
            val removed = app.database.pendingEvidenceDao().clearAllSynced()
            _bannerMessage.value = "Rimossi $removed record già sincronizzati dalla cache locale."
        }
    }

    fun testServerConnection(hostOrUrl: String, port: String) {
        val targetUrl = CredentialStore.buildServerBaseUrl(hostOrUrl, port)
        if (targetUrl.isBlank()) {
            _serverTestMessage.value = "Inserisci un indirizzo server valido."
            return
        }
        viewModelScope.launch {
            _isTestingServer.value = true
            _serverTestMessage.value = null
            try {
                when (val res = app.apiClient.fetchMeta(targetUrl)) {
                    is ApiResult.Success -> {
                        _serverTestMessage.value = "Connessione riuscita a $targetUrl (API v${res.data.apiVersion})"
                    }
                    is ApiResult.NetworkError -> {
                        _serverTestMessage.value = "Errore di connessione verso $targetUrl: ${res.message}"
                    }
                    is ApiResult.HttpError -> {
                        _serverTestMessage.value = "Server raggiungibile ma HTTP ${res.httpCode}: ${res.message}"
                    }
                    else -> {
                        _serverTestMessage.value = "Risposta inattesa dal server $targetUrl"
                    }
                }
            } finally {
                _isTestingServer.value = false
            }
        }
    }

    fun saveServerEndpoint(hostOrUrl: String, port: String) {
        val targetUrl = CredentialStore.buildServerBaseUrl(hostOrUrl, port)
        if (targetUrl.isBlank()) {
            _bannerMessage.value = "Inserisci un URL/IP server valido."
            return
        }
        viewModelScope.launch {
            _isBusyPairing.value = true
            _serverTestMessage.value = null
            try {
                val prevUrl = app.credentialStore.serverBaseUrl
                app.credentialStore.updateServerEndpoint(hostOrUrl, port)
                _webSession.value = null
                runCatching { CookieManager.getInstance().removeAllCookies(null) }

                val currentToken = app.credentialStore.deviceToken
                if (currentToken.isNullOrBlank()) {
                    _bannerMessage.value = "Indirizzo server aggiornato a $targetUrl. Effettua il collegamento."
                    return@launch
                }

                when (val devRes = app.apiClient.verifyTokenAndFetchDevice(targetUrl, currentToken)) {
                    is ApiResult.Success -> {
                        val dev = devRes.data.device
                        app.credentialStore.savePairing(
                            rawServerUrl = targetUrl,
                            token = currentToken,
                            resolvedDeviceUid = dev.deviceUid,
                            resolvedDeviceName = dev.name,
                            journalId = dev.journalId,
                            aiConsent = dev.aiProcessingConsent,
                        )
                        SyncScheduler.schedulePeriodic(app, app.credentialStore.state.value.syncIntervalMinutes)
                        _bannerMessage.value = "Server aggiornato e connesso: $targetUrl (Journal #${dev.journalId})"
                        app.syncEngine.log("INFO", "SETTINGS", null, "Endpoint server aggiornato: $prevUrl -> $targetUrl")
                    }
                    is ApiResult.Unauthorized, is ApiResult.DeviceRevoked -> {
                        SyncScheduler.cancelAll(app)
                        app.credentialStore.setDisconnected(true)
                        _bannerMessage.value = "Server impostato su $targetUrl. Il vecchio token non è valido su questo server: ricollegati qui sotto."
                        app.syncEngine.log("WARN", "SETTINGS", null, "Cambio server a $targetUrl: token precedente non valido, sync in pausa")
                    }
                    is ApiResult.NetworkError -> {
                        _bannerMessage.value = "Indirizzo salvato ($targetUrl), ma server non raggiungibile ora: ${devRes.message}"
                    }
                    else -> {
                        _bannerMessage.value = "Indirizzo salvato su $targetUrl."
                    }
                }
            } finally {
                _isBusyPairing.value = false
            }
        }
    }

    fun disconnectServer() {
        SyncScheduler.cancelAll(app)
        app.credentialStore.setDisconnected(true)
        _webSession.value = null
        runCatching { CookieManager.getInstance().removeAllCookies(null) }
        viewModelScope.launch {
            app.syncEngine.log("WARN", "SETTINGS", null, "Scollegato temporaneamente dal server ${app.credentialStore.serverBaseUrl} (coda locale preservata)")
        }
        _bannerMessage.value = "Scollegato dal server. Sync in pausa (coda locale e configurazione salvate)."
    }

    fun reconnectServer() {
        val targetUrl = app.credentialStore.serverBaseUrl
        val token = app.credentialStore.deviceToken
        if (targetUrl.isBlank() || token.isNullOrBlank()) {
            _bannerMessage.value = "Configura URL server e credenziali per collegarti."
            return
        }
        viewModelScope.launch {
            _isBusyPairing.value = true
            try {
                when (val devRes = app.apiClient.verifyTokenAndFetchDevice(targetUrl, token)) {
                    is ApiResult.Success -> {
                        val dev = devRes.data.device
                        app.credentialStore.savePairing(
                            rawServerUrl = targetUrl,
                            token = token,
                            resolvedDeviceUid = dev.deviceUid,
                            resolvedDeviceName = dev.name,
                            journalId = dev.journalId,
                            aiConsent = dev.aiProcessingConsent,
                        )
                        SyncScheduler.schedulePeriodic(app, app.credentialStore.state.value.syncIntervalMinutes)
                        _bannerMessage.value = "Ricollegato a $targetUrl."
                        app.syncEngine.log("INFO", "SETTINGS", null, "Ricollegato al server $targetUrl")
                        app.syncEngine.runFullCycle(trigger = "reconnect")
                    }
                    is ApiResult.DeviceRevoked -> {
                        app.credentialStore.markRevoked(true)
                        _bannerMessage.value = "Token revocato sul server. Esegui una nuova associazione."
                    }
                    is ApiResult.Unauthorized -> {
                        _bannerMessage.value = "Token non accettato da $targetUrl. Inserisci nuove credenziali qui sotto."
                    }
                    is ApiResult.NetworkError -> {
                        _bannerMessage.value = "Impossibile ricollegarsi a $targetUrl: ${devRes.message}"
                    }
                    else -> {
                        _bannerMessage.value = "Riconnessione fallita verso $targetUrl."
                    }
                }
            } finally {
                _isBusyPairing.value = false
            }
        }
    }

    fun unpairDevice() {
        viewModelScope.launch {
            runCatching { app.apiClient.revokeSelf() }
            SyncScheduler.cancelAll(app)
            _webSession.value = null
            runCatching { CookieManager.getInstance().removeAllCookies(null) }
            app.credentialStore.clearPairing()
            app.syncEngine.log("WARN", "PAIRING", null, "Dispositivo revocato e scollegato dall'utente")
        }
    }
}
