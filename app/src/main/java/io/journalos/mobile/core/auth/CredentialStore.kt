package io.journalos.mobile.core.auth

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

data class PairingSnapshot(
    val isPaired: Boolean,
    val isRevoked: Boolean,
    val isDisconnected: Boolean,
    val serverBaseUrl: String,
    val apiBaseUrl: String,
    val savedServers: List<String>,
    val deviceUid: String,
    val deviceName: String,
    val journalId: Int?,
    val syncIntervalMinutes: Int,
    val maxBatchSize: Int,
    val wifiOnlyMedia: Boolean,
    val aiProcessingConsent: Boolean,
)

class CredentialStore(context: Context) {

    private val prefs: SharedPreferences = createSecurePrefs(context.applicationContext)

    private val _state = MutableStateFlow(readSnapshot())
    val state: StateFlow<PairingSnapshot> = _state.asStateFlow()

    val deviceToken: String?
        get() = prefs.getString(KEY_DEVICE_TOKEN, null)?.takeIf { it.isNotBlank() }

    val isPaired: Boolean
        get() = deviceToken != null && apiBaseUrl.isNotBlank()

    val isRevoked: Boolean
        get() = prefs.getBoolean(KEY_IS_REVOKED, false)

    val isDisconnected: Boolean
        get() = prefs.getBoolean(KEY_IS_DISCONNECTED, false)

    val serverBaseUrl: String
        get() = prefs.getString(KEY_SERVER_BASE_URL, "").orEmpty()

    val savedServers: List<String>
        get() {
            val raw = prefs.getString(KEY_SAVED_SERVERS, "").orEmpty()
            return raw.split("\n")
                .map { normalizeRootUrl(it) }
                .filter { it.isNotBlank() }
                .distinct()
                .take(8)
        }

    val apiBaseUrl: String
        get() = normalizeApiBaseUrl(serverBaseUrl)

    val deviceUid: String
        get() {
            val existing = prefs.getString(KEY_DEVICE_UID, null)
            if (!existing.isNullOrBlank()) return existing
            val generated = "and-${UUID.randomUUID()}"
            prefs.edit().putString(KEY_DEVICE_UID, generated).apply()
            return generated
        }

    val deviceName: String
        get() = prefs.getString(KEY_DEVICE_NAME, null)
            ?.takeIf { it.isNotBlank() }
            ?: "${Build.MANUFACTURER.replaceFirstChar { it.uppercase() }} ${Build.MODEL}".trim()

    fun savePairing(
        rawServerUrl: String,
        token: String,
        resolvedDeviceUid: String? = null,
        resolvedDeviceName: String? = null,
        journalId: Int? = null,
        aiConsent: Boolean = true,
    ) {
        val cleanRoot = normalizeRootUrl(rawServerUrl)
        val updatedServers = (listOf(cleanRoot) + savedServers).distinct().take(8)
        prefs.edit().apply {
            putString(KEY_SERVER_BASE_URL, cleanRoot)
            putString(KEY_SAVED_SERVERS, updatedServers.joinToString("\n"))
            putString(KEY_DEVICE_TOKEN, token.trim())
            if (!resolvedDeviceUid.isNullOrBlank()) {
                putString(KEY_DEVICE_UID, resolvedDeviceUid.trim())
            }
            if (!resolvedDeviceName.isNullOrBlank()) {
                putString(KEY_DEVICE_NAME, resolvedDeviceName.trim())
            }
            if (journalId != null) {
                putInt(KEY_JOURNAL_ID, journalId)
            }
            putBoolean(KEY_AI_CONSENT, aiConsent)
            putBoolean(KEY_IS_REVOKED, false)
            putBoolean(KEY_IS_DISCONNECTED, false)
        }.apply()
        refreshState()
    }

