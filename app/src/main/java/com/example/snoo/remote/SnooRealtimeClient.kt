package com.example.snoo.remote

import com.example.snoo.model.AwsIoTConfig
import com.example.snoo.model.RealtimeAuthBundle
import com.example.snoo.model.SnooCommand
import com.example.snoo.model.SnooCredentials
import com.example.snoo.model.SnooDevice
import com.example.snoo.model.SnooLiveStatus
import com.example.snoo.model.StreamConnectionState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

interface SnooRealtimeClient {
    fun observeDeviceStatus(
        device: SnooDevice,
        credentialsProvider: suspend (forceRefresh: Boolean) -> SnooCredentials,
        pubnubAuthProvider: suspend (forceRefresh: Boolean) -> RealtimeAuthBundle,
    ): Flow<SnooLiveStatus>

    suspend fun sendCommand(
        device: SnooDevice,
        command: SnooCommand,
        credentialsProvider: suspend (forceRefresh: Boolean) -> SnooCredentials,
        pubnubAuthProvider: suspend (forceRefresh: Boolean) -> RealtimeAuthBundle,
    )
}

/**
 * Coroutine-native real-time client for Happiest Baby SNOO telemetry and control commands.
 *
 * Primary transport (matching `Lash-L/python-snoo`):
 *   AWS IoT Core MQTT 3.1 (`MQIsdp`) over WebSocket Secure (`wss://<clientEndpoint>:443/mqtt`)
 *   using Cognito `IdToken` in the `token` header, subscribing to
 *   `<thingName>/state_machine/activity_state` and publishing commands to
 *   `<thingName>/state_machine/control`.
 *
 * Fallback transport (for legacy devices without `awsIoT` metadata):
 *   HTTPS PubNub long-poll subscribe on `ActivityState.<serial>` and publish on
 *   `ControlCommand.<serial>`.
 */
