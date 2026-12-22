package io.journalos.mobile.collectors

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.DistanceRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.records.TotalCaloriesBurnedRecord
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import io.journalos.mobile.core.db.PendingEvidenceEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import okhttp3.OkHttpClient
import okhttp3.Request
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.tan

data class TodayTelemetrySnapshot(
    val steps: Int = 0,
    val distanceKm: Double = 0.0,
    val wakeUpTime: String? = null,
    val bedtime: String? = null,
    val screenTimeMinutes: Int = 0,
    val unlockCount: Int = 0,
    val weatherSummary: String? = null,
    val lastPlace: String? = null,
)

object TodayTelemetryHelper {
    private const val PREFS = "journalos_telemetry_prefs"
    private const val KEY_DAY = "day"
    private const val KEY_STEPS = "steps"
    private const val KEY_DIST_KM = "dist_km"
    private const val KEY_WAKE = "wake"
    private const val KEY_BED = "bed"
    private const val KEY_SCREEN = "screen"
    private const val KEY_UNLOCKS = "unlocks"
    private const val KEY_WEATHER = "weather"
    private const val KEY_LAST_LAT = "last_lat"
    private const val KEY_LAST_LON = "last_lon"
    private const val KEY_LAST_PLACE = "last_place"

    private const val KEY_HW_BOOT_ID = "hw_boot_ts"
    private const val KEY_HW_DAY = "hw_day"
    private const val KEY_HW_BASE = "hw_base_steps"
    private const val KEY_HW_CARRY = "hw_carry_steps"

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun ensureDay(context: Context): String {
        val today = LocalDate.now().toString()
        val p = prefs(context)
        if (p.getString(KEY_DAY, null) != today) {
            p.edit()
                .putString(KEY_DAY, today)
                .putInt(KEY_STEPS, 0)
                .putFloat(KEY_DIST_KM, 0f)
                .remove(KEY_WAKE)
                .remove(KEY_BED)
                .putInt(KEY_SCREEN, 0)
                .putInt(KEY_UNLOCKS, 0)
                .remove(KEY_WEATHER)
                .apply()
        }
        return today
    }

    fun saveLastLocation(context: Context, lat: Double, lon: Double, placeName: String?) {
        prefs(context).edit()
            .putString(KEY_LAST_LAT, lat.toString())
            .putString(KEY_LAST_LON, lon.toString())
            .apply {
                if (!placeName.isNullOrBlank()) putString(KEY_LAST_PLACE, placeName)
            }
            .apply()
    }

    fun getLastLocation(context: Context): Triple<Double, Double, String>? {
        val p = prefs(context)
        val lat = p.getString(KEY_LAST_LAT, null)?.toDoubleOrNull() ?: return null
        val lon = p.getString(KEY_LAST_LON, null)?.toDoubleOrNull() ?: return null
        val place = p.getString(KEY_LAST_PLACE, null)?.takeIf { it.isNotBlank() } ?: "Torino"
        return Triple(lat, lon, place)
    }

    fun updateSteps(context: Context, steps: Int, distKm: Double) {
        ensureDay(context)
        val p = prefs(context)
        p.edit()
            .putInt(KEY_STEPS, max(p.getInt(KEY_STEPS, 0), steps))
            .putFloat(KEY_DIST_KM, max(p.getFloat(KEY_DIST_KM, 0f), distKm.toFloat()))
            .apply()
    }

    fun updateRoutine(context: Context, wake: String?, bed: String?, unlocks: Int) {
        ensureDay(context)
        val p = prefs(context)
        p.edit().apply {
            if (!wake.isNullOrBlank()) putString(KEY_WAKE, wake)
            if (!bed.isNullOrBlank()) putString(KEY_BED, bed)
            if (unlocks > 0) putInt(KEY_UNLOCKS, max(p.getInt(KEY_UNLOCKS, 0), unlocks))
        }.apply()
    }

    fun updateScreenTime(context: Context, minutes: Int) {
        ensureDay(context)
        val p = prefs(context)
        p.edit().putInt(KEY_SCREEN, max(p.getInt(KEY_SCREEN, 0), minutes)).apply()
    }

    fun updateWeatherSummary(context: Context, summary: String) {
        ensureDay(context)
        prefs(context).edit().putString(KEY_WEATHER, summary).apply()
    }

