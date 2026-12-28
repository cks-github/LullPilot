package com.example.snoo.data

import com.example.snoo.model.RealtimeAuthBundle
import com.example.snoo.model.SnooCommand
import com.example.snoo.model.SnooCredentials
import com.example.snoo.model.SnooDevice
import com.example.snoo.model.SnooLiveStatus
import com.example.snoo.remote.SnooAuthException
import com.example.snoo.remote.SnooCloudApi
import com.example.snoo.remote.SnooRealtimeClient
import com.example.snoo.storage.CredentialStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class RestoredSession(
    val email: String,
    val devices: List<SnooDevice>,
    val selectedSerial: String?,
    val holdEnabled: Boolean,
    val sleepytimeTimeoutMinutes: Int = 15,
)

/**
 * Single source of truth for SNOO authentication, encrypted local persistence,
 * device discovery, real-time telemetry, and bassinet control commands.
 */
class SnooRepository(
    private val credentialStore: CredentialStore,
    private val cloudApi: SnooCloudApi,
    private val realtimeClient: SnooRealtimeClient,
) {
    private val tokenMutex = Mutex()
    private var cachedCredentials: SnooCredentials? = null
    private var cachedRealtimeAuth: RealtimeAuthBundle? = null

    suspend fun hasSavedCredentials(): Boolean {
        val loaded = credentialStore.loadCredentials()
        cachedCredentials = loaded
        return loaded != null
    }

    suspend fun getSavedEmail(): String? {
        val creds = cachedCredentials ?: credentialStore.loadCredentials().also { cachedCredentials = it }
        return creds?.email
    }

    suspend fun loadHoldPreference(): Boolean = credentialStore.loadHoldPreference()

    suspend fun saveHoldPreference(enabled: Boolean) {
        credentialStore.saveHoldPreference(enabled)
    }

    suspend fun loadSleepytimeTimeoutMinutes(): Int =
        credentialStore.loadSleepytimeTimeoutMinutes()

    suspend fun saveSleepytimeTimeoutMinutes(minutes: Int) {
        credentialStore.saveSleepytimeTimeoutMinutes(minutes)
    }

    /**
     * Authenticates with the SNOO cloud, persists encrypted credentials locally,
     * and loads all connected SNOO bassinets on the account.
     */
    suspend fun signInAndFetchDevices(email: String, password: String): RestoredSession {
        val authorized = cloudApi.authorize(email.trim(), password)
        tokenMutex.withLock {
            cachedCredentials = authorized
            cachedRealtimeAuth = null
            credentialStore.saveCredentials(authorized)
        }

        if (authorized.activeBearerToken == null) {
            throw SnooAuthException("Authentication did not return an active token.")
        }
        val devices = cloudApi.getDevices(authorized)
        val savedSerial = credentialStore.loadSelectedDeviceSerial()
        val resolvedSerial = resolveSelectedSerial(devices, savedSerial)
        if (resolvedSerial != null) {
            devices.firstOrNull { it.serialNumber == resolvedSerial }?.let {
                credentialStore.saveSelectedDevice(it.serialNumber, it.name)
            }
        }

        return RestoredSession(
            email = authorized.email,
            devices = devices,
            selectedSerial = resolvedSerial,
            holdEnabled = credentialStore.loadHoldPreference(),
            sleepytimeTimeoutMinutes = credentialStore.loadSleepytimeTimeoutMinutes(),
        )
    }

    /**
     * Restores a previously saved encrypted session on app launch, automatically
     * refreshing expired tokens before listing connected devices.
     */
    suspend fun restoreSession(): RestoredSession? {
        val stored = tokenMutex.withLock {
            credentialStore.loadCredentials().also { cachedCredentials = it }
        } ?: return null

        val devices = fetchDevicesWithAutoRefresh()
        val savedSerial = credentialStore.loadSelectedDeviceSerial()
        val resolvedSerial = resolveSelectedSerial(devices, savedSerial)
        if (resolvedSerial != null && resolvedSerial != savedSerial) {
            devices.firstOrNull { it.serialNumber == resolvedSerial }?.let {
                credentialStore.saveSelectedDevice(it.serialNumber, it.name)
            }
        }

        return RestoredSession(
            email = stored.email,
            devices = devices,
            selectedSerial = resolvedSerial,
            holdEnabled = credentialStore.loadHoldPreference(),
            sleepytimeTimeoutMinutes = credentialStore.loadSleepytimeTimeoutMinutes(),
        )
    }

    suspend fun refreshDevices(): List<SnooDevice> = fetchDevicesWithAutoRefresh()

    suspend fun selectDevice(device: SnooDevice) {
        credentialStore.saveSelectedDevice(device.serialNumber, device.name)
    }

    fun observeDeviceStatus(device: SnooDevice): Flow<SnooLiveStatus> {
        return realtimeClient.observeDeviceStatus(
            device = device,
            credentialsProvider = { forceRefresh -> getValidCredentials(forceRefresh) },
            pubnubAuthProvider = { forceRefresh -> getValidRealtimeAuth(forceRefresh) },
        )
    }

    suspend fun sendCommand(device: SnooDevice, command: SnooCommand) {
        val resolvedDevice = if (device.awsIoT == null) {
            runCatching {
                fetchDevicesWithAutoRefresh()
                    .firstOrNull { it.serialNumber == device.serialNumber }
            }.getOrNull() ?: device
        } else {
            device
        }

        realtimeClient.sendCommand(
            device = resolvedDevice,
            command = command,
            credentialsProvider = { forceRefresh -> getValidCredentials(forceRefresh) },
            pubnubAuthProvider = { forceRefresh -> getValidRealtimeAuth(forceRefresh) },
        )
    }

    suspend fun signOut() {
        tokenMutex.withLock {
            cachedCredentials = null
            cachedRealtimeAuth = null
            credentialStore.clearAll()
        }
    }

    private suspend fun fetchDevicesWithAutoRefresh(): List<SnooDevice> {
        val creds = getValidCredentials(forceRefresh = false)
        return try {
            cloudApi.getDevices(creds)
        } catch (e: SnooAuthException) {
            val refreshedCreds = getValidCredentials(forceRefresh = true)
            cloudApi.getDevices(refreshedCreds)
        }
    }

    private suspend fun getValidCredentials(forceRefresh: Boolean): SnooCredentials {
        return tokenMutex.withLock {
            val current = cachedCredentials ?: credentialStore.loadCredentials()
                ?: throw SnooAuthException("Please sign in with your SNOO account.")

            if (!forceRefresh && current.isTokenFresh()) {
                return@withLock current
            }

            val refreshed = cloudApi.refreshSession(current)
            cachedCredentials = refreshed
            credentialStore.saveCredentials(refreshed)
            if (refreshed.activeBearerToken == null) {
                throw SnooAuthException("Session refresh did not return a valid token.")
            }
            refreshed
        }
    }

    private suspend fun getValidRealtimeAuth(forceRefresh: Boolean): RealtimeAuthBundle {
        val now = System.currentTimeMillis()
        val existing = tokenMutex.withLock { cachedRealtimeAuth }
        if (!forceRefresh && existing != null && existing.expiresAtEpochMs > now + 60_000L) {
            return existing
        }

        val creds = getValidCredentials(forceRefresh = forceRefresh)
        val bundle = try {
            cloudApi.authorizeRealtime(creds)
        } catch (e: SnooAuthException) {
            val refreshedCreds = getValidCredentials(forceRefresh = true)
            cloudApi.authorizeRealtime(refreshedCreds)
        }

        tokenMutex.withLock {
            cachedRealtimeAuth = bundle
        }
        return bundle
    }

    private fun resolveSelectedSerial(devices: List<SnooDevice>, savedSerial: String?): String? {
        if (devices.isEmpty()) return null
        if (savedSerial != null && devices.any { it.serialNumber == savedSerial }) {
            return savedSerial
        }
        // Automatically select when there is a single bassinet; if multiple exist and none
        // was saved previously, return null so the user can choose which bassinet to control.
        return if (devices.size == 1) devices.first().serialNumber else null
    }
}
