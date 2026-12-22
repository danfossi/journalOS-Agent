package io.journalos.mobile.collectors

import android.app.Notification
import android.content.Context
import android.net.Uri
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import io.journalos.mobile.JournalOsApplication
import io.journalos.mobile.core.crypto.HashingUtils
import io.journalos.mobile.core.db.PendingEvidenceEntity
import io.journalos.mobile.core.db.SyncLogEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.BufferedReader
import java.io.InputStreamReader
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.zip.ZipInputStream

data class ClassifiedNotification(
    val collectorId: String,
    val title: String,
    val body: String,
    val appPackage: String,
    val amount: Double? = null,
    val currency: String? = null,
)

object NotificationClassifier {

    private val WHATSAPP_PACKAGES = setOf("com.whatsapp", "com.whatsapp.w4b")

    private val MESSAGING_PACKAGES = mapOf(
        "org.telegram.messenger" to "telegram",
        "org.thoughtcrime.securesms" to "signal",
        "com.google.android.gm" to "gmail",
        "com.microsoft.office.outlook" to "outlook",
        "com.microsoft.teams" to "teams",
        "com.Slack" to "slack",
        "com.discord" to "discord",
        "com.instagram.android" to "instagram",
        "com.facebook.orca" to "messenger",
        "com.linkedin.android" to "linkedin",
    )

    private val FINANCIAL_PACKAGES = setOf(
        "com.google.android.apps.walletnfcrel",
        "com.revolut.revolut",
        "com.paypal.android.p2pmobile",
        "com.satispay.customer",
        "com.latuabancaperandroid",
        "com.intesasanpaolo.mobile",
        "com.unicredit",
        "com.fineco.it",
        "it.bancasella.mobile",
        "it.bper.smart",
        "posteitaliane.posteapp.apppostepay",
        "com.bbva.nxt_italia",
        "com.hype.app",
        "com.americanexpress.android.acctsvcs.it",
        "com.n26.android",
        "com.wise.android",
        "com.glovo",
        "com.deliveroo.orderapp",
        "com.justeat.app.it",
    )

    private val MEDIA_PACKAGES = mapOf(
        "com.spotify.music" to "music",
        "com.google.android.apps.youtube.music" to "music",
        "com.apple.android.music" to "music",
        "deezer.android.app" to "music",
        "com.aspiro.tidal" to "music",
        "com.audible.application" to "audiobook",
        "au.com.shiftyjelly.pocketcasts" to "podcast",
        "com.netflix.mediaclient" to "series",
        "com.amazon.avod.thirdpartyclient" to "movie",
        "com.disney.disneyplus" to "movie",
        "tv.twitch.android.app" to "series",
        "com.google.android.youtube" to "series",
    )

    private val AMOUNT_REGEX = Regex(
        """(?:€|EUR|\$|USD)\s*(\d{1,6}(?:[.,]\d{1,2})?)|(\d{1,6}(?:[.,]\d{1,2})?)\s*(?:€|EUR|\$|USD)""",
        RegexOption.IGNORE_CASE,
    )

    fun classify(
        packageName: String,
        rawTitle: String?,
        rawText: String?,
    ): ClassifiedNotification? {
        val title = rawTitle?.trim().orEmpty()
        val body = rawText?.trim().orEmpty()
        if (title.isBlank() && body.isBlank()) return null

        // Ignore generic WhatsApp summary banners such as "24 messages from 3 chats"
        if (packageName in WHATSAPP_PACKAGES) {
            if (body.isBlank() || GENERIC_SUMMARY_REGEX.matches(body)) return null
            if (NoiseFilter.isNoisyMessage(isSms = false, sender = title, body = body)) return null
            return ClassifiedNotification(
                collectorId = "whatsapp_communications",
                title = title,
                body = body,
                appPackage = packageName,
            )
        }

        if (packageName in FINANCIAL_PACKAGES || hasPaymentKeywords(title, body)) {
            val parsedAmount = parseCurrencyAmount("$title $body")
            if (parsedAmount != null) {
                return ClassifiedNotification(
                    collectorId = "financial_notifications",
                    title = title,
                    body = body,
                    appPackage = packageName,
                    amount = parsedAmount.first,
                    currency = parsedAmount.second,
                )
            }
        }

        if (packageName in MESSAGING_PACKAGES.keys) {
            if (body.isBlank()) return null
            if (NoiseFilter.isNoisyMessage(isSms = false, sender = title, body = body)) return null
            return ClassifiedNotification(
                collectorId = "messaging_notifications",
                title = title,
                body = body,
                appPackage = packageName,
            )
        }

        if (packageName in MEDIA_PACKAGES.keys) {
            if (title.isBlank()) return null
            return ClassifiedNotification(
                collectorId = "media_playback_notifications",
                title = title,
                body = body,
                appPackage = packageName,
            )
        }

        return null
    }