    fun readSnapshot(context: Context): TodayTelemetrySnapshot {
        ensureDay(context)
        val p = prefs(context)
        return TodayTelemetrySnapshot(
            steps = p.getInt(KEY_STEPS, 0),
            distanceKm = p.getFloat(KEY_DIST_KM, 0f).toDouble(),
            wakeUpTime = p.getString(KEY_WAKE, null),
            bedtime = p.getString(KEY_BED, null),
            screenTimeMinutes = p.getInt(KEY_SCREEN, 0),
            unlockCount = p.getInt(KEY_UNLOCKS, 0),
            weatherSummary = p.getString(KEY_WEATHER, null),
            lastPlace = p.getString(KEY_LAST_PLACE, null),
        )
    }

    /**
     * Reboot-safe daily step counter delta calculator for Sensor.TYPE_STEP_COUNTER.
     */
    fun recordHardwareCounter(context: Context, rawTotalSinceBoot: Int): Int {
        val today = LocalDate.now().toString()
        val approxBootMs = System.currentTimeMillis() - SystemClock.elapsedRealtime()
        val bootBucket = approxBootMs / 60_000L
        val p = prefs(context)

        val storedDay = p.getString(KEY_HW_DAY, null)
        val storedBoot = p.getLong(KEY_HW_BOOT_ID, -1L)
        var base = p.getInt(KEY_HW_BASE, -1)
        var carry = p.getInt(KEY_HW_CARRY, 0)

        if (storedDay != today) {
            base = rawTotalSinceBoot
            carry = 0
        } else if (base < 0 || rawTotalSinceBoot < base || (storedBoot > 0 && kotlin.math.abs(storedBoot - bootBucket) > 5)) {
            val prevSteps = p.getInt(KEY_STEPS, 0)
            carry = max(carry, prevSteps)
            base = rawTotalSinceBoot
        }

        val todaySteps = max(0, carry + (rawTotalSinceBoot - base))
        p.edit()
            .putString(KEY_HW_DAY, today)
            .putLong(KEY_HW_BOOT_ID, bootBucket)
            .putInt(KEY_HW_BASE, base)
            .putInt(KEY_HW_CARRY, carry)
            .apply()

        return todaySteps
    }
}

object WeatherCodeMapper {
    fun mapWmoCondition(wmoCode: Int, precipMm: Double): String {
        return when {
            wmoCode in listOf(71, 73, 75, 77, 85, 86) -> "snow"
            wmoCode in listOf(51, 53, 55, 56, 57, 61, 63, 65, 66, 67, 80, 81, 82, 95, 96, 99) || precipMm >= 2.0 -> "rain"
            wmoCode in listOf(0, 1) -> "sunny"
            wmoCode == 2 -> "mixed"
            else -> "cloudy"
        }
    }

    fun mapTemperatureRange(avgC: Double): String = when {
        avgC < 5.0 -> "very_cold"
        avgC < 14.0 -> "cold"
        avgC < 22.0 -> "mild"
        avgC <= 28.0 -> "warm"
        else -> "hot"
    }

    fun mapPrecipitation(precipMm: Double): String = when {
        precipMm < 0.5 -> "none"
        precipMm <= 8.0 -> "light"
        else -> "heavy"
    }

    fun mapDaylightHours(hours: Double): String = when {
        hours < 10.0 -> "very_short"
        hours <= 14.0 -> "normal"
        else -> "very_long"
    }

    fun estimateStepsToDistanceKm(steps: Int): Double {
        return ((steps * 0.000762) * 100.0).roundToInt() / 100.0
    }

    fun calculateDaylightHours(latDeg: Double, date: LocalDate): Double {
        val doy = date.dayOfYear
        val latRad = Math.toRadians(latDeg.coerceIn(-66.0, 66.0))
        val decl = Math.toRadians(23.44) * sin(Math.toRadians((360.0 / 365.0) * (doy - 81)))
        val cosH = (-tan(latRad) * tan(decl)).coerceIn(-1.0, 1.0)
        val haDeg = Math.toDegrees(acos(cosH))
        return (((2.0 * haDeg) / 15.0) * 100.0).roundToInt() / 100.0
    }
}

class StepsAndPedometerCollector : EvidenceCollector {

    override val spec: CollectorSpec = CollectorCatalog.ALL_SPECS.first { it.id == "steps_and_pedometer" }

    override fun hasPermission(context: Context): Boolean {
        val perms = spec.runtimePermissions
        val hasRuntime = perms.isEmpty() || perms.all {
            ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
        }
        return hasRuntime || HealthConnectCollector.isAvailable(context)
    }

