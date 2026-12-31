/** SleepTimerComponents — Active countdown status banners, preset minute chips, shutoff time math, and formatters. */
package com.quandot.musicplayer.feature.nowplaying.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.quandot.musicplayer.R
import java.util.Calendar
import java.util.Locale

import com.quandot.musicplayer.core.audio.MusicViewModel

// ═══ Timer Constants ═══
internal const val DEFAULT_OFFSET_MINUTES: Int = 30
internal const val SLEEP_TIMER_END_OF_TRACK: Int = -1
internal const val SECONDS_PER_HOUR: Long = 3_600L

// ═══ Active Banner Composable ═══

/**
 * Status banner displaying active sleep timer countdown or "End of track" shutoff state.
 */
@Composable
internal fun SleepTimerActiveBanner(
    viewModel: MusicViewModel,
    sleepTimerMinutes: Int,
) {
    val sleepTimerRemainingSec by viewModel.sleepTimerRemainingSec.collectAsStateWithLifecycle()
    if ((sleepTimerMinutes != SLEEP_TIMER_END_OF_TRACK) && (sleepTimerRemainingSec <= 0L)) return

    Spacer(modifier = Modifier.height(10.dp))
    val statusText = if (sleepTimerMinutes == SLEEP_TIMER_END_OF_TRACK) {
        stringResource(R.string.sleep_timer_active_track_end)
    } else {
        stringResource(
            R.string.sleep_timer_active_remaining,
            formatSleepCountdown(sleepTimerRemainingSec),
        )
    }
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            text = statusText,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onPrimaryContainer,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
        )
    }
}

// ═══ Quick Preset Chip Composable ═══

/**
 * Preset minute chip button (e.g. 15m, 30m, 45m, 60m, End of Track).
 */
@Composable
internal fun QuickTimerChip(
    label: String,
    onClick: () -> Unit,
    highlighted: Boolean = false,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(50),
        color = if (highlighted) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.7f)
        },
        border = BorderStroke(
            width = 1.dp,
            color = if (highlighted) {
                MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)
            } else {
                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
            },
        ),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = if (highlighted) {
                MaterialTheme.colorScheme.onPrimaryContainer
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
        )
    }
}

// ═══ Shutoff Time Math & Models ═══

internal data class ShutoffPreview(
    val hours: Int,
    val minutes: Int,
    val isTomorrow: Boolean,
)

/** Visual display state for the player sleep timer utility button. */
@Immutable
internal data class SleepTimerButtonDisplay(
    val isActive: Boolean,
    val countdownLabel: String? = null,
)

/**
 * Calculates hours and minutes until target [selectedHour]:[selectedMinute] shutoff time.
 */
internal fun computeShutoffPreview(selectedHour: Int, selectedMinute: Int): ShutoffPreview {
    val now = Calendar.getInstance()
    val target = Calendar.getInstance().apply {
        set(Calendar.HOUR_OF_DAY, selectedHour)
        set(Calendar.MINUTE, selectedMinute)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }
    var isTomorrow = false
    if (!target.after(now)) {
        target.add(Calendar.DAY_OF_YEAR, 1)
        isTomorrow = true
    }
    val totalMinutes = (((target.timeInMillis - now.timeInMillis) + 59_999L) / 60_000L).toInt().coerceAtLeast(1)
    return ShutoffPreview(
        hours = totalMinutes / 60,
        minutes = totalMinutes % 60,
        isTomorrow = isTomorrow,
    )
}

// ═══ Time String Formatter ═══

/**
 * Formats countdown remaining seconds into `hh:mm:ss` or `mm:ss` string format.
 */
internal fun formatSleepCountdown(remainingSec: Long): String {
    val safeSec = remainingSec.coerceAtLeast(0L)
    val hours = safeSec / SECONDS_PER_HOUR
    val mins = (safeSec % SECONDS_PER_HOUR) / 60L
    val secs = safeSec % 60L
    return if (hours > 0L) {
        String.format(Locale.US, "%d:%02d:%02d", hours, mins, secs)
    } else {
        String.format(Locale.US, "%02d:%02d", mins, secs)
    }
}

/**
 * Formats [remainingSec] as `MM:ss` when strictly under 1 hour (`1..3599` seconds), or `null`
 * when inactive or `>= 1` hour (`H:MM:ss`).
 */
internal fun formatSleepButtonCountdown(remainingSec: Long): String? =
    if ((remainingSec > 0L) && (remainingSec < SECONDS_PER_HOUR)) {
        formatSleepCountdown(remainingSec)
    } else {
        null
    }

/**
 * Maps countdown [remainingSec] to the player sleep timer button state, suppressing `H:MM:ss`
 * text while at least 1 hour remains so only the active icon is shown until minutes and seconds.
 */
internal fun resolveRemainingSleepTimerDisplay(remainingSec: Long): SleepTimerButtonDisplay = when {
    remainingSec >= SECONDS_PER_HOUR -> SleepTimerButtonDisplay(isActive = true)
    remainingSec > 0L -> SleepTimerButtonDisplay(
        isActive = true,
        countdownLabel = formatSleepButtonCountdown(remainingSec),
    )
    else -> SleepTimerButtonDisplay(isActive = false)
}

/**
 * Resolves the player sleep timer button display state from [activeMinutes] and [remainingSec].
 */
internal fun resolveSleepTimerButtonDisplay(
    activeMinutes: Int,
    remainingSec: Long,
): SleepTimerButtonDisplay = when {
    activeMinutes == SLEEP_TIMER_END_OF_TRACK -> SleepTimerButtonDisplay(isActive = true)
    activeMinutes > 0 -> resolveRemainingSleepTimerDisplay(remainingSec)
    else -> SleepTimerButtonDisplay(isActive = false)
}
