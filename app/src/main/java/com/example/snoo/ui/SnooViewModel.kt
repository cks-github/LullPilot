package com.example.snoo.ui

import android.util.Patterns
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.snoo.data.SnooRepository
import com.example.snoo.model.SnooCommand
import com.example.snoo.model.SnooDevice
import com.example.snoo.model.SnooLevel
import com.example.snoo.model.SnooLiveStatus
import com.example.snoo.model.StreamConnectionState
import com.example.snoo.remote.SnooException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

sealed interface AppScreen {
    data object Bootstrapping : AppScreen
    data class SignIn(val isUpdatingCredentials: Boolean = false) : AppScreen
    data object Dashboard : AppScreen
}

data class BannerError(
    val message: String,
    val requiresReauth: Boolean = false,
)

sealed interface SnackbarFeedback {
    data class WeaningSent(val holdEnabled: Boolean) : SnackbarFeedback
    data class LevelSent(val level: SnooLevel, val holdEnabled: Boolean) : SnackbarFeedback
    data object StopSent : SnackbarFeedback
    data class SleepytimeSoundsSent(val enabled: Boolean, val timeoutMinutes: Int) : SnackbarFeedback
    data class DevicesRefreshed(val count: Int) : SnackbarFeedback
}

data class SnooUiState(
    val screen: AppScreen = AppScreen.Bootstrapping,
    val emailInput: String = "",
    val passwordInput: String = "",
    val showEmailValidationError: Boolean = false,
    val showPasswordValidationError: Boolean = false,
    val isAuthenticating: Boolean = false,
    val signedInEmail: String? = null,
    val devices: List<SnooDevice> = emptyList(),
    val selectedDevice: SnooDevice? = null,
    val isRefreshingDevices: Boolean = false,
    val liveStatus: SnooLiveStatus = SnooLiveStatus(),
    val holdEnabled: Boolean = true,
    val sleepytimeTimeoutMinutes: Int = 15,
    val inFlightCommandLevel: SnooLevel? = null,
    val isSendingSleepytimeSounds: Boolean = false,
    val showDevicePicker: Boolean = false,
    val showAccountSheet: Boolean = false,
    val showSignOutDialog: Boolean = false,
    val bannerError: BannerError? = null,
    val snackbarFeedback: SnackbarFeedback? = null,
) {
    val isAnyCommandInFlight: Boolean
        get() = inFlightCommandLevel != null || isSendingSleepytimeSounds
}

