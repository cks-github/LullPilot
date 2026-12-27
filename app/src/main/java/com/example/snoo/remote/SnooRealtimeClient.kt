package com.example.snoo.remote

import com.example.snoo.model.RealtimeAuthBundle
import com.example.snoo.model.SnooCommand
import com.example.snoo.model.SnooLiveStatus
import com.example.snoo.model.StreamConnectionState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit

interface SnooRealtimeClient {
    fun observeDeviceStatus(
        serialNumber: String,
        authProvider: suspend (forceRefresh: Boolean) -> RealtimeAuthBundle,
    ): Flow<SnooLiveStatus>

    suspend fun sendCommand(
        serialNumber: String,
        command: SnooCommand,
        auth: RealtimeAuthBundle,
    )
}

/**
 * Coroutine-native real-time client for Happiest Baby SNOO telemetry and control commands.
 *
 * Uses HTTPS long-poll subscription on `ActivityState.<serial>` for real-time updates
 * and HTTPS command publishing on `ControlCommand.<serial>` — requiring only standard
 * `INTERNET` permission with clean coroutine cancellation and exponential backoff.
 */
class HttpSnooRealtimeClient(
    private val commandClient: OkHttpClient = HttpSnooCloudApi.defaultHttpClient(),
    private val streamClient: OkHttpClient = defaultStreamClient(),
) : SnooRealtimeClient {

    private val clientUuid: String = "lullpilot-${UUID.randomUUID()}"

    override fun observeDeviceStatus(
        serialNumber: String,
        authProvider: suspend (forceRefresh: Boolean) -> RealtimeAuthBundle,
    ): Flow<SnooLiveStatus> = flow {
        val validSerial = SnooTelemetryParser.validateSerialNumber(serialNumber)
        val channel = SnooTelemetryParser.activityChannel(validSerial)

        var currentStatus = SnooLiveStatus(connectionState = StreamConnectionState.CONNECTING)
        emit(currentStatus)

        var timeToken = "0"
        var region: Int? = null
        var authBundle: RealtimeAuthBundle? = null
        var forceAuthRefresh = false
        var retryDelayMs = INITIAL_RETRY_DELAY_MS

        while (currentCoroutineContext().isActive) {
            try {
                val now = System.currentTimeMillis()
                if (authBundle == null || forceAuthRefresh || authBundle.expiresAtEpochMs <= now + 60_000L) {
                    authBundle = authProvider(forceAuthRefresh)
                    forceAuthRefresh = false
                }

                val activeAuth = authBundle
                val subscribeUrl = buildSubscribeUrl(
                    subscribeKey = activeAuth.subscribeKey,
                    channel = channel,
                    timeToken = timeToken,
                    region = region,
                    authToken = activeAuth.token,
                )

                val request = Request.Builder()
                    .url(subscribeUrl)
                    .get()
                    .header("Accept", "application/json")
                    .header("User-Agent", HttpSnooCloudApi.MOBILE_USER_AGENT)
                    .build()

                val batch = streamClient.newCall(request).execute().use { response ->
                    val rawBody = response.body?.string().orEmpty()
                    if (response.code == 401 || response.code == 403) {
                        throw SnooAuthException(
                            "Live stream authorization expired. Refreshing token…",
                            requiresReauth = false,
                        )
                    }
                    if (!response.isSuccessful) {
                        throw SnooNetworkException("Live stream returned HTTP ${response.code}.")
                    }
                    SnooTelemetryParser.parseSubscribeEnvelope(rawBody, currentStatus)
                }

                timeToken = batch.nextTimeToken
                region = batch.nextRegion
                retryDelayMs = INITIAL_RETRY_DELAY_MS

                val nextStatus = batch.updatedStatus
                if (nextStatus != currentStatus) {
                    currentStatus = nextStatus
                    emit(currentStatus)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: SnooAuthException) {
                if (e.requiresReauth) {
                    currentStatus = currentStatus.copy(
                        connectionState = StreamConnectionState.ERROR,
                        lastErrorMessage = e.message,
                    )
                    emit(currentStatus)
                    return@flow
                }
                forceAuthRefresh = true
                currentStatus = currentStatus.copy(
                    connectionState = StreamConnectionState.RECONNECTING,
                    lastErrorMessage = null,
                )
                emit(currentStatus)
                delay(retryDelayMs)
                retryDelayMs = (retryDelayMs * 2).coerceAtMost(MAX_RETRY_DELAY_MS)
            } catch (e: IOException) {
                currentStatus = currentStatus.copy(
                    connectionState = StreamConnectionState.RECONNECTING,
                    lastErrorMessage = "Connection interrupted. Retrying…",
                )
                emit(currentStatus)
                delay(retryDelayMs)
                retryDelayMs = (retryDelayMs * 2).coerceAtMost(MAX_RETRY_DELAY_MS)
            } catch (e: Exception) {
                currentStatus = currentStatus.copy(
                    connectionState = StreamConnectionState.ERROR,
                    lastErrorMessage = e.message ?: "Live stream encountered an error.",
                )
                emit(currentStatus)
                delay(retryDelayMs)
                retryDelayMs = (retryDelayMs * 2).coerceAtMost(MAX_RETRY_DELAY_MS)
            }
        }
    }.flowOn(Dispatchers.IO)

    override suspend fun sendCommand(
        serialNumber: String,
        command: SnooCommand,
        auth: RealtimeAuthBundle,
    ) = withContext(Dispatchers.IO) {
        val validSerial = SnooTelemetryParser.validateSerialNumber(serialNumber)
        val channel = SnooTelemetryParser.commandChannel(validSerial)
        val payloadJson = SnooTelemetryParser.serializeCommand(command)

        val publishUrl = HttpUrl.Builder()
            .scheme("https")
            .host(PUBNUB_HOST)
            .addPathSegment("publish")
            .addPathSegment(auth.publishKey)
            .addPathSegment(auth.subscribeKey)
            .addPathSegment("0")
            .addPathSegment(channel)
            .addPathSegment("0")
            .addQueryParameter("auth", auth.token)
            .addQueryParameter("uuid", clientUuid)
            .build()

        val request = Request.Builder()
            .url(publishUrl)
            .post(payloadJson.toRequestBody(MEDIA_TYPE_JSON))
            .header("Accept", "application/json")
            .header("User-Agent", HttpSnooCloudApi.MOBILE_USER_AGENT)
            .build()

        try {
            commandClient.newCall(request).execute().use { response ->
                val rawBody = response.body?.string().orEmpty()
                if (response.code == 401 || response.code == 403) {
                    throw SnooCommandException(
                        "Real-time command authorization expired.",
                        requiresReauth = true,
                    )
                }
                if (!response.isSuccessful) {
                    throw SnooCommandException(
                        "Bassinet command was rejected by SNOO cloud (HTTP ${response.code}).",
                    )
                }

                // PubNub publish responds with [1, "Sent", "<timetoken>"] on success
                if (rawBody.trim().startsWith("[")) {
                    val ack = JSONArray(rawBody)
                    val statusFlag = ack.optInt(0, 1)
                    if (statusFlag != 1) {
                        val reason = ack.optString(1, "Command delivery failed")
                        throw SnooCommandException("SNOO cloud rejected command: $reason")
                    }
                }
            }
        } catch (e: SnooException) {
            throw e
        } catch (e: IOException) {
            throw SnooNetworkException(
                "Could not reach SNOO cloud to deliver command. Check your connection.",
                cause = e,
            )
        }
    }

    private fun buildSubscribeUrl(
        subscribeKey: String,
        channel: String,
        timeToken: String,
        region: Int?,
        authToken: String,
    ): HttpUrl {
        return HttpUrl.Builder()
            .scheme("https")
            .host(PUBNUB_HOST)
            .addPathSegment("v2")
            .addPathSegment("subscribe")
            .addPathSegment(subscribeKey)
            .addPathSegment(channel)
            .addPathSegment("0")
            .addQueryParameter("tt", timeToken)
            .apply {
                if (region != null) {
                    addQueryParameter("tr", region.toString())
                }
            }
            .addQueryParameter("auth", authToken)
            .addQueryParameter("uuid", clientUuid)
            .build()
    }

    companion object {
        private const val PUBNUB_HOST = "happiestbaby.pubnubapi.com"
        private const val INITIAL_RETRY_DELAY_MS = 2_000L
        private const val MAX_RETRY_DELAY_MS = 20_000L
        private val MEDIA_TYPE_JSON = "application/json; charset=utf-8".toMediaType()

        fun defaultStreamClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(65, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }
}
