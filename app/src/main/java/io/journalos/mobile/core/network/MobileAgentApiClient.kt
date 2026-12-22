package io.journalos.mobile.core.network

import io.journalos.mobile.core.auth.CredentialStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

sealed interface ApiResult<out T> {
    data class Success<T>(val data: T, val httpCode: Int) : ApiResult<T>
    data class DeviceRevoked(val message: String) : ApiResult<Nothing>
    data class Unauthorized(val code: String, val message: String) : ApiResult<Nothing>
    data class RateLimited(val retryAfterSeconds: Long) : ApiResult<Nothing>
    data class HttpError(val httpCode: Int, val code: String, val message: String) : ApiResult<Nothing>
    data class NetworkError(val message: String, val cause: Throwable? = null) : ApiResult<Nothing>
}

class MobileAgentApiClient(
    private val credentialStore: CredentialStore,
    private val okHttpClient: OkHttpClient = defaultHttpClient(),
    val json: Json = defaultJson(),
) {

    suspend fun fetchMeta(rawServerUrl: String? = null): ApiResult<CompatibilityMeta> {
        val base = rawServerUrl?.let { CredentialStore.normalizeApiBaseUrl(it) } ?: credentialStore.apiBaseUrl
        if (base.isBlank()) return ApiResult.NetworkError("Server URL non configurato")
        val req = Request.Builder()
            .url("$base/meta")
            .header("Accept", "application/json")
            .get()
            .build()
        return executeEnvelope(req)
    }

    suspend fun registerDevice(
        rawServerUrl: String,
        payload: RegisterDeviceRequest,
    ): ApiResult<RegisterDevicePayload> {
        val base = CredentialStore.normalizeApiBaseUrl(rawServerUrl)
        if (base.isBlank()) return ApiResult.NetworkError("Server URL non valido")
        val bodyStr = json.encodeToString(payload)
        val req = Request.Builder()
            .url("$base/devices/register")
            .header("Accept", "application/json")
            .post(bodyStr.toRequestBody(JSON_MEDIA_TYPE))
            .build()
        return executeEnvelope(req)
    }

    suspend fun verifyTokenAndFetchDevice(
        rawServerUrl: String,
        candidateToken: String,
    ): ApiResult<DeviceProfilePayload> {
        val base = CredentialStore.normalizeApiBaseUrl(rawServerUrl)
        if (base.isBlank()) return ApiResult.NetworkError("Server URL non valido")
        val req = Request.Builder()
            .url("$base/device")
            .header("Accept", "application/json")
            .header("Authorization", "Bearer ${candidateToken.trim()}")
            .get()
            .build()
        return executeEnvelope(req)
    }

    suspend fun fetchCurrentDevice(): ApiResult<DeviceProfilePayload> {
        val req = authorizedRequestBuilder("/device")?.get()?.build()
            ?: return ApiResult.Unauthorized("NO_CREDENTIALS", "Dispositivo non associato")
        return executeEnvelope(req)
    }

    suspend fun updateCurrentDevice(update: UpdateDeviceRequest): ApiResult<DeviceProfilePayload> {
        val bodyStr = json.encodeToString(update)
        val req = authorizedRequestBuilder("/device")
            ?.put(bodyStr.toRequestBody(JSON_MEDIA_TYPE))
            ?.build()
            ?: return ApiResult.Unauthorized("NO_CREDENTIALS", "Dispositivo non associato")
        return executeEnvelope(req)
    }

    suspend fun revokeSelf(): ApiResult<Unit> {
        val req = authorizedRequestBuilder("/device/revoke")
            ?.post("{}".toRequestBody(JSON_MEDIA_TYPE))
            ?.build()
            ?: return ApiResult.Unauthorized("NO_CREDENTIALS", "Dispositivo non associato")
        return executeRaw(req)
    }

    suspend fun fetchSyncConfig(): ApiResult<SyncConfigPayload> {
        val req = authorizedRequestBuilder("/sync/config")?.get()?.build()
            ?: return ApiResult.Unauthorized("NO_CREDENTIALS", "Dispositivo non associato")
        return executeEnvelope(req)
    }

    suspend fun submitBatch(batch: BatchSyncRequest): ApiResult<BatchSyncPayload> {
        val bodyStr = json.encodeToString(batch)
        val req = authorizedRequestBuilder("/sync/batches")
            ?.post(bodyStr.toRequestBody(JSON_MEDIA_TYPE))
            ?.build()
            ?: return ApiResult.Unauthorized("NO_CREDENTIALS", "Dispositivo non associato")
        return executeEnvelope(req)
    }

    suspend fun uploadMediaDirect(
        file: File,
        mimeType: String,
        mediaKind: String,
        uploadUid: String,
        sha256Hex: String,
        occurredAtIso: String?,
        caption: String? = null,
    ): ApiResult<Unit> {
        val multipart = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("file", file.name, file.asRequestBody(mimeType.toMediaType()))
            .addFormDataPart("media_kind", mediaKind)
            .addFormDataPart("upload_uid", uploadUid)
            .addFormDataPart("sha256_checksum", sha256Hex)
            .apply {
                if (!occurredAtIso.isNullOrBlank()) addFormDataPart("occurred_at", occurredAtIso)
                if (!caption.isNullOrBlank()) addFormDataPart("caption", caption)
            }
            .build()

        val req = authorizedRequestBuilder("/media/upload")
            ?.post(multipart)
            ?.build()
            ?: return ApiResult.Unauthorized("NO_CREDENTIALS", "Dispositivo non associato")
        return executeRaw(req)
    }

    suspend fun reportDiagnostic(diagnostic: DiagnosticRequest): ApiResult<Unit> {
        val bodyStr = json.encodeToString(diagnostic)
        val req = authorizedRequestBuilder("/diagnostics")
            ?.post(bodyStr.toRequestBody(JSON_MEDIA_TYPE))
            ?.build()
            ?: return ApiResult.Unauthorized("NO_CREDENTIALS", "Dispositivo non associato")
        return executeRaw(req)
    }

    suspend fun createWebSession(section: String = "today"): ApiResult<WebSessionPayload> {
        val bodyStr = json.encodeToString(WebSessionRequest(section = section))
        val req = authorizedRequestBuilder("/auth/web-session")
            ?.post(bodyStr.toRequestBody(JSON_MEDIA_TYPE))
            ?.build()
            ?: return ApiResult.Unauthorized("NO_CREDENTIALS", "Dispositivo non associato")
        return executeEnvelope(req)
    }

    private fun authorizedRequestBuilder(relativePath: String): Request.Builder? {
        val base = credentialStore.apiBaseUrl
        val token = credentialStore.deviceToken
        if (base.isBlank() || token.isNullOrBlank()) return null
        return Request.Builder()
            .url("$base$relativePath")
            .header("Accept", "application/json")
            .header("Authorization", "Bearer $token")
    }

    private suspend inline fun <reified T> executeEnvelope(
        request: Request,
    ): ApiResult<T> {
        return when (val raw = executeString(request)) {
            is ApiResult.Success -> runCatching {
                val decoded = json.decodeFromString<DataEnvelope<T>>(raw.data)
                ApiResult.Success(decoded.data, raw.httpCode)
            }.getOrElse { ex ->
                ApiResult.NetworkError("Risposta server non valida: ${ex.message}", ex)
            }
            is ApiResult.DeviceRevoked -> raw
            is ApiResult.HttpError -> raw
            is ApiResult.NetworkError -> raw
            is ApiResult.RateLimited -> raw
            is ApiResult.Unauthorized -> raw
        }
    }

    private suspend fun executeString(request: Request): ApiResult<String> = withContext(Dispatchers.IO) {
        try {
            okHttpClient.newCall(request).execute().use { resp ->
                val rawBody = resp.body?.string().orEmpty()
                if (resp.isSuccessful) {
                    ApiResult.Success(rawBody, resp.code)
                } else {
                    mapHttpError(resp.code, resp.header("Retry-After"), rawBody)
                }
            }
        } catch (io: IOException) {
            ApiResult.NetworkError(io.message ?: "Errore di connessione di rete", io)
        }
    }

    private suspend fun executeRaw(request: Request): ApiResult<Unit> = withContext(Dispatchers.IO) {
        try {
            okHttpClient.newCall(request).execute().use { resp ->
                val rawBody = resp.body?.string().orEmpty()
                if (resp.isSuccessful) {
                    ApiResult.Success(Unit, resp.code)
                } else {
                    mapHttpError(resp.code, resp.header("Retry-After"), rawBody)
                }
            }
        } catch (io: IOException) {
            ApiResult.NetworkError(io.message ?: "Errore di connessione di rete", io)
        }
    }

    private fun mapHttpError(
        httpCode: Int,
        retryAfterHeader: String?,
        rawBody: String,
    ): ApiResult<Nothing> {
        if (httpCode == 429) {
            val secs = retryAfterHeader?.toLongOrNull()?.coerceIn(1L, 600L) ?: 30L
            return ApiResult.RateLimited(secs)
        }

        val parsed = runCatching { json.decodeFromString<ApiErrorEnvelope>(rawBody) }.getOrNull()
        val errCode = parsed?.error?.code ?: "HTTP_$httpCode"
        val errMsg = parsed?.error?.message ?: parsed?.message ?: "HTTP $httpCode"

        if (httpCode == 403 && errCode == "DEVICE_REVOKED") {
            return ApiResult.DeviceRevoked(errMsg)
        }
        if (httpCode == 401 || (httpCode == 403 && errCode == "INVALID_TOKEN_SCOPE")) {
            return ApiResult.Unauthorized(errCode, errMsg)
        }
        return ApiResult.HttpError(httpCode, errCode, errMsg)
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        fun defaultJson(): Json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
            explicitNulls = false
        }

        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .writeTimeout(45, TimeUnit.SECONDS)
            .build()
    }
}
