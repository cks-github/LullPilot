package com.example.snoo.remote

import com.example.snoo.model.SnooCommand
import com.example.snoo.model.SnooLevel
import com.example.snoo.model.SnooLiveStatus
import com.example.snoo.model.StreamConnectionState
import org.json.JSONObject

data class SubscribeBatch(
    val nextTimeToken: String,
    val nextRegion: Int?,
    val updatedStatus: SnooLiveStatus,
    val messageCount: Int,
)

/**
 * Pure JSON serializer and parser for SNOO real-time control commands and
 * `ActivityState.<serial>` telemetry payloads.
 */
object SnooTelemetryParser {

    private val SERIAL_PATTERN = Regex("^[A-Za-z0-9_-]{4,64}$")
    private val THING_NAME_PATTERN = Regex("^[A-Za-z0-9_.:-]{2,128}$")

    fun validateSerialNumber(serialNumber: String): String {
        val clean = serialNumber.trim()
        require(SERIAL_PATTERN.matches(clean)) {
            "Invalid SNOO serial number format."
        }
        return clean
    }

    fun validateThingName(thingName: String): String {
        val clean = thingName.trim()
        require(THING_NAME_PATTERN.matches(clean) && !clean.contains("..")) {
            "Invalid SNOO AWS IoT thing name."
        }
        return clean
    }

    fun mqttActivityTopic(thingName: String): String =
        "${validateThingName(thingName)}/state_machine/activity_state"

    fun mqttControlTopic(thingName: String): String =
        "${validateThingName(thingName)}/state_machine/control"

    fun activityChannel(serialNumber: String): String =
        "ActivityState.${validateSerialNumber(serialNumber)}"

    fun commandChannel(serialNumber: String): String =
        "ControlCommand.${validateSerialNumber(serialNumber)}"

    fun currentSnooTimestamp(): Long = System.currentTimeMillis() * 10_000L

    /**
     * Produces the exact JSON command payload expected by the SNOO cloud/bassinet
     * state machine (matching `python-snoo`'s `send_command` / `set_level` / `stop_snoo`).
     */
    fun serializeCommand(
        command: SnooCommand,
        timestamp: Long = currentSnooTimestamp(),
    ): String {
        val json = JSONObject()
        json.put("ts", timestamp)
        when (command) {
            is SnooCommand.SetLevel -> {
                json.put("command", "go_to_state")
                json.put("state", command.level.wireValue)
                json.put("hold", if (command.hold) "on" else "off")
            }
            SnooCommand.Stop -> {
                json.put("command", "go_to_state")
                json.put("state", SnooLevel.STANDBY.wireValue)
                json.put("hold", "off")
            }
            SnooCommand.SendStatus -> {
                json.put("command", "send_status")
            }
            is SnooCommand.SetStickyWhiteNoise -> {
                json.put("command", "set_sticky_white_noise")
                json.put("state", if (command.enabled) "on" else "off")
                json.put("timeout_min", command.timeoutMinutes)
            }
        }
        return json.toString()
    }

    /**
     * Parses a PubNub v2 subscribe response envelope:
     * `{ "t": { "t": "17000000000000000", "r": 12 }, "m": [ { "d": { ... } } ] }`
     */
    fun parseSubscribeEnvelope(
        rawBody: String,
        currentStatus: SnooLiveStatus,
        nowMs: Long = System.currentTimeMillis(),
    ): SubscribeBatch {
        val root = JSONObject(rawBody)
        val timeObj = root.optJSONObject("t")
        val nextToken = timeObj?.optString("t")?.takeIf { it.isNotBlank() } ?: "0"
        val nextRegion = if (timeObj != null && timeObj.has("r")) timeObj.optInt("r") else null

        val messages = root.optJSONArray("m")
        var status = currentStatus.copy(
            connectionState = StreamConnectionState.CONNECTED,
            lastErrorMessage = null,
        )
        var count = 0

        if (messages != null) {
            for (i in 0 until messages.length()) {
                val envelope = messages.optJSONObject(i) ?: continue
                val payload = envelope.optJSONObject("d") ?: continue
                status = parseActivityPayload(payload, status, nowMs)
                count++
            }
        }

        return SubscribeBatch(
            nextTimeToken = nextToken,
            nextRegion = nextRegion,
            updatedStatus = status,
            messageCount = count,
        )
    }

