package com.example.snoo.model

import androidx.annotation.StringRes
import com.example.R

/**
 * Operational states / soothing levels of a Happiest Baby SNOO bassinet,
 * mirroring `SnooLevels` / `SnooStates` from `python-snoo`.
 */
enum class SnooLevel(
    val wireValue: String,
    @StringRes val labelRes: Int,
    val isActiveSession: Boolean,
    val sortOrder: Int,
) {
    STANDBY(
        wireValue = "ONLINE",
        labelRes = R.string.level_standby,
        isActiveSession = false,
        sortOrder = 0,
    ),
    WEANING_BASELINE(
        wireValue = "WEANING_BASELINE",
        labelRes = R.string.level_weaning_baseline,
        isActiveSession = true,
        sortOrder = 1,
    ),
    BASELINE(
        wireValue = "BASELINE",
        labelRes = R.string.level_baseline,
        isActiveSession = true,
        sortOrder = 2,
    ),
    LEVEL1(
        wireValue = "LEVEL1",
        labelRes = R.string.level_1,
        isActiveSession = true,
        sortOrder = 3,
    ),
    LEVEL2(
        wireValue = "LEVEL2",
        labelRes = R.string.level_2,
        isActiveSession = true,
        sortOrder = 4,
    ),
    LEVEL3(
        wireValue = "LEVEL3",
        labelRes = R.string.level_3,
        isActiveSession = true,
        sortOrder = 5,
    ),
    LEVEL4(
        wireValue = "LEVEL4",
        labelRes = R.string.level_4,
        isActiveSession = true,
        sortOrder = 6,
    ),
    UNKNOWN(
        wireValue = "UNKNOWN",
        labelRes = R.string.level_unknown,
        isActiveSession = false,
        sortOrder = 99,
    );

    companion object {
        val basicControlLevels: List<SnooLevel> = listOf(
            STANDBY,
            BASELINE,
            LEVEL1,
            LEVEL2,
            LEVEL3,
            LEVEL4,
        )

        fun fromWireValue(raw: String?): SnooLevel {
            val normalized = raw?.trim()?.uppercase() ?: return UNKNOWN
            return when (normalized) {
                "ONLINE", "STANDBY", "STOP", "STOPPED", "OFFLINE", "IDLE" -> STANDBY
                "WEANING_BASELINE", "WEANING" -> WEANING_BASELINE
                "BASELINE" -> BASELINE
                "LEVEL1", "LEVEL_1", "1" -> LEVEL1
                "LEVEL2", "LEVEL_2", "2" -> LEVEL2
                "LEVEL3", "LEVEL_3", "3" -> LEVEL3
                "LEVEL4", "LEVEL_4", "4" -> LEVEL4
                else -> UNKNOWN
            }
        }
    }
}

/**
 * Extensible command model for controlling SNOO bassinets.
 * Additional settings (e.g., volume, motion limiter, car ride mode, responsiveness)
 * can be added as new subclasses without changing auth, storage, or stream layers.
 */
sealed interface SnooCommand {
    data class SetLevel(
        val level: SnooLevel,
        val hold: Boolean,
    ) : SnooCommand

    data object Stop : SnooCommand

    data object SendStatus : SnooCommand

    data class SetStickyWhiteNoise(
        val enabled: Boolean,
        val timeoutMinutes: Int = 15,
    ) : SnooCommand
}

data class AwsIoTConfig(
    val clientEndpoint: String,
    val thingName: String,
)

data class SnooDevice(
    val serialNumber: String,
    val name: String,
    val firmwareVersion: String? = null,
    val serviceStatus: String? = null,
    val awsIoT: AwsIoTConfig? = null,
)

data class SnooCredentials(
    val email: String,
    val password: String,
    val accessToken: String? = null,
    val idToken: String? = null,
    val refreshToken: String? = null,
    val expiresAtEpochMs: Long = 0L,
) {
    val activeBearerToken: String?
        get() = idToken?.takeIf { it.isNotBlank() } ?: accessToken?.takeIf { it.isNotBlank() }

    fun isTokenFresh(nowMs: Long = System.currentTimeMillis()): Boolean {
        return activeBearerToken != null && expiresAtEpochMs > nowMs + 60_000L
    }
}

data class RealtimeAuthBundle(
    val token: String,
    val serialNumbers: List<String>,
    val expiresAtEpochMs: Long,
    val publishKey: String,
    val subscribeKey: String,
    val mqttHost: String? = null,
    val mqttPort: Int = 443,
)

enum class StreamConnectionState {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    RECONNECTING,
    ERROR,
}

data class SnooLiveStatus(
    val connectionState: StreamConnectionState = StreamConnectionState.DISCONNECTED,
    val activeLevel: SnooLevel = SnooLevel.UNKNOWN,
    val isHoldEnabled: Boolean = false,
    val leftClipEngaged: Boolean? = null,
    val rightClipEngaged: Boolean? = null,
    val stickyWhiteNoise: Boolean? = null,
    val lastUpdatedEpochMs: Long? = null,
    val lastErrorMessage: String? = null,
) {
    val areBothClipsEngaged: Boolean?
        get() = when {
            leftClipEngaged == null && rightClipEngaged == null -> null
            leftClipEngaged == true && rightClipEngaged == true -> true
            else -> false
        }
}
