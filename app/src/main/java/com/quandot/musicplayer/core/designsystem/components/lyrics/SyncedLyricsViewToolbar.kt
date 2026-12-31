/** SyncedLyricsViewToolbar — Floating bottom toolbar extracted from [SyncedLyricsContent]. */
package com.quandot.musicplayer.core.designsystem.components.lyrics

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.outlined.AvTimer
import androidx.compose.material.icons.outlined.FileOpen
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

import com.quandot.musicplayer.R

import com.quandot.musicplayer.core.designsystem.theme.M3Motion
import com.quandot.musicplayer.core.model.LyricsDisplayMode

// ═══ Floating Toolbar ═══
@Composable
internal fun SyncedLyricsFloatingToolbar(
    visible: Boolean,
    animationsEnabled: Boolean,
    syncButtonBottomPadding: Dp,
    syncButtonOffsetYPxProvider: (() -> Float)?,
    displayMode: LyricsDisplayMode,
    canTransliterate: Boolean,
    canTranslate: Boolean,
    isEnhancing: Boolean,
    canUpgradeWithByok: Boolean,
    canAdjustSyncDelay: Boolean,
    primaryContentColor: Color,
    chipContainerColor: Color,
    chipContentColor: Color,
    onCycleDisplayMode: () -> Unit,
    onUpgradeWithByok: () -> Unit,
    onOpenSyncDelayDialog: () -> Unit,
    onReloadLyrics: () -> Unit,
    onImportLyrics: () -> Unit,
    onSyncNow: () -> Unit,
    modifier: Modifier = Modifier,
) {
    AnimatedVisibility(
        visible = visible,
        enter = M3Motion.floatingPillEnter(animationsEnabled),
        exit = M3Motion.floatingPillExit(animationsEnabled),
        modifier = modifier
            .fillMaxWidth()
            .padding(bottom = syncButtonBottomPadding)
            .then(
                if (syncButtonOffsetYPxProvider != null) {
                    Modifier.graphicsLayer { translationY = syncButtonOffsetYPxProvider() }
                } else {
                    Modifier
                },
            ),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(modifier = Modifier.weight(1f)) {
                LyricsEnhancementToolbar(
                    displayMode = displayMode,
                    canTransliterate = canTransliterate,
                    canTranslate = canTranslate,
                    isEnhancing = isEnhancing,
                    canUpgradeWithByok = canUpgradeWithByok,
                    primaryContentColor = primaryContentColor,
                    chipContainerColor = chipContainerColor,
                    chipContentColor = chipContentColor,
                    onCycleDisplayMode = onCycleDisplayMode,
                    onUpgradeWithByok = onUpgradeWithByok,
                )
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (canAdjustSyncDelay) {
                    FloatingLyricsIconButton(
                        icon = Icons.Outlined.AvTimer,
                        contentDescription = stringResource(R.string.lyrics_delay_action),
                        onClick = onOpenSyncDelayDialog,
                        primaryContentColor = primaryContentColor,
                        chipContainerColor = chipContainerColor,
                        chipContentColor = chipContentColor,
                    )
                }

                FloatingLyricsIconButton(
                    icon = Icons.Outlined.FileOpen,
                    contentDescription = stringResource(R.string.lyrics_import_action),
                    onClick = onImportLyrics,
                    primaryContentColor = primaryContentColor,
                    chipContainerColor = chipContainerColor,
                    chipContentColor = chipContentColor,
                )

                FloatingLyricsIconButton(
                    icon = Icons.Default.Refresh,
                    contentDescription = stringResource(R.string.lyrics_reload_action),
                    onClick = onReloadLyrics,
                    primaryContentColor = primaryContentColor,
                    chipContainerColor = chipContainerColor,
                    chipContentColor = chipContentColor,
                )

                CompositionLocalProvider(LocalContentColor provides chipContentColor) {
                    Box(
                        modifier = Modifier
                            .height(34.dp)
                            .clip(SYNC_PILL_SHAPE)
                            .background(chipContainerColor.copy(alpha = 0.86f))
                            .border(1.dp, primaryContentColor.copy(alpha = 0.16f), SYNC_PILL_SHAPE)
                            .clickable(onClick = onSyncNow)
                            .padding(horizontal = 14.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = stringResource(R.string.lyrics_sync_action),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}
