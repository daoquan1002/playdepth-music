/** SleepTimerDialog — Material 3 24-hour time input dialog for scheduling playback auto-stop. */
package com.quandot.musicplayer.feature.nowplaying.ui.components

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.util.Calendar
import java.util.Locale

import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.audio.MusicViewModel
import com.quandot.musicplayer.core.designsystem.components.APP_DIALOG_BUTTON_SHAPE
import com.quandot.musicplayer.core.designsystem.components.APP_DIALOG_PROPERTIES
import com.quandot.musicplayer.core.designsystem.components.Material3SystemScrollbar
import com.quandot.musicplayer.core.designsystem.components.rememberIsScrollable
import com.quandot.musicplayer.core.designsystem.components.appDialogWidth
import com.quandot.musicplayer.core.designsystem.components.SyncDialogSystemBars


// ═══ Pure Helpers ═══

/** Formats the wall-clock target time `HH:mm` for a quick timer offset of [minutes] from [nowMs]. */
internal fun resolveQuickSleepTimerTargetFormatted(
    minutes: Int,
    nowMs: Long = System.currentTimeMillis(),
): String {
    val targetCal = Calendar.getInstance().apply {
        timeInMillis = nowMs
        add(Calendar.MINUTE, minutes.coerceAtLeast(1))
    }
    return String.format(
        Locale.US,
        "%02d:%02d",
        targetCal[Calendar.HOUR_OF_DAY],
        targetCal[Calendar.MINUTE],
    )
}

