package io.journalos.mobile.collectors

import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import androidx.exifinterface.media.ExifInterface
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.DistanceRecord
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.HeartRateVariabilityRmssdRecord
import androidx.health.connect.client.records.HydrationRecord
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.records.TotalCaloriesBurnedRecord
import androidx.health.connect.client.records.WeightRecord
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import io.journalos.mobile.core.db.PendingEvidenceEntity
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

class HealthConnectCollector : EvidenceCollector {

    override val spec: CollectorSpec = CollectorCatalog.ALL_SPECS.first { it.id == "health_connect" }

    override fun hasPermission(context: Context): Boolean = isAvailable(context)

    override suspend fun collectIncremental(
        context: Context,
        currentCursor: String?,
    ): CollectorRunResult {
        if (!isAvailable(context)) {
            return CollectorRunResult(spec.id, emptyList(), currentCursor, "Health Connect non installato")
        }
        val client = HealthConnectClient.getOrCreate(context)
        val granted = client.permissionController.getGrantedPermissions()
        if (granted.isEmpty()) {
            return CollectorRunResult(spec.id, emptyList(), currentCursor, "Nessun permesso Health Connect concesso")
        }

        val now = Instant.now()
        val since = currentCursor?.toLongOrNull()?.let { Instant.ofEpochMilli(it) }
            ?: now.minus(Duration.ofDays(14))
        val filter = TimeRangeFilter.between(since, now)
        val zone = ZoneId.systemDefault()
        val hhMm = DateTimeFormatter.ofPattern("HH:mm").withZone(zone)
        val items = mutableListOf<PendingEvidenceEntity>()

        if (granted.contains(HealthPermission.getReadPermission(SleepSessionRecord::class))) {
            val sleeps = client.readRecords(ReadRecordsRequest(SleepSessionRecord::class, filter)).records
            sleeps.forEach { rec ->
                val mins = Duration.between(rec.startTime, rec.endTime).toMinutes()
                val payload = buildJsonObject {
                    put("record_type", "sleep")
                    put("bedtime", hhMm.format(rec.startTime))
                    put("wake_up_time", hhMm.format(rec.endTime))
                    put("duration_minutes", mins)
                }
                items.add(
                    CollectorCatalog.buildEntity(
                        eventId = "hc:sleep:${rec.metadata.id}",
                        collectorId = spec.id,
                        acquisitionMethod = "health_connect_api",
                        occurredAtMs = rec.endTime.toEpochMilli(),
                        payload = payload,
                    ),
                )
            }
        }

        if (granted.contains(HealthPermission.getReadPermission(ExerciseSessionRecord::class))) {
            val exercises = client.readRecords(ReadRecordsRequest(ExerciseSessionRecord::class, filter)).records
            exercises.forEach { rec ->
                val mins = Duration.between(rec.startTime, rec.endTime).toMinutes()
                val activityName = mapExerciseType(rec.exerciseType)
                val payload = buildJsonObject {
                    put("record_type", "exercise")
                    put("activity_type", activityName)
                    put("duration_minutes", mins)
                    rec.title?.takeIf { it.isNotBlank() }?.let { put("title", it) }
                    rec.notes?.takeIf { it.isNotBlank() }?.let { put("notes", it) }
                }
                items.add(
                    CollectorCatalog.buildEntity(
                        eventId = "hc:exercise:${rec.metadata.id}",
                        collectorId = spec.id,
                        acquisitionMethod = "health_connect_api",
                        occurredAtMs = rec.startTime.toEpochMilli(),
                        payload = payload,
                    ),
                )
            }
        }

        if (granted.contains(HealthPermission.getReadPermission(WeightRecord::class))) {
            client.readRecords(ReadRecordsRequest(WeightRecord::class, filter)).records.forEach { rec ->
                val payload = buildJsonObject {
                    put("record_type", "metric")
                    put("metric_type", "weight")
                    put("value", rec.weight.inKilograms)
                    put("unit", "kg")
                }
                items.add(
                    CollectorCatalog.buildEntity(
                        eventId = "hc:weight:${rec.metadata.id}",
                        collectorId = spec.id,
                        acquisitionMethod = "health_connect_api",
                        occurredAtMs = rec.time.toEpochMilli(),
                        payload = payload,
                    ),
                )
            }
        }

        if (granted.contains(HealthPermission.getReadPermission(HeartRateVariabilityRmssdRecord::class))) {
            client.readRecords(ReadRecordsRequest(HeartRateVariabilityRmssdRecord::class, filter)).records.forEach { rec ->
                val payload = buildJsonObject {
                    put("record_type", "metric")
                    put("metric_type", "hrv")
                    put("value", rec.heartRateVariabilityMillis)
                    put("unit", "ms")
                }
                items.add(
                    CollectorCatalog.buildEntity(
                        eventId = "hc:hrv:${rec.metadata.id}",
                        collectorId = spec.id,
                        acquisitionMethod = "health_connect_api",
                        occurredAtMs = rec.time.toEpochMilli(),
                        payload = payload,
                    ),
                )
            }
        }

        if (granted.contains(HealthPermission.getReadPermission(StepsRecord::class))) {
            val steps = client.readRecords(ReadRecordsRequest(StepsRecord::class, filter)).records
            val byDay = steps.groupBy { it.endTime.atZone(zone).toLocalDate() }
            byDay.forEach { (date, recs) ->
                val sum = recs.sumOf { it.count }
                val latestMs = recs.maxOf { it.endTime.toEpochMilli() }
                val payload = buildJsonObject {
                    put("record_type", "metric")
                    put("metric_type", "steps")
                    put("value", sum)
                    put("unit", "steps")
                }
                items.add(
                    CollectorCatalog.buildEntity(
                        eventId = "hc:steps:$date:$sum",
                        collectorId = spec.id,
                        acquisitionMethod = "health_connect_api",
                        occurredAtMs = latestMs,
                        payload = payload,
                    ),
                )
            }
        }

        if (granted.contains(HealthPermission.getReadPermission(HydrationRecord::class))) {
            client.readRecords(ReadRecordsRequest(HydrationRecord::class, filter)).records.forEach { rec ->
                val payload = buildJsonObject {
                    put("record_type", "metric")
                    put("metric_type", "hydration")
                    put("value", rec.volume.inMilliliters)
                    put("unit", "ml")
                }
                items.add(
                    CollectorCatalog.buildEntity(
                        eventId = "hc:hydration:${rec.metadata.id}",
                        collectorId = spec.id,
                        acquisitionMethod = "health_connect_api",
                        occurredAtMs = rec.endTime.toEpochMilli(),
                        payload = payload,
                    ),
                )
            }
        }

        if (granted.contains(HealthPermission.getReadPermission(DistanceRecord::class))) {
            val distances = client.readRecords(ReadRecordsRequest(DistanceRecord::class, filter)).records
            distances.groupBy { it.endTime.atZone(zone).toLocalDate() }.forEach { (date, recs) ->
                val totalKm = Math.round(recs.sumOf { it.distance.inKilometers } * 100.0) / 100.0
                if (totalKm <= 0.0) return@forEach
                val latestMs = recs.maxOf { it.endTime.toEpochMilli() }
                val payload = buildJsonObject {
                    put("logical_date", date.toString())
                    put("record_type", "metric")
                    put("metric_type", "walking_distance")
                    put("value", totalKm)
                    put("unit", "km")
                }
                items.add(
                    CollectorCatalog.buildEntity(
                        eventId = "hc:dist:$date:$totalKm",
                        collectorId = spec.id,
                        acquisitionMethod = "health_connect_api",
                        occurredAtMs = latestMs,
                        payload = payload,
                    ),
                )
            }
        }

        if (granted.contains(HealthPermission.getReadPermission(TotalCaloriesBurnedRecord::class))) {
            val cals = client.readRecords(ReadRecordsRequest(TotalCaloriesBurnedRecord::class, filter)).records
            cals.groupBy { it.endTime.atZone(zone).toLocalDate() }.forEach { (date, recs) ->
                val totalKcal = Math.round(recs.sumOf { it.energy.inKilocalories }).toDouble()
                if (totalKcal <= 0.0) return@forEach
                val latestMs = recs.maxOf { it.endTime.toEpochMilli() }
                val payload = buildJsonObject {
                    put("logical_date", date.toString())
                    put("record_type", "metric")
                    put("metric_type", "active_calories")
                    put("value", totalKcal)
                    put("unit", "kcal")
                }
                items.add(
                    CollectorCatalog.buildEntity(
                        eventId = "hc:kcal:$date:${totalKcal.toInt()}",
                        collectorId = spec.id,
                        acquisitionMethod = "health_connect_api",
                        occurredAtMs = latestMs,
                        payload = payload,
                    ),
                )
            }
        }

        if (granted.contains(HealthPermission.getReadPermission(HeartRateRecord::class))) {
            val hrs = client.readRecords(ReadRecordsRequest(HeartRateRecord::class, filter)).records
            hrs.groupBy { it.endTime.atZone(zone).toLocalDate() }.forEach { (date, recs) ->
                val allBpm = recs.flatMap { r -> r.samples.map { it.beatsPerMinute } }
                if (allBpm.isEmpty()) return@forEach
                val minBpm = allBpm.minOrNull() ?: return@forEach
                val latestMs = recs.maxOf { it.endTime.toEpochMilli() }
                val payload = buildJsonObject {
                    put("logical_date", date.toString())
                    put("record_type", "metric")
                    put("metric_type", "resting_heart_rate")
                    put("value", minBpm.toDouble())
                    put("unit", "bpm")
                }
                items.add(
                    CollectorCatalog.buildEntity(
                        eventId = "hc:hr:$date:$minBpm",
                        collectorId = spec.id,
                        acquisitionMethod = "health_connect_api",
                        occurredAtMs = latestMs,
                        payload = payload,
                    ),
                )
            }
        }

        return CollectorRunResult(
            collectorId = spec.id,
            items = items,
            nextCursor = now.toEpochMilli().toString(),
            summary = "Record Health Connect: ${items.size}",
        )
    }

