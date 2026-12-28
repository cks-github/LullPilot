package com.example.snoo.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.StopCircle
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.Crib
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Verified
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.snoo.model.SnooDevice
import com.example.snoo.model.SnooLevel
import com.example.snoo.model.SnooLiveStatus
import com.example.snoo.model.StreamConnectionState
import com.example.ui.theme.MonoBadgeTextStyle
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LiveStatusHeroCard(
    device: SnooDevice,
    liveStatus: SnooLiveStatus,
    onReconnect: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isWeaning = liveStatus.activeLevel == SnooLevel.WEANING_BASELINE
    val isActiveSession = liveStatus.activeLevel.isActiveSession

    val accentColor by animateColorAsState(
        targetValue = when {
            isWeaning -> MaterialTheme.colorScheme.secondary
            isActiveSession -> MaterialTheme.colorScheme.primary
            else -> MaterialTheme.colorScheme.outline
        },
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "status_accent",
    )

    val cardContainerColor by animateColorAsState(
        targetValue = when {
            isWeaning -> MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.42f)
            isActiveSession -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.42f)
            else -> MaterialTheme.colorScheme.surfaceContainerLow
        },
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "status_container",
    )

    val infiniteTransition = rememberInfiniteTransition(label = "breathing_aura")
    val breathProgress by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 3600, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "breath_progress",
    )

    Surface(
        shape = RoundedCornerShape(28.dp),
        color = cardContainerColor,
        border = BorderStroke(
            width = 1.dp,
            color = accentColor.copy(alpha = if (isActiveSession) 0.35f else 0.18f),
        ),
        modifier = modifier
            .fillMaxWidth()
            .testTag("live_status_hero_card"),
    ) {
        Box(modifier = Modifier.fillMaxWidth()) {
            // Subtle ambient breathing rings behind active bassinet readout
            Canvas(
                modifier = Modifier
                    .matchParentSize(),
            ) {
                val glowCenter = Offset(size.width * 0.88f, size.height * 0.25f)
                val baseRadius = size.minDimension * 0.36f
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            accentColor.copy(alpha = if (isActiveSession) 0.18f else 0.08f),
                            Color.Transparent,
                        ),
                        center = glowCenter,
                        radius = baseRadius * (1.25f + breathProgress * 0.2f),
                    ),
                    radius = baseRadius * (1.25f + breathProgress * 0.2f),
                    center = glowCenter,
                )
                if (isActiveSession) {
                    val ringRadius = baseRadius * (0.65f + breathProgress * 0.45f)
                    drawCircle(
                        color = accentColor.copy(alpha = 0.20f * (1f - breathProgress * 0.55f)),
                        radius = ringRadius,
                        center = glowCenter,
                        style = Stroke(width = 2.dp.toPx()),
                    )
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                // Header row: label + connection pill
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = stringResource(R.string.status_live_label).uppercase(),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = stringResource(R.string.dashboard_serial_prefix, device.serialNumber),
                            style = MonoBadgeTextStyle,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    ConnectionStatusPill(connectionState = liveStatus.connectionState)
                }

                // Active Mode Display Readout
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            imageVector = when {
                                isWeaning -> Icons.Filled.Bedtime
                                isActiveSession -> Icons.Outlined.GraphicEq
                                else -> Icons.Outlined.Crib
                            },
                            contentDescription = null,
                            tint = accentColor,
                            modifier = Modifier.size(28.dp),
                        )
                        Text(
                            text = stringResource(liveStatus.activeLevel.labelRes),
                            style = MaterialTheme.typography.headlineMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.testTag("live_status_level_text"),
                        )
                    }

                    Text(
                        text = levelDescription(liveStatus.activeLevel),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                // Telemetry Badges: Hold Lock & Safety Clips
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    StatusInfoBadge(
                        icon = if (liveStatus.isHoldEnabled) Icons.Filled.Lock else Icons.Filled.LockOpen,
                        text = stringResource(
                            if (liveStatus.isHoldEnabled) {
                                R.string.status_hold_locked
                            } else {
                                R.string.status_hold_auto
                            },
                        ),
                        containerColor = if (liveStatus.isHoldEnabled) {
                            MaterialTheme.colorScheme.tertiaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerHigh
                        },
                        contentColor = if (liveStatus.isHoldEnabled) {
                            MaterialTheme.colorScheme.onTertiaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )

                    val clipsEngaged = liveStatus.areBothClipsEngaged
                    if (clipsEngaged != null) {
                        StatusInfoBadge(
                            icon = if (clipsEngaged) Icons.Outlined.Verified else Icons.Outlined.WarningAmber,
                            text = stringResource(
                                if (clipsEngaged) {
                                    R.string.status_clips_secured
                                } else {
                                    R.string.status_clips_unclipped
                                },
                            ),
                            containerColor = if (clipsEngaged) {
                                MaterialTheme.colorScheme.secondaryContainer
                            } else {
                                MaterialTheme.colorScheme.errorContainer
                            },
                            contentColor = if (clipsEngaged) {
                                MaterialTheme.colorScheme.onSecondaryContainer
                            } else {
                                MaterialTheme.colorScheme.onErrorContainer
                            },
                        )
                    }

                    if (liveStatus.stickyWhiteNoise == true) {
                        StatusInfoBadge(
                            icon = Icons.Outlined.GraphicEq,
                            text = stringResource(R.string.status_sleepytime_sounds_on),
                            containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                            contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                        )
                    }
                }

                // Footer: Timestamp or reconnect prompt
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val footerText = when {
                        liveStatus.lastErrorMessage != null -> liveStatus.lastErrorMessage
                        liveStatus.lastUpdatedEpochMs != null -> {
                            val formatted = DateFormat.getTimeInstance(DateFormat.SHORT)
                                .format(Date(liveStatus.lastUpdatedEpochMs))
                            stringResource(R.string.status_updated_at, formatted)
                        }
                        else -> stringResource(R.string.status_awaiting_telemetry)
                    }

                    Text(
                        text = footerText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )

                    if (liveStatus.connectionState == StreamConnectionState.ERROR ||
                        liveStatus.connectionState == StreamConnectionState.DISCONNECTED
                    ) {
                        TextButton(
                            onClick = onReconnect,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("live_status_reconnect_button"),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Refresh,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(stringResource(R.string.status_reconnect_button))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ConnectionStatusPill(connectionState: StreamConnectionState) {
    val (labelRes, dotColor, containerColor, textColor) = when (connectionState) {
        StreamConnectionState.CONNECTED -> Quadruple(
            R.string.status_connected,
            MaterialTheme.colorScheme.secondary,
            MaterialTheme.colorScheme.secondaryContainer,
            MaterialTheme.colorScheme.onSecondaryContainer,
        )
        StreamConnectionState.CONNECTING -> Quadruple(
            R.string.status_connecting,
            MaterialTheme.colorScheme.tertiary,
            MaterialTheme.colorScheme.tertiaryContainer,
            MaterialTheme.colorScheme.onTertiaryContainer,
        )
        StreamConnectionState.RECONNECTING -> Quadruple(
            R.string.status_reconnecting,
            MaterialTheme.colorScheme.tertiary,
            MaterialTheme.colorScheme.tertiaryContainer,
            MaterialTheme.colorScheme.onTertiaryContainer,
        )
        StreamConnectionState.ERROR -> Quadruple(
            R.string.status_error,
            MaterialTheme.colorScheme.error,
            MaterialTheme.colorScheme.errorContainer,
            MaterialTheme.colorScheme.onErrorContainer,
        )
        StreamConnectionState.DISCONNECTED -> Quadruple(
            R.string.status_offline,
            MaterialTheme.colorScheme.outline,
            MaterialTheme.colorScheme.surfaceContainerHigh,
            MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }

    Surface(
        shape = CircleShape,
        color = containerColor,
        modifier = Modifier.testTag("connection_status_pill"),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Surface(
                shape = CircleShape,
                color = dotColor,
                modifier = Modifier.size(8.dp),
            ) {}
            Text(
                text = stringResource(labelRes),
                style = MaterialTheme.typography.labelMedium,
                color = textColor,
            )
        }
    }
}

@Composable
private fun StatusInfoBadge(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    text: String,
    containerColor: Color,
    contentColor: Color,
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = containerColor,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = text,
                style = MaterialTheme.typography.labelMedium,
                color = contentColor,
            )
        }
    }
}

