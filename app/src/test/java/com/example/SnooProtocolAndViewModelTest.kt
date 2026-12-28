package com.example

import com.example.snoo.data.SnooRepository
import com.example.snoo.model.AwsIoTConfig
import com.example.snoo.model.RealtimeAuthBundle
import com.example.snoo.model.SnooCommand
import com.example.snoo.model.SnooCredentials
import com.example.snoo.model.SnooDevice
import com.example.snoo.model.SnooLevel
import com.example.snoo.model.SnooLiveStatus
import com.example.snoo.model.StreamConnectionState
import com.example.snoo.remote.HttpSnooCloudApi
import com.example.snoo.remote.MqttCodec
import com.example.snoo.remote.SnooCloudApi
import com.example.snoo.remote.SnooRealtimeClient
import com.example.snoo.remote.SnooTelemetryParser
import com.example.snoo.storage.CredentialStore
import com.example.snoo.ui.AppScreen
import com.example.snoo.ui.SnooViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.nio.charset.StandardCharsets

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class SnooProtocolAndViewModelTest {

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun serializeWeaningBaselineWithHoldOnMatchesPythonSnooPayload() {
        val raw = SnooTelemetryParser.serializeCommand(
            command = SnooCommand.SetLevel(SnooLevel.WEANING_BASELINE, hold = true),
            timestamp = 17350000000000000L,
        )
        val json = JSONObject(raw)
        assertEquals(17350000000000000L, json.getLong("ts"))
        assertEquals("go_to_state", json.getString("command"))
        assertEquals("WEANING_BASELINE", json.getString("state"))
        assertEquals("on", json.getString("hold"))
    }

    @Test
    fun serializeWeaningBaselineWithHoldOffSetsHoldOff() {
        val raw = SnooTelemetryParser.serializeCommand(
            command = SnooCommand.SetLevel(SnooLevel.WEANING_BASELINE, hold = false),
            timestamp = 17350000000000001L,
        )
        val json = JSONObject(raw)
        assertEquals(17350000000000001L, json.getLong("ts"))
        assertEquals("go_to_state", json.getString("command"))
        assertEquals("WEANING_BASELINE", json.getString("state"))
        assertEquals("off", json.getString("hold"))
    }

    @Test
    fun serializeStopAndSendStatusAndStickyWhiteNoiseMatchPythonSnoo() {
        val stopJson = JSONObject(SnooTelemetryParser.serializeCommand(SnooCommand.Stop, timestamp = 100L))
        assertEquals(100L, stopJson.getLong("ts"))
        assertEquals("go_to_state", stopJson.getString("command"))
        assertEquals("ONLINE", stopJson.getString("state"))
        assertEquals("off", stopJson.getString("hold"))

        val statusJson = JSONObject(SnooTelemetryParser.serializeCommand(SnooCommand.SendStatus, timestamp = 200L))
        assertEquals(200L, statusJson.getLong("ts"))
        assertEquals("send_status", statusJson.getString("command"))

        val noiseJson = JSONObject(
            SnooTelemetryParser.serializeCommand(
                SnooCommand.SetStickyWhiteNoise(enabled = true, timeoutMinutes = 30),
                timestamp = 300L,
            ),
        )
        assertEquals(300L, noiseJson.getLong("ts"))
        assertEquals("set_sticky_white_noise", noiseJson.getString("command"))
        assertEquals("on", noiseJson.getString("state"))
        assertEquals(30, noiseJson.getInt("timeout_min"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun validateSerialNumberBlocksPathTraversal() {
        SnooTelemetryParser.validateSerialNumber("../admin/other")
    }

    @Test
    fun parseDevicesPayloadReadsHdsV11SnooArrayAndAwsIoTConfig() {
        val body = """
            {
              "snoo": [
                {
                  "serialNumber": "SNOO987654321",
                  "name": "Nursery SNOO",
                  "firmwareVersion": "1.20.4",
                  "awsIoT": {
                    "awsRegion": "us-east-1",
                    "clientEndpoint": "a1b2c3d4e5f6g7-ats.iot.us-east-1.amazonaws.com",
                    "clientReady": true,
                    "thingName": "snoo-thing-987654321"
                  }
                }
              ]
            }
        """.trimIndent()

        val devices = HttpSnooCloudApi().parseDevicesPayload(body)
        assertEquals(1, devices.size)
        val device = devices.first()
        assertEquals("SNOO987654321", device.serialNumber)
        assertEquals("Nursery SNOO", device.name)
        assertEquals("1.20.4", device.firmwareVersion)
        assertNotNull(device.awsIoT)
        assertEquals("a1b2c3d4e5f6g7-ats.iot.us-east-1.amazonaws.com", device.awsIoT?.clientEndpoint)
        assertEquals("snoo-thing-987654321", device.awsIoT?.thingName)
        assertEquals(
            "snoo-thing-987654321/state_machine/control",
            SnooTelemetryParser.mqttControlTopic(device.awsIoT!!.thingName),
        )
        assertEquals(
            "snoo-thing-987654321/state_machine/activity_state",
            SnooTelemetryParser.mqttActivityTopic(device.awsIoT!!.thingName),
        )
    }

    @Test
    fun isTrustedAwsIoTHostAllowsAwsAndHappiestBabyOnly() {
        assertTrue(HttpSnooCloudApi.isTrustedAwsIoTHost("abc123-ats.iot.us-east-1.amazonaws.com"))
        assertTrue(HttpSnooCloudApi.isTrustedAwsIoTHost("mqtt.happiestbaby.com"))
        assertFalse(HttpSnooCloudApi.isTrustedAwsIoTHost("evil.example.com"))
        assertFalse(HttpSnooCloudApi.isTrustedAwsIoTHost("amazonaws.com.evil.net"))
        assertFalse(HttpSnooCloudApi.isTrustedAwsIoTHost("https://abc123.iot.us-east-1.amazonaws.com"))
    }

    @Test
    fun mqttCodecEncodesV31ConnectAndDecodesFragmentedAndConcatenatedPackets() {
        val connect = MqttCodec.encodeConnect(
            clientId = "LullPilot_test",
            username = "?SDK=iOS&Version=2.40.1",
            password = null,
            keepAliveSeconds = 60,
            cleanSession = true,
        )
        // Fixed header: CONNECT (0x10)
        assertEquals(0x10, connect[0].toInt() and 0xFF)
        // Protocol name "MQIsdp" (length 6) + level 0x03 + flags 0x82 (username + cleanSession)
        val protocolName = String(connect, 4, 6, StandardCharsets.UTF_8)
        assertEquals("MQIsdp", protocolName)
        assertEquals(0x03, connect[10].toInt() and 0xFF)
        assertEquals(0x82, connect[11].toInt() and 0xFF)

        val subscribe = MqttCodec.encodeSubscribe(
            packetId = 7,
            topicFilter = "thing-1/state_machine/activity_state",
            qos = 0,
        )
        assertEquals(0x82, subscribe[0].toInt() and 0xFF)

        val publishFrame = MqttCodec.encodePublishQos0(
            topic = "thing-1/state_machine/activity_state",
            payloadUtf8 = """{"state_machine":{"state":"LEVEL2","hold":"on"}}""",
        )
        val connAck = byteArrayOf(0x20, 0x02, 0x00, 0x00)
        val subAck = byteArrayOf(0x90.toByte(), 0x03, 0x00, 0x07, 0x00)
        val pingResp = byteArrayOf(0xD0.toByte(), 0x00)

        // Concatenate all four packets and feed in small fragments to exercise stream buffering
        val combined = connAck + subAck + publishFrame + pingResp
        val decoder = MqttCodec.StreamDecoder()
        val decoded = mutableListOf<MqttCodec.Packet>()
        var idx = 0
        while (idx < combined.size) {
            val end = (idx + 5).coerceAtMost(combined.size)
            decoded.addAll(decoder.feed(combined.copyOfRange(idx, end)))
            idx = end
        }

        assertEquals(4, decoded.size)
        assertEquals(MqttCodec.Packet.ConnAck(0), decoded[0])
        assertEquals(MqttCodec.Packet.SubAck(7, listOf(0)), decoded[1])
        val pub = decoded[2] as MqttCodec.Packet.Publish
        assertEquals("thing-1/state_machine/activity_state", pub.topic)
        assertEquals(0, pub.qos)
        assertEquals("""{"state_machine":{"state":"LEVEL2","hold":"on"}}""", pub.payload)
        assertEquals(MqttCodec.Packet.PingResp, decoded[3])
    }

    @Test
    fun parseSubscribeEnvelopeUpdatesLiveStateAndSafetyClips() {
        val envelope = """
            {
              "t": { "t": "17350000000000000", "r": 12 },
              "m": [
                {
                  "d": {
                    "event_time_ms": 1735000001234,
                    "left_safety_clip": true,
                    "right_safety_clip": true,
                    "state_machine": {
                      "state": "WEANING_BASELINE",
                      "hold": "on",
                      "sticky_white_noise": false
                    }
                  }
                }
              ]
            }
        """.trimIndent()

        val batch = SnooTelemetryParser.parseSubscribeEnvelope(envelope, SnooLiveStatus())
        assertEquals("17350000000000000", batch.nextTimeToken)
        assertEquals(12, batch.nextRegion)
        assertEquals(SnooLevel.WEANING_BASELINE, batch.updatedStatus.activeLevel)
        assertTrue(batch.updatedStatus.isHoldEnabled)
        assertEquals(true, batch.updatedStatus.areBothClipsEngaged)
        assertEquals(StreamConnectionState.CONNECTED, batch.updatedStatus.connectionState)
    }

    @Test
    fun parseActivityPayloadFallsBackToTransitionsWhenStateIsPretimeout() {
        val payload = JSONObject(
            """
            {
              "event_time_ms": 1735000002222,
              "left_safety_clip": 1,
              "right_safety_clip": 1,
              "state_machine": {
                "state": "PRETIMEOUT",
                "up_transition": "LEVEL3",
                "down_transition": "LEVEL1",
                "hold": "off"
              }
            }
            """.trimIndent(),
        )

        val status = SnooTelemetryParser.parseActivityPayload(payload, SnooLiveStatus())
        assertEquals(SnooLevel.LEVEL2, status.activeLevel)
        assertFalse(status.isHoldEnabled)
        assertEquals(true, status.areBothClipsEngaged)
    }

    @Test
    fun viewModelSignInAutoSelectsSingleDeviceAndSendsWeaningCommandWithDefaultHoldOn() = runTest {
        val store = FakeCredentialStore()
        val api = FakeCloudApi(
            devices = listOf(
                SnooDevice(
                    serialNumber = "SNOO123456",
                    name = "Nursery SNOO",
                    awsIoT = AwsIoTConfig(
                        clientEndpoint = "a1b2c3-ats.iot.us-east-1.amazonaws.com",
                        thingName = "thing-snoo123456",
                    ),
                ),
            ),
        )
        val realtime = FakeRealtimeClient()
        val repo = SnooRepository(store, api, realtime)
        val vm = SnooViewModel(repo)

        advanceUntilIdle()
        assertTrue(vm.uiState.value.screen is AppScreen.SignIn)
        assertTrue(vm.uiState.value.holdEnabled)

        vm.onEmailChanged("parent@example.com")
        vm.onPasswordChanged("super-secret")
        vm.submitSignIn()
        advanceUntilIdle()

        assertEquals(AppScreen.Dashboard, vm.uiState.value.screen)
        assertEquals("SNOO123456", vm.uiState.value.selectedDevice?.serialNumber)
        assertEquals("parent@example.com", store.savedCredentials?.email)

        vm.enableWeaningMode()
        advanceUntilIdle()

        assertEquals(1, realtime.sentCommands.size)
        val (device, cmd) = realtime.sentCommands.first()
        assertEquals("SNOO123456", device.serialNumber)
        assertEquals("thing-snoo123456", device.awsIoT?.thingName)
        assertEquals(SnooCommand.SetLevel(SnooLevel.WEANING_BASELINE, hold = true), cmd)

        // Toggle hold OFF and verify next weaning command sends hold=false
        vm.setHoldEnabled(false)
        vm.enableWeaningMode()
        advanceUntilIdle()
        assertFalse(vm.uiState.value.holdEnabled)
        assertEquals(
            SnooCommand.SetLevel(SnooLevel.WEANING_BASELINE, hold = false),
            realtime.sentCommands.last().second,
        )

        // Adjust Sleepytime Sounds timer and start/stop it
        vm.setSleepytimeTimeoutMinutes(45)
        vm.setSleepytimeSounds(true)
        advanceUntilIdle()
        assertEquals(45, vm.uiState.value.sleepytimeTimeoutMinutes)
        assertEquals(45, store.sleepytimeTimeoutMinutes)
        assertEquals(true, vm.uiState.value.liveStatus.stickyWhiteNoise)
        assertEquals(
            SnooCommand.SetStickyWhiteNoise(enabled = true, timeoutMinutes = 45),
            realtime.sentCommands.last().second,
        )

        vm.setSleepytimeSounds(false)
        advanceUntilIdle()
        assertEquals(false, vm.uiState.value.liveStatus.stickyWhiteNoise)
        assertEquals(
            SnooCommand.SetStickyWhiteNoise(enabled = false, timeoutMinutes = 45),
            realtime.sentCommands.last().second,
        )

        // Sign out clears stored credentials and returns to SignIn
        vm.confirmSignOut()
        advanceUntilIdle()
        assertNull(store.savedCredentials)
        assertTrue(vm.uiState.value.screen is AppScreen.SignIn)
    }

    @Test
    fun sleepytimeTimeoutNormalizationClampsAndSnapsToFiveMinuteSteps() {
        assertEquals(5, com.example.snoo.storage.SecureCredentialStore.normalizeSleepytimeTimeoutMinutes(0))
        assertEquals(5, com.example.snoo.storage.SecureCredentialStore.normalizeSleepytimeTimeoutMinutes(3))
        assertEquals(15, com.example.snoo.storage.SecureCredentialStore.normalizeSleepytimeTimeoutMinutes(15))
        assertEquals(20, com.example.snoo.storage.SecureCredentialStore.normalizeSleepytimeTimeoutMinutes(18))
        assertEquals(180, com.example.snoo.storage.SecureCredentialStore.normalizeSleepytimeTimeoutMinutes(250))
    }

    private class FakeCredentialStore : CredentialStore {
        var savedCredentials: SnooCredentials? = null
        var selectedSerial: String? = null
        var holdPref: Boolean = true
        var sleepytimeTimeoutMinutes: Int = 15

        override suspend fun saveCredentials(credentials: SnooCredentials) {
            savedCredentials = credentials
        }

        override suspend fun loadCredentials(): SnooCredentials? = savedCredentials

        override suspend fun saveSelectedDevice(serialNumber: String, name: String) {
            selectedSerial = serialNumber
        }

        override suspend fun loadSelectedDeviceSerial(): String? = selectedSerial

        override suspend fun saveHoldPreference(enabled: Boolean) {
            holdPref = enabled
        }

        override suspend fun loadHoldPreference(): Boolean = holdPref

        override suspend fun saveSleepytimeTimeoutMinutes(minutes: Int) {
            sleepytimeTimeoutMinutes = minutes
        }

        override suspend fun loadSleepytimeTimeoutMinutes(): Int = sleepytimeTimeoutMinutes

        override suspend fun clearAll() {
            savedCredentials = null
            selectedSerial = null
            holdPref = true
            sleepytimeTimeoutMinutes = 15
        }
    }

    private class FakeCloudApi(
        private val devices: List<SnooDevice>,
    ) : SnooCloudApi {
        override suspend fun authorize(email: String, password: String): SnooCredentials {
            return SnooCredentials(
                email = email,
                password = password,
                accessToken = "test-access-token",
                idToken = "test-id-token",
                refreshToken = "test-refresh",
                expiresAtEpochMs = System.currentTimeMillis() + 3_600_000L,
            )
        }

        override suspend fun refreshSession(current: SnooCredentials): SnooCredentials = current

        override suspend fun getDevices(credentials: SnooCredentials): List<SnooDevice> = devices

        override suspend fun authorizeRealtime(credentials: SnooCredentials): RealtimeAuthBundle {
            return RealtimeAuthBundle(
                token = "rt-token",
                serialNumbers = devices.map { it.serialNumber },
                expiresAtEpochMs = System.currentTimeMillis() + 3_600_000L,
                publishKey = "pub-test",
                subscribeKey = "sub-test",
            )
        }
    }

    private class FakeRealtimeClient : SnooRealtimeClient {
        val statusFlow = MutableSharedFlow<SnooLiveStatus>(replay = 1)
        val sentCommands = mutableListOf<Pair<SnooDevice, SnooCommand>>()

        override fun observeDeviceStatus(
            device: SnooDevice,
            credentialsProvider: suspend (Boolean) -> SnooCredentials,
            pubnubAuthProvider: suspend (Boolean) -> RealtimeAuthBundle,
        ): Flow<SnooLiveStatus> = statusFlow

        override suspend fun sendCommand(
            device: SnooDevice,
            command: SnooCommand,
            credentialsProvider: suspend (Boolean) -> SnooCredentials,
            pubnubAuthProvider: suspend (Boolean) -> RealtimeAuthBundle,
        ) {
            sentCommands.add(device to command)
        }
    }
}