    private fun mapExerciseType(type: Int): String = when (type) {
        ExerciseSessionRecord.EXERCISE_TYPE_RUNNING,
        ExerciseSessionRecord.EXERCISE_TYPE_RUNNING_TREADMILL -> "running"
        ExerciseSessionRecord.EXERCISE_TYPE_BIKING,
        ExerciseSessionRecord.EXERCISE_TYPE_BIKING_STATIONARY -> "cycling"
        ExerciseSessionRecord.EXERCISE_TYPE_SWIMMING_OPEN_WATER,
        ExerciseSessionRecord.EXERCISE_TYPE_SWIMMING_POOL -> "swimming"
        ExerciseSessionRecord.EXERCISE_TYPE_WALKING,
        ExerciseSessionRecord.EXERCISE_TYPE_HIKING -> "walking"
        ExerciseSessionRecord.EXERCISE_TYPE_WEIGHTLIFTING,
        ExerciseSessionRecord.EXERCISE_TYPE_STRENGTH_TRAINING -> "weights"
        ExerciseSessionRecord.EXERCISE_TYPE_CALISTHENICS -> "calisthenics"
        ExerciseSessionRecord.EXERCISE_TYPE_MARTIAL_ARTS -> "martial_arts"
        ExerciseSessionRecord.EXERCISE_TYPE_STRETCHING,
        ExerciseSessionRecord.EXERCISE_TYPE_YOGA -> "stretching"
        else -> "gym"
    }