// ═══ Public Dialog ═══
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SleepTimerClockDialog(
    viewModel: MusicViewModel,
    onDismissRequest: () -> Unit,
) {
    val context = LocalContext.current
    val resources = context.applicationContext.resources

    val sleepTimerMinutes by viewModel.sleepTimerMinutes.collectAsStateWithLifecycle()
    val sleepTimerTargetEpochMs by viewModel.sleepTimerTargetEpochMs.collectAsStateWithLifecycle()

    val isTimerActive = (sleepTimerMinutes == SLEEP_TIMER_END_OF_TRACK) || (sleepTimerMinutes > 0)

    val initialCal = remember {
        Calendar.getInstance().apply {
            if (sleepTimerTargetEpochMs > System.currentTimeMillis()) {
                timeInMillis = sleepTimerTargetEpochMs
            } else {
                add(Calendar.MINUTE, DEFAULT_OFFSET_MINUTES)
            }
        }
    }

    var seedHour by rememberSaveable { mutableIntStateOf(initialCal[Calendar.HOUR_OF_DAY]) }
    var seedMinute by rememberSaveable { mutableIntStateOf(initialCal[Calendar.MINUTE]) }
    var dialSeedNonce by rememberSaveable { mutableIntStateOf(0) }
    var selectedQuickMinutes by rememberSaveable { mutableStateOf<Int?>(null) }

    val applyQuickOffset: (Int) -> Unit = { addMinutes ->
        val cal = Calendar.getInstance().apply {
            add(Calendar.MINUTE, addMinutes)
        }
        seedHour = cal[Calendar.HOUR_OF_DAY]
        seedMinute = cal[Calendar.MINUTE]
        selectedQuickMinutes = addMinutes
        dialSeedNonce++
    }

    Dialog(
        onDismissRequest = onDismissRequest,
        properties = APP_DIALOG_PROPERTIES,
    ) {
        SyncDialogSystemBars()

        Surface(
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 4.dp,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f)),
            modifier = Modifier.appDialogWidth(),
        ) {
            val timePickerState = key(dialSeedNonce) {
                rememberTimePickerState(
                    initialHour = seedHour,
                    initialMinute = seedMinute,
                    is24Hour = true,
                )
            }

            val nowTickMs by produceState(initialValue = System.currentTimeMillis()) {
                while (true) {
                    kotlinx.coroutines.delay(1_000L)
                    value = System.currentTimeMillis()
                }
            }
            val effectiveQuickMinutes = selectedQuickMinutes?.takeIf {
                (timePickerState.hour == seedHour) && (timePickerState.minute == seedMinute)
            }
            val (hours, minutes, isTomorrow) = if (effectiveQuickMinutes != null) {
                ShutoffPreview(
                    hours = effectiveQuickMinutes / 60,
                    minutes = effectiveQuickMinutes % 60,
                    isTomorrow = false,
                )
            } else {
                nowTickMs
                computeShutoffPreview(
                    selectedHour = timePickerState.hour,
                    selectedMinute = timePickerState.minute,
                )
            }
            val formattedTime = String.format(
                Locale.US,
                "%02d:%02d",
                timePickerState.hour,
                timePickerState.minute,
            )
            val timeLabel = if (isTomorrow) {
                stringResource(R.string.sleep_timer_tomorrow_format, formattedTime)
            } else {
                formattedTime
            }
            val previewText = when {
                (hours > 0) && (minutes > 0) -> stringResource(
                    R.string.sleep_timer_stop_at_hours_minutes,
                    hours,
                    minutes,
                    timeLabel,
                )
                hours > 0 -> stringResource(
                    R.string.sleep_timer_stop_at_hours,
                    hours,
                    timeLabel,
                )
                else -> stringResource(
                    R.string.sleep_timer_stop_at_minutes,
                    minutes.coerceAtLeast(1),
                    timeLabel,
                )
            }

            val dialogScroll = rememberScrollState()
            val showScrollbar = rememberIsScrollable(dialogScroll)
            Box(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(dialogScroll)
                        .padding(
                            start = 20.dp,
                            top = 18.dp,
                            bottom = 18.dp,
                            end = if (showScrollbar) 28.dp else 20.dp,
                        ),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Timer,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(22.dp),
                    )
                    Text(
                        text = stringResource(R.string.settings_sleep_timer_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }

                if (isTimerActive) {
                    SleepTimerActiveBanner(
                        viewModel = viewModel,
                        sleepTimerMinutes = sleepTimerMinutes,
                    )
                }

                Spacer(modifier = Modifier.height(14.dp))

                val pickerColors = TimePickerDefaults.colors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    timeSelectorSelectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                    timeSelectorUnselectedContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    timeSelectorSelectedContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    timeSelectorUnselectedContentColor = MaterialTheme.colorScheme.onSurface,
                )
                TimeInput(
                    state = timePickerState,
                    colors = pickerColors,
                )

                Spacer(modifier = Modifier.height(6.dp))

                Text(
                    text = previewText,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary,
                    textAlign = TextAlign.Center,
                )

                Spacer(modifier = Modifier.height(12.dp))

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    QuickTimerChip(
                        label = stringResource(R.string.sleep_timer_quick_15m),
                        highlighted = effectiveQuickMinutes == 15,
                        onClick = { applyQuickOffset(15) },
                    )
                    QuickTimerChip(
                        label = stringResource(R.string.sleep_timer_quick_30m),
                        highlighted = effectiveQuickMinutes == 30,
                        onClick = { applyQuickOffset(30) },
                    )
                    QuickTimerChip(
                        label = stringResource(R.string.sleep_timer_quick_60m),
                        highlighted = effectiveQuickMinutes == 60,
                        onClick = { applyQuickOffset(60) },
                    )
                    QuickTimerChip(
                        label = stringResource(R.string.settings_timer_track_end),
                        highlighted = sleepTimerMinutes == SLEEP_TIMER_END_OF_TRACK,
                        onClick = {
                            viewModel.setSleepTimer(SLEEP_TIMER_END_OF_TRACK)
                            Toast.makeText(
                                context,
                                resources.getString(R.string.toast_timer_track_end),
                                Toast.LENGTH_SHORT,
                            ).show()
                            onDismissRequest()
                        },
                    )
                }

                Spacer(modifier = Modifier.height(16.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    if (isTimerActive) {
                        TextButton(
                            onClick = {
                                viewModel.setSleepTimer(0)
                                Toast.makeText(
                                    context,
                                    resources.getString(R.string.toast_timer_off),
                                    Toast.LENGTH_SHORT,
                                ).show()
                                onDismissRequest()
                            },
                            shape = APP_DIALOG_BUTTON_SHAPE,
                            colors = ButtonDefaults.textButtonColors(
                                contentColor = MaterialTheme.colorScheme.error,
                            ),
                        ) {
                            Text(
                                text = stringResource(R.string.sleep_timer_turn_off),
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    } else {
                        Spacer(modifier = Modifier.width(1.dp))
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(
                            onClick = onDismissRequest,
                            shape = APP_DIALOG_BUTTON_SHAPE,
                        ) {
                            Text(text = stringResource(R.string.action_cancel))
                        }
                        Button(
                            onClick = {
                                val confirmedFormattedTime = if (effectiveQuickMinutes != null) {
                                    viewModel.setSleepTimer(effectiveQuickMinutes)
                                    resolveQuickSleepTimerTargetFormatted(effectiveQuickMinutes)
                                } else {
                                    viewModel.setSleepTimerUntil(
                                        hour = timePickerState.hour,
                                        minute = timePickerState.minute,
                                    )
                                    formattedTime
                                }
                                Toast.makeText(
                                    context,
                                    resources.getString(R.string.toast_timer_scheduled, confirmedFormattedTime),
                                    Toast.LENGTH_SHORT,
                                ).show()
                                onDismissRequest()
                            },
                            shape = RoundedCornerShape(14.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.sleep_timer_set),
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
            }
                Material3SystemScrollbar(
                    scrollState = dialogScroll,
                    alwaysVisible = true,
                    modifier = Modifier
                        .matchParentSize()
                        .padding(top = 12.dp, bottom = 12.dp, end = 4.dp),
                )
            }
        }
    }
}