    fun updateServerEndpoint(hostOrUrl: String, portInput: String): String {
        val cleanRoot = buildServerBaseUrl(hostOrUrl, portInput)
        val updatedServers = if (cleanRoot.isNotBlank()) {
            (listOf(cleanRoot) + savedServers).distinct().take(8)
        } else {
            savedServers
        }
        prefs.edit()
            .putString(KEY_SERVER_BASE_URL, cleanRoot)
            .putString(KEY_SAVED_SERVERS, updatedServers.joinToString("\n"))
            .putBoolean(KEY_IS_REVOKED, false)
            .apply()
        refreshState()
        return cleanRoot
    }

    fun setDisconnected(disconnected: Boolean) {
        prefs.edit().putBoolean(KEY_IS_DISCONNECTED, disconnected).apply()
        refreshState()
    }

    fun updateToken(newToken: String) {
        prefs.edit()
            .putString(KEY_DEVICE_TOKEN, newToken.trim())
            .putBoolean(KEY_IS_REVOKED, false)
            .apply()
        refreshState()
    }

    fun markRevoked(revoked: Boolean = true) {
        prefs.edit().putBoolean(KEY_IS_REVOKED, revoked).apply()
        refreshState()
    }

    fun clearPairing() {
        prefs.edit()
            .remove(KEY_DEVICE_TOKEN)
            .remove(KEY_JOURNAL_ID)
            .putBoolean(KEY_IS_REVOKED, false)
            .putBoolean(KEY_IS_DISCONNECTED, false)
            .apply()
        refreshState()
    }

    fun updateSyncPolicy(
        syncIntervalMinutes: Int,
        maxBatchSize: Int,
        wifiOnlyMedia: Boolean,
    ) {
        prefs.edit()
            .putInt(KEY_SYNC_INTERVAL_MIN, syncIntervalMinutes.coerceIn(15, 1440))
            .putInt(KEY_MAX_BATCH_SIZE, maxBatchSize.coerceIn(10, 500))
            .putBoolean(KEY_WIFI_ONLY_MEDIA, wifiOnlyMedia)
            .apply()
        refreshState()
    }

    fun isCollectorEnabled(collectorId: String): Boolean {
        return prefs.getBoolean("$PREFIX_COLLECTOR$collectorId", true)
    }

    fun setCollectorEnabled(collectorId: String, enabled: Boolean) {
        prefs.edit().putBoolean("$PREFIX_COLLECTOR$collectorId", enabled).apply()
    }

    fun applyServerCollectorMap(serverMap: Map<String, Boolean>) {
        val editor = prefs.edit()
        serverMap.forEach { (collectorId, enabled) ->
            editor.putBoolean("$PREFIX_COLLECTOR$collectorId", enabled)
        }
        editor.apply()
    }

    private fun refreshState() {
        _state.value = readSnapshot()
    }

    private fun readSnapshot(): PairingSnapshot {
        val rawUrl = prefs.getString(KEY_SERVER_BASE_URL, "").orEmpty()
        val token = prefs.getString(KEY_DEVICE_TOKEN, null)?.takeIf { it.isNotBlank() }
        val jId = if (prefs.contains(KEY_JOURNAL_ID)) prefs.getInt(KEY_JOURNAL_ID, 0).takeIf { it > 0 } else null
        return PairingSnapshot(
            isPaired = token != null && rawUrl.isNotBlank(),
            isRevoked = prefs.getBoolean(KEY_IS_REVOKED, false),
            isDisconnected = prefs.getBoolean(KEY_IS_DISCONNECTED, false),
            serverBaseUrl = rawUrl,
            apiBaseUrl = normalizeApiBaseUrl(rawUrl),
            savedServers = savedServers,
            deviceUid = deviceUid,
            deviceName = deviceName,
            journalId = jId,
            syncIntervalMinutes = prefs.getInt(KEY_SYNC_INTERVAL_MIN, 15),
            maxBatchSize = prefs.getInt(KEY_MAX_BATCH_SIZE, 200),
            wifiOnlyMedia = prefs.getBoolean(KEY_WIFI_ONLY_MEDIA, true),
            aiProcessingConsent = prefs.getBoolean(KEY_AI_CONSENT, true),
        )
    }

