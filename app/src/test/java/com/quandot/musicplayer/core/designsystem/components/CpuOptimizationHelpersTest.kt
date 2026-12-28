/** CpuOptimizationHelpersTest — Unit tests for row playback bitmask flags. */
package com.quandot.musicplayer.core.designsystem.components

import com.quandot.musicplayer.feature.library.ui.ROW_FLAG_CURRENT
import com.quandot.musicplayer.feature.library.ui.ROW_FLAG_PLAYING
import com.quandot.musicplayer.feature.library.ui.computeRowPlaybackFlags
import org.junit.Assert.assertEquals
import org.junit.Test

// ═══ Unit Tests ═══
class CpuOptimizationHelpersTest {

    @Test
    fun computeRowPlaybackFlags_encodesCurrentAndPlayingStates() {
        assertEquals(0, computeRowPlaybackFlags(songId = 1L, currentSongId = null, isPlaying = true))
        assertEquals(0, computeRowPlaybackFlags(songId = 1L, currentSongId = 2L, isPlaying = true))
        assertEquals(ROW_FLAG_CURRENT, computeRowPlaybackFlags(songId = 2L, currentSongId = 2L, isPlaying = false))
        assertEquals(
            ROW_FLAG_CURRENT or ROW_FLAG_PLAYING,
            computeRowPlaybackFlags(songId = 2L, currentSongId = 2L, isPlaying = true),
        )
    }
}