    override suspend fun collectIncremental(
        context: Context,
        currentCursor: String?,
    ): CollectorRunResult {
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        val items = mutableListOf<PendingEvidenceEntity>()

        // 1. Hardware step counter (works on Xiaomi/all Android phones without smartwatch)
        val hwRaw = readHardwareStepCounter(context)
        val hwTodaySteps = hwRaw?.let { TodayTelemetryHelper.recordHardwareCounter(context, it) } ?: 0

        // 2. Fuse with Health Connect steps, distance & calories (last 7 days)
        val hcStepsByDay = mutableMapOf<LocalDate, Long>()
        val hcDistByDay = mutableMapOf<LocalDate, Double>()
        val hcCalByDay = mutableMapOf<LocalDate, Double>()

        if (HealthConnectCollector.isAvailable(context)) {
            runCatching {
                val client = HealthConnectClient.getOrCreate(context)
                val granted = client.permissionController.getGrantedPermissions()
                val startInstant = today.minusDays(7).atStartOfDay(zone).toInstant()
                val filter = TimeRangeFilter.between(startInstant, Instant.now())

                if (granted.contains(HealthPermission.getReadPermission(StepsRecord::class))) {
                    client.readRecords(ReadRecordsRequest(StepsRecord::class, filter)).records
                        .groupBy { it.endTime.atZone(zone).toLocalDate() }
                        .forEach { (d, recs) -> hcStepsByDay[d] = recs.sumOf { it.count } }
                }
                if (granted.contains(HealthPermission.getReadPermission(DistanceRecord::class))) {
                    client.readRecords(ReadRecordsRequest(DistanceRecord::class, filter)).records
                        .groupBy { it.endTime.atZone(zone).toLocalDate() }
                        .forEach { (d, recs) ->
                            hcDistByDay[d] = recs.sumOf { it.distance.inKilometers }
                        }
                }
                if (granted.contains(HealthPermission.getReadPermission(TotalCaloriesBurnedRecord::class))) {
                    client.readRecords(ReadRecordsRequest(TotalCaloriesBurnedRecord::class, filter)).records
                        .groupBy { it.endTime.atZone(zone).toLocalDate() }
                        .forEach { (d, recs) ->
                            hcCalByDay[d] = recs.sumOf { it.energy.inKilocalories }
                        }
                }
            }
        }

        val allDays = (hcStepsByDay.keys + hcDistByDay.keys + setOf(today)).sorted()
        var todayFinalSteps = hwTodaySteps
        var todayFinalDist = WeatherCodeMapper.estimateStepsToDistanceKm(hwTodaySteps)

        for (day in allDays) {
            val hcSteps = hcStepsByDay[day]?.toInt() ?: 0
            val steps = if (day == today) max(hwTodaySteps, hcSteps) else hcSteps
            val distKm = hcDistByDay[day]?.takeIf { it > 0.0 }?.let { (it * 100.0).roundToInt() / 100.0 }
                ?: WeatherCodeMapper.estimateStepsToDistanceKm(steps)
            if (steps <= 0 && distKm <= 0.0) continue

            val activeMins = max(1, (steps / 100.0).roundToInt())
            val calories = hcCalByDay[day]?.takeIf { it > 0.0 } ?: (steps * 0.04)
            val source = when {
                day == today && hwTodaySteps >= hcSteps && hwTodaySteps > 0 -> "hardware_step_counter"
                else -> "health_connect"
            }

            if (day == today) {
                todayFinalSteps = steps
                todayFinalDist = distKm
                TodayTelemetryHelper.updateSteps(context, steps, distKm)
            }

            val payload = buildJsonObject {
                put("logical_date", day.toString())
                put("steps", steps)
                put("distance_km", distKm)
                put("active_minutes", activeMins)
                put("calories_kcal", calories.roundToInt())
                put("source", source)
                put("summary", "$steps passi (${String.format("%.2f", distKm)} km)")
            }

            val dayEndMs = day.atTime(23, 55).atZone(zone).toInstant().toEpochMilli()
                .coerceAtMost(System.currentTimeMillis())
            val stepBucket = steps / 250

            items.add(
                CollectorCatalog.buildEntity(
                    eventId = "steps:$day:b$stepBucket",
                    collectorId = spec.id,
                    acquisitionMethod = if (source == "hardware_step_counter") "hardware_step_counter" else "health_connect_api",
                    occurredAtMs = dayEndMs,
                    payload = payload,
                    completenessLevel = "complete",
                    confidence = 0.94,
                ),
            )
        }

        return CollectorRunResult(
            collectorId = spec.id,
            items = items,
            nextCursor = today.toString(),
            summary = "Passi oggi: $todayFinalSteps (${String.format("%.2f", todayFinalDist)} km)",
        )
    }