    /**
     * Parses an individual `ActivityState.<serial>` JSON message object into [SnooLiveStatus].
     */
    fun parseActivityPayload(
        payload: JSONObject,
        currentStatus: SnooLiveStatus,
        nowMs: Long = System.currentTimeMillis(),
    ): SnooLiveStatus {
        val stateMachine = payload.optJSONObject("state_machine") ?: payload

        val rawState = stateMachine.optString("state").takeIf { it.isNotBlank() }
            ?: payload.optString("state").takeIf { it.isNotBlank() }
            ?: stateMachine.optString("level").takeIf { it.isNotBlank() }

        val parsedLevel = when {
            rawState != null -> {
                val direct = SnooLevel.fromWireValue(rawState)
                if (direct != SnooLevel.UNKNOWN) {
                    direct
                } else {
                    inferLevelFromTransitions(stateMachine) ?: currentStatus.activeLevel
                }
            }
            else -> inferLevelFromTransitions(stateMachine) ?: currentStatus.activeLevel
        }

        val parsedHold = parseBooleanLike(stateMachine, "hold")
            ?: parseBooleanLike(payload, "hold")
            ?: currentStatus.isHoldEnabled

        val stickyWhiteNoise = parseBooleanLike(stateMachine, "sticky_white_noise")
            ?: parseBooleanLike(payload, "sticky_white_noise")
            ?: currentStatus.stickyWhiteNoise

        val leftClip = parseBooleanLike(payload, "left_safety_clip")
            ?: parseBooleanLike(stateMachine, "left_safety_clip")
            ?: currentStatus.leftClipEngaged

        val rightClip = parseBooleanLike(payload, "right_safety_clip")
            ?: parseBooleanLike(stateMachine, "right_safety_clip")
            ?: currentStatus.rightClipEngaged

        val eventTimeMs = payload.optLong("event_time_ms", 0L).takeIf { it > 0L } ?: nowMs

        return currentStatus.copy(
            connectionState = StreamConnectionState.CONNECTED,
            activeLevel = parsedLevel,
            isHoldEnabled = parsedHold,
            leftClipEngaged = leftClip,
            rightClipEngaged = rightClip,
            stickyWhiteNoise = stickyWhiteNoise,
            lastUpdatedEpochMs = eventTimeMs,
            lastErrorMessage = null,
        )
    }

    private fun inferLevelFromTransitions(stateMachine: JSONObject): SnooLevel? {
        val up = stateMachine.optString("up_transition").trim().uppercase()
        val down = stateMachine.optString("down_transition").trim().uppercase()
        return when {
            up == "NONE" && down == "NONE" -> SnooLevel.STANDBY
            up == "LEVEL1" -> SnooLevel.BASELINE
            up == "LEVEL2" -> SnooLevel.LEVEL1
            up == "LEVEL3" -> SnooLevel.LEVEL2
            up == "LEVEL4" -> SnooLevel.LEVEL3
            down == "LEVEL3" -> SnooLevel.LEVEL4
            else -> null
        }
    }

    private fun parseBooleanLike(obj: JSONObject, key: String): Boolean? {
        if (!obj.has(key) || obj.isNull(key)) return null
        val raw = obj.opt(key) ?: return null
        return when (raw) {
            is Boolean -> raw
            is Number -> raw.toInt() != 0
            is String -> when (raw.trim().lowercase()) {
                "on", "true", "1", "yes", "engaged", "locked" -> true
                "off", "false", "0", "no", "disengaged", "unlocked" -> false
                else -> null
            }
            else -> null
        }
    }
}
