package io.journalos.mobile.collectors

import android.Manifest
import android.annotation.SuppressLint
import android.app.usage.UsageStatsManager
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.location.Geocoder
import android.provider.CalendarContract
import androidx.core.content.ContextCompat
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import io.journalos.mobile.core.db.PendingEvidenceEntity
import kotlinx.coroutines.tasks.await
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import kotlin.math.roundToInt

class CalendarCollector : EvidenceCollector {

    override val spec: CollectorSpec = CollectorCatalog.ALL_SPECS.first { it.id == "calendar_events" }

    override fun hasPermission(context: Context): Boolean {
        return ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED
    }

    override suspend fun collectIncremental(
        context: Context,
        currentCursor: String?,
    ): CollectorRunResult {
        val nowMs = System.currentTimeMillis()
        val startWindowMs = currentCursor?.toLongOrNull() ?: (nowMs - 30L * 24L * 3600L * 1000L)
        val endWindowMs = nowMs + (7L * 24L * 3600L * 1000L)
        val collected = mutableListOf<PendingEvidenceEntity>()
        var latestCapturedBegin = startWindowMs

        val builder = CalendarContract.Instances.CONTENT_URI.buildUpon()
        ContentUris.appendId(builder, startWindowMs)
        ContentUris.appendId(builder, endWindowMs)

        val projection = arrayOf(
            CalendarContract.Instances.EVENT_ID,
            CalendarContract.Instances.TITLE,
            CalendarContract.Instances.DESCRIPTION,
            CalendarContract.Instances.EVENT_LOCATION,
            CalendarContract.Instances.BEGIN,
            CalendarContract.Instances.END,
        )

        context.contentResolver.query(
            builder.build(),
            projection,
            null,
            null,
            "${CalendarContract.Instances.BEGIN} ASC",
        )?.use { cursor ->
            val idxEventId = cursor.getColumnIndexOrThrow(CalendarContract.Instances.EVENT_ID)
            val idxTitle = cursor.getColumnIndexOrThrow(CalendarContract.Instances.TITLE)
            val idxDesc = cursor.getColumnIndexOrThrow(CalendarContract.Instances.DESCRIPTION)
            val idxLoc = cursor.getColumnIndexOrThrow(CalendarContract.Instances.EVENT_LOCATION)
            val idxBegin = cursor.getColumnIndexOrThrow(CalendarContract.Instances.BEGIN)
            val idxEnd = cursor.getColumnIndexOrThrow(CalendarContract.Instances.END)

            var count = 0
            while (cursor.moveToNext() && count < 250) {
                val eventId = cursor.getLong(idxEventId)
                val title = cursor.getString(idxTitle)?.trim().orEmpty()
                val beginMs = cursor.getLong(idxBegin)
                val endMs = cursor.getLong(idxEnd)
                if (title.isBlank() || beginMs <= startWindowMs) continue
                count++

                val desc = cursor.getString(idxDesc)?.trim().orEmpty()
                val location = cursor.getString(idxLoc)?.trim().orEmpty()
                val durationMins = ((endMs - beginMs).coerceAtLeast(0L) / 60_000L).toInt()
                if (beginMs <= nowMs && beginMs > latestCapturedBegin) {
                    latestCapturedBegin = beginMs
                }

                val attendees = mutableListOf<String>()
                runCatching {
                    context.contentResolver.query(
                        CalendarContract.Attendees.CONTENT_URI,
                        arrayOf(CalendarContract.Attendees.ATTENDEE_NAME, CalendarContract.Attendees.ATTENDEE_EMAIL),
                        "${CalendarContract.Attendees.EVENT_ID} = ?",
                        arrayOf(eventId.toString()),
                        null,
                    )?.use { ac ->
                        while (ac.moveToNext() && attendees.size < 10) {
                            val aName = ac.getString(0)?.trim().takeIf { !it.isNullOrBlank() }
                                ?: ac.getString(1)?.substringBefore("@")?.trim()
                            if (!aName.isNullOrBlank()) attendees.add(aName)
                        }
                    }
                }

                val payload = buildJsonObject {
                    put("title", title)
                    if (desc.isNotBlank()) put("description", desc.take(600))
                    if (location.isNotBlank()) put("location", location)
                    if (attendees.isNotEmpty()) {
                        put("attendees", kotlinx.serialization.json.JsonArray(attendees.distinct().map { kotlinx.serialization.json.JsonPrimitive(it) }))
                    }
                    put("duration_minutes", durationMins)
                    put("event_type", if (title.lowercase().contains("ferie") || title.lowercase().contains("vacanza")) "vacation" else "meeting")
                    put("attendance_confirmed", beginMs <= nowMs)
                }

                collected.add(
                    CollectorCatalog.buildEntity(
                        eventId = "cal:$eventId:$beginMs",
                        collectorId = spec.id,
                        acquisitionMethod = "calendar_contract_provider",
                        occurredAtMs = beginMs,
                        payload = payload,
                        completenessLevel = "complete",
                        confidence = 0.92,
                    ),
                )
            }
        }

        return CollectorRunResult(
            collectorId = spec.id,
            items = collected,
            nextCursor = latestCapturedBegin.toString(),
            summary = "Eventi calendario: ${collected.size}",
        )
    }
}