    private suspend fun readHardwareStepCounter(context: Context): Int? = withTimeoutOrNull(1800L) {
        val sm = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager ?: return@withTimeoutOrNull null
        val sensor = sm.getDefaultSensor(Sensor.TYPE_STEP_COUNTER) ?: return@withTimeoutOrNull null

        suspendCancellableCoroutine { cont ->
            val listener = object : SensorEventListener {
                override fun onSensorChanged(event: SensorEvent?) {
                    val value = event?.values?.firstOrNull()?.toInt()
                    sm.unregisterListener(this)
                    if (cont.isActive) cont.resume(value)
                }

                override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
            }
            val ok = sm.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_NORMAL)
            if (!ok && cont.isActive) {
                cont.resume(null)
            }
            cont.invokeOnCancellation { sm.unregisterListener(listener) }
        }
    }
}

class ActivityRecognitionCollector : EvidenceCollector {

    override val spec: CollectorSpec = CollectorCatalog.ALL_SPECS.first { it.id == "activity_recognition" }

    override fun hasPermission(context: Context): Boolean {
        val perms = spec.runtimePermissions
        return perms.isEmpty() || perms.all {
            ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
        }
    }

    override suspend fun collectIncremental(
        context: Context,
        currentCursor: String?,
    ): CollectorRunResult {
        val today = LocalDate.now()
        val snap = TodayTelemetryHelper.readSnapshot(context)
        if (snap.steps < 1000) {
            return CollectorRunResult(spec.id, emptyList(), currentCursor, "In attesa di passi/mobilità significativi")
        }

        val activityType = if (snap.steps >= 10000) "walking" else "walking"
        val payload = buildJsonObject {
            put("logical_date", today.toString())
            put("activity_type", activityType)
            put("travel_mode", "walk")
            put("steps", snap.steps)
            put("distance_km", snap.distanceKm)
            put("summary", "Mobilità rilevata: camminata (${snap.steps} passi / ${String.format("%.1f", snap.distanceKm)} km)")
        }

        val entity = CollectorCatalog.buildEntity(
            eventId = "actrec:$today:walk:${snap.steps / 1000}",
            collectorId = spec.id,
            acquisitionMethod = "activity_recognition_transition_api",
            occurredAtMs = System.currentTimeMillis(),
            payload = payload,
            completenessLevel = "sampled",
            confidence = 0.85,
        )

        return CollectorRunResult(
            collectorId = spec.id,
            items = listOf(entity),
            nextCursor = today.toString(),
            summary = "Mobilità giornaliera aggiornata (${snap.steps} passi)",
        )
    }
}

class DeviceRoutineCollector : EvidenceCollector {

    override val spec: CollectorSpec = CollectorCatalog.ALL_SPECS.first { it.id == "device_routine" }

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
        val hhMm = DateTimeFormatter.ofPattern("HH:mm").withZone(zone)
        val items = mutableListOf<PendingEvidenceEntity>()