    companion object {
        val REQUIRED_PERMISSIONS: Set<String> = setOf(
            HealthPermission.getReadPermission(SleepSessionRecord::class),
            HealthPermission.getReadPermission(ExerciseSessionRecord::class),
            HealthPermission.getReadPermission(StepsRecord::class),
            HealthPermission.getReadPermission(DistanceRecord::class),
            HealthPermission.getReadPermission(TotalCaloriesBurnedRecord::class),
            HealthPermission.getReadPermission(HeartRateRecord::class),
            HealthPermission.getReadPermission(HeartRateVariabilityRmssdRecord::class),
            HealthPermission.getReadPermission(WeightRecord::class),
            HealthPermission.getReadPermission(HydrationRecord::class),
        )

        fun isAvailable(context: Context): Boolean {
            return HealthConnectClient.getSdkStatus(context) == HealthConnectClient.SDK_AVAILABLE
        }
    }
}

class PersonalMediaCollector : EvidenceCollector {

    override val spec: CollectorSpec = CollectorCatalog.ALL_SPECS.first { it.id == "personal_media" }

    override fun hasPermission(context: Context): Boolean {
        val primaryPerm = CollectorCatalog.mediaPermissionsForSdk().first()
        return ContextCompat.checkSelfPermission(context, primaryPerm) == PackageManager.PERMISSION_GRANTED
    }

    override suspend fun collectIncremental(
        context: Context,
        currentCursor: String?,
    ): CollectorRunResult {
        val defaultSinceSec = (System.currentTimeMillis() / 1000L) - (14L * 24L * 3600L)
        val sinceSec = currentCursor?.toLongOrNull() ?: defaultSinceSec
        var maxDateAddedSec = sinceSec
        val items = mutableListOf<PendingEvidenceEntity>()

        val projection = arrayOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.DISPLAY_NAME,
            MediaStore.Images.Media.MIME_TYPE,
            MediaStore.Images.Media.SIZE,
            MediaStore.Images.Media.DATE_TAKEN,
            MediaStore.Images.Media.DATE_ADDED,
            MediaStore.Images.Media.WIDTH,
            MediaStore.Images.Media.HEIGHT,
        )

