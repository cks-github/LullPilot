package com.example.snoo.remote

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets

/**
 * Minimal, standards-compliant MQTT 3.1 (`MQIsdp`, protocol level 3) binary packet codec
 * for communicating with Happiest Baby's AWS IoT Core WebSocket MQTT broker (`wss://<host>:443/mqtt`),
 * matching `aiomqtt.ProtocolVersion.V31` in `python-snoo`.
 */
object MqttCodec {

    private const val PROTOCOL_NAME_V31 = "MQIsdp"
    private const val PROTOCOL_LEVEL_V31 = 0x03
    private const val MAX_PACKET_PAYLOAD_BYTES = 256 * 1024

    sealed interface Packet {
        data class ConnAck(val returnCode: Int) : Packet
        data class SubAck(val packetId: Int, val returnCodes: List<Int>) : Packet
        data class Publish(
            val topic: String,
            val payload: String,
            val qos: Int,
            val packetId: Int?,
        ) : Packet
        data class PubAck(val packetId: Int) : Packet
        data object PingResp : Packet
        data class Other(val packetType: Int) : Packet
    }

    fun encodeConnect(
        clientId: String,
        username: String? = null,
        password: String? = null,
        keepAliveSeconds: Int = 60,
        cleanSession: Boolean = true,
    ): ByteArray {
        val body = ByteArrayOutputStream()
        writeUtf8String(body, PROTOCOL_NAME_V31)
        body.write(PROTOCOL_LEVEL_V31)

        var connectFlags = 0
        if (cleanSession) connectFlags = connectFlags or 0x02
        if (username != null) connectFlags = connectFlags or 0x80
        if (password != null) connectFlags = connectFlags or 0x40
        body.write(connectFlags)

        body.write((keepAliveSeconds ushr 8) and 0xFF)
        body.write(keepAliveSeconds and 0xFF)

        writeUtf8String(body, clientId)
        if (username != null) {
            writeUtf8String(body, username)
        }
        if (password != null) {
            writeUtf8String(body, password)
        }

        return wrapPacket(fixedHeaderByte = 0x10, body = body.toByteArray())
    }

    fun encodeSubscribe(
        packetId: Int,
        topicFilter: String,
        qos: Int = 0,
    ): ByteArray {
        val body = ByteArrayOutputStream()
        body.write((packetId ushr 8) and 0xFF)
        body.write(packetId and 0xFF)
        writeUtf8String(body, topicFilter)
        body.write(qos and 0x03)
        // MQTT spec requires SUBSCRIBE fixed header flags to be 0010 (0x82)
        return wrapPacket(fixedHeaderByte = 0x82, body = body.toByteArray())
    }

    fun encodePublishQos0(
        topic: String,
        payloadUtf8: String,
    ): ByteArray {
        val body = ByteArrayOutputStream()
        writeUtf8String(body, topic)
        body.write(payloadUtf8.toByteArray(StandardCharsets.UTF_8))
        return wrapPacket(fixedHeaderByte = 0x30, body = body.toByteArray())
    }

    fun encodePubAck(packetId: Int): ByteArray = byteArrayOf(
        0x40.toByte(),
        0x02.toByte(),
        ((packetId ushr 8) and 0xFF).toByte(),
        (packetId and 0xFF).toByte(),
    )

    fun encodePingReq(): ByteArray = byteArrayOf(0xC0.toByte(), 0x00.toByte())

    fun encodeDisconnect(): ByteArray = byteArrayOf(0xE0.toByte(), 0x00.toByte())

    /**
     * Stateful streaming frame accumulator that decodes zero, one, or multiple MQTT packets
     * from arbitrary WebSocket binary chunks (handles both concatenated and fragmented packets).
     */
    class StreamDecoder {
        private var buffer = ByteArray(0)

        @Synchronized
        fun feed(chunk: ByteArray): List<Packet> {
            if (chunk.isEmpty()) return emptyList()
            val combined = ByteArray(buffer.size + chunk.size)
            System.arraycopy(buffer, 0, combined, 0, buffer.size)
            System.arraycopy(chunk, 0, combined, buffer.size, chunk.size)
            buffer = combined

            val decoded = mutableListOf<Packet>()
            var offset = 0

            while (offset < buffer.size) {
                val fixedHeader = buffer[offset].toInt() and 0xFF
                val packetType = (fixedHeader ushr 4) and 0x0F

                var multiplier = 1
                var remainingLength = 0
                var lenBytes = 0
                var completeHeader = false

                while (offset + 1 + lenBytes < buffer.size) {
                    val encodedByte = buffer[offset + 1 + lenBytes].toInt() and 0xFF
                    remainingLength += (encodedByte and 0x7F) * multiplier
                    lenBytes++
                    if ((encodedByte and 0x80) == 0) {
                        completeHeader = true
                        break
                    }
                    multiplier *= 128
                    if (lenBytes >= 4) {
                        throw IllegalArgumentException("Malformed MQTT remaining length.")
                    }
                }

                if (!completeHeader) break
                if (remainingLength < 0 || remainingLength > MAX_PACKET_PAYLOAD_BYTES) {
                    throw IllegalArgumentException("MQTT packet size out of bounds: $remainingLength")
                }

                val bodyStart = offset + 1 + lenBytes
                val packetEnd = bodyStart + remainingLength
                if (packetEnd > buffer.size) break

                decoded.add(
                    parsePacket(
                        fixedHeader = fixedHeader,
                        packetType = packetType,
                        data = buffer,
                        bodyStart = bodyStart,
                        bodyLength = remainingLength,
                    ),
                )
                offset = packetEnd
            }

            buffer = if (offset == 0) {
                buffer
            } else if (offset >= buffer.size) {
                ByteArray(0)
            } else {
                buffer.copyOfRange(offset, buffer.size)
            }

            return decoded
        }