        for (offset in 6L downTo 0L) {
            val day = today.minusDays(offset)
            val routine = computeRoutineForLogicalDay(usm, day, zone, hhMm) ?: continue

            if (day == today) {
                TodayTelemetryHelper.updateRoutine(context, routine.wakeUpTime, routine.bedtime, routine.unlockCount)
            }

            val dayTypeHint = if (day.dayOfWeek == DayOfWeek.SATURDAY || day.dayOfWeek == DayOfWeek.SUNDAY) {
                "weekend"
            } else {
                "workday"
            }

            val alarmClock = runCatching {
                val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
                am?.nextAlarmClock?.triggerTime?.let { hhMm.format(Instant.ofEpochMilli(it)) }
            }.getOrNull()

            val isCharging = runCatching {
                val bm = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
                bm?.isCharging
            }.getOrNull()

            val payload = buildJsonObject {
                put("logical_date", day.toString())
                routine.wakeUpTime?.let { put("wake_up_time", it) }
                routine.bedtime?.let { put("bedtime", it) }
                routine.estimatedSleepMinutes?.let { put("estimated_sleep_minutes", it) }
                put("unlock_count", routine.unlockCount)
                routine.firstApp?.let { put("first_app", it) }
                routine.lastApp?.let { put("last_app", it) }
                put("day_type_hint", dayTypeHint)
                if (day == today && alarmClock != null) put("next_alarm_time", alarmClock)
                if (day == today && isCharging != null) put("is_charging", isCharging)
                put(
                    "summary",
                    "Routine $day: sveglia ${routine.wakeUpTime ?: "?"}, ultimo uso ${routine.bedtime ?: "?"}, ${routine.unlockCount} sblocchi",
                )
            }

            val stampSuffix = if (day == today) ":h${System.currentTimeMillis() / 3_600_000L}" else ""
            val occurredMs = day.atTime(23, 50).atZone(zone).toInstant().toEpochMilli()
                .coerceAtMost(System.currentTimeMillis())

            items.add(
                CollectorCatalog.buildEntity(
                    eventId = "routine:$day$stampSuffix",
                    collectorId = spec.id,
                    acquisitionMethod = "usage_stats_events",
                    occurredAtMs = occurredMs,
                    payload = payload,
                    completenessLevel = "complete",
                    inferenceLevel = "inferred",
                    confidence = 0.84,
                ),
            )
        }

        return CollectorRunResult(
            collectorId = spec.id,
            items = items,
            nextCursor = today.toString(),
            summary = "Routine sveglia/bedtime calcolata per ${items.size} giorni",
        )
    }

    data class DayRoutine(
        val wakeUpTime: String?,
        val bedtime: String?,
        val estimatedSleepMinutes: Int?,
        val unlockCount: Int,
        val firstApp: String?,
        val lastApp: String?,
    )

    companion object {
        fun computeRoutineForLogicalDay(
            usm: UsageStatsManager,
            day: LocalDate,
            zone: ZoneId,
            hhMm: DateTimeFormatter,
        ): DayRoutine? {
            val windowStartMs = day.atTime(LocalTime.of(4, 0)).atZone(zone).toInstant().toEpochMilli()
            val windowEndMs = day.plusDays(1).atTime(LocalTime.of(3, 30)).atZone(zone).toInstant().toEpochMilli()
                .coerceAtMost(System.currentTimeMillis())
            if (windowEndMs <= windowStartMs) return null

            val events = runCatching { usm.queryEvents(windowStartMs, windowEndMs) }.getOrNull() ?: return null
            val ev = UsageEvents.Event()

            var firstMorningMs: Long? = null
            var firstMorningApp: String? = null
            var lastEveningMs: Long? = null
            var lastEveningApp: String? = null
            var unlocks = 0

            while (events.hasNextEvent()) {
                events.getNextEvent(ev)
                val ts = ev.timeStamp
                val type = ev.eventType

                if (type == UsageEvents.Event.KEYGUARD_HIDDEN) {
                    unlocks++
                }

                val isInteractive = type == UsageEvents.Event.ACTIVITY_RESUMED ||
                    type == UsageEvents.Event.KEYGUARD_HIDDEN ||
                    type == UsageEvents.Event.SCREEN_INTERACTIVE

                if (!isInteractive) continue

                val localDt = Instant.ofEpochMilli(ts).atZone(zone)
                val localDate = localDt.toLocalDate()
                val hour = localDt.hour

                // First morning interaction (04:15 - 13:30)
                if (localDate == day && (hour > 4 || (hour == 4 && localDt.minute >= 15)) && hour <= 13) {
                    if (firstMorningMs == null || ts < firstMorningMs) {
                        firstMorningMs = ts
                        if (!ev.packageName.isNullOrBlank()) firstMorningApp = ev.packageName
                    }
                }

                // Last evening/night interaction (20:30 same day -> 03:30 next day)
                val isEvening = (localDate == day && (hour > 20 || (hour == 20 && localDt.minute >= 30))) ||
                    (localDate == day.plusDays(1) && hour <= 3)
                if (isEvening && (lastEveningMs == null || ts > lastEveningMs)) {
                    lastEveningMs = ts
                    if (!ev.packageName.isNullOrBlank()) lastEveningApp = ev.packageName
                }
            }

            if (firstMorningMs == null && lastEveningMs == null && unlocks == 0) return null

            val wakeStr = firstMorningMs?.let { hhMm.format(Instant.ofEpochMilli(it)) }
            val bedStr = lastEveningMs?.let { hhMm.format(Instant.ofEpochMilli(it)) }

            return DayRoutine(
                wakeUpTime = wakeStr,
                bedtime = bedStr,
                estimatedSleepMinutes = null,
                unlockCount = unlocks,
                firstApp = firstMorningApp,
                lastApp = lastEveningApp,
            )
        }
    }
}

