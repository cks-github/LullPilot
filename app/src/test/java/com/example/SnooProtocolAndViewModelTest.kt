package com.example

import com.example.snoo.data.SnooRepository
import com.example.snoo.model.RealtimeAuthBundle
import com.example.snoo.model.SnooCommand
import com.example.snoo.model.SnooCredentials
import com.example.snoo.model.SnooDevice
import com.example.snoo.model.SnooLevel
import com.example.snoo.model.SnooLiveStatus
import com.example.snoo.model.StreamConnectionState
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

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
            SnooCommand.SetLevel(SnooLevel.WEANING_BASELINE, hold = true),
        )
        val json = JSONObject(raw)
        assertEquals("go_to_state", json.getString("command"))
        assertEquals("WEANING_BASELINE", json.getString("state"))
        assertEquals("on", json.getString("hold"))
    }

    @Test
    fun serializeWeaningBaselineWithHoldOffSetsHoldOff() {
        val raw = SnooTelemetryParser.serializeCommand(
            SnooCommand.SetLevel(SnooLevel.WEANING_BASELINE, hold = false),
        )
        val json = JSONObject(raw)
        assertEquals("go_to_state", json.getString("command"))
        assertEquals("WEANING_BASELINE", json.getString("state"))
        assertEquals("off", json.getString("hold"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun validateSerialNumberBlocksPathTraversal() {
        SnooTelemetryParser.validateSerialNumber("../admin/other")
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
    fun viewModelSignInAutoSelectsSingleDeviceAndSendsWeaningCommandWithDefaultHoldOn() = runTest {
        val store = FakeCredentialStore()
        val api = FakeCloudApi(
            devices = listOf(SnooDevice(serialNumber = "SNOO123456", name = "Nursery SNOO")),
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
        val (serial, cmd) = realtime.sentCommands.first()
        assertEquals("SNOO123456", serial)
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

        // Sign out clears stored credentials and returns to SignIn
        vm.confirmSignOut()
        advanceUntilIdle()
        assertNull(store.savedCredentials)
        assertTrue(vm.uiState.value.screen is AppScreen.SignIn)
    }

    private class FakeCredentialStore : CredentialStore {
        var savedCredentials: SnooCredentials? = null
        var selectedSerial: String? = null
        var holdPref: Boolean = true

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

        override suspend fun clearAll() {
            savedCredentials = null
            selectedSerial = null
            holdPref = true
        }
    }

    private class FakeCloudApi(
        private val devices: List<SnooDevice>,
    ) : SnooCloudApi {
        override suspend fun authorize(email: String, password: String): SnooCredentials {
            return SnooCredentials(
                email = email,
                password = password,
                accessToken = "test-token",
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
        val sentCommands = mutableListOf<Pair<String, SnooCommand>>()

        override fun observeDeviceStatus(
            serialNumber: String,
            authProvider: suspend (Boolean) -> RealtimeAuthBundle,
        ): Flow<SnooLiveStatus> = statusFlow

        override suspend fun sendCommand(
            serialNumber: String,
            command: SnooCommand,
            auth: RealtimeAuthBundle,
        ) {
            sentCommands.add(serialNumber to command)
        }
    }
}
