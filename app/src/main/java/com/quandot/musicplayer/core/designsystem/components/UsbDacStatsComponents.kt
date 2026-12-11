/**
 * UsbDacStatsComponents — Reusable card containers, metric rows, dividers, and formatters for USB DAC telemetry.
 *
 * @remarks
 * Renders USB DAC pipeline metric cards ([UsbStatsSectionCard]), key-value rows ([UsbStatRow]), and formats
 * async feedback clock sync modes ([formatClockSyncLabel]) and supported sample rate lists ([formatSampleRateList]).
 *
 * @see UsbDacStatisticsBottomSheet
 * @see com.quandot.musicplayer.core.audio.AudioOutputUiState
 */
package com.quandot.musicplayer.core.designsystem.components

// External SDK / Jetpack / third-party libraries
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

// Internal modules
import com.quandot.musicplayer.core.audio.UsbDacNative
import com.quandot.musicplayer.core.audio.AudioSpecsHelper

// ═══ USB DAC Section Card ═══

/**
 * Surface card container with title header and optional status badge.
 */
@Composable
internal fun UsbStatsSectionCard(
    title: String,
    modifier: Modifier = Modifier,
    badgeText: String? = null,
    badgeContainerColor: Color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
    badgeContentColor: Color = MaterialTheme.colorScheme.primary,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainer,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = containerColor,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.28f)),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(horizontal = 18.dp, vertical = 16.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                if (!badgeText.isNullOrBlank()) {
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = badgeContainerColor,
                    ) {
                        Text(
                            text = badgeText,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = badgeContentColor,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                }
            }
            content()
        }
    }
}

// ═══ USB DAC Metric Row ═══

/**
 * Two-column key-value metric row with optional primary highlight color.
 */
@Composable
internal fun UsbStatRow(
    label: String,
    value: String,
    highlight: Boolean = false,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 7.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(0.46f),
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = if (highlight) FontWeight.Bold else FontWeight.Medium,
            color = if (highlight) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.End,
            modifier = Modifier.weight(0.54f),
        )
    }
}

// ═══ USB DAC Stat Divider ═══

/**
 * Lightweight subtle divider between metric rows.
 */
@Composable
internal fun UsbStatDivider() {
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.24f))
}

// ═══ Formatters ═══

/**
 * Formats UAC async feedback clock synchronization mode codes into human-readable strings.
 */
internal fun formatClockSyncLabel(mode: Int, idleLabel: String): String = when (mode) {
    UsbDacNative.SYNC_MODE_ASYNC_FEEDBACK -> "Async Feedback"
    UsbDacNative.SYNC_MODE_ADAPTIVE -> "Adaptive"
    UsbDacNative.SYNC_MODE_SYNCHRONOUS -> "Synchronous"
    UsbDacNative.SYNC_MODE_WATCHDOG_FALLBACK -> "Nominal (Watchdog)"
    else -> idleLabel
}

/**
 * Formats supported sample rate integers in Hz into comma-separated kHz strings.
 */
internal fun formatSampleRateList(rates: List<Int>): String =
    rates.asSequence().sorted().joinToString(", ") { hz ->
        AudioSpecsHelper.formatKhz(hz)
    }
