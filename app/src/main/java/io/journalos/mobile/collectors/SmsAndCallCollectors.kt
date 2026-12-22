package io.journalos.mobile.collectors

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.CallLog
import android.provider.ContactsContract
import android.provider.Telephony
import androidx.core.content.ContextCompat
import io.journalos.mobile.core.db.PendingEvidenceEntity
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

object ContactLookupHelper {

    fun resolveDisplayName(context: Context, phoneNumber: String?): String? {
        val clean = phoneNumber?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            return null
        }
        val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(clean))
        return runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0)?.takeIf { it.isNotBlank() } else null
            }
        }.getOrNull()
    }
}

class SmsCollector : EvidenceCollector {

    override val spec: CollectorSpec = CollectorCatalog.ALL_SPECS.first { it.id == "sms_messages" }

    override fun hasPermission(context: Context): Boolean {
        return ContextCompat.checkSelfPermission(context, Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED
    }

    override suspend fun collectIncremental(
        context: Context,
        currentCursor: String?,
    ): CollectorRunResult {
        val defaultLookbackMs = System.currentTimeMillis() - (30L * 24L * 3600L * 1000L)
        val sinceMs = currentCursor?.toLongOrNull() ?: defaultLookbackMs
        val collected = mutableListOf<PendingEvidenceEntity>()
        var maxDateMs = sinceMs
        val contactCache = mutableMapOf<String, String?>()

        val projection = arrayOf(
            Telephony.Sms._ID,
            Telephony.Sms.ADDRESS,
            Telephony.Sms.BODY,
            Telephony.Sms.DATE,
            Telephony.Sms.TYPE,
        )

        context.contentResolver.query(
            Telephony.Sms.CONTENT_URI,
            projection,
            "${Telephony.Sms.DATE} > ?",
            arrayOf(sinceMs.toString()),
            "${Telephony.Sms.DATE} ASC LIMIT 500",
        )?.use { cursor ->
            val idxId = cursor.getColumnIndexOrThrow(Telephony.Sms._ID)
            val idxAddr = cursor.getColumnIndexOrThrow(Telephony.Sms.ADDRESS)
            val idxBody = cursor.getColumnIndexOrThrow(Telephony.Sms.BODY)
            val idxDate = cursor.getColumnIndexOrThrow(Telephony.Sms.DATE)
            val idxType = cursor.getColumnIndexOrThrow(Telephony.Sms.TYPE)

            while (cursor.moveToNext()) {
                val id = cursor.getLong(idxId)
                val address = cursor.getString(idxAddr)?.trim().orEmpty()
                val body = cursor.getString(idxBody)?.trim().orEmpty()
                val dateMs = cursor.getLong(idxDate)
                val smsType = cursor.getInt(idxType)

                if (dateMs > maxDateMs) maxDateMs = dateMs
                if (body.isBlank() && address.isBlank()) continue
                if (NoiseFilter.isNoisyMessage(isSms = true, sender = address, body = body)) continue

                val contactName = contactCache.getOrPut(address) {
                    ContactLookupHelper.resolveDisplayName(context, address)
                } ?: address.ifBlank { "Unknown" }
                if (NoiseFilter.isNoisyMessage(isSms = true, sender = contactName, body = body)) continue

                val direction = if (smsType == Telephony.Sms.MESSAGE_TYPE_SENT) "outgoing" else "incoming"

                val payload = buildJsonObject {
                    put("contact_name", contactName)
                    put("sender", if (direction == "incoming") contactName else "Self")
                    put("address", address)
                    put("direction", direction)
                    put("message_excerpt", body.take(500))
                }

                collected.add(
                    CollectorCatalog.buildEntity(
                        eventId = "sms:$id",
                        collectorId = spec.id,
                        acquisitionMethod = "telephony_provider",
                        occurredAtMs = dateMs,
                        payload = payload,
                        completenessLevel = "complete",
                        confidence = 0.98,
                    ),
                )
            }
        }

        return CollectorRunResult(
            collectorId = spec.id,
            items = collected,
            nextCursor = maxDateMs.toString(),
            summary = "SMS letti: ${collected.size}",
        )
    }
}

class CallLogCollector : EvidenceCollector {

