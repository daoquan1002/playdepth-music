/**
 * NowPlayingAudioBadges — Audio quality badge row and duration formatting helpers.
 *
 * @remarks
 * Renders strict-priority audio transport badges (Bit-Perfect, Direct PCM, Native DSD, DoP, DSD->PCM, Resampled, Hi-Res)
 * and formats total playhead duration into compact `mm:ss` strings.
 *
 * @see com.quandot.musicplayer.core.audio.AudioOutputUiState
 * @see com.quandot.musicplayer.feature.nowplaying.ui.components.NowPlayingSeekbar
 */
package com.quandot.musicplayer.core.designsystem.components

// External SDK / Jetpack / third-party libraries
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.StateFlow

// Internal modules
import com.quandot.musicplayer.core.audio.UsbDacManager
import com.quandot.musicplayer.core.audio.AudioSpecsHelper
import com.quandot.musicplayer.core.audio.SongQualityBadge
import com.quandot.musicplayer.core.audio.AudioOutputUiState
import com.quandot.musicplayer.core.audio.buildAudioOutputUiState

// Domain models & theme tokens
import com.quandot.musicplayer.core.model.Song
import com.quandot.musicplayer.core.designsystem.theme.collectWhenActive




// ═══ Constants ═══
private val BADGE_CHIP_SHAPE = RoundedCornerShape(6.dp)
private val BADGE_ROW_SPACING = 6.dp
private val BADGE_CHIP_VERTICAL_PADDING = 3.dp
private val BADGE_TEXT_SLOT_SP = 17.sp
internal val HI_RES_BADGE_COLOR: Color = Color(0xFFFFD54F)
internal val HQ_BADGE_COLOR: Color = Color(0xFF81D4FA)
internal val DSD_BADGE_COLOR: Color = Color(0xFF81C784)

// ═══ Audio Badges Row Composable ═══

/**
 * Isolated slot that collects live audio specs and DAC output state locally so async spec/DAC
 * emissions only recompose the badge strip rather than the entire [com.quandot.musicplayer.feature.nowplaying.ui.NowPlayingSheet] tree.
 */
@Composable
internal fun NowPlayingAudioBadgesSlot(
    song: Song,
    audioSpecsFlow: StateFlow<String>?,
    audioOutputStateFlow: StateFlow<AudioOutputUiState>?,
    isActive: Boolean,
    isCompactHeight: Boolean,
    palette: NowPlayingPalette,
    onPathBadgeClick: (() -> Unit)? = null,
    centerAligned: Boolean = false,
) {
    val currentAudioSpecs = audioSpecsFlow?.collectWhenActive(isActive)?.value
    val displaySpecs = if (!currentAudioSpecs.isNullOrBlank()) {
        currentAudioSpecs
    } else {
        remember(song.id) { AudioSpecsHelper.getFastFallbackSpecs(song) }
    }
    val audioOutputState = audioOutputStateFlow?.collectWhenActive(isActive)?.value
        ?: remember(displaySpecs) { buildAudioOutputUiState(displaySpecs, UsbDacManager.state.value) }
    val qualityBadge = remember(
        song.id,
        song.codec,
        song.bitDepth,
        song.sampleRate,
        song.path,
        displaySpecs,
    ) {
        AudioSpecsHelper.resolveSongQualityBadge(
            codec = song.codec,
            sampleRate = song.sampleRate,
            bitDepth = song.bitDepth,
            path = song.path,
            cachedSpecs = displaySpecs,
        )
    }
    NowPlayingAudioBadgesRow(
        displaySpecs = displaySpecs,
        qualityBadge = qualityBadge,
        audioOutputState = audioOutputState,
        isCompactHeight = isCompactHeight,
        palette = palette,
        onPathBadgeClick = onPathBadgeClick,
        centerAligned = centerAligned,
    )
}

/**
 * Renders audio path and quality badges (Direct PCM, Bit-Perfect, Hi-Res, HQ, DSD, Resampled)
 * inside a strictly fixed-height single-line slot so long badge text never wraps, shifts layout,
 * or resizes surrounding cover artwork.
 */
