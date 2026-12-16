/**
 * LyricsDelayAdjustDialog — Interactive slider and step button dialog for fine-tuning per-song lyrics sync delay.
 *
 * @remarks
 * Allows users to adjust lyrics sync offset in 50ms increments (-2000ms to +2000ms) with reset options,
 * applying live sync delay updates to active lyrics panels.
 *
 * @see NowPlayingLyricsPanel
 * @see com.quandot.musicplayer.core.designsystem.components.APP_DIALOG_PROPERTIES
 */
package com.quandot.musicplayer.core.designsystem.components.lyrics

// External SDK / Jetpack / third-party libraries
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

// Internal modules
import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.designsystem.components.APP_DIALOG_BUTTON_SHAPE
import com.quandot.musicplayer.core.designsystem.components.APP_DIALOG_PROPERTIES
import com.quandot.musicplayer.core.designsystem.components.appDialogWidth

// ═══ Lyrics Delay Adjust Dialog ═══

/**
 * Dialog for adjusting per-song lyrics sync delay in millisecond steps.
 */
@Composable
internal fun LyricsDelayAdjustDialog(
    delayMs: Int,
    onDelayChange: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val sign = if (delayMs > 0) "+" else ""
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.appDialogWidth(),
        properties = APP_DIALOG_PROPERTIES,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(28.dp),
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = "$sign$delayMs ms",
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center,
                )

                Slider(
                    value = delayMs.toFloat(),
                    onValueChange = { raw ->
                        val snapped = ((raw / 50f).roundToInt() * 50).coerceIn(-2000, 2000)
                        if (snapped != delayMs) {
                            onDelayChange(snapped)
                        }
                    },
                    valueRange = -2000f..2000f,
                    modifier = Modifier.fillMaxWidth(),
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedButton(
                        onClick = { onDelayChange((delayMs - 50).coerceIn(-2000, 2000)) },
                        shape = RoundedCornerShape(16.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    ) {
                        Text(text = "-50 ms", style = MaterialTheme.typography.labelMedium)
                    }
                    if (delayMs != 0) {
                        TextButton(
                            onClick = { onDelayChange(0) },
                            shape = APP_DIALOG_BUTTON_SHAPE,
                        ) {
                            Text(
                                text = stringResource(R.string.settings_lyrics_delay_reset),
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                    OutlinedButton(
                        onClick = { onDelayChange((delayMs + 50).coerceIn(-2000, 2000)) },
                        shape = RoundedCornerShape(16.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    ) {
                        Text(text = "+50 ms", style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                shape = APP_DIALOG_BUTTON_SHAPE,
            ) {
                Text(stringResource(R.string.action_close))
            }
        },
    )
}
