package com.example.snoo.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.Crib
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.snoo.model.SnooDevice
import com.example.snoo.model.SnooLevel
import com.example.ui.theme.MonoBadgeTextStyle

@Composable
fun DashboardScreen(
    uiState: SnooUiState,
    onOpenDevicePicker: () -> Unit,
    onDismissDevicePicker: () -> Unit,
    onSelectDevice: (SnooDevice) -> Unit,
    onRefreshDevices: () -> Unit,
    onReconnectStream: () -> Unit,
    onHoldChanged: (Boolean) -> Unit,
    onEnableWeaningMode: () -> Unit,
    onSelectBasicLevel: (SnooLevel) -> Unit,
    onSleepytimeTimeoutChanged: (Int) -> Unit,
    onStartSleepytimeSounds: () -> Unit,
    onStopSleepytimeSounds: () -> Unit,
    onOpenAccountSheet: () -> Unit,
    onDismissAccountSheet: () -> Unit,
    onOpenUpdateCredentials: () -> Unit,
    onRequestSignOut: () -> Unit,
    onDismissSignOutDialog: () -> Unit,
    onConfirmSignOut: () -> Unit,
    onDismissBanner: () -> Unit,
    onConsumeSnackbar: () -> Unit,
) {
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current

    LaunchedEffect(uiState.snackbarFeedback) {
        val feedback = uiState.snackbarFeedback ?: return@LaunchedEffect
        val message = when (feedback) {
            is SnackbarFeedback.WeaningSent -> {
                val holdLabel = context.getString(
                    if (feedback.holdEnabled) R.string.feedback_hold_on else R.string.feedback_hold_off,
                )
                context.getString(R.string.feedback_weaning_sent, holdLabel)
            }
            is SnackbarFeedback.LevelSent -> {
                val levelLabel = context.getString(feedback.level.labelRes)
                val holdLabel = context.getString(
                    if (feedback.holdEnabled) R.string.feedback_hold_on else R.string.feedback_hold_off,
                )
                context.getString(R.string.feedback_level_sent, levelLabel, holdLabel)
            }
            SnackbarFeedback.StopSent -> context.getString(R.string.feedback_stop_sent)
            is SnackbarFeedback.SleepytimeSoundsSent -> {
                if (feedback.enabled) {
                    val durationLabel = formatSleepytimeDuration(context, feedback.timeoutMinutes)
                    context.getString(R.string.feedback_sleepytime_started, durationLabel)
                } else {
                    context.getString(R.string.feedback_sleepytime_stopped)
                }
            }
            is SnackbarFeedback.DevicesRefreshed ->
                context.getString(R.string.feedback_devices_refreshed, feedback.count)
        }
        snackbarHostState.showSnackbar(message)
        onConsumeSnackbar()
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets.safeDrawing,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            DashboardTopBar(
                selectedDevice = uiState.selectedDevice,
                deviceCount = uiState.devices.size,
                onDeviceSelectorClick = onOpenDevicePicker,
                onAccountClick = onOpenAccountSheet,
            )
        },
    ) { innerPadding ->
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter,
        ) {
            val isExpandedLayout = maxWidth >= 720.dp
            val scrollState = rememberScrollState()

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = if (isExpandedLayout) 1040.dp else 600.dp)
                    .verticalScroll(scrollState)
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                AnimatedVisibility(visible = uiState.bannerError != null) {
                    uiState.bannerError?.let { error ->
                        ErrorBannerCard(
                            error = error,
                            onRetry = {
                                if (uiState.selectedDevice == null) {
                                    onRefreshDevices()
                                } else {
                                    onReconnectStream()
                                }
                            },
                            onUpdateLogin = onOpenUpdateCredentials,
                            onDismiss = onDismissBanner,
                        )
                    }
                }

                val selectedDevice = uiState.selectedDevice
                when {
                    uiState.devices.isEmpty() -> {
                        EmptyDevicesCard(
                            isRefreshing = uiState.isRefreshingDevices,
                            onRefresh = onRefreshDevices,
                            onOpenAccount = onOpenUpdateCredentials,
                        )
                    }

                    selectedDevice == null -> {
                        // Multiple bassinets found and user hasn't picked one yet
                        Surface(
                            onClick = onOpenDevicePicker,
                            shape = RoundedCornerShape(28.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 120.dp)
                                .testTag("prompt_select_device_card"),
                        ) {
                            Column(
                                modifier = Modifier.padding(24.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = stringResource(R.string.device_picker_title),
                                    style = MaterialTheme.typography.headlineSmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Text(
                                    text = stringResource(R.string.device_picker_subtitle),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }

                    isExpandedLayout -> {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(20.dp),
                            verticalAlignment = Alignment.Top,
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(18.dp),
                            ) {
                                LiveStatusHeroCard(
                                    device = selectedDevice,
                                    liveStatus = uiState.liveStatus,
                                    onReconnect = onReconnectStream,
                                )
                                SleepytimeSoundsCard(
                                    isPlaying = uiState.liveStatus.stickyWhiteNoise == true,
                                    timeoutMinutes = uiState.sleepytimeTimeoutMinutes,
                                    isSending = uiState.isSendingSleepytimeSounds,
                                    isAnyCommandInFlight = uiState.isAnyCommandInFlight,
                                    onTimeoutChanged = onSleepytimeTimeoutChanged,
                                    onStartOrUpdate = onStartSleepytimeSounds,
                                    onStop = onStopSleepytimeSounds,
                                )
                            }
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(18.dp),
                            ) {
                                WeaningModeCard(
                                    holdEnabled = uiState.holdEnabled,
                                    isWeaningActive = uiState.liveStatus.activeLevel == SnooLevel.WEANING_BASELINE,
                                    isSendingWeaning = uiState.inFlightCommandLevel == SnooLevel.WEANING_BASELINE,
                                    isAnyCommandInFlight = uiState.isAnyCommandInFlight,
                                    onHoldChanged = onHoldChanged,
                                    onEnableWeaning = onEnableWeaningMode,
                                )
                                BasicLevelsCard(
                                    activeLevel = uiState.liveStatus.activeLevel,
                                    inFlightLevel = uiState.inFlightCommandLevel,
                                    isAnyCommandInFlight = uiState.isAnyCommandInFlight,
                                    onSelectLevel = onSelectBasicLevel,
                                )
                            }
                        }
                    }

                    else -> {
                        LiveStatusHeroCard(
                            device = selectedDevice,
                            liveStatus = uiState.liveStatus,
                            onReconnect = onReconnectStream,
                        )
                        WeaningModeCard(
                            holdEnabled = uiState.holdEnabled,
                            isWeaningActive = uiState.liveStatus.activeLevel == SnooLevel.WEANING_BASELINE,
                            isSendingWeaning = uiState.inFlightCommandLevel == SnooLevel.WEANING_BASELINE,
                            isAnyCommandInFlight = uiState.isAnyCommandInFlight,
                            onHoldChanged = onHoldChanged,
                            onEnableWeaning = onEnableWeaningMode,
                        )
                        BasicLevelsCard(
                            activeLevel = uiState.liveStatus.activeLevel,
                            inFlightLevel = uiState.inFlightCommandLevel,
                            isAnyCommandInFlight = uiState.isAnyCommandInFlight,
                            onSelectLevel = onSelectBasicLevel,
                        )
                        SleepytimeSoundsCard(
                            isPlaying = uiState.liveStatus.stickyWhiteNoise == true,
                            timeoutMinutes = uiState.sleepytimeTimeoutMinutes,
                            isSending = uiState.isSendingSleepytimeSounds,
                            isAnyCommandInFlight = uiState.isAnyCommandInFlight,
                            onTimeoutChanged = onSleepytimeTimeoutChanged,
                            onStartOrUpdate = onStartSleepytimeSounds,
                            onStop = onStopSleepytimeSounds,
                        )
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))
            }
        }
    }

    if (uiState.showDevicePicker) {
        DevicePickerSheet(
            devices = uiState.devices,
            selectedDevice = uiState.selectedDevice,
            isRefreshing = uiState.isRefreshingDevices,
            onSelectDevice = onSelectDevice,
            onRefreshDevices = onRefreshDevices,
            onDismiss = onDismissDevicePicker,
        )
    }

    if (uiState.showAccountSheet) {
        AccountSettingsSheet(
            email = uiState.signedInEmail,
            selectedDevice = uiState.selectedDevice,
            isRefreshing = uiState.isRefreshingDevices,
            onRefreshDevices = onRefreshDevices,
            onReconnectStream = onReconnectStream,
            onUpdateCredentials = onOpenUpdateCredentials,
            onRequestSignOut = onRequestSignOut,
            onDismiss = onDismissAccountSheet,
        )
    }

    if (uiState.showSignOutDialog) {
        SignOutConfirmDialog(
            onConfirm = onConfirmSignOut,
            onDismiss = onDismissSignOutDialog,
        )
    }
}

