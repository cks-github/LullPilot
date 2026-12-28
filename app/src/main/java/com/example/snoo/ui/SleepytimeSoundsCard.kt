package com.example.snoo.ui

import android.content.Context
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.filled.StopCircle
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.snoo.storage.SecureCredentialStore
import kotlin.math.roundToInt

private val SLEEPYTIME_PRESETS_MINUTES = listOf(15, 30, 60, 120)

@Composable
fun SleepytimeSoundsCard(
    isPlaying: Boolean,
    timeoutMinutes: Int,
    isSending: Boolean,
    isAnyCommandInFlight: Boolean,
    onTimeoutChanged: (Int) -> Unit,
    onStartOrUpdate: () -> Unit,
    onStop: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val borderColor by animateColorAsState(
        targetValue = if (isPlaying) {
            MaterialTheme.colorScheme.tertiary
        } else {
            MaterialTheme.colorScheme.outlineVariant
        },
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "sleepytime_border",
    )

    val statusContainerColor by animateColorAsState(
        targetValue = if (isPlaying) {
            MaterialTheme.colorScheme.tertiaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerHigh
        },
        label = "sleepytime_pill_bg",
    )

    val statusContentColor by animateColorAsState(
        targetValue = if (isPlaying) {
            MaterialTheme.colorScheme.onTertiaryContainer
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
        label = "sleepytime_pill_fg",
    )

    Surface(
        shape = RoundedCornerShape(28.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(
            width = if (isPlaying) 1.5.dp else 1.dp,
            color = borderColor,
        ),
        modifier = modifier
            .fillMaxWidth()
            .testTag("sleepytime_sounds_card"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // Header row: title + live playing pill
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top,
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = stringResource(R.string.sleepytime_card_title),
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = stringResource(R.string.sleepytime_card_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                Surface(
                    shape = CircleShape,
                    color = statusContainerColor,
                    modifier = Modifier.testTag("sleepytime_status_pill"),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.GraphicEq,
                            contentDescription = null,
                            tint = statusContentColor,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = stringResource(
                                if (isPlaying) R.string.sleepytime_status_on else R.string.sleepytime_status_off,
                            ),
                            style = MaterialTheme.typography.labelMedium,
                            color = statusContentColor,
                        )
                    }
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))

            // Timer header + fine-tune stepper (-5m / +5m)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = stringResource(R.string.sleepytime_duration_label),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = formatSleepytimeDuration(timeoutMinutes),
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.testTag("sleepytime_duration_text"),
                        )
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        IconButton(
                            onClick = {
                                onTimeoutChanged(
                                    timeoutMinutes - SecureCredentialStore.SLEEPYTIME_TIMEOUT_STEP_MINUTES,
                                )
                            },
                            enabled = !isAnyCommandInFlight &&
                                timeoutMinutes > SecureCredentialStore.MIN_SLEEPYTIME_TIMEOUT_MINUTES,
                            modifier = Modifier.testTag("sleepytime_decrease_button"),
                        ) {
                            Surface(
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                modifier = Modifier.size(36.dp),
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Outlined.Remove,
                                        contentDescription = stringResource(R.string.sleepytime_decrease_cd),
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                        }

                        IconButton(
                            onClick = {
                                onTimeoutChanged(
                                    timeoutMinutes + SecureCredentialStore.SLEEPYTIME_TIMEOUT_STEP_MINUTES,
                                )
                            },
                            enabled = !isAnyCommandInFlight &&
                                timeoutMinutes < SecureCredentialStore.MAX_SLEEPYTIME_TIMEOUT_MINUTES,
                            modifier = Modifier.testTag("sleepytime_increase_button"),
                        ) {
                            Surface(
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                modifier = Modifier.size(36.dp),
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Outlined.Add,
                                        contentDescription = stringResource(R.string.sleepytime_increase_cd),
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                        }
                    }
                }

                // 5..180 min slider in exact 5-minute increments (34 intermediate steps)
                Slider(
                    value = timeoutMinutes.toFloat(),
                    onValueChange = { raw ->
                        onTimeoutChanged(raw.roundToInt())
                    },
                    valueRange = SecureCredentialStore.MIN_SLEEPYTIME_TIMEOUT_MINUTES.toFloat()..
                        SecureCredentialStore.MAX_SLEEPYTIME_TIMEOUT_MINUTES.toFloat(),
                    steps = 34,
                    enabled = !isAnyCommandInFlight,
                    colors = SliderDefaults.colors(
                        thumbColor = MaterialTheme.colorScheme.tertiary,
                        activeTrackColor = MaterialTheme.colorScheme.tertiary,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("sleepytime_duration_slider"),
                )

                // Quick preset pills (>= 48.dp height for dark-room accessibility)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    SLEEPYTIME_PRESETS_MINUTES.forEach { preset ->
                        val isSelected = timeoutMinutes == preset
                        val chipBg by animateColorAsState(
                            targetValue = if (isSelected) {
                                MaterialTheme.colorScheme.tertiaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceContainer
                            },
                            label = "preset_bg_$preset",
                        )
                        val chipFg by animateColorAsState(
                            targetValue = if (isSelected) {
                                MaterialTheme.colorScheme.onTertiaryContainer
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            label = "preset_fg_$preset",
                        )

                        Surface(
                            onClick = { onTimeoutChanged(preset) },
                            enabled = !isAnyCommandInFlight,
                            shape = RoundedCornerShape(14.dp),
                            color = chipBg,
                            contentColor = chipFg,
                            border = BorderStroke(
                                width = if (isSelected) 1.5.dp else 1.dp,
                                color = if (isSelected) {
                                    MaterialTheme.colorScheme.tertiary
                                } else {
                                    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)
                                },
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("sleepytime_preset_$preset"),
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 10.dp),
                            ) {
                                Text(
                                    text = if (preset >= 60 && preset % 60 == 0) {
                                        stringResource(R.string.sleepytime_preset_hours, preset / 60)
                                    } else {
                                        stringResource(R.string.sleepytime_preset_minutes, preset)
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

            // Action button(s)
            if (isPlaying) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedButton(
                        onClick = onStartOrUpdate,
                        enabled = !isAnyCommandInFlight,
                        shape = RoundedCornerShape(18.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(56.dp)
                            .testTag("sleepytime_update_button"),
                    ) {
                        Text(
                            text = stringResource(R.string.sleepytime_update_button),
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    Button(
                        onClick = onStop,
                        enabled = !isAnyCommandInFlight,
                        shape = RoundedCornerShape(18.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.tertiary,
                            contentColor = MaterialTheme.colorScheme.onTertiary,
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .height(56.dp)
                            .testTag("sleepytime_stop_button"),
                    ) {
                        if (isSending) {
                            CircularProgressIndicator(
                                strokeWidth = 2.5.dp,
                                color = MaterialTheme.colorScheme.onTertiary,
                                modifier = Modifier.size(20.dp),
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Filled.StopCircle,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = stringResource(R.string.sleepytime_stop_button),
                                style = MaterialTheme.typography.labelLarge,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            } else {
                FilledTonalButton(
                    onClick = onStartOrUpdate,
                    enabled = !isAnyCommandInFlight,
                    shape = RoundedCornerShape(18.dp),
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(56.dp)
                        .testTag("sleepytime_start_button"),
                ) {
                    if (isSending) {
                        CircularProgressIndicator(
                            strokeWidth = 2.5.dp,
                            color = MaterialTheme.colorScheme.onTertiaryContainer,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Text(
                            text = stringResource(R.string.sleepytime_sending),
                            style = MaterialTheme.typography.titleMedium,
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Outlined.GraphicEq,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(
                            text = stringResource(R.string.sleepytime_start_button),
                            style = MaterialTheme.typography.titleMedium,
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun formatSleepytimeDuration(minutes: Int): String {
    val hours = minutes / 60
    val remMinutes = minutes % 60
    return when {
        hours == 0 -> stringResource(R.string.sleepytime_duration_minutes, minutes)
        remMinutes == 0 -> stringResource(R.string.sleepytime_duration_hours, hours)
        else -> stringResource(R.string.sleepytime_duration_hours_minutes, hours, remMinutes)
    }
}

fun formatSleepytimeDuration(context: Context, minutes: Int): String {
    val hours = minutes / 60
    val remMinutes = minutes % 60
    return when {
        hours == 0 -> context.getString(R.string.sleepytime_duration_minutes, minutes)
        remMinutes == 0 -> context.getString(R.string.sleepytime_duration_hours, hours)
        else -> context.getString(R.string.sleepytime_duration_hours_minutes, hours, remMinutes)
    }
}