class WeatherContextCollector : EvidenceCollector {

    override val spec: CollectorSpec = CollectorCatalog.ALL_SPECS.first { it.id == "weather_context" }

    override fun hasPermission(context: Context): Boolean = true

    override suspend fun collectIncremental(
        context: Context,
        currentCursor: String?,
    ): CollectorRunResult = withContext(Dispatchers.IO) {
        val loc = TodayTelemetryHelper.getLastLocation(context) ?: Triple(45.0703, 7.6869, "Torino")
        val lat = loc.first
        val lon = loc.second
        val city = loc.third.substringBefore(",").trim().ifBlank { "Torino" }

        val url = "https://api.open-meteo.com/v1/forecast" +
            "?latitude=${String.format(java.util.Locale.US, "%.4f", lat)}" +
            "&longitude=${String.format(java.util.Locale.US, "%.4f", lon)}" +
            "&past_days=14&forecast_days=1" +
            "&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_sum,daylight_duration" +
            "&timezone=auto"

        val client = OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .build()

        val rawBody = runCatching {
            client.newCall(Request.Builder().url(url).get().build()).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                resp.body?.string()
            }
        }.getOrNull() ?: return@withContext CollectorRunResult(
            collectorId = spec.id,
            items = emptyList(),
            nextCursor = currentCursor,
            summary = "Meteo Open-Meteo temporaneamente non raggiungibile",
        )

        val json = Json { ignoreUnknownKeys = true }
        val root = runCatching { json.parseToJsonElement(rawBody).jsonObject }.getOrNull()
            ?: return@withContext CollectorRunResult(spec.id, emptyList(), currentCursor, "Risposta meteo non valida")

        val daily = root["daily"]?.jsonObject
            ?: return@withContext CollectorRunResult(spec.id, emptyList(), currentCursor, "Dati daily meteo mancanti")

        val dates = daily["time"]?.jsonArray.orEmpty()
        val codes = daily["weather_code"]?.jsonArray.orEmpty()
        val maxArr = daily["temperature_2m_max"]?.jsonArray.orEmpty()
        val minArr = daily["temperature_2m_min"]?.jsonArray.orEmpty()
        val precArr = daily["precipitation_sum"]?.jsonArray.orEmpty()
        val dayArr = daily["daylight_duration"]?.jsonArray.orEmpty()

        val zone = ZoneId.systemDefault()
        val todayStr = LocalDate.now(zone).toString()
        val items = mutableListOf<PendingEvidenceEntity>()

        for (i in dates.indices) {
            val dStr = dates[i].jsonPrimitive.content
            val code = codes.getOrNull(i)?.jsonPrimitive?.intOrNull ?: 3
            val maxC = maxArr.getOrNull(i)?.jsonPrimitive?.doubleOrNull ?: continue
            val minC = minArr.getOrNull(i)?.jsonPrimitive?.doubleOrNull ?: continue
            val precipMm = precArr.getOrNull(i)?.jsonPrimitive?.doubleOrNull ?: 0.0
            val daylightSec = dayArr.getOrNull(i)?.jsonPrimitive?.doubleOrNull
            val daylightHrs = if (daylightSec != null) {
                ((daylightSec / 3600.0) * 100.0).roundToInt() / 100.0
            } else {
                WeatherCodeMapper.calculateDaylightHours(lat, LocalDate.parse(dStr))
            }

            val condition = WeatherCodeMapper.mapWmoCondition(code, precipMm)
            val tempRange = WeatherCodeMapper.mapTemperatureRange((minC + maxC) / 2.0)
            val precipBucket = WeatherCodeMapper.mapPrecipitation(precipMm)
            val daylightBucket = WeatherCodeMapper.mapDaylightHours(daylightHrs)

            if (dStr == todayStr) {
                TodayTelemetryHelper.updateWeatherSummary(
                    context,
                    "$city: $condition (${minC.roundToInt()}°–${maxC.roundToInt()}°C)",
                )
            }

            val payload = buildJsonObject {
                put("logical_date", dStr)
                put("city", city)
                put("latitude", lat)
                put("longitude", lon)
                put("condition", condition)
                put("temperature_range", tempRange)
                put("temp_min_c", (minC * 10.0).roundToInt() / 10.0)
                put("temp_max_c", (maxC * 10.0).roundToInt() / 10.0)
                put("precipitation", precipBucket)
                put("precipitation_mm", (precipMm * 10.0).roundToInt() / 10.0)
                put("daylight", daylightBucket)
                put("daylight_hours", daylightHrs)
                put("summary", "$city $dStr: $condition, ${minC.roundToInt()}°..${maxC.roundToInt()}°C")
            }

            val occurredMs = LocalDate.parse(dStr).atTime(12, 0).atZone(zone).toInstant().toEpochMilli()
            items.add(
                CollectorCatalog.buildEntity(
                    eventId = "wx:$dStr:$city",
                    collectorId = spec.id,
                    acquisitionMethod = "open_meteo_api",
                    occurredAtMs = occurredMs,
                    payload = payload,
                    completenessLevel = "complete",
                    confidence = 0.96,
                ),
            )
        }