@Composable
private fun DashboardTopBar(
    selectedDevice: SnooDevice?,
    deviceCount: Int,
    onDeviceSelectorClick: () -> Unit,
    onAccountClick: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.background,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .windowInsetsPadding(
                    WindowInsets.safeDrawing.only(
                        WindowInsetsSides.Top + WindowInsetsSides.Horizontal,
                    ),
                )
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Surface(
                onClick = onDeviceSelectorClick,
                enabled = deviceCount > 0,
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier
                    .weight(1f, fill = false)
                    .heightIn(min = 48.dp)
                    .testTag("device_selector_button"),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Crib,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.secondary,
                        modifier = Modifier.size(20.dp),
                    )
                    Column(
                        modifier = Modifier.weight(1f, fill = false),
                        verticalArrangement = Arrangement.spacedBy(1.dp),
                    ) {
                        Text(
                            text = selectedDevice?.name
                                ?: stringResource(R.string.dashboard_no_device_selected),
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (selectedDevice != null) {
                            Text(
                                text = selectedDevice.serialNumber,
                                style = MonoBadgeTextStyle,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    if (deviceCount > 0) {
                        Icon(
                            imageVector = Icons.Outlined.KeyboardArrowDown,
                            contentDescription = stringResource(R.string.dashboard_device_selector_cd),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }

            IconButton(
                onClick = onAccountClick,
                modifier = Modifier.testTag("account_settings_button"),
            ) {
                Icon(
                    imageVector = Icons.Outlined.AccountCircle,
                    contentDescription = stringResource(R.string.dashboard_account_settings_cd),
                    tint = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(26.dp),
                )
            }
        }
    }
}