class AppUsageCollector : EvidenceCollector {

    override val spec: CollectorSpec = CollectorCatalog.ALL_SPECS.first { it.id == "app_usage" }

    override fun hasPermission(context: Context): Boolean {
        return CollectorCatalog.hasUsageStatsPermission(context)
    }

    override suspend fun collectIncremental(
        context: Context,
        currentCursor: String?,
    ): CollectorRunResult {
        val usm = context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
            ?: return CollectorRunResult(spec.id, emptyList(), currentCursor, "UsageStatsManager non disponibile")

        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        val startDay = currentCursor?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
            ?: today.minusDays(7)

        val items = mutableListOf<PendingEvidenceEntity>()
        var day = startDay
        while (!day.isAfter(today)) {
            val dayStartMs = day.atStartOfDay(zone).toInstant().toEpochMilli()
            val dayEndMs = day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli().coerceAtMost(System.currentTimeMillis())

            val stats = usm.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, dayStartMs, dayEndMs)
            val perPackageMins = mutableMapOf<String, Int>()
            stats.forEach { stat ->
                val mins = (stat.totalTimeInForeground / 60_000L).toInt()
                if (mins > 0 && stat.packageName != context.packageName) {
                    perPackageMins[stat.packageName] = (perPackageMins[stat.packageName] ?: 0) + mins
                }
            }

            val totalMins = perPackageMins.values.sum().coerceAtMost(1440)
            if (totalMins > 0) {
                var socialMins = 0
                var gamingMins = 0
                var musicMins = 0
                var videoMins = 0
                var workMins = 0
                var readingMins = 0
                var navMins = 0

                perPackageMins.forEach { (pkg, mins) ->
                    val lower = pkg.lowercase()
                    when {
                        SOCIAL_PKGS.any { lower.contains(it) } -> socialMins += mins
                        MUSIC_PKGS.any { lower.contains(it) } -> musicMins += mins
                        VIDEO_PKGS.any { lower.contains(it) } -> videoMins += mins
                        WORK_PKGS.any { lower.contains(it) } -> workMins += mins
                        READING_PKGS.any { lower.contains(it) } -> readingMins += mins
                        NAV_PKGS.any { lower.contains(it) } -> navMins += mins
                        lower.contains("game") || lower.contains("supercell") || lower.contains("riot") -> gamingMins += mins
                    }
                }

                val routine = DeviceRoutineCollector.computeRoutineForLogicalDay(
                    usm = usm,
                    day = day,
                    zone = zone,
                    hhMm = java.time.format.DateTimeFormatter.ofPattern("HH:mm").withZone(zone),
                )

                if (day == today) {
                    TodayTelemetryHelper.updateScreenTime(context, totalMins)
                    if (routine != null) {
                        TodayTelemetryHelper.updateRoutine(context, routine.wakeUpTime, routine.bedtime, routine.unlockCount)
                    }
                }

                val topAppsJson = buildJsonObject {
                    perPackageMins.entries
                        .sortedByDescending { it.value }
                        .take(15)
                        .forEach { (pkg, mins) -> put(pkg, mins) }
                }

                val payload = buildJsonObject {
                    put("logical_date", day.toString())
                    put("screen_time_minutes", totalMins)
                    put("social_media_minutes", socialMins.coerceAtMost(1440))
                    put("gaming_minutes", gamingMins.coerceAtMost(1440))
                    put("music_minutes", musicMins.coerceAtMost(1440))
                    put("video_minutes", videoMins.coerceAtMost(1440))
                    put("work_apps_minutes", workMins.coerceAtMost(1440))
                    put("reading_apps_minutes", readingMins.coerceAtMost(1440))
                    put("navigation_minutes", navMins.coerceAtMost(1440))
                    routine?.wakeUpTime?.let { put("wake_up_time", it) }
                    routine?.bedtime?.let { put("bedtime", it) }
                    routine?.let { put("unlock_count", it.unlockCount) }
                    put("app_usage", topAppsJson)
                    put("summary", "Screen time $day: $totalMins min" + (routine?.wakeUpTime?.let { " • sveglia $it" } ?: ""))
                }

                val stampSuffix = if (day == today) ":h${System.currentTimeMillis() / 3_600_000L}" else ""
                items.add(
                    CollectorCatalog.buildEntity(
                        eventId = "usage:$day$stampSuffix",
                        collectorId = spec.id,
                        acquisitionMethod = "usage_stats_manager",
                        occurredAtMs = dayEndMs,
                        payload = payload,
                        completenessLevel = "complete",
                        confidence = 0.96,
                    ),
                )
            }
            day = day.plusDays(1)
        }

