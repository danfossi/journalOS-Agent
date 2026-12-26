package io.journalos.mobile

import io.journalos.mobile.collectors.CollectorCatalog
import io.journalos.mobile.collectors.DeviceRoutineAnalyzer
import io.journalos.mobile.collectors.HealthSleepWindow
import io.journalos.mobile.collectors.NoiseFilter
import io.journalos.mobile.collectors.NotificationClassifier
import io.journalos.mobile.collectors.UsageSignal
import io.journalos.mobile.collectors.UsageSignalKind
import io.journalos.mobile.collectors.WeatherCodeMapper
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import org.junit.Assert.assertFalse
import io.journalos.mobile.collectors.WhatsAppExportImporter
import io.journalos.mobile.core.auth.CredentialStore
import io.journalos.mobile.core.crypto.HashingUtils
import io.journalos.mobile.core.network.BatchSyncPayload
import io.journalos.mobile.core.network.BatchSyncRequest
import io.journalos.mobile.core.network.DataEnvelope
import io.journalos.mobile.core.network.MobileAgentApiClient
import io.journalos.mobile.core.network.MobileEvidenceRecord
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MobileAgentCoreTest {

    @Test
    fun normalizesServerAndApiUrlsCleanly() {
        assertEquals(
            "http://192.168.33.170:8000/api/mobile-agent/v1",
            CredentialStore.normalizeApiBaseUrl("192.168.33.170:8000/"),
        )
        assertEquals(
            "https://journal.example.com/api/mobile-agent/v1",
            CredentialStore.normalizeApiBaseUrl("https://journal.example.com/api/mobile-agent/v1/"),
        )
        assertEquals(
            "http://192.168.33.170:8080",
            CredentialStore.buildServerBaseUrl("http://192.168.33.170:8000", "8080"),
        )
        assertEquals(
            "https://demo.journalos.local:8443",
            CredentialStore.buildServerBaseUrl("https://demo.journalos.local", "8443"),
        )
        assertEquals(
            "http://192.168.33.170" to "8000",
            CredentialStore.splitUrlAndPort("http://192.168.33.170:8000"),
        )
        assertEquals(
            "https://journal.example.com" to "",
            CredentialStore.splitUrlAndPort("https://journal.example.com"),
        )
    }

    @Test
    fun classifiesWhatsAppMessagingAndFinancialNotifications() {
        val waSummary = NotificationClassifier.classify(
            packageName = "com.whatsapp",
            rawTitle = "WhatsApp",
            rawText = "18 nuovi messaggi da 3 chat",
        )
        assertNull(waSummary)

        val waMsg = NotificationClassifier.classify(
            packageName = "com.whatsapp",
            rawTitle = "Marco Rossi",
            rawText = "Ci vediamo sabato mattina in pista!",
        )
        assertNotNull(waMsg)
        assertEquals("whatsapp_communications", waMsg?.collectorId)

        val payment = NotificationClassifier.classify(
            packageName = "com.revolut.revolut",
            rawTitle = "Pagamento carta",
            rawText = "Hai speso € 24,90 presso Trattoria Torino",
        )
        assertNotNull(payment)
        assertEquals("financial_notifications", payment?.collectorId)
        assertEquals(24.90, payment?.amount ?: 0.0, 0.001)
        assertEquals("EUR", payment?.currency)
    }

    @Test
    fun parsesWhatsAppExportAndSkipsOmittedMediaPlaceholders() {
        val sampleLines = sequenceOf(
            "15/06/24, 09:15 - Marco Rossi: Pronto per il turno in pista?",
            "15/06/24, 09:16 - Dennis: Sì, arrivo tra 10 minuti!",
            "15/06/24, 09:17 - Marco Rossi: <Media omessi>",
        )

        val parsed = WhatsAppExportImporter.parseExportLines(
            lines = sampleLines,
            selfAliases = setOf("Dennis"),
        )

        assertEquals(2, parsed.size)
        assertEquals("whatsapp_communications", parsed[0].collectorId)
        assertEquals("user_chat_export", parsed[0].acquisitionMethod)
        assertEquals("complete", parsed[0].completenessLevel)
        assertTrue(parsed[0].payloadJson.contains("\"direction\":\"incoming\""))
        assertTrue(parsed[1].payloadJson.contains("\"direction\":\"outgoing\""))
        assertEquals(64, parsed[0].contentHash.length)
    }

    @Test
    fun serializesAndDeserializesMobileAgentV1BatchWireContract() {
        val json = MobileAgentApiClient.defaultJson()
        val record = MobileEvidenceRecord(
            eventId = "sms:1024",
            collectorId = "sms_messages",
            acquisitionMethod = "telephony_provider",
            completenessLevel = "complete",
            occurredAt = "2026-12-21T18:30:00+01:00",
            timezone = "Europe/Rome",
            payload = buildJsonObject {
                put("contact_name", "Nuria")
                put("direction", "incoming")
                put("message_excerpt", "Torno per cena alle 20")
            },
            contentHash = HashingUtils.sha256Hex("sms:1024"),
        )

        val encoded = json.encodeToString(
            BatchSyncRequest(
                batchUid = "batch-test-0001",
                schemaVersion = "1.0",
                records = listOf(record),
            ),
        )

        assertTrue(encoded.contains("\"batch_uid\":\"batch-test-0001\""))
        assertTrue(encoded.contains("\"collector_id\":\"sms_messages\""))
        assertTrue(encoded.contains("\"completeness_level\":\"complete\""))

        val serverResponseJson = """
            {
              "data": {
                "batch_uid": "batch-test-0001",
                "idempotent_replay": false,
                "status": "processed",
                "submitted_count": 1,
                "accepted_count": 1,
                "duplicate_count": 0,
                "rejected_count": 0,
                "processed_count": 1,
                "accepted_event_ids": ["sms:1024"],
                "duplicate_event_ids": [],
                "rejected_records": []
              }
            }
        """.trimIndent()

        val decoded = json.decodeFromString<DataEnvelope<BatchSyncPayload>>(serverResponseJson)
        assertEquals("processed", decoded.data.status)
        assertEquals(listOf("sms:1024"), decoded.data.acceptedEventIds)
    }

    @Test
    fun filtersOutOtpCarrierSpamAndUnknownShortCalls() {
        assertTrue(NoiseFilter.isNoisyMessage(isSms = true, sender = "Nexi", body = "Il tuo codice di verifica OTP e' 482910. Non condividere questo codice."))
        assertTrue(NoiseFilter.isNoisyMessage(isSms = true, sender = "Vodafone", body = "Hai 10 Giga residui prima del rinnovo della tua offerta."))
        assertFalse(NoiseFilter.isNoisyMessage(isSms = true, sender = "Marco Rossi", body = "Stasera pizza alle 20:30 in centro?"))

        assertTrue(NoiseFilter.isNoisyCall(contactName = "+390299887766", direction = "missed", durationSeconds = 0))
        assertTrue(NoiseFilter.isNoisyCall(contactName = "Private Number", direction = "incoming", durationSeconds = 3))
        assertFalse(NoiseFilter.isNoisyCall(contactName = "Nuria", direction = "incoming", durationSeconds = 180))
    }

    @Test
    fun catalogsAllSixteenNativeCollectorsAndMapsWeatherAndSteps() {
        val ids = CollectorCatalog.ALL_SPECS.map { it.id }.toSet()
        assertEquals(16, ids.size)
        assertTrue("steps_and_pedometer" in ids)
        assertTrue("device_routine" in ids)
        assertTrue("weather_context" in ids)
        assertTrue("wifi_and_bluetooth_context" in ids)
        assertTrue("media_playback_notifications" in ids)
        assertTrue("activity_recognition" in ids)

        assertEquals("sunny", WeatherCodeMapper.mapWmoCondition(0, 0.0))
        assertEquals("rain", WeatherCodeMapper.mapWmoCondition(61, 4.5))
        assertEquals("snow", WeatherCodeMapper.mapWmoCondition(73, 3.0))
        assertEquals("very_cold", WeatherCodeMapper.mapTemperatureRange(2.0))
        assertEquals("warm", WeatherCodeMapper.mapTemperatureRange(24.0))
        assertEquals(7.62, WeatherCodeMapper.estimateStepsToDistanceKm(10_000), 0.05)

        val spotify = NotificationClassifier.classify(
            packageName = "com.spotify.music",
            rawTitle = "Bohemian Rhapsody",
            rawText = "Queen",
        )
        assertNotNull(spotify)
        assertEquals("media_playback_notifications", spotify?.collectorId)
        assertEquals("music", NotificationClassifier.inferMediaType("com.spotify.music"))
    }

    @Test
    fun estimatesWakeUpIgnoringNightNoiseAndShortGlances() {
        val zone = ZoneId.of("Europe/Rome")
        val day = LocalDate.of(2026, 12, 22)
        val prevDay = day.minusDays(1)
        fun ts(d: LocalDate, hh: Int, mm: Int, ss: Int = 0): Long =
            d.atTime(LocalTime.of(hh, mm, ss)).atZone(zone).toInstant().toEpochMilli()

        val signals = listOf(
            // Late evening WhatsApp session ending 23:30
            UsageSignal(ts(prevDay, 23, 15, 0), UsageSignalKind.APP_RESUMED, "com.whatsapp"),
            UsageSignal(ts(prevDay, 23, 30, 0), UsageSignalKind.APP_PAUSED, "com.whatsapp"),
            // Spurious system/AoD wakes overnight
            UsageSignal(ts(day, 4, 20, 0), UsageSignalKind.APP_RESUMED, "com.android.systemui"),
            UsageSignal(ts(day, 4, 22, 0), UsageSignalKind.APP_PAUSED, "com.android.systemui"),
            UsageSignal(ts(day, 5, 10, 0), UsageSignalKind.APP_RESUMED, "com.miui.aod"),
            UsageSignal(ts(day, 5, 12, 0), UsageSignalKind.APP_PAUSED, "com.miui.aod"),
            // Brief 10-second phone glance at 05:40 (must be ignored!)
            UsageSignal(ts(day, 5, 40, 0), UsageSignalKind.APP_RESUMED, "com.whatsapp"),
            UsageSignal(ts(day, 5, 40, 10), UsageSignalKind.APP_PAUSED, "com.whatsapp"),
            // Real sustained wake-up at 07:35
            UsageSignal(ts(day, 7, 34, 50), UsageSignalKind.UNLOCK, "com.android.systemui"),
            UsageSignal(ts(day, 7, 35, 0), UsageSignalKind.APP_RESUMED, "com.whatsapp"),
            UsageSignal(ts(day, 7, 38, 0), UsageSignalKind.APP_PAUSED, "com.whatsapp"),
            UsageSignal(ts(day, 7, 42, 0), UsageSignalKind.APP_RESUMED, "com.android.chrome"),
            UsageSignal(ts(day, 7, 48, 0), UsageSignalKind.APP_PAUSED, "com.android.chrome"),
        )

        val routine = DeviceRoutineAnalyzer.estimateRoutine(
            day = day,
            zone = zone,
            nowMs = ts(day, 11, 30),
            signals = signals,
        )

        assertNotNull(routine)
        assertTrue(routine?.wakeUpTime == "07:34" || routine?.wakeUpTime == "07:35")
        assertTrue("Expected sleepBedtime ~23:15, got ${routine?.sleepBedtime}", routine?.sleepBedtime == "23:15" || routine?.sleepBedtime == "23:30")
        assertTrue("Expected ~485 min sleep, got ${routine?.estimatedSleepMinutes}", (routine?.estimatedSleepMinutes ?: 0) in 470..520)
        assertNull("Should not report bedtime at 11:30 AM on today", routine?.bedtime)
        assertEquals("com.whatsapp", routine?.firstApp)
    }

    @Test
    fun rejectsUnrealisticOverElevenHourInferredSleepGap() {
        val zone = ZoneId.of("Europe/Rome")
        val day = LocalDate.of(2026, 12, 22)
        val prevDay = day.minusDays(1)
        fun ts(d: LocalDate, hh: Int, mm: Int): Long =
            d.atTime(LocalTime.of(hh, mm)).atZone(zone).toInstant().toEpochMilli()

        val signals = listOf(
            UsageSignal(ts(prevDay, 20, 0), UsageSignalKind.APP_RESUMED, "com.whatsapp"),
            UsageSignal(ts(prevDay, 20, 5), UsageSignalKind.APP_PAUSED, "com.whatsapp"),
            UsageSignal(ts(day, 10, 0), UsageSignalKind.APP_RESUMED, "com.android.chrome"),
            UsageSignal(ts(day, 10, 5), UsageSignalKind.APP_PAUSED, "com.android.chrome"),
        )

        val routine = DeviceRoutineAnalyzer.estimateRoutine(
            day = day,
            zone = zone,
            nowMs = ts(day, 12, 0),
            signals = signals,
        )
        assertNotNull(routine)
        assertEquals("10:00", routine?.wakeUpTime)
        assertNull("14h inferred gap must be rejected", routine?.sleepBedtime)
        assertNull("14h inferred sleep duration must be rejected", routine?.estimatedSleepMinutes)
    }

    @Test
    fun estimatesBedtimeForCompletedPastDayAndPrefersHealthConnectSleep() {
        val zone = ZoneId.of("Europe/Rome")
        val pastDay = LocalDate.of(2026, 12, 20)
        val today = LocalDate.of(2026, 12, 21)
        fun ts(d: LocalDate, hh: Int, mm: Int, ss: Int = 0): Long =
            d.atTime(LocalTime.of(hh, mm, ss)).atZone(zone).toInstant().toEpochMilli()

        val signals = listOf(
            UsageSignal(ts(pastDay, 23, 35), UsageSignalKind.APP_RESUMED, "com.whatsapp"),
            UsageSignal(ts(pastDay, 23, 40), UsageSignalKind.APP_PAUSED, "com.whatsapp"),
            UsageSignal(ts(today, 6, 10), UsageSignalKind.APP_RESUMED, "com.android.chrome"),
            UsageSignal(ts(today, 6, 15), UsageSignalKind.APP_PAUSED, "com.android.chrome"),
        )

        val pastRoutine = DeviceRoutineAnalyzer.estimateRoutine(
            day = pastDay,
            zone = zone,
            nowMs = ts(today, 12, 0),
            signals = signals,
        )
        assertEquals("23:35", pastRoutine?.bedtime)

        val hcRoutine = DeviceRoutineAnalyzer.estimateRoutine(
            day = today,
            zone = zone,
            nowMs = ts(today, 12, 0),
            signals = signals,
            healthConnectSleep = HealthSleepWindow(
                startMs = ts(pastDay, 23, 45),
                endMs = ts(today, 7, 15),
            ),
        )
        assertEquals("07:15", hcRoutine?.wakeUpTime)
        assertEquals(450, hcRoutine?.estimatedSleepMinutes)
    }
}