    fun inferMediaType(packageName: String): String = MEDIA_PACKAGES[packageName] ?: "music"

    fun parseCurrencyAmount(text: String): Pair<Double, String>? {
        val match = AMOUNT_REGEX.find(text) ?: return null
        val rawNumber = (match.groups[1]?.value ?: match.groups[2]?.value) ?: return null
        val normalized = rawNumber.replace(',', '.')
        val value = normalized.toDoubleOrNull() ?: return null
        val currency = if (match.value.contains("$") || match.value.contains("USD", ignoreCase = true)) "USD" else "EUR"
        return value to currency
    }

    private fun hasPaymentKeywords(title: String, body: String): Boolean {
        val combined = "$title $body".lowercase()
        return combined.contains("pagamento") ||
            combined.contains("addebito") ||
            combined.contains("payment") ||
            combined.contains("acquisto") ||
            combined.contains("autorizzat")
    }

    private val GENERIC_SUMMARY_REGEX = Regex(
        """^\d+\s+(nuovi\s+)?messaggi(\s+da\s+\d+\s+chat)?$|^\d+\s+new\s+messages.*$""",
        RegexOption.IGNORE_CASE,
    )
}

class JournalNotificationListenerService : NotificationListenerService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null || sbn.isOngoing) return
        val notification = sbn.notification ?: return
        if ((notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return

        val extras = notification.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()
        val text = (extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
            ?: extras.getCharSequence(Notification.EXTRA_TEXT))?.toString()

        val classified = NotificationClassifier.classify(sbn.packageName, title, text) ?: return

        val app = applicationContext as? JournalOsApplication ?: return
        val creds = app.credentialStore
        if (!creds.isPaired || creds.isRevoked || !creds.isCollectorEnabled(classified.collectorId)) {
            return
        }

        val postTimeMs = sbn.postTime.takeIf { it > 0L } ?: System.currentTimeMillis()
        val payload = when (classified.collectorId) {
            "financial_notifications" -> buildJsonObject {
                put("amount", classified.amount ?: 0.0)
                put("currency", classified.currency ?: "EUR")
                put("transaction_type", "expense")
                put("merchant", classified.title.take(120))
                put("description", "${classified.title}: ${classified.body}".take(400))
                put("payment_method", "mobile_notification")
            }
            "media_playback_notifications" -> buildJsonObject {
                put("title", classified.title.take(180))
                if (classified.body.isNotBlank()) put("creator", classified.body.take(140))
                put("media_type", NotificationClassifier.inferMediaType(classified.appPackage))
                put("app_name", classified.appPackage)
                put("summary", "${classified.title}" + if (classified.body.isNotBlank()) " — ${classified.body}" else "")
            }
            else -> buildJsonObject {
                put("sender", classified.title.ifBlank { "Contact" })
                put("contact_name", classified.title.ifBlank { "Contact" })
                put("direction", "incoming")
                put("app_name", classified.appPackage)
                put("message_excerpt", classified.body.take(500))
            }
        }

        val digest12 = HashingUtils.sha256Hex("${classified.appPackage}|${classified.title}|${classified.body}|${postTimeMs / 60_000L}")
            .take(12)
        val entity = CollectorCatalog.buildEntity(
            eventId = "notif:${classified.collectorId}:$digest12",
            collectorId = classified.collectorId,
            acquisitionMethod = "notification_listener",
            occurredAtMs = postTimeMs,
            payload = payload,
            completenessLevel = "partial_notification",
            inferenceLevel = "observed",
            verificationStatus = "unverified",
            confidence = 0.72,
        )

        serviceScope.launch {
            val dao = app.database.pendingEvidenceDao()
            if (!dao.existsByContentHash(entity.collectorId, entity.contentHash)) {
                dao.insertIgnore(entity)
            }
        }
    }
}

object WhatsAppExportImporter {