        CollectorRunResult(
            collectorId = spec.id,
            items = items,
            nextCursor = todayStr,
            summary = "Meteo $city aggiornato (${items.size} giorni)",
        )
    }
}

class WifiAndBluetoothContextCollector : EvidenceCollector {

    override val spec: CollectorSpec = CollectorCatalog.ALL_SPECS.first { it.id == "wifi_and_bluetooth_context" }

    override fun hasPermission(context: Context): Boolean = true

    @SuppressLint("MissingPermission")
    override suspend fun collectIncremental(
        context: Context,
        currentCursor: String?,
    ): CollectorRunResult {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val caps = cm?.getNetworkCapabilities(cm.activeNetwork)
        val transport = when {
            caps == null -> "offline"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cellular"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "vpn"
            else -> "other"
        }

        var inCarBt = false
        var audioHeadset = false
        val connectedNames = mutableListOf<String>()

        val hasBtPerm = Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

        if (hasBtPerm) {
            runCatching {
                val bm = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
                bm?.adapter?.bondedDevices?.forEach { dev ->
                    val name = dev.name?.trim().orEmpty()
                    val lower = name.lowercase()
                    val major = dev.bluetoothClass?.majorDeviceClass
                    val isConnected = runCatching {
                        dev.javaClass.getMethod("isConnected").invoke(dev) as? Boolean ?: false
                    }.getOrDefault(false)
                    if (!isConnected) return@forEach

                    if (name.isNotBlank()) connectedNames.add(name)
                    if (
                        major == BluetoothClass.Device.Major.AUDIO_VIDEO &&
                        (lower.contains("car") || lower.contains("auto") || lower.contains("sync") ||
                            lower.contains("uconnect") || lower.contains("vw") || lower.contains("audi") ||
                            lower.contains("bmw") || lower.contains("fiat") || lower.contains("mycar") ||
                            lower.contains("toyota") || lower.contains("mercedes") || lower.contains("kia"))
                    ) {
                        inCarBt = true
                    } else if (major == BluetoothClass.Device.Major.AUDIO_VIDEO) {
                        audioHeadset = true
                    }
                }
            }
        }

        val bucket30Min = System.currentTimeMillis() / (30L * 60_000L)
        val payload = buildJsonObject {
            put("transport", transport)
            put("in_car_bluetooth", inCarBt)
            put("audio_headset_connected", audioHeadset)
            putJsonArray("connected_bt_names") {
                connectedNames.take(5).forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) }
            }
            put("summary", "Rete: $transport" + (if (inCarBt) " • Auto BT collegata" else "") + (if (audioHeadset) " • Cuffie/Audio BT" else ""))
        }

        val entity = CollectorCatalog.buildEntity(
            eventId = "ctx:$bucket30Min:$transport:${if (inCarBt) 1 else 0}",
            collectorId = spec.id,
            acquisitionMethod = "connectivity_and_bluetooth_manager",
            occurredAtMs = System.currentTimeMillis(),
            payload = payload,
            completenessLevel = "sampled",
            confidence = 0.88,
        )

        return CollectorRunResult(
            collectorId = spec.id,
            items = listOf(entity),
            nextCursor = bucket30Min.toString(),
            summary = "Contesto rete=$transport, autoBT=$inCarBt",
        )
    }
}