        // Keep today re-collectable on next sync so end-of-day total stays accurate
        val nextCursor = today.toString()
        return CollectorRunResult(
            collectorId = spec.id,
            items = items,
            nextCursor = nextCursor,
            summary = "Giorni screen-time elaborati: ${items.size}",
        )
    }

    companion object {
        private val SOCIAL_PKGS = listOf("instagram", "facebook", "tiktok", "twitter", "reddit", "threads", "linkedin")
        private val MUSIC_PKGS = listOf("spotify", "music", "deezer", "tidal", "soundcloud", "audible", "pocketcasts")
        private val VIDEO_PKGS = listOf("youtube", "netflix", "primevideo", "disney", "twitch", "plex")
        private val WORK_PKGS = listOf("slack", "teams", "outlook", "gmail", "docs", "sheets", "termius", "authenticator", "notion", "jira", "github")
        private val READING_PKGS = listOf("kindle", "kobo", "readera", "medium", "substack", "wikipedia", "pocket", "epub")
        private val NAV_PKGS = listOf("apps.maps", "waze", "android.auto", "projection.gearhead")
    }
}

class LocationCollector : EvidenceCollector {

    override val spec: CollectorSpec = CollectorCatalog.ALL_SPECS.first { it.id == "gps_location" }

    override fun hasPermission(context: Context): Boolean {
        return ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
    }

    @SuppressLint("MissingPermission")
    override suspend fun collectIncremental(
        context: Context,
        currentCursor: String?,
    ): CollectorRunResult {
        val client = LocationServices.getFusedLocationProviderClient(context)
        val location = runCatching {
            client.getCurrentLocation(
                Priority.PRIORITY_BALANCED_POWER_ACCURACY,
                CancellationTokenSource().token,
            ).await()
        }.getOrNull() ?: runCatching { client.lastLocation.await() }.getOrNull()
            ?: return CollectorRunResult(spec.id, emptyList(), currentCursor, "Nessun fix GPS disponibile")

        val prevParts = currentCursor?.split(",")
        val prevLat = prevParts?.getOrNull(0)?.toDoubleOrNull()
        val prevLon = prevParts?.getOrNull(1)?.toDoubleOrNull()
        val distanceKm = if (prevLat != null && prevLon != null) {
            val results = FloatArray(1)
            android.location.Location.distanceBetween(prevLat, prevLon, location.latitude, location.longitude, results)
            ((results[0] / 1000.0) * 100.0).roundToInt() / 100.0
        } else {
            0.0
        }

        val placeName = resolvePlaceName(context, location.latitude, location.longitude)
        TodayTelemetryHelper.saveLastLocation(context, location.latitude, location.longitude, placeName)
        val bucket15Min = location.time / (15L * 60_000L)

        val payload = buildJsonObject {
            put("latitude", location.latitude)
            put("longitude", location.longitude)
            put("accuracy_meters", location.accuracy.toDouble())
            if (!placeName.isNullOrBlank()) put("place_name", placeName)
            put("distance_km", distanceKm)
        }

        val entity = CollectorCatalog.buildEntity(
            eventId = "loc:$bucket15Min",
            collectorId = spec.id,
            acquisitionMethod = "fused_location_provider",
            occurredAtMs = location.time,
            payload = payload,
            completenessLevel = "sampled",
            confidence = 0.88,
        )

        return CollectorRunResult(
            collectorId = spec.id,
            items = listOf(entity),
            nextCursor = "${location.latitude},${location.longitude}",
            summary = "Posizione campionata: ${placeName ?: "${location.latitude}, ${location.longitude}"}",
        )
    }

    @Suppress("DEPRECATION")
    private fun resolvePlaceName(context: Context, lat: Double, lon: Double): String? {
        return runCatching {
            val geocoder = Geocoder(context, Locale.getDefault())
            val addr = geocoder.getFromLocation(lat, lon, 1)?.firstOrNull() ?: return null
            listOfNotNull(addr.locality ?: addr.subAdminArea, addr.thoroughfare)
                .joinToString(", ")
                .takeIf { it.isNotBlank() }
        }.getOrNull()
    }
}