    // Matches Italian & English WhatsApp export lines:
    // 15/06/24, 19:32 - Marco Rossi: Messaggio
    // 15/06/2024, 19:32 - Marco Rossi: Messaggio
    // [15/06/24, 19:32:10] Marco Rossi: Messaggio
    private val LINE_REGEX = Regex(
        """^\[?(\d{1,2}/\d{1,2}/\d{2,4}),?\s+(\d{1,2}:\d{2}(?::\d{2})?)]?\s*(?:-\s*)?([^:]+):\s+(.+)$""",
    )

    private val FORMATTERS = listOf(
        DateTimeFormatter.ofPattern("d/M/yy HH:mm"),
        DateTimeFormatter.ofPattern("d/M/yyyy HH:mm"),
        DateTimeFormatter.ofPattern("d/M/yy HH:mm:ss"),
        DateTimeFormatter.ofPattern("d/M/yyyy HH:mm:ss"),
    )

    fun parseExportLines(lines: Sequence<String>, selfAliases: Set<String> = emptySet()): List<PendingEvidenceEntity> {
        val normalizedSelf = (selfAliases.map { it.lowercase().trim() } + setOf("tu", "you", "io", "me")).toSet()
        val zone = ZoneId.systemDefault()
        val entities = mutableListOf<PendingEvidenceEntity>()

        lines.forEach { rawLine ->
            val clean = rawLine.trim().removePrefix("\uFEFF")
            val match = LINE_REGEX.find(clean) ?: return@forEach
            val datePart = match.groupValues[1]
            val timePart = match.groupValues[2]
            val author = match.groupValues[3].trim()
            val body = match.groupValues[4].trim()

            if (body.equals("<Media omessi>", ignoreCase = true) ||
                body.equals("<Media omitted>", ignoreCase = true) ||
                body.isBlank()
            ) {
                return@forEach
            }

            val occurredMs = parseLocalTimestamp("$datePart $timePart", zone) ?: return@forEach
            val isSelf = author.lowercase() in normalizedSelf
            val direction = if (isSelf) "outgoing" else "incoming"

            val payload = buildJsonObject {
                put("sender", author)
                if (!isSelf) put("contact_name", author)
                put("direction", direction)
                put("message_excerpt", body.take(500))
            }

            val hash16 = HashingUtils.sha256Hex("$occurredMs|$author|$body").take(16)
            entities.add(
                CollectorCatalog.buildEntity(
                    eventId = "wa-export:$hash16",
                    collectorId = "whatsapp_communications",
                    acquisitionMethod = "user_chat_export",
                    occurredAtMs = occurredMs,
                    payload = payload,
                    completenessLevel = "complete",
                    confidence = 0.97,
                ),
            )
        }
        return entities
    }

    suspend fun importFromUri(context: Context, uri: Uri, app: JournalOsApplication): Int {
        val mime = context.contentResolver.getType(uri).orEmpty()
        val parsed = mutableListOf<PendingEvidenceEntity>()

        context.contentResolver.openInputStream(uri)?.use { rawStream ->
            if (mime.contains("zip") || uri.toString().endsWith(".zip", ignoreCase = true)) {
                ZipInputStream(rawStream).use { zis ->
                    var entry = zis.nextEntry
                    while (entry != null) {
                        if (!entry.isDirectory && entry.name.endsWith(".txt", ignoreCase = true)) {
                            val lines = BufferedReader(InputStreamReader(zis, Charsets.UTF_8)).lineSequence().toList()
                            parsed.addAll(parseExportLines(lines.asSequence()))
                        }
                        entry = zis.nextEntry
                    }
                }
            } else {
                BufferedReader(InputStreamReader(rawStream, Charsets.UTF_8)).useLines { seq ->
                    parsed.addAll(parseExportLines(seq))
                }
            }
        }

        var inserted = 0
        val dao = app.database.pendingEvidenceDao()
        parsed.forEach { item ->
            if (!dao.existsByContentHash(item.collectorId, item.contentHash)) {
                if (dao.insertIgnore(item) != -1L) inserted++
            }
        }

        app.database.syncLogDao().insert(
            SyncLogEntity(
                level = "INFO",
                category = "COLLECTOR",
                collectorId = "whatsapp_communications",
                message = "Import export WhatsApp completato: $inserted nuovi messaggi accodati (su ${parsed.size} letti)",
            ),
        )
        return inserted
    }

    private fun parseLocalTimestamp(combined: String, zone: ZoneId): Long? {
        for (fmt in FORMATTERS) {
            val dt = runCatching { LocalDateTime.parse(combined, fmt) }.getOrNull()
            if (dt != null) {
                return dt.atZone(zone).toInstant().toEpochMilli()
            }
        }
        return null
    }
}
