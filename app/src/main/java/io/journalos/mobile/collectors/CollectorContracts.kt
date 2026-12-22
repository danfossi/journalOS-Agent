package io.journalos.mobile.collectors

import android.Manifest
import android.app.AppOpsManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process
import android.provider.Settings
import androidx.core.content.ContextCompat
import io.journalos.mobile.core.crypto.HashingUtils
import io.journalos.mobile.core.db.PendingEvidenceEntity
import kotlinx.serialization.json.JsonObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

data class CollectorRunResult(
    val collectorId: String,
    val items: List<PendingEvidenceEntity>,
    val nextCursor: String?,
    val summary: String,
)

enum class SpecialPermissionKind {
    NONE,
    USAGE_STATS,
    NOTIFICATION_LISTENER,
    HEALTH_CONNECT,
}

data class CollectorSpec(
    val id: String,
    val titleIt: String,
    val descriptionIt: String,
    val runtimePermissions: List<String> = emptyList(),
    val specialPermission: SpecialPermissionKind = SpecialPermissionKind.NONE,
    val isEventDriven: Boolean = false,
)

interface EvidenceCollector {
    val spec: CollectorSpec
    fun hasPermission(context: Context): Boolean
    suspend fun collectIncremental(context: Context, currentCursor: String?): CollectorRunResult
}

object CollectorCatalog {

    val ALL_SPECS: List<CollectorSpec> = listOf(
        CollectorSpec(
            id = "sms_messages",
            titleIt = "SMS & Messaggi",
            descriptionIt = "Cronologia SMS incrementale con risoluzione nome contatto",
            runtimePermissions = listOf(Manifest.permission.READ_SMS, Manifest.permission.READ_CONTACTS),
        ),
        CollectorSpec(
            id = "call_logs",
            titleIt = "Registro Chiamate",
            descriptionIt = "Chiamate ricevute, effettuate e perse con durata e contatto",
            runtimePermissions = listOf(Manifest.permission.READ_CALL_LOG, Manifest.permission.READ_CONTACTS),
        ),
        CollectorSpec(
            id = "calendar_events",
            titleIt = "Calendario Dispositivo",
            descriptionIt = "Appuntamenti, riunioni, luoghi e durata eventi sincronizzati",
            runtimePermissions = listOf(Manifest.permission.READ_CALENDAR),
        ),
        CollectorSpec(
            id = "app_usage",
            titleIt = "Screen Time & Utilizzo App",
            descriptionIt = "Minuti giornalieri di schermo e categorie (social, gaming, musica, video)",
            specialPermission = SpecialPermissionKind.USAGE_STATS,
        ),
        CollectorSpec(
            id = "gps_location",
            titleIt = "Posizione & Luoghi",
            descriptionIt = "Posizione periodica, città/luogo e spostamenti rilevanti",
            runtimePermissions = listOf(
                Manifest.permission.ACCESS_COARSE_LOCATION,
                Manifest.permission.ACCESS_FINE_LOCATION,
            ),
        ),
        CollectorSpec(
            id = "health_connect",
            titleIt = "Health Connect (Sonno, Sport, Parametri)",
            descriptionIt = "Sessioni di sonno, allenamenti, passi, battito, HRV e peso",
            specialPermission = SpecialPermissionKind.HEALTH_CONNECT,
        ),
        CollectorSpec(
            id = "personal_media",
            titleIt = "Foto & Media (EXIF / GPS)",
            descriptionIt = "Metadati foto/video recenti con data scatto e coordinate EXIF",
            runtimePermissions = mediaPermissionsForSdk(),
        ),
        CollectorSpec(
            id = "whatsapp_communications",
            titleIt = "WhatsApp (Notifiche + Share Export)",
            descriptionIt = "Notifiche in arrivo (partial_notification) e import .zip/.txt completi",
            specialPermission = SpecialPermissionKind.NOTIFICATION_LISTENER,
            isEventDriven = true,
        ),
        CollectorSpec(
            id = "messaging_notifications",
            titleIt = "Notifiche Messaggistica & Email",
            descriptionIt = "Notifiche da Telegram, Signal, Gmail, Slack e Discord",
            specialPermission = SpecialPermissionKind.NOTIFICATION_LISTENER,
            isEventDriven = true,
        ),
        CollectorSpec(
            id = "financial_notifications",
            titleIt = "Notifiche Pagamenti & Banche",
            descriptionIt = "Avvisi carte/banche salvati come transazioni non verificate e acquisti",
            specialPermission = SpecialPermissionKind.NOTIFICATION_LISTENER,
            isEventDriven = true,
        ),
        CollectorSpec(
            id = "steps_and_pedometer",
            titleIt = "Passi, Distanza & Calorie (Contapassi)",
            descriptionIt = "Contapassi hardware nativo + Health Connect (funziona anche senza smartwatch)",
            runtimePermissions = activityRecognitionPermissions(),
        ),
        CollectorSpec(
            id = "activity_recognition",
            titleIt = "Riconoscimento Mobilità",
            descriptionIt = "Rilevamento camminata, corsa, bici e auto da sensori e velocità GPS",
            runtimePermissions = activityRecognitionPermissions(),
        ),
        CollectorSpec(
            id = "device_routine",
            titleIt = "Sveglia, Bedtime & Routine Giorno",
            descriptionIt = "Prima/ultima interazione col telefono, sblocchi, ore sonno stimate e day type",
            specialPermission = SpecialPermissionKind.USAGE_STATS,
        ),
        CollectorSpec(
            id = "weather_context",
            titleIt = "Meteo Locale & Ore di Luce",
            descriptionIt = "Meteo reale giornaliero (ultimi 14g) via Open-Meteo dalla posizione GPS",
            runtimePermissions = listOf(Manifest.permission.ACCESS_COARSE_LOCATION),
        ),
        CollectorSpec(
            id = "wifi_and_bluetooth_context",
            titleIt = "Contesto Wi-Fi & Bluetooth Auto",
            descriptionIt = "Rete attiva (Wi-Fi/cellulare) e dispositivi BT collegati (auto/cuffie)",
            runtimePermissions = bluetoothPermissionsForSdk(),
        ),
        CollectorSpec(
            id = "media_playback_notifications",
            titleIt = "Musica, Podcast & Video Ascoltati",
            descriptionIt = "Cattura tracce Spotify, YouTube Music, Audible, Pocket Casts e Netflix",
            specialPermission = SpecialPermissionKind.NOTIFICATION_LISTENER,
            isEventDriven = true,
        ),
    )