        private fun parsePacket(
            fixedHeader: Int,
            packetType: Int,
            data: ByteArray,
            bodyStart: Int,
            bodyLength: Int,
        ): Packet {
            return when (packetType) {
                2 -> { // CONNACK
                    if (bodyLength < 2) {
                        throw IllegalArgumentException("Truncated CONNACK packet.")
                    }
                    val returnCode = data[bodyStart + 1].toInt() and 0xFF
                    Packet.ConnAck(returnCode = returnCode)
                }

                3 -> { // PUBLISH
                    val qos = (fixedHeader ushr 1) and 0x03
                    if (bodyLength < 2) {
                        throw IllegalArgumentException("Truncated PUBLISH packet.")
                    }
                    val topicLen = ((data[bodyStart].toInt() and 0xFF) shl 8) or
                        (data[bodyStart + 1].toInt() and 0xFF)
                    val topicStart = bodyStart + 2
                    val topicEnd = topicStart + topicLen
                    if (topicEnd > bodyStart + bodyLength) {
                        throw IllegalArgumentException("PUBLISH topic exceeds packet bounds.")
                    }
                    val topic = String(data, topicStart, topicLen, StandardCharsets.UTF_8)

                    var payloadStart = topicEnd
                    val packetId = if (qos > 0) {
                        if (payloadStart + 2 > bodyStart + bodyLength) {
                            throw IllegalArgumentException("PUBLISH missing packet identifier.")
                        }
                        val id = ((data[payloadStart].toInt() and 0xFF) shl 8) or
                            (data[payloadStart + 1].toInt() and 0xFF)
                        payloadStart += 2
                        id
                    } else {
                        null
                    }

                    val payloadLen = (bodyStart + bodyLength) - payloadStart
                    val payload = String(data, payloadStart, payloadLen, StandardCharsets.UTF_8)
                    Packet.Publish(
                        topic = topic,
                        payload = payload,
                        qos = qos,
                        packetId = packetId,
                    )
                }

                4 -> { // PUBACK
                    if (bodyLength < 2) {
                        throw IllegalArgumentException("Truncated PUBACK packet.")
                    }
                    val id = ((data[bodyStart].toInt() and 0xFF) shl 8) or
                        (data[bodyStart + 1].toInt() and 0xFF)
                    Packet.PubAck(packetId = id)
                }

                9 -> { // SUBACK
                    if (bodyLength < 3) {
                        throw IllegalArgumentException("Truncated SUBACK packet.")
                    }
                    val id = ((data[bodyStart].toInt() and 0xFF) shl 8) or
                        (data[bodyStart + 1].toInt() and 0xFF)
                    val codes = buildList {
                        for (i in 2 until bodyLength) {
                            add(data[bodyStart + i].toInt() and 0xFF)
                        }
                    }
                    Packet.SubAck(packetId = id, returnCodes = codes)
                }

                13 -> Packet.PingResp // PINGRESP
                else -> Packet.Other(packetType = packetType)
            }
        }
    }

    private fun wrapPacket(fixedHeaderByte: Int, body: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(body.size + 5)
        out.write(fixedHeaderByte)
        writeRemainingLength(out, body.size)
        out.write(body)
        return out.toByteArray()
    }

    private fun writeRemainingLength(out: ByteArrayOutputStream, length: Int) {
        var x = length
        do {
            var encodedByte = x % 128
            x /= 128
            if (x > 0) {
                encodedByte = encodedByte or 0x80
            }
            out.write(encodedByte)
        } while (x > 0)
    }

    private fun writeUtf8String(out: ByteArrayOutputStream, value: String) {
        val bytes = value.toByteArray(StandardCharsets.UTF_8)
        require(bytes.size <= 0xFFFF) { "MQTT string exceeds 65535 bytes." }
        out.write((bytes.size ushr 8) and 0xFF)
        out.write(bytes.size and 0xFF)
        out.write(bytes)
    }
}