    companion object {
        private const val PREFS_FILE = "journalos_agent_secure_prefs"
        private const val KEY_SERVER_BASE_URL = "server_base_url"
        private const val KEY_SAVED_SERVERS = "saved_servers"
        private const val KEY_DEVICE_TOKEN = "device_token"
        private const val KEY_DEVICE_UID = "device_uid"
        private const val KEY_DEVICE_NAME = "device_name"
        private const val KEY_JOURNAL_ID = "journal_id"
        private const val KEY_IS_REVOKED = "is_revoked"
        private const val KEY_IS_DISCONNECTED = "is_disconnected"
        private const val KEY_AI_CONSENT = "ai_processing_consent"
        private const val KEY_SYNC_INTERVAL_MIN = "sync_interval_minutes"
        private const val KEY_MAX_BATCH_SIZE = "max_batch_size"
        private const val KEY_WIFI_ONLY_MEDIA = "wifi_only_media"
        private const val PREFIX_COLLECTOR = "collector_enabled_"

        fun normalizeRootUrl(raw: String): String {
            var trimmed = raw.trim().trimEnd('/')
            if (trimmed.isEmpty()) return ""
            if (!trimmed.startsWith("http://") && !trimmed.startsWith("https://")) {
                trimmed = "http://$trimmed"
            }
            return trimmed.removeSuffix("/api/mobile-agent/v1").trimEnd('/')
        }

        fun normalizeApiBaseUrl(raw: String): String {
            val root = normalizeRootUrl(raw)
            return if (root.isEmpty()) "" else "$root/api/mobile-agent/v1"
        }

        fun splitUrlAndPort(serverBaseUrl: String): Pair<String, String> {
            val normalized = normalizeRootUrl(serverBaseUrl)
            if (normalized.isEmpty()) return "" to "8000"
            val schemeEnd = normalized.indexOf("://")
            val scheme = if (schemeEnd > 0) normalized.substring(0, schemeEnd + 3) else "http://"
            val authority = if (schemeEnd > 0) normalized.substring(schemeEnd + 3) else normalized
            val hostPart = authority.substringBefore('/')
            val lastColon = hostPart.lastIndexOf(':')
            return if (lastColon > 0 && !hostPart.endsWith("]")) {
                val host = hostPart.substring(0, lastColon)
                val port = hostPart.substring(lastColon + 1).filter { it.isDigit() }
                (scheme + host) to port
            } else {
                (scheme + hostPart) to ""
            }
        }

        fun buildServerBaseUrl(hostOrUrl: String, portInput: String): String {
            val raw = normalizeRootUrl(hostOrUrl)
            if (raw.isEmpty()) return ""
            val schemeEnd = raw.indexOf("://")
            val scheme = if (schemeEnd > 0) raw.substring(0, schemeEnd + 3) else "http://"
            val authorityAndPath = if (schemeEnd > 0) raw.substring(schemeEnd + 3) else raw
            val hostAndExistingPort = authorityAndPath.substringBefore('/')
            val pathSuffix = authorityAndPath.substringAfter('/', missingDelimiterValue = "").let {
                if (it.isNotEmpty()) "/$it" else ""
            }
            val cleanHost = if (hostAndExistingPort.contains(':') && !hostAndExistingPort.endsWith("]")) {
                hostAndExistingPort.substringBeforeLast(':')
            } else {
                hostAndExistingPort
            }
            val cleanPort = portInput.trim().filter { it.isDigit() }
            val portNum = cleanPort.toIntOrNull()
            val portSuffix = if (portNum != null && portNum in 1..65535) ":$portNum" else ""
            return normalizeRootUrl("$scheme$cleanHost$portSuffix$pathSuffix")
        }

        private fun createSecurePrefs(context: Context): SharedPreferences {
            return try {
                val masterKey = MasterKey.Builder(context)
                    .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                    .build()
                EncryptedSharedPreferences.create(
                    context,
                    PREFS_FILE,
                    masterKey,
                    EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                    EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
                )
            } catch (_: Exception) {
                context.getSharedPreferences("${PREFS_FILE}_fallback", Context.MODE_PRIVATE)
            }
        }
    }
}