    override val spec: CollectorSpec = CollectorCatalog.ALL_SPECS.first { it.id == "call_logs" }

    override fun hasPermission(context: Context): Boolean {
        return ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALL_LOG) == PackageManager.PERMISSION_GRANTED
    }

    override suspend fun collectIncremental(
        context: Context,
        currentCursor: String?,
    ): CollectorRunResult {
        val defaultLookbackMs = System.currentTimeMillis() - (60L * 24L * 3600L * 1000L)
        val sinceMs = currentCursor?.toLongOrNull() ?: defaultLookbackMs
        val collected = mutableListOf<PendingEvidenceEntity>()
        var maxDateMs = sinceMs
        val contactCache = mutableMapOf<String, String?>()

        val projection = arrayOf(
            CallLog.Calls._ID,
            CallLog.Calls.NUMBER,
            CallLog.Calls.CACHED_NAME,
            CallLog.Calls.DATE,
            CallLog.Calls.DURATION,
            CallLog.Calls.TYPE,
        )

        context.contentResolver.query(
            CallLog.Calls.CONTENT_URI,
            projection,
            "${CallLog.Calls.DATE} > ?",
            arrayOf(sinceMs.toString()),
            "${CallLog.Calls.DATE} ASC",
        )?.use { cursor ->
            val idxId = cursor.getColumnIndexOrThrow(CallLog.Calls._ID)
            val idxNumber = cursor.getColumnIndexOrThrow(CallLog.Calls.NUMBER)
            val idxCachedName = cursor.getColumnIndexOrThrow(CallLog.Calls.CACHED_NAME)
            val idxDate = cursor.getColumnIndexOrThrow(CallLog.Calls.DATE)
            val idxDuration = cursor.getColumnIndexOrThrow(CallLog.Calls.DURATION)
            val idxType = cursor.getColumnIndexOrThrow(CallLog.Calls.TYPE)

            var count = 0
            while (cursor.moveToNext() && count < 500) {
                count++
                val id = cursor.getLong(idxId)
                val number = cursor.getString(idxNumber)?.trim().orEmpty()
                val cachedName = cursor.getString(idxCachedName)?.trim()
                val dateMs = cursor.getLong(idxDate)
                val durationSec = cursor.getLong(idxDuration)
                val callType = cursor.getInt(idxType)

                if (dateMs > maxDateMs) maxDateMs = dateMs

                val resolvedName = cachedName?.takeIf { it.isNotBlank() }
                    ?: contactCache.getOrPut(number) { ContactLookupHelper.resolveDisplayName(context, number) }
                    ?: number.ifBlank { "Private Number" }

                val direction = when (callType) {
                    CallLog.Calls.OUTGOING_TYPE -> "outgoing"
                    CallLog.Calls.MISSED_TYPE, CallLog.Calls.REJECTED_TYPE -> "missed"
                    else -> "incoming"
                }

                if (NoiseFilter.isNoisyCall(resolvedName, direction, durationSec)) continue

                val payload = buildJsonObject {
                    put("contact_name", resolvedName)
                    put("phone_number", number)
                    put("direction", direction)
                    put("duration_seconds", durationSec)
                    put("summary", "Chiamata $direction con $resolvedName (${durationSec}s)")
                }

                collected.add(
                    CollectorCatalog.buildEntity(
                        eventId = "call:$id",
                        collectorId = spec.id,
                        acquisitionMethod = "call_log_provider",
                        occurredAtMs = dateMs,
                        payload = payload,
                        completenessLevel = "complete",
                        confidence = 0.99,
                    ),
                )
            }
        }

        return CollectorRunResult(
            collectorId = spec.id,
            items = collected,
            nextCursor = maxDateMs.toString(),
            summary = "Chiamate lette: ${collected.size}",
        )
    }
}