class HttpSnooRealtimeClient(
    private val commandClient: OkHttpClient = HttpSnooCloudApi.defaultHttpClient(),
    private val streamClient: OkHttpClient = defaultStreamClient(),
    private val webSocketClient: OkHttpClient = defaultWebSocketClient(),
) : SnooRealtimeClient {

    private val clientUuid: String = "lullpilot-${UUID.randomUUID()}"

    private val activeMqttSessions = MutableStateFlow<Map<String, ActiveMqttSession>>(emptyMap())
    private val connectingSerials = ConcurrentHashMap.newKeySet<String>()

    private class ActiveMqttSession(
        val id: String,
        val thingName: String,
        private val webSocket: WebSocket,
    ) {
        @Volatile
        private var closed: Boolean = false

        fun publish(topic: String, payloadJson: String): Boolean {
            if (closed) return false
            val frame = MqttCodec.encodePublishQos0(topic = topic, payloadUtf8 = payloadJson)
            return webSocket.send(ByteString.of(*frame))
        }

        fun sendRaw(bytes: ByteArray): Boolean {
            if (closed) return false
            return webSocket.send(ByteString.of(*bytes))
        }

        fun markClosed() {
            closed = true
        }
    }

    private sealed interface WsEvent {
        data object Opened : WsEvent
        data class Binary(val bytes: ByteArray) : WsEvent
        data class Closed(val code: Int, val reason: String) : WsEvent
        data class Failure(val error: Throwable, val httpCode: Int?) : WsEvent
    }

    override fun observeDeviceStatus(
        device: SnooDevice,
        credentialsProvider: suspend (forceRefresh: Boolean) -> SnooCredentials,
        pubnubAuthProvider: suspend (forceRefresh: Boolean) -> RealtimeAuthBundle,
    ): Flow<SnooLiveStatus> {
        val awsIoT = device.awsIoT
        return if (awsIoT != null) {
            observeViaAwsIoTMqtt(device, awsIoT, credentialsProvider)
        } else {
            observeViaPubNub(device.serialNumber, pubnubAuthProvider)
        }
    }

    override suspend fun sendCommand(
        device: SnooDevice,
        command: SnooCommand,
        credentialsProvider: suspend (forceRefresh: Boolean) -> SnooCredentials,
        pubnubAuthProvider: suspend (forceRefresh: Boolean) -> RealtimeAuthBundle,
    ) = withContext(Dispatchers.IO) {
        val awsIoT = device.awsIoT
        if (awsIoT != null) {
            sendCommandViaAwsIoTMqtt(device, awsIoT, command, credentialsProvider)
        } else {
            sendCommandViaPubNub(device.serialNumber, command, pubnubAuthProvider)
        }
    }

    // -------------------------------------------------------------------------
    // AWS IoT MQTT 3.1 over WebSockets (Primary Transport)
    // -------------------------------------------------------------------------

    private fun observeViaAwsIoTMqtt(
        device: SnooDevice,
        awsIoT: AwsIoTConfig,
        credentialsProvider: suspend (forceRefresh: Boolean) -> SnooCredentials,
    ): Flow<SnooLiveStatus> = flow {
        val validSerial = SnooTelemetryParser.validateSerialNumber(device.serialNumber)
        val validatedThing = SnooTelemetryParser.validateThingName(awsIoT.thingName)
        val endpoint = awsIoT.clientEndpoint.trim()
        if (!HttpSnooCloudApi.isTrustedAwsIoTHost(endpoint)) {
            throw SnooNetworkException("Untrusted AWS IoT endpoint returned by SNOO cloud.")
        }

        var currentStatus = SnooLiveStatus(connectionState = StreamConnectionState.CONNECTING)
        emit(currentStatus)

        var forceRefresh = false
        var retryDelayMs = INITIAL_RETRY_DELAY_MS

        while (currentCoroutineContext().isActive) {
            connectingSerials.add(validSerial)
            try {
                val creds = resolveMqttCredentials(credentialsProvider, forceRefresh)
                forceRefresh = false

                val sessionToken = creds.idToken?.takeIf { it.isNotBlank() }
                    ?: creds.activeBearerToken
                    ?: throw SnooAuthException(
                        "Missing AWS Cognito token for SNOO real-time connection.",
                        requiresReauth = true,
                    )

                runAwsIoTMqttSession(
                    serialNumber = validSerial,
                    endpoint = endpoint,
                    thingName = validatedThing,
                    idToken = sessionToken,
                    tokenExpiresAtEpochMs = creds.expiresAtEpochMs,
                    initialStatus = currentStatus,
                    onConnected = {
                        retryDelayMs = INITIAL_RETRY_DELAY_MS
                    },
                    onStatusUpdate = { nextStatus ->
                        if (nextStatus != currentStatus) {
                            currentStatus = nextStatus
                            emit(currentStatus)
                        }
                    },
                )

                // Session ended cleanly (for example, proactive token refresh before expiry)
                forceRefresh = true
                currentStatus = currentStatus.copy(
                    connectionState = StreamConnectionState.RECONNECTING,
                    lastErrorMessage = null,
                )
                emit(currentStatus)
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
                forceRefresh = true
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
            } finally {
                connectingSerials.remove(validSerial)
            }
        }
    }.flowOn(Dispatchers.IO)

    private suspend fun runAwsIoTMqttSession(
        serialNumber: String,
        endpoint: String,
        thingName: String,
        idToken: String,
        tokenExpiresAtEpochMs: Long,
        initialStatus: SnooLiveStatus,
        onConnected: () -> Unit,
        onStatusUpdate: suspend (SnooLiveStatus) -> Unit,
    ) = coroutineScope {
        val events = Channel<WsEvent>(capacity = Channel.UNLIMITED)
        val decoder = MqttCodec.StreamDecoder()
        val request = buildAwsIoTWebSocketRequest(endpoint = endpoint, idToken = idToken)
        val sessionId = UUID.randomUUID().toString()
        val mqttClientId = "LullPilot_${UUID.randomUUID()}"

        val webSocket = webSocketClient.newWebSocket(
            request,
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    events.trySend(WsEvent.Opened)
                }

                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    events.trySend(WsEvent.Binary(bytes.toByteArray()))
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    events.trySend(WsEvent.Binary(text.toByteArray(StandardCharsets.UTF_8)))
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    events.trySend(WsEvent.Closed(code, reason))
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    events.trySend(WsEvent.Closed(code, reason))
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    events.trySend(WsEvent.Failure(t, response?.code))
                }
            },
        )

        val session = ActiveMqttSession(
            id = sessionId,
            thingName = thingName,
            webSocket = webSocket,
        )
        var latestStatus = initialStatus
        var pingJob: kotlinx.coroutines.Job? = null

        try {
            // 1. Wait for WebSocket upgrade
            awaitWebSocketOpened(events)

            // 2. Send MQTT 3.1 CONNECT matching python-snoo
            val connectFrame = MqttCodec.encodeConnect(
                clientId = mqttClientId,
                username = MQTT_USERNAME,
                password = null,
                keepAliveSeconds = MQTT_KEEP_ALIVE_SECONDS,
                cleanSession = true,
            )
            if (!session.sendRaw(connectFrame)) {
                throw IOException("Failed to send MQTT CONNECT packet.")
            }

            // 3. Wait for CONNACK
            awaitMqttConnAck(events, decoder)

            // 4. Subscribe to <thingName>/state_machine/activity_state
            val activityTopic = SnooTelemetryParser.mqttActivityTopic(thingName)
            val subscribePacketId = 1
            val subscribeFrame = MqttCodec.encodeSubscribe(
                packetId = subscribePacketId,
                topicFilter = activityTopic,
                qos = 0,
            )
            if (!session.sendRaw(subscribeFrame)) {
                throw IOException("Failed to send MQTT SUBSCRIBE packet.")
            }

            val earlyPublishes = awaitMqttSubAck(events, decoder, subscribePacketId)

            // 5. Register active session for instant command publishing
            registerActiveSession(serialNumber, session)
            connectingSerials.remove(serialNumber)
            onConnected()

            latestStatus = latestStatus.copy(
                connectionState = StreamConnectionState.CONNECTED,
                lastErrorMessage = null,
            )
            onStatusUpdate(latestStatus)

            // 6. Request immediate status snapshot from the bassinet
            val controlTopic = SnooTelemetryParser.mqttControlTopic(thingName)
            session.publish(
                topic = controlTopic,
                payloadJson = SnooTelemetryParser.serializeCommand(SnooCommand.SendStatus),
            )

            // Process any PUBLISH packets that arrived alongside SUBACK
            for (publish in earlyPublishes) {
                latestStatus = handleIncomingPublish(publish, session, latestStatus)
                onStatusUpdate(latestStatus)
            }

            // 7. Keep-alive PINGREQ coroutine
            pingJob = launch {
                while (isActive) {
                    delay(MQTT_PING_INTERVAL_MS)
                    if (!session.sendRaw(MqttCodec.encodePingReq())) {
                        break
                    }
                }
            }

            // 8. Stream live MQTT messages until disconnect or proactive token refresh window
            val refreshAtMs = if (tokenExpiresAtEpochMs > 0L) {
                (tokenExpiresAtEpochMs - TOKEN_REFRESH_LEAD_MS).coerceAtLeast(System.currentTimeMillis() + 60_000L)
            } else {
                Long.MAX_VALUE
            }

            while (isActive) {
                val remainingMs = (refreshAtMs - System.currentTimeMillis()).coerceAtLeast(0L)
                if (remainingMs == 0L) {
                    // Proactively cycle the session to refresh Cognito IdToken before AWS IoT drops it
                    break
                }

                val event = withTimeoutOrNull(remainingMs.coerceAtMost(MQTT_RECEIVE_POLL_MS)) {
                    events.receive()
                } ?: continue

                when (event) {
                    WsEvent.Opened -> Unit
                    is WsEvent.Binary -> {
                        val packets = decoder.feed(event.bytes)
                        for (packet in packets) {
                            when (packet) {
                                is MqttCodec.Packet.Publish -> {
                                    latestStatus = handleIncomingPublish(packet, session, latestStatus)
                                    onStatusUpdate(latestStatus)
                                }
                                is MqttCodec.Packet.ConnAck,
                                is MqttCodec.Packet.SubAck,
                                is MqttCodec.Packet.PubAck,
                                MqttCodec.Packet.PingResp,
                                is MqttCodec.Packet.Other,
                                -> Unit
                            }
                        }
                    }
                    is WsEvent.Closed -> {
                        throw IOException("SNOO MQTT stream closed (${event.code}).")
                    }
                    is WsEvent.Failure -> {
                        throw mapWebSocketFailure(event)
                    }
                }
            }
        } finally {
            pingJob?.cancel()
            session.markClosed()
            unregisterActiveSession(serialNumber, sessionId)
            runCatching {
                webSocket.send(ByteString.of(*MqttCodec.encodeDisconnect()))
            }
            runCatching {
                webSocket.close(1000, "closed")
            }
            events.close()
        }
    }

    private suspend fun sendCommandViaAwsIoTMqtt(
        device: SnooDevice,
        awsIoT: AwsIoTConfig,
        command: SnooCommand,
        credentialsProvider: suspend (forceRefresh: Boolean) -> SnooCredentials,
    ) {
        val validSerial = SnooTelemetryParser.validateSerialNumber(device.serialNumber)
        val validatedThing = SnooTelemetryParser.validateThingName(awsIoT.thingName)
        val endpoint = awsIoT.clientEndpoint.trim()
        if (!HttpSnooCloudApi.isTrustedAwsIoTHost(endpoint)) {
            throw SnooCommandException("Untrusted AWS IoT endpoint returned by SNOO cloud.")
        }

        val controlTopic = SnooTelemetryParser.mqttControlTopic(validatedThing)
        val payloadJson = SnooTelemetryParser.serializeCommand(command)

        // 1. Prefer the already-connected live MQTT session (waiting briefly if it's connecting)
        val existingSession = activeMqttSessions.value[validSerial]
            ?: if (connectingSerials.contains(validSerial)) {
                withTimeoutOrNull(ACTIVE_SESSION_WAIT_MS) {
                    activeMqttSessions.first { it[validSerial] != null }[validSerial]
                }
            } else {
                null
            }

        if (existingSession != null && existingSession.publish(controlTopic, payloadJson)) {
            return
        }

        // 2. Fallback: open a short-lived MQTT 3.1 WebSocket connection to deliver the command
        try {
            publishOneShotMqtt(
                endpoint = endpoint,
                controlTopic = controlTopic,
                payloadJson = payloadJson,
                credentials = resolveMqttCredentials(credentialsProvider, forceRefresh = false),
            )
        } catch (e: SnooAuthException) {
            if (e.requiresReauth) {
                throw SnooCommandException(
                    e.message ?: "SNOO session expired. Please sign in again.",
                    requiresReauth = true,
                    cause = e,
                )
            }
            val refreshed = resolveMqttCredentials(credentialsProvider, forceRefresh = true)
            try {
                publishOneShotMqtt(
                    endpoint = endpoint,
                    controlTopic = controlTopic,
                    payloadJson = payloadJson,
                    credentials = refreshed,
                )
            } catch (retryError: SnooAuthException) {
                throw SnooCommandException(
                    retryError.message ?: "SNOO rejected command authorization. Please sign in again.",
                    requiresReauth = true,
                    cause = retryError,
                )
            }
        }
    }

    private suspend fun publishOneShotMqtt(
        endpoint: String,
        controlTopic: String,
        payloadJson: String,
        credentials: SnooCredentials,
    ) {
        val idToken = credentials.idToken?.takeIf { it.isNotBlank() }
            ?: credentials.activeBearerToken
            ?: throw SnooAuthException(
                "Missing AWS Cognito token for SNOO command.",
                requiresReauth = true,
            )

        val events = Channel<WsEvent>(capacity = Channel.UNLIMITED)
        val decoder = MqttCodec.StreamDecoder()
        val request = buildAwsIoTWebSocketRequest(endpoint = endpoint, idToken = idToken)
        val mqttClientId = "LullPilot_cmd_${UUID.randomUUID()}"

        val webSocket = webSocketClient.newWebSocket(
            request,
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    events.trySend(WsEvent.Opened)
                }

                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    events.trySend(WsEvent.Binary(bytes.toByteArray()))
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    events.trySend(WsEvent.Binary(text.toByteArray(StandardCharsets.UTF_8)))
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    events.trySend(WsEvent.Closed(code, reason))
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    events.trySend(WsEvent.Closed(code, reason))
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    events.trySend(WsEvent.Failure(t, response?.code))
                }
            },
        )

        try {
            awaitWebSocketOpened(events)

            val connectFrame = MqttCodec.encodeConnect(
                clientId = mqttClientId,
                username = MQTT_USERNAME,
                password = null,
                keepAliveSeconds = MQTT_KEEP_ALIVE_SECONDS,
                cleanSession = true,
            )
            if (!webSocket.send(ByteString.of(*connectFrame))) {
                throw SnooCommandException("Could not send MQTT CONNECT to SNOO cloud.")
            }

            awaitMqttConnAck(events, decoder)

            val publishFrame = MqttCodec.encodePublishQos0(
                topic = controlTopic,
                payloadUtf8 = payloadJson,
            )
            if (!webSocket.send(ByteString.of(*publishFrame))) {
                throw SnooCommandException("Could not send command packet to SNOO bassinet.")
            }

            // Allow OkHttp writer thread to flush the PUBLISH frame before DISCONNECT
            delay(ONE_SHOT_FLUSH_DELAY_MS)
        } catch (e: SnooException) {
            throw e
        } catch (e: IOException) {
            throw SnooNetworkException(
                "Could not reach SNOO cloud to deliver command. Check your connection.",
                cause = e,
            )
        } finally {
            runCatching {
                webSocket.send(ByteString.of(*MqttCodec.encodeDisconnect()))
            }
            runCatching {
                webSocket.close(1000, "command_sent")
            }
            events.close()
        }
    }

    private suspend fun resolveMqttCredentials(
        credentialsProvider: suspend (forceRefresh: Boolean) -> SnooCredentials,
        forceRefresh: Boolean,
    ): SnooCredentials {
        val creds = credentialsProvider(forceRefresh)
        if (!forceRefresh && creds.idToken.isNullOrBlank()) {
            return credentialsProvider(true)
        }
        return creds
    }

    private fun buildAwsIoTWebSocketRequest(endpoint: String, idToken: String): Request {
        val url = HttpUrl.Builder()
            .scheme("https")
            .host(endpoint)
            .port(AWS_IOT_MQTT_PORT)
            .addPathSegment("mqtt")
            .build()

        return Request.Builder()
            .url(url)
            .header("Sec-WebSocket-Protocol", "mqtt")
            .header("token", idToken)
            .header("User-Agent", HttpSnooCloudApi.MOBILE_USER_AGENT)
            .build()
    }

    private suspend fun awaitWebSocketOpened(events: Channel<WsEvent>) {
        try {
            withTimeout(MQTT_HANDSHAKE_TIMEOUT_MS) {
                while (true) {
                    when (val event = events.receive()) {
                        WsEvent.Opened -> return@withTimeout
                        is WsEvent.Closed -> throw IOException(
                            "SNOO MQTT WebSocket closed before opening (${event.code}).",
                        )
                        is WsEvent.Failure -> throw mapWebSocketFailure(event)
                        is WsEvent.Binary -> Unit
                    }
                }
            }
        } catch (e: TimeoutCancellationException) {
            throw IOException("Timed out connecting to SNOO real-time broker.", e)
        }
    }

    private suspend fun awaitMqttConnAck(
        events: Channel<WsEvent>,
        decoder: MqttCodec.StreamDecoder,
    ) {
        try {
            withTimeout(MQTT_HANDSHAKE_TIMEOUT_MS) {
                while (true) {
                    when (val event = events.receive()) {
                        WsEvent.Opened -> Unit
                        is WsEvent.Binary -> {
                            val packets = decoder.feed(event.bytes)
                            for (packet in packets) {
                                if (packet is MqttCodec.Packet.ConnAck) {
                                    when (packet.returnCode) {
                                        0 -> return@withTimeout
                                        4, 5 -> throw SnooAuthException(
                                            "SNOO broker rejected authorization (MQTT code ${packet.returnCode}).",
                                            requiresReauth = false,
                                        )
                                        else -> throw SnooCommandException(
                                            "SNOO broker rejected MQTT connection (code ${packet.returnCode}).",
                                        )
                                    }
                                }
                            }
                        }
                        is WsEvent.Closed -> throw IOException(
                            "SNOO MQTT broker closed connection during handshake (${event.code}).",
                        )
                        is WsEvent.Failure -> throw mapWebSocketFailure(event)
                    }
                }
            }
        } catch (e: TimeoutCancellationException) {
            throw IOException("Timed out waiting for SNOO MQTT CONNACK.", e)
        }
    }

    private suspend fun awaitMqttSubAck(
        events: Channel<WsEvent>,
        decoder: MqttCodec.StreamDecoder,
        expectedPacketId: Int,
    ): List<MqttCodec.Packet.Publish> {
        val bufferedPublishes = mutableListOf<MqttCodec.Packet.Publish>()
        try {
            withTimeout(MQTT_HANDSHAKE_TIMEOUT_MS) {
                while (true) {
                    when (val event = events.receive()) {
                        WsEvent.Opened -> Unit
                        is WsEvent.Binary -> {
                            val packets = decoder.feed(event.bytes)
                            for (packet in packets) {
                                when (packet) {
                                    is MqttCodec.Packet.SubAck -> {
                                        if (packet.packetId == expectedPacketId) {
                                            if (packet.returnCodes.any { it == 0x80 }) {
                                                throw SnooAuthException(
                                                    "SNOO broker denied topic subscription.",
                                                    requiresReauth = false,
                                                )
                                            }
                                            return@withTimeout
                                        }
                                    }
                                    is MqttCodec.Packet.Publish -> bufferedPublishes.add(packet)
                                    else -> Unit
                                }
                            }
                        }
                        is WsEvent.Closed -> throw IOException(
                            "SNOO MQTT broker closed connection during subscribe (${event.code}).",
                        )
                        is WsEvent.Failure -> throw mapWebSocketFailure(event)
                    }
                }
            }
        } catch (e: TimeoutCancellationException) {
            throw IOException("Timed out waiting for SNOO MQTT SUBACK.", e)
        }
        return bufferedPublishes
    }

    private fun handleIncomingPublish(
        packet: MqttCodec.Packet.Publish,
        session: ActiveMqttSession,
        currentStatus: SnooLiveStatus,
    ): SnooLiveStatus {
        if (packet.qos == 1 && packet.packetId != null) {
            session.sendRaw(MqttCodec.encodePubAck(packet.packetId))
        }
        val trimmed = packet.payload.trim()
        if (!trimmed.startsWith("{")) return currentStatus
        return runCatching {
            SnooTelemetryParser.parseActivityPayload(JSONObject(trimmed), currentStatus)
        }.getOrDefault(currentStatus)
    }

    private fun mapWebSocketFailure(event: WsEvent.Failure): Throwable {
        if (event.httpCode == 401 || event.httpCode == 403) {
            return SnooAuthException(
                "SNOO real-time authorization expired (HTTP ${event.httpCode}). Refreshing…",
                requiresReauth = false,
                cause = event.error,
            )
        }
        return if (event.error is IOException) {
            event.error
        } else {
            IOException(event.error.message ?: "MQTT WebSocket failure.", event.error)
        }
    }

    private fun registerActiveSession(serialNumber: String, session: ActiveMqttSession) {
        activeMqttSessions.update { current -> current + (serialNumber to session) }
    }

    private fun unregisterActiveSession(serialNumber: String, sessionId: String) {
        activeMqttSessions.update { current ->
            if (current[serialNumber]?.id == sessionId) {
                current - serialNumber
            } else {
                current
            }
        }
    }

    // -------------------------------------------------------------------------
    // Legacy PubNub HTTPS Transport (Fallback when awsIoT is unavailable)
    // -------------------------------------------------------------------------

    private fun observeViaPubNub(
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

    private suspend fun sendCommandViaPubNub(
        serialNumber: String,
        command: SnooCommand,
        authProvider: suspend (forceRefresh: Boolean) -> RealtimeAuthBundle,
    ) {
        val auth = authProvider(false)
        try {
            publishToPubNub(serialNumber, command, auth)
        } catch (e: SnooCommandException) {
            if (!e.requiresReauth) throw e
            val refreshed = authProvider(true)
            publishToPubNub(serialNumber, command, refreshed)
        }
    }

    private fun publishToPubNub(
        serialNumber: String,
        command: SnooCommand,
        auth: RealtimeAuthBundle,
    ) {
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
                    val detail = extractPubNubErrorDetail(rawBody)
                    val suffix = if (detail != null) ": $detail" else ""
                    throw SnooCommandException(
                        "Bassinet command was rejected by SNOO cloud (HTTP ${response.code})$suffix.",
                    )
                }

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

    private fun extractPubNubErrorDetail(rawBody: String): String? {
        val trimmed = rawBody.trim()
        if (trimmed.isBlank()) return null
        return runCatching {
            when {
                trimmed.startsWith("[") -> JSONArray(trimmed).optString(1).takeIf { it.isNotBlank() }
                trimmed.startsWith("{") -> {
                    val obj = JSONObject(trimmed)
                    obj.optString("message").takeIf { it.isNotBlank() }
                        ?: obj.optString("error").takeIf { it.isNotBlank() }
                }
                else -> null
            }
        }.getOrNull()?.take(120)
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
        private const val AWS_IOT_MQTT_PORT = 443
        private const val MQTT_USERNAME = "?SDK=iOS&Version=2.40.1"
        private const val MQTT_KEEP_ALIVE_SECONDS = 60
        private const val MQTT_PING_INTERVAL_MS = 30_000L
        private const val MQTT_HANDSHAKE_TIMEOUT_MS = 12_000L
        private const val MQTT_RECEIVE_POLL_MS = 60_000L
        private const val ACTIVE_SESSION_WAIT_MS = 5_000L
        private const val ONE_SHOT_FLUSH_DELAY_MS = 250L
        private const val TOKEN_REFRESH_LEAD_MS = 300_000L
        private const val INITIAL_RETRY_DELAY_MS = 2_000L
        private const val MAX_RETRY_DELAY_MS = 20_000L
        private val MEDIA_TYPE_JSON = "application/json; charset=utf-8".toMediaType()

        fun defaultStreamClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(65, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()

        fun defaultWebSocketClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }
}