@Composable
internal fun NowPlayingAudioBadgesRow(
    displaySpecs: String,
    qualityBadge: SongQualityBadge?,
    audioOutputState: AudioOutputUiState,
    isCompactHeight: Boolean,
    palette: NowPlayingPalette,
    onPathBadgeClick: (() -> Unit)? = null,
    centerAligned: Boolean = false,
) {
    val pathBadge = audioOutputState.audioPathBadge
    val showPathBadge = audioOutputState.isDirectStreaming && pathBadge.isNotBlank()
    val density = LocalDensity.current
    val chipHeight = with(density) { BADGE_TEXT_SLOT_SP.toDp() } + (BADGE_CHIP_VERTICAL_PADDING * 2)
    val bottomPadding = if (isCompactHeight) 2.dp else 6.dp
    val slotHeight = chipHeight + bottomPadding

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(slotHeight)
            .padding(bottom = bottomPadding)
            .clipToBounds(),
        contentAlignment = if (centerAligned) Alignment.Center else Alignment.CenterStart,
    ) {
        if (displaySpecs.isBlank() && !showPathBadge && (qualityBadge == null)) return@Box

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(chipHeight),
            horizontalArrangement = Arrangement.spacedBy(
                space = BADGE_ROW_SPACING,
                alignment = if (centerAligned) Alignment.CenterHorizontally else Alignment.Start,
            ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (displaySpecs.isNotBlank()) {
                Box(
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .height(chipHeight)
                        .clip(BADGE_CHIP_SHAPE)
                        .background(palette.chipContainerColor)
                        .padding(horizontal = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = displaySpecs,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = palette.chipContentColor,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                        letterSpacing = 0.3.sp,
                    )
                }
            }

            if (showPathBadge) {
                val isBitExact = audioOutputState.isBitExactRoute
                val pathContainerColor = if (isBitExact) palette.accentColor else palette.chipContainerColor
                val pathContentColor = if (isBitExact) palette.onAccentColor else palette.chipContentColor
                Box(
                    modifier = Modifier
                        .height(chipHeight)
                        .clip(BADGE_CHIP_SHAPE)
                        .background(pathContainerColor)
                        .then(
                            if (isBitExact) {
                                Modifier
                            } else {
                                Modifier.border(
                                    width = 1.dp,
                                    color = palette.secondaryContentColor.copy(alpha = 0.35f),
                                    shape = BADGE_CHIP_SHAPE,
                                )
                            },
                        )
                        .then(
                            if (onPathBadgeClick != null) {
                                Modifier.clickable(onClick = onPathBadgeClick)
                            } else {
                                Modifier
                            },
                        )
                        .padding(horizontal = 7.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = pathBadge,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.ExtraBold,
                        color = pathContentColor,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                        letterSpacing = 0.35.sp,
                    )
                }
            }

            qualityBadge?.let { badge ->
                val (badgeColor, badgeText) = when (badge) {
                    SongQualityBadge.HI_RES -> HI_RES_BADGE_COLOR to "Hi-Res"
                    SongQualityBadge.HQ -> HQ_BADGE_COLOR to "HQ"
                    SongQualityBadge.DSD -> DSD_BADGE_COLOR to "DSD"
                }
                Box(
                    modifier = Modifier
                        .height(chipHeight)
                        .clip(BADGE_CHIP_SHAPE)
                        .background(badgeColor)
                        .padding(horizontal = 7.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = badgeText,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.ExtraBold,
                        color = Color.Black,
                        maxLines = 1,
                        softWrap = false,
                        letterSpacing = 0.4.sp,
                    )
                }
            }
        }
    }
}

// ═══ Time Formatting Helper ═══

/**
 * Formats playhead elapsed time in seconds to `mm:ss` string format.
 */
internal fun formatElapsedMmSs(totalSec: Long): String {
    val min = totalSec / 60L
    val sec = totalSec % 60L
    return buildString(5) {
        if (min < 10L) append('0')
        append(min)
        append(':')
        if (sec < 10L) append('0')
        append(sec)
    }
}
