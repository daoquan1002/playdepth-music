/** SubDetailEditableSongRow — Queue-styled drag-reorderable and removable track row for playlist edit mode. */
package com.quandot.musicplayer.feature.library.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

import com.quandot.musicplayer.core.artwork.ArtResolutionBucket
import com.quandot.musicplayer.core.common.localizedArtistName
import com.quandot.musicplayer.core.designsystem.components.AlbumArtImage
import com.quandot.musicplayer.core.designsystem.components.QueueEqualizerIndicator

import com.quandot.musicplayer.core.designsystem.theme.M3Motion
import com.quandot.musicplayer.core.model.Song

// ═══ Constants & Shapes ═══
private val EDIT_ROW_SHAPE = RoundedCornerShape(12.dp)
private val EDIT_THUMB_SHAPE = RoundedCornerShape(8.dp)

// ═══ Editable Song Row Composable ═══

/**
 * Queue-styled track row displayed in playlist edit mode with per-item remove button and drag grip.
 */
@Composable
internal fun SubDetailEditableSongRow(
    song: Song,
    isCurrent: Boolean,
    isCurrentPlaying: Boolean,
    isDragging: Boolean,
    animationsEnabled: Boolean,
    removeDesc: String,
    dragReorderDesc: String,
    dragHandleModifier: Modifier,
    onSongClick: (Song) -> Unit,
    onRemoveClick: (Song) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colorScheme = MaterialTheme.colorScheme
    val rowBg = when {
        isDragging -> colorScheme.primary.copy(alpha = 0.18f)
        isCurrent -> colorScheme.primary.copy(alpha = 0.12f)
        else -> Color.Transparent
    }
    val dragScaleState = animateFloatAsState(
        targetValue = if (isDragging) 1.025f else 1f,
        animationSpec = M3Motion.snappySpring(
            visibilityThreshold = 0.001f,
            enabled = animationsEnabled,
        ),
        label = "PlaylistEditDragScale",
    )
    val onClickItem = remember(song.id, onSongClick) { { onSongClick(song) } }
    val onRemoveItem = remember(song.id, onRemoveClick) { { onRemoveClick(song) } }
    val artistLabel = localizedArtistName(song.artist)
    val subtitleText = remember(artistLabel, song.formattedDuration) {
        "$artistLabel • ${song.formattedDuration}"
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .graphicsLayer {
                val scale = dragScaleState.value
                scaleX = scale
                scaleY = scale
                shape = EDIT_ROW_SHAPE
                clip = isDragging
            }
            .then(
                if (isDragging) {
                    Modifier.border(
                        width = 1.5.dp,
                        color = colorScheme.primary,
                        shape = EDIT_ROW_SHAPE,
                    )
                } else {
                    Modifier
                },
            )
            .drawBehind {
                if (rowBg.alpha > 0f) {
                    val radius = 12.dp.toPx()
                    drawRoundRect(
                        color = rowBg,
                        cornerRadius = CornerRadius(radius, radius),
                    )
                }
            },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .clickable(onClick = onClickItem)
                .padding(start = 10.dp, top = 8.dp, bottom = 8.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(EDIT_THUMB_SHAPE),
                contentAlignment = Alignment.Center,
            ) {
                AlbumArtImage(
                    song = song,
                    bucket = ArtResolutionBucket.THUMBNAIL,
                    shape = RectangleShape,
                    modifier = Modifier.fillMaxSize(),
                )
                if (isCurrent) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color.Black.copy(alpha = 0.44f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        QueueEqualizerIndicator(
                            isPlaying = isCurrentPlaying,
                            barColor = Color.White,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = song.title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Medium,
                    color = if (isCurrent) colorScheme.primary else colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = subtitleText,
                    style = MaterialTheme.typography.bodySmall,
                    color = colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        IconButton(
            onClick = onRemoveItem,
            modifier = Modifier.size(34.dp),
        ) {
            Icon(
                imageVector = Icons.Default.Close,
                contentDescription = removeDesc,
                tint = colorScheme.onSurfaceVariant.copy(alpha = 0.85f),
                modifier = Modifier.size(18.dp),
            )
        }

        Box(
            modifier = Modifier
                .size(width = 48.dp, height = 56.dp)
                .then(dragHandleModifier),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Default.DragHandle,
                contentDescription = dragReorderDesc,
                tint = colorScheme.onSurfaceVariant.copy(alpha = 0.85f),
                modifier = Modifier.size(20.dp),
            )
        }
    }
}
