/**
 * AlbumDetailComponents — Hero artwork shapes, split-pane layout weights, and row constants for AlbumDetailScreen.
 *
 * @remarks
 * Encapsulates rounded corner shapes for album hero artwork cards across phone, tablet, and landscape screens,
 * as well as track number label fallbacks and split-pane column weights.
 *
 * @see AlbumDetailScreen
 */
package com.quandot.musicplayer.feature.library.ui.components

// External SDK / Jetpack / third-party libraries
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.dp
import com.quandot.musicplayer.feature.library.ui.AlbumDetailScreen

// ═══ Layout Weight & Label Constants ═══
internal const val ALBUM_HEADER_WEIGHT_COMPACT: Float = 0.42f
internal const val ALBUM_LIST_WEIGHT_COMPACT: Float = 0.58f
internal const val NO_TRACK_NUMBER_LABEL: String = "-"

// ═══ Shape Constants ═══
internal val ALBUM_SONG_ROW_SHAPE: RoundedCornerShape = RoundedCornerShape(12.dp)
internal val ALBUM_SONG_THUMB_SHAPE: RoundedCornerShape = RoundedCornerShape(8.dp)
internal val ALBUM_HERO_SHAPE_TABLET: RoundedCornerShape = RoundedCornerShape(22.dp)
internal val ALBUM_HERO_SHAPE_LANDSCAPE: RoundedCornerShape = RoundedCornerShape(16.dp)
internal val ALBUM_HERO_SHAPE_PHONE: RoundedCornerShape = RoundedCornerShape(18.dp)