        context.contentResolver.query(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            projection,
            "${MediaStore.Images.Media.DATE_ADDED} > ?",
            arrayOf(sinceSec.toString()),
            "${MediaStore.Images.Media.DATE_ADDED} ASC",
        )?.use { cursor ->
            val idxId = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
            val idxName = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
            val idxMime = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.MIME_TYPE)
            val idxSize = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.SIZE)
            val idxTaken = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_TAKEN)
            val idxAdded = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_ADDED)
            val idxW = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.WIDTH)
            val idxH = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.HEIGHT)

            var count = 0
            while (cursor.moveToNext() && count < 200) {
                count++
                val mediaId = cursor.getLong(idxId)
                val name = cursor.getString(idxName)?.trim().orEmpty()
                val mime = cursor.getString(idxMime)?.trim() ?: "image/jpeg"
                val size = cursor.getLong(idxSize)
                val dateAddedSec = cursor.getLong(idxAdded)
                val dateTakenMs = cursor.getLong(idxTaken).takeIf { it > 0L } ?: (dateAddedSec * 1000L)
                val width = cursor.getInt(idxW)
                val height = cursor.getInt(idxH)

                if (dateAddedSec > maxDateAddedSec) maxDateAddedSec = dateAddedSec

                var uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, mediaId)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    runCatching { uri = MediaStore.setRequireOriginal(uri) }
                }

                val latLon = readExifLatLon(context, uri)

                val payload = buildJsonObject {
                    put("filename", name)
                    put("mime_type", mime)
                    put("size_bytes", size)
                    put("width", width)
                    put("height", height)
                    put("media_store_id", mediaId)
                    put("content_uri", uri.toString())
                    put("summary", "Foto $name (${width}x$height)")
                    if (latLon != null) {
                        put("latitude", latLon.first)
                        put("longitude", latLon.second)
                    }
                }

                items.add(
                    CollectorCatalog.buildEntity(
                        eventId = "media:img:$mediaId",
                        collectorId = spec.id,
                        acquisitionMethod = "media_store",
                        occurredAtMs = dateTakenMs,
                        payload = payload,
                        completenessLevel = "complete",
                        confidence = 0.95,
                    ),
                )
            }
        }

        val vidProjection = arrayOf(
            MediaStore.Video.Media._ID,
            MediaStore.Video.Media.DISPLAY_NAME,
            MediaStore.Video.Media.MIME_TYPE,
            MediaStore.Video.Media.SIZE,
            MediaStore.Video.Media.DATE_TAKEN,
            MediaStore.Video.Media.DATE_ADDED,
            MediaStore.Video.Media.DURATION,
        )

        context.contentResolver.query(
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
            vidProjection,
            "${MediaStore.Video.Media.DATE_ADDED} > ?",
            arrayOf(sinceSec.toString()),
            "${MediaStore.Video.Media.DATE_ADDED} ASC",
        )?.use { cursor ->
            val idxId = cursor.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
            val idxName = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME)
            val idxMime = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.MIME_TYPE)
            val idxSize = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.SIZE)
            val idxTaken = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DATE_TAKEN)
            val idxAdded = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DATE_ADDED)
            val idxDur = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DURATION)

            var count = 0
            while (cursor.moveToNext() && count < 80) {
                count++
                val mediaId = cursor.getLong(idxId)
                val name = cursor.getString(idxName)?.trim().orEmpty()
                val mime = cursor.getString(idxMime)?.trim() ?: "video/mp4"
                val size = cursor.getLong(idxSize)
                val dateAddedSec = cursor.getLong(idxAdded)
                val dateTakenMs = cursor.getLong(idxTaken).takeIf { it > 0L } ?: (dateAddedSec * 1000L)
                val durSec = (cursor.getLong(idxDur) / 1000L).toInt()
                if (dateAddedSec > maxDateAddedSec) maxDateAddedSec = dateAddedSec

                val payload = buildJsonObject {
                    put("filename", name)
                    put("mime_type", mime)
                    put("size_bytes", size)
                    put("duration_seconds", durSec)
                    put("summary", "Video $name (${durSec}s)")
                }

                items.add(
                    CollectorCatalog.buildEntity(
                        eventId = "media:vid:$mediaId",
                        collectorId = spec.id,
                        acquisitionMethod = "media_store",
                        occurredAtMs = dateTakenMs,
                        payload = payload,
                        completenessLevel = "complete",
                        confidence = 0.95,
                    ),
                )
            }
        }

        return CollectorRunResult(
            collectorId = spec.id,
            items = items,
            nextCursor = maxDateAddedSec.toString(),
            summary = "Media EXIF/video indicizzati: ${items.size}",
        )
    }

    private fun readExifLatLon(context: Context, uri: android.net.Uri): Pair<Double, Double>? {
        return runCatching {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                val exif = ExifInterface(stream)
                val latLong = exif.latLong ?: return null
                latLong[0] to latLong[1]
            }
        }.getOrNull()
    }
}
