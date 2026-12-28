/** LyricsDelayAdjustDialog — Interactive slider and step button dialog for fine-tuning per-song lyrics sync delay. */
package com.quandot.musicplayer.core.designsystem.components.lyrics

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.designsystem.components.APP_DIALOG_BUTTON_SHAPE
import com.quandot.musicplayer.core.designsystem.components.APP_DIALOG_PROPERTIES
import com.quandot.musicplayer.core.designsystem.components.SyncDialogSystemBars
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
                SyncDialogSystemBars()

                Text(
                    text = "$sign$delayMs ms",
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center,
                )

                val delayTarget = delayMs.toFloat().coerceIn(-2000f, 2000f)
                val interactionSource = remember { MutableInteractionSource() }
                val isDragged by interactionSource.collectIsDraggedAsState()
                var sliderValue by remember { mutableFloatStateOf(delayTarget) }
                val lastEmittedDelayRef = remember { intArrayOf(delayMs) }
                LaunchedEffect(delayTarget, delayMs, isDragged) {
                    lastEmittedDelayRef[0] = delayMs
                    if (!isDragged && (sliderValue != delayTarget)) {
                        sliderValue = delayTarget
                    }
                }
                Slider(
                    value = sliderValue,
                    onValueChange = { raw ->
                        val snapped = ((raw / 50f).roundToInt() * 50).coerceIn(-2000, 2000)
                        sliderValue = snapped.toFloat()
                        if (snapped != lastEmittedDelayRef[0]) {
                            lastEmittedDelayRef[0] = snapped
                            onDelayChange(snapped)
                        }
                    },
                    valueRange = -2000f..2000f,
                    interactionSource = interactionSource,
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