@Composable
fun WeaningModeCard(
    holdEnabled: Boolean,
    isWeaningActive: Boolean,
    isSendingWeaning: Boolean,
    isAnyCommandInFlight: Boolean,
    onHoldChanged: (Boolean) -> Unit,
    onEnableWeaning: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(28.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(
            width = if (isWeaningActive) 1.5.dp else 1.dp,
            color = if (isWeaningActive) {
                MaterialTheme.colorScheme.secondary
            } else {
                MaterialTheme.colorScheme.outlineVariant
            },
        ),
        modifier = modifier
            .fillMaxWidth()
            .testTag("weaning_mode_card"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = stringResource(R.string.weaning_card_eyebrow),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.secondary,
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = stringResource(R.string.weaning_card_title),
                        style = MaterialTheme.typography.headlineSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    if (isWeaningActive) {
                        Icon(
                            imageVector = Icons.Filled.CheckCircle,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
                Text(
                    text = stringResource(R.string.weaning_card_description),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))

            // Hold Lock Toggle Row — full clickable row >= 56dp for dark-room ergonomics
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .clickable(
                        enabled = !isAnyCommandInFlight,
                        role = Role.Switch,
                        onClick = { onHoldChanged(!holdEnabled) },
                    )
                    .padding(vertical = 8.dp, horizontal = 4.dp)
                    .testTag("hold_toggle_row"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = if (holdEnabled) {
                            MaterialTheme.colorScheme.tertiaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerHigh
                        },
                        modifier = Modifier.size(40.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = if (holdEnabled) Icons.Filled.Lock else Icons.Filled.LockOpen,
                                contentDescription = null,
                                tint = if (holdEnabled) {
                                    MaterialTheme.colorScheme.onTertiaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }

                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = stringResource(R.string.weaning_hold_title),
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = stringResource(
                                if (holdEnabled) {
                                    R.string.weaning_hold_subtitle_on
                                } else {
                                    R.string.weaning_hold_subtitle_off
                                },
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                Switch(
                    checked = holdEnabled,
                    onCheckedChange = onHoldChanged,
                    enabled = !isAnyCommandInFlight,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = MaterialTheme.colorScheme.onSecondary,
                        checkedTrackColor = MaterialTheme.colorScheme.secondary,
                    ),
                    modifier = Modifier.testTag("weaning_hold_switch"),
                )
            }

            // Prominent One-Tap Weaning Mode Button
            Button(
                onClick = onEnableWeaning,
                enabled = !isAnyCommandInFlight,
                shape = RoundedCornerShape(18.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.secondary,
                    contentColor = MaterialTheme.colorScheme.onSecondary,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(56.dp)
                    .testTag("enable_weaning_mode_button"),
            ) {
                if (isSendingWeaning) {
                    CircularProgressIndicator(
                        strokeWidth = 2.5.dp,
                        color = MaterialTheme.colorScheme.onSecondary,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Text(
                        text = stringResource(R.string.weaning_sending),
                        style = MaterialTheme.typography.titleMedium,
                    )
                } else {
                    Icon(
                        imageVector = Icons.Filled.Bedtime,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = stringResource(
                            if (isWeaningActive) {
                                R.string.weaning_active_button
                            } else {
                                R.string.weaning_enable_button
                            },
                        ),
                        style = MaterialTheme.typography.titleMedium,
                    )
                }
            }
        }
    }
}

@Composable
fun BasicLevelsCard(
    activeLevel: SnooLevel,
    inFlightLevel: SnooLevel?,
    isAnyCommandInFlight: Boolean = inFlightLevel != null,
    onSelectLevel: (SnooLevel) -> Unit,
    modifier: Modifier = Modifier,
) {
    val rows = SnooLevel.basicControlLevels.chunked(3)
    val isAnyInFlight = isAnyCommandInFlight

    Surface(
        shape = RoundedCornerShape(28.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier
            .fillMaxWidth()
            .testTag("basic_levels_card"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = stringResource(R.string.levels_section_title),
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = stringResource(R.string.levels_section_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            rows.forEach { rowLevels ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    rowLevels.forEach { level ->
                        val isSelected = activeLevel == level
                        val isSending = inFlightLevel == level
                        val isStop = level == SnooLevel.STANDBY

                        val containerColor by animateColorAsState(
                            targetValue = when {
                                isSelected && isStop -> MaterialTheme.colorScheme.surfaceContainerHighest
                                isSelected -> MaterialTheme.colorScheme.primary
                                else -> MaterialTheme.colorScheme.surfaceContainer
                            },
                            label = "level_bg_${level.name}",
                        )
                        val contentColor by animateColorAsState(
                            targetValue = when {
                                isSelected && isStop -> MaterialTheme.colorScheme.onSurface
                                isSelected -> MaterialTheme.colorScheme.onPrimary
                                else -> MaterialTheme.colorScheme.onSurface
                            },
                            label = "level_fg_${level.name}",
                        )

                        Surface(
                            onClick = { onSelectLevel(level) },
                            enabled = !isAnyInFlight,
                            shape = RoundedCornerShape(16.dp),
                            color = containerColor,
                            contentColor = contentColor,
                            border = BorderStroke(
                                width = if (isSelected) 1.5.dp else 1.dp,
                                color = if (isSelected) {
                                    if (isStop) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)
                                },
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 56.dp)
                                .testTag("level_button_${level.name.lowercase()}"),
                        ) {
                            Box(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 12.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (isSending) {
                                    CircularProgressIndicator(
                                        strokeWidth = 2.dp,
                                        color = contentColor,
                                        modifier = Modifier.size(20.dp),
                                    )
                                } else {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        if (isStop) {
                                            Icon(
                                                imageVector = Icons.Filled.StopCircle,
                                                contentDescription = null,
                                                modifier = Modifier.size(16.dp),
                                            )
                                        }
                                        Text(
                                            text = if (isStop) {
                                                stringResource(R.string.levels_stop_label)
                                            } else {
                                                stringResource(level.labelRes)
                                            },
                                            style = MaterialTheme.typography.labelLarge,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun ErrorBannerCard(
    error: BannerError,
    onRetry: () -> Unit,
    onUpdateLogin: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.errorContainer,
        modifier = modifier
            .fillMaxWidth()
            .testTag("dashboard_error_banner"),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.ErrorOutline,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    text = error.message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(
                        text = stringResource(R.string.action_dismiss),
                        color = MaterialTheme.colorScheme.onErrorContainer,
                    )
                }
                Spacer(modifier = Modifier.width(4.dp))
                if (error.requiresReauth) {
                    FilledTonalButton(
                        onClick = onUpdateLogin,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("banner_update_login_button"),
                    ) {
                        Text(stringResource(R.string.action_update_credentials))
                    }
                } else {
                    FilledTonalButton(
                        onClick = onRetry,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("banner_retry_button"),
                    ) {
                        Text(stringResource(R.string.action_retry))
                    }
                }
            }
        }
    }
}

@Composable
fun EmptyDevicesCard(
    isRefreshing: Boolean,
    onRefresh: () -> Unit,
    onOpenAccount: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(28.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier
            .fillMaxWidth()
            .testTag("empty_devices_card"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier.size(64.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Outlined.CloudOff,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(30.dp),
                    )
                }
            }
            Text(
                text = stringResource(R.string.empty_devices_title),
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = stringResource(R.string.empty_devices_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(4.dp))
            Button(
                onClick = onRefresh,
                enabled = !isRefreshing,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp)
                    .testTag("empty_refresh_devices_button"),
            ) {
                if (isRefreshing) {
                    CircularProgressIndicator(
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.size(20.dp),
                    )
                } else {
                    Icon(
                        imageVector = Icons.Outlined.Refresh,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(stringResource(R.string.action_refresh_devices))
                }
            }
            OutlinedButton(
                onClick = onOpenAccount,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp),
            ) {
                Text(stringResource(R.string.account_update_credentials))
            }
        }
    }
}

@Composable
private fun levelDescription(level: SnooLevel): String = when (level) {
    SnooLevel.STANDBY -> stringResource(R.string.level_desc_standby)
    SnooLevel.WEANING_BASELINE -> stringResource(R.string.level_desc_weaning_baseline)
    SnooLevel.BASELINE -> stringResource(R.string.level_desc_baseline)
    SnooLevel.LEVEL1 -> stringResource(R.string.level_desc_soothing, 1)
    SnooLevel.LEVEL2 -> stringResource(R.string.level_desc_soothing, 2)
    SnooLevel.LEVEL3 -> stringResource(R.string.level_desc_soothing, 3)
    SnooLevel.LEVEL4 -> stringResource(R.string.level_desc_soothing, 4)
    SnooLevel.UNKNOWN -> stringResource(R.string.status_awaiting_telemetry)
}

private data class Quadruple<A, B, C, D>(
    val first: A,
    val second: B,
    val third: C,
    val fourth: D,
)