    fun activityRecognitionPermissions(): List<String> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            listOf(Manifest.permission.ACTIVITY_RECOGNITION)
        } else {
            emptyList()
        }
    }

    fun bluetoothPermissionsForSdk(): List<String> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            listOf(Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            emptyList()
        }
    }

    fun mediaPermissionsForSdk(): List<String> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            listOf(
                Manifest.permission.READ_MEDIA_IMAGES,
                Manifest.permission.READ_MEDIA_VIDEO,
                Manifest.permission.ACCESS_MEDIA_LOCATION,
            )
        } else {
            listOf(
                Manifest.permission.READ_EXTERNAL_STORAGE,
                Manifest.permission.ACCESS_MEDIA_LOCATION,
            )
        }
    }

    fun isSpecPermitted(context: Context, spec: CollectorSpec): Boolean {
        return when (spec.specialPermission) {
            SpecialPermissionKind.USAGE_STATS -> hasUsageStatsPermission(context)
            SpecialPermissionKind.NOTIFICATION_LISTENER -> isNotificationListenerEnabled(context)
            SpecialPermissionKind.HEALTH_CONNECT -> HealthConnectCollector.isAvailable(context)
            SpecialPermissionKind.NONE -> spec.runtimePermissions.all { perm ->
                ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED
            }
        }
    }

    fun hasUsageStatsPermission(context: Context): Boolean {
        val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager ?: return false
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            appOps.unsafeCheckOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                context.packageName,
            )
        } else {
            @Suppress("DEPRECATION")
            appOps.checkOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                context.packageName,
            )
        }
        return mode == AppOpsManager.MODE_ALLOWED
    }

    fun isNotificationListenerEnabled(context: Context): Boolean {
        val flat = Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners")
            ?: return false
        val cn = ComponentName(context, JournalNotificationListenerService::class.java).flattenToString()
        return flat.split(":").any { it == cn }
    }

    fun grantedAndroidPermissions(context: Context): List<String> {
        val result = mutableListOf<String>()
        ALL_SPECS.flatMap { it.runtimePermissions }.distinct().forEach { perm ->
            if (ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED) {
                result.add(perm)
            }
        }
        if (hasUsageStatsPermission(context)) {
            result.add(Manifest.permission.PACKAGE_USAGE_STATS)
        }
        if (isNotificationListenerEnabled(context)) {
            result.add("android.permission.BIND_NOTIFICATION_LISTENER_SERVICE")
        }
        return result
    }

    fun formatIso(epochMillis: Long): String {
        return DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(
            Instant.ofEpochMilli(epochMillis).atZone(ZoneId.systemDefault()),
        )
    }

    fun buildEntity(
        eventId: String,
        collectorId: String,
        acquisitionMethod: String,
        occurredAtMs: Long,
        payload: JsonObject,
        completenessLevel: String = "complete",
        inferenceLevel: String = "observed",
        verificationStatus: String = "unverified",
        confidence: Double = 0.95,
    ): PendingEvidenceEntity {
        val occurredIso = formatIso(occurredAtMs)
        val recordedIso = formatIso(System.currentTimeMillis())
        val tz = ZoneId.systemDefault().id
        val payloadStr = payload.toString()
        val hash = HashingUtils.buildEvidenceContentHash(collectorId, occurredIso, payloadStr)

        return PendingEvidenceEntity(
            eventId = eventId,
            collectorId = collectorId,
            sourceType = collectorId,
            sourceId = eventId,
            acquisitionMethod = acquisitionMethod,
            completenessLevel = completenessLevel,
            inferenceLevel = inferenceLevel,
            verificationStatus = verificationStatus,
            confidence = confidence,
            occurredAt = occurredIso,
            sourceTimestamp = occurredIso,
            recordedAt = recordedIso,
            timezone = tz,
            payloadJson = payloadStr,
            contentHash = hash,
        )
    }
}