class SnooViewModel(
    private val repository: SnooRepository,
) : ViewModel() {

    private val _uiState = MutableStateFlow(SnooUiState())
    val uiState: StateFlow<SnooUiState> = _uiState.asStateFlow()

    private var telemetryJob: Job? = null

    init {
        restoreSavedSession()
    }

    private fun restoreSavedSession() {
        viewModelScope.launch {
            val savedHold = repository.loadHoldPreference()
            val savedSleepytimeTimeout = repository.loadSleepytimeTimeoutMinutes()
            val savedEmail = repository.getSavedEmail()
            if (savedEmail == null) {
                _uiState.update {
                    it.copy(
                        screen = AppScreen.SignIn(isUpdatingCredentials = false),
                        holdEnabled = savedHold,
                        sleepytimeTimeoutMinutes = savedSleepytimeTimeout,
                    )
                }
                return@launch
            }

            _uiState.update {
                it.copy(
                    signedInEmail = savedEmail,
                    emailInput = savedEmail,
                    holdEnabled = savedHold,
                    sleepytimeTimeoutMinutes = savedSleepytimeTimeout,
                )
            }

            try {
                val restored = repository.restoreSession()
                if (restored == null) {
                    _uiState.update {
                        it.copy(screen = AppScreen.SignIn(isUpdatingCredentials = false))
                    }
                    return@launch
                }

                val selected = restored.devices.firstOrNull { it.serialNumber == restored.selectedSerial }
                _uiState.update {
                    it.copy(
                        screen = AppScreen.Dashboard,
                        signedInEmail = restored.email,
                        devices = restored.devices,
                        selectedDevice = selected,
                        holdEnabled = restored.holdEnabled,
                        sleepytimeTimeoutMinutes = restored.sleepytimeTimeoutMinutes,
                        showDevicePicker = selected == null && restored.devices.size > 1,
                        bannerError = null,
                    )
                }
                if (selected != null) {
                    startTelemetry(selected)
                }
            } catch (e: SnooException) {
                if (e.requiresReauth) {
                    _uiState.update {
                        it.copy(
                            screen = AppScreen.SignIn(isUpdatingCredentials = false),
                            emailInput = savedEmail,
                            bannerError = BannerError(
                                message = e.message ?: "Saved session expired. Please sign in again.",
                                requiresReauth = true,
                            ),
                        )
                    }
                } else {
                    _uiState.update {
                        it.copy(
                            screen = AppScreen.Dashboard,
                            bannerError = BannerError(
                                message = e.message ?: "Could not connect to SNOO cloud.",
                                requiresReauth = false,
                            ),
                        )
                    }
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        screen = AppScreen.Dashboard,
                        bannerError = BannerError(
                            message = e.message ?: "Unexpected error while restoring session.",
                            requiresReauth = false,
                        ),
                    )
                }
            }
        }
    }

    fun onEmailChanged(value: String) {
        _uiState.update {
            it.copy(
                emailInput = value,
                showEmailValidationError = false,
                bannerError = null,
            )
        }
    }

    fun onPasswordChanged(value: String) {
        _uiState.update {
            it.copy(
                passwordInput = value,
                showPasswordValidationError = false,
                bannerError = null,
            )
        }
    }

    fun submitSignIn() {
        val current = _uiState.value
        val email = current.emailInput.trim()
        val password = current.passwordInput

        val emailValid = email.isNotEmpty() && isValidEmail(email)
        val passwordValid = password.isNotEmpty()
        if (!emailValid || !passwordValid) {
            _uiState.update {
                it.copy(
                    showEmailValidationError = !emailValid,
                    showPasswordValidationError = !passwordValid,
                )
            }
            return
        }

        viewModelScope.launch {
            _uiState.update { it.copy(isAuthenticating = true, bannerError = null) }
            try {
                val session = repository.signInAndFetchDevices(email, password)
                val selected = session.devices.firstOrNull { it.serialNumber == session.selectedSerial }
                stopTelemetry()
                _uiState.update {
                    it.copy(
                        screen = AppScreen.Dashboard,
                        isAuthenticating = false,
                        passwordInput = "",
                        signedInEmail = session.email,
                        devices = session.devices,
                        selectedDevice = selected,
                        holdEnabled = session.holdEnabled,
                        sleepytimeTimeoutMinutes = session.sleepytimeTimeoutMinutes,
                        liveStatus = SnooLiveStatus(),
                        showDevicePicker = selected == null && session.devices.size > 1,
                        showAccountSheet = false,
                        bannerError = null,
                    )
                }
                if (selected != null) {
                    startTelemetry(selected)
                }
            } catch (e: SnooException) {
                _uiState.update {
                    it.copy(
                        isAuthenticating = false,
                        bannerError = BannerError(
                            message = e.message ?: "Sign-in failed.",
                            requiresReauth = e.requiresReauth,
                        ),
                    )
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isAuthenticating = false,
                        bannerError = BannerError(
                            message = e.message ?: "Unable to sign in right now.",
                            requiresReauth = false,
                        ),
                    )
                }
            }
        }
    }

    fun openUpdateCredentials() {
        _uiState.update {
            it.copy(
                screen = AppScreen.SignIn(isUpdatingCredentials = true),
                emailInput = it.signedInEmail.orEmpty(),
                passwordInput = "",
                showEmailValidationError = false,
                showPasswordValidationError = false,
                showAccountSheet = false,
                bannerError = null,
            )
        }
    }

    fun cancelUpdateCredentials() {
        if (_uiState.value.signedInEmail != null) {
            _uiState.update {
                it.copy(
                    screen = AppScreen.Dashboard,
                    passwordInput = "",
                    bannerError = null,
                )
            }
        }
    }

    fun selectDevice(device: SnooDevice) {
        viewModelScope.launch {
            repository.selectDevice(device)
            _uiState.update {
                it.copy(
                    selectedDevice = device,
                    showDevicePicker = false,
                    liveStatus = SnooLiveStatus(connectionState = StreamConnectionState.CONNECTING),
                    bannerError = null,
                )
            }
            startTelemetry(device)
        }
    }

    fun refreshDevices() {
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isRefreshingDevices = true,
                    bannerError = null,
                )
            }
            try {
                val devices = repository.refreshDevices()
                val currentSelected = _uiState.value.selectedDevice
                val nextSelected = when {
                    currentSelected != null && devices.any { it.serialNumber == currentSelected.serialNumber } ->
                        devices.first { it.serialNumber == currentSelected.serialNumber }
                    devices.size == 1 -> devices.first().also { repository.selectDevice(it) }
                    else -> null
                }

                _uiState.update {
                    it.copy(
                        isRefreshingDevices = false,
                        devices = devices,
                        selectedDevice = nextSelected,
                        showDevicePicker = nextSelected == null && devices.size > 1,
                        snackbarFeedback = SnackbarFeedback.DevicesRefreshed(devices.size),
                    )
                }

                if (nextSelected != null && nextSelected.serialNumber != currentSelected?.serialNumber) {
                    startTelemetry(nextSelected)
                }
            } catch (e: SnooException) {
                _uiState.update {
                    it.copy(
                        isRefreshingDevices = false,
                        bannerError = BannerError(
                            message = e.message ?: "Unable to refresh SNOO devices.",
                            requiresReauth = e.requiresReauth,
                        ),
                    )
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isRefreshingDevices = false,
                        bannerError = BannerError(
                            message = e.message ?: "Unexpected error refreshing devices.",
                        ),
                    )
                }
            }
        }
    }

    fun reconnectLiveStream() {
        val device = _uiState.value.selectedDevice ?: return
        _uiState.update { it.copy(showAccountSheet = false, bannerError = null) }
        startTelemetry(device)
    }

    fun setHoldEnabled(enabled: Boolean) {
        _uiState.update { it.copy(holdEnabled = enabled) }
        viewModelScope.launch {
            repository.saveHoldPreference(enabled)
        }
    }

    fun enableWeaningMode() {
        val device = _uiState.value.selectedDevice ?: return
        val hold = _uiState.value.holdEnabled
        dispatchCommand(
            device = device,
            level = SnooLevel.WEANING_BASELINE,
            command = SnooCommand.SetLevel(SnooLevel.WEANING_BASELINE, hold = hold),
            feedback = SnackbarFeedback.WeaningSent(holdEnabled = hold),
        )
    }

    fun selectBasicLevel(level: SnooLevel) {
        val device = _uiState.value.selectedDevice ?: return
        val hold = _uiState.value.holdEnabled
        val command = if (level == SnooLevel.STANDBY) {
            SnooCommand.Stop
        } else {
            SnooCommand.SetLevel(level, hold = hold)
        }
        val feedback = if (level == SnooLevel.STANDBY) {
            SnackbarFeedback.StopSent
        } else {
            SnackbarFeedback.LevelSent(level = level, holdEnabled = hold)
        }
        dispatchCommand(device = device, level = level, command = command, feedback = feedback)
    }

    fun setSleepytimeTimeoutMinutes(minutes: Int) {
        val normalized = com.example.snoo.storage.SecureCredentialStore
            .normalizeSleepytimeTimeoutMinutes(minutes)
        _uiState.update { it.copy(sleepytimeTimeoutMinutes = normalized) }
        viewModelScope.launch {
            repository.saveSleepytimeTimeoutMinutes(normalized)
        }
    }

    fun setSleepytimeSounds(enabled: Boolean) {
        val device = _uiState.value.selectedDevice ?: return
        if (_uiState.value.isAnyCommandInFlight) return

        val timeoutMinutes = _uiState.value.sleepytimeTimeoutMinutes
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isSendingSleepytimeSounds = true,
                    bannerError = null,
                )
            }
            try {
                repository.sendCommand(
                    device = device,
                    command = SnooCommand.SetStickyWhiteNoise(
                        enabled = enabled,
                        timeoutMinutes = timeoutMinutes,
                    ),
                )
                _uiState.update { state ->
                    state.copy(
                        isSendingSleepytimeSounds = false,
                        liveStatus = state.liveStatus.copy(
                            stickyWhiteNoise = enabled,
                            lastUpdatedEpochMs = System.currentTimeMillis(),
                            lastErrorMessage = null,
                        ),
                        snackbarFeedback = SnackbarFeedback.SleepytimeSoundsSent(
                            enabled = enabled,
                            timeoutMinutes = timeoutMinutes,
                        ),
                    )
                }
            } catch (e: SnooException) {
                _uiState.update {
                    it.copy(
                        isSendingSleepytimeSounds = false,
                        bannerError = BannerError(
                            message = e.message ?: "Could not update Sleepytime Sounds.",
                            requiresReauth = e.requiresReauth,
                        ),
                    )
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isSendingSleepytimeSounds = false,
                        bannerError = BannerError(
                            message = e.message ?: "Unexpected error updating Sleepytime Sounds.",
                        ),
                    )
                }
            }
        }
    }

    private fun dispatchCommand(
        device: SnooDevice,
        level: SnooLevel,
        command: SnooCommand,
        feedback: SnackbarFeedback,
    ) {
        if (_uiState.value.isAnyCommandInFlight) return

        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    inFlightCommandLevel = level,
                    bannerError = null,
                )
            }
            try {
                repository.sendCommand(device, command)
                val nextHold = when (command) {
                    is SnooCommand.SetLevel -> command.hold
                    SnooCommand.Stop -> false
                    SnooCommand.SendStatus -> _uiState.value.liveStatus.isHoldEnabled
                    is SnooCommand.SetStickyWhiteNoise -> _uiState.value.liveStatus.isHoldEnabled
                }
                _uiState.update { state ->
                    state.copy(
                        inFlightCommandLevel = null,
                        liveStatus = state.liveStatus.copy(
                            activeLevel = level,
                            isHoldEnabled = nextHold,
                            lastUpdatedEpochMs = System.currentTimeMillis(),
                            lastErrorMessage = null,
                        ),
                        snackbarFeedback = feedback,
                    )
                }
            } catch (e: SnooException) {
                _uiState.update {
                    it.copy(
                        inFlightCommandLevel = null,
                        bannerError = BannerError(
                            message = e.message ?: "Could not deliver command to bassinet.",
                            requiresReauth = e.requiresReauth,
                        ),
                    )
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        inFlightCommandLevel = null,
                        bannerError = BannerError(
                            message = e.message ?: "Unexpected error sending command.",
                        ),
                    )
                }
            }
        }
    }

    fun openDevicePicker() {
        _uiState.update { it.copy(showDevicePicker = true) }
    }

    fun dismissDevicePicker() {
        _uiState.update { it.copy(showDevicePicker = false) }
    }

    fun openAccountSheet() {
        _uiState.update { it.copy(showAccountSheet = true) }
    }

    fun dismissAccountSheet() {
        _uiState.update { it.copy(showAccountSheet = false) }
    }

    fun requestSignOut() {
        _uiState.update { it.copy(showAccountSheet = false, showSignOutDialog = true) }
    }

    fun dismissSignOutDialog() {
        _uiState.update { it.copy(showSignOutDialog = false) }
    }

    fun confirmSignOut() {
        viewModelScope.launch {
            stopTelemetry()
            repository.signOut()
            _uiState.value = SnooUiState(
                screen = AppScreen.SignIn(isUpdatingCredentials = false),
                holdEnabled = true,
            )
        }
    }

    fun dismissBanner() {
        _uiState.update { it.copy(bannerError = null) }
    }

    fun consumeSnackbar() {
        _uiState.update { it.copy(snackbarFeedback = null) }
    }

    private fun startTelemetry(device: SnooDevice) {
        stopTelemetry()
        telemetryJob = viewModelScope.launch {
            repository.observeDeviceStatus(device)
                .catch { error ->
                    _uiState.update { state ->
                        state.copy(
                            liveStatus = state.liveStatus.copy(
                                connectionState = StreamConnectionState.ERROR,
                                lastErrorMessage = error.message,
                            ),
                        )
                    }
                }
                .collect { status ->
                    _uiState.update { it.copy(liveStatus = status) }
                }
        }
    }

    private fun stopTelemetry() {
        telemetryJob?.cancel()
        telemetryJob = null
    }

    override fun onCleared() {
        stopTelemetry()
        super.onCleared()
    }

    private fun isValidEmail(email: String): Boolean {
        return try {
            Patterns.EMAIL_ADDRESS?.matcher(email)?.matches() ?: SIMPLE_EMAIL_REGEX.matches(email)
        } catch (_: Throwable) {
            SIMPLE_EMAIL_REGEX.matches(email)
        }
    }

    companion object {
        private val SIMPLE_EMAIL_REGEX = Regex("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$")

        fun factory(repository: SnooRepository): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return SnooViewModel(repository) as T
                }
            }
    }
}
