package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.snoo.di.LullPilotContainer
import com.example.snoo.ui.AppScreen
import com.example.snoo.ui.DashboardScreen
import com.example.snoo.ui.SignInScreen
import com.example.snoo.ui.SnooViewModel
import com.example.ui.theme.LullPilotTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val container = LullPilotContainer(applicationContext)

        setContent {
            LullPilotTheme {
                val viewModel: SnooViewModel = viewModel(
                    factory = remember(container) {
                        SnooViewModel.factory(container.repository)
                    },
                )
                LullPilotApp(viewModel = viewModel)
            }
        }
    }
}

@Composable
fun LullPilotApp(viewModel: SnooViewModel) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    Crossfade(
        targetState = uiState.screen,
        label = "screen_transition",
    ) { screen ->
        when (screen) {
            AppScreen.Bootstrapping -> BootstrappingScreen()

            is AppScreen.SignIn -> SignInScreen(
                uiState = uiState,
                isUpdatingCredentials = screen.isUpdatingCredentials,
                onEmailChanged = viewModel::onEmailChanged,
                onPasswordChanged = viewModel::onPasswordChanged,
                onSubmit = viewModel::submitSignIn,
                onCancelUpdate = viewModel::cancelUpdateCredentials,
            )

            AppScreen.Dashboard -> DashboardScreen(
                uiState = uiState,
                onOpenDevicePicker = viewModel::openDevicePicker,
                onDismissDevicePicker = viewModel::dismissDevicePicker,
                onSelectDevice = viewModel::selectDevice,
                onRefreshDevices = viewModel::refreshDevices,
                onReconnectStream = viewModel::reconnectLiveStream,
                onHoldChanged = viewModel::setHoldEnabled,
                onEnableWeaningMode = viewModel::enableWeaningMode,
                onSelectBasicLevel = viewModel::selectBasicLevel,
                onSleepytimeTimeoutChanged = viewModel::setSleepytimeTimeoutMinutes,
                onStartSleepytimeSounds = { viewModel.setSleepytimeSounds(true) },
                onStopSleepytimeSounds = { viewModel.setSleepytimeSounds(false) },
                onOpenAccountSheet = viewModel::openAccountSheet,
                onDismissAccountSheet = viewModel::dismissAccountSheet,
                onOpenUpdateCredentials = viewModel::openUpdateCredentials,
                onRequestSignOut = viewModel::requestSignOut,
                onDismissSignOutDialog = viewModel::dismissSignOutDialog,
                onConfirmSignOut = viewModel::confirmSignOut,
                onDismissBanner = viewModel::dismissBanner,
                onConsumeSnackbar = viewModel::consumeSnackbar,
            )
        }
    }
}

@Composable
private fun BootstrappingScreen() {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            CircularProgressIndicator(
                color = MaterialTheme.colorScheme.secondary,
                strokeWidth = 3.dp,
                modifier = Modifier.size(36.dp),
            )
            Text(
                text = stringResource(R.string.app_name),
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onBackground,
            )
        }
    }
}
