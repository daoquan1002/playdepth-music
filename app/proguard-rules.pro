# PlayDepth Optimized Release R8 Rules

# Compact obfuscated package hierarchy into root package to shrink DEX strings & speed class lookup
-repackageclasses ''

# Preserve source file names and line numbers for readable crash stack traces
-keepattributes SourceFile,LineNumberTable,Exceptions

# Keep JNI USB DAC native driver class name & native method signatures intact
# while allowing R8 to inline constants and optimize non-native helpers
-keep,includedescriptorclasses class com.quandot.musicplayer.core.audio.UsbDacNative {
    native <methods>;
}

# Keep Media3 FFmpeg audio renderer constructor (directly constructed in PlayDepthRenderersFactory)
# (FfmpegAudioDecoder.growOutputBuffer and native methods are already covered by consumer rules)
-keep class androidx.media3.decoder.ffmpeg.FfmpegAudioRenderer {
    public <init>(android.os.Handler, androidx.media3.exoplayer.audio.AudioRendererEventListener, androidx.media3.exoplayer.audio.AudioSink);
}

# Keep persisted, backup-serialized, and saved-state enum classes & constant names under -repackageclasses ''
-keep enum com.quandot.musicplayer.core.model.** { *; }
-keep enum com.quandot.musicplayer.feature.library.domain.FileBrowserSortMode { *; }
-keep enum com.quandot.musicplayer.feature.settings.ui.SettingsSubPage { *; }
-keep enum com.quandot.musicplayer.core.network.lyrics.CachedLyricFormat { *; }
-keep enum com.quandot.musicplayer.core.database.lyrics.CacheRecordStatus { *; }
-keep enum com.quandot.musicplayer.feature.settings.ui.SettingsNestedPage { *; }
-keep enum com.quandot.musicplayer.feature.library.ui.AlbumListSortMode { *; }
-keep enum com.quandot.musicplayer.feature.library.ui.ArtistSortMode { *; }
-keep enum com.quandot.musicplayer.feature.library.ui.GenreSortMode { *; }
-keep enum com.quandot.musicplayer.feature.library.ui.YearSortMode { *; }
-keep enum com.quandot.musicplayer.feature.library.ui.FolderSortMode { *; }
-keep enum com.quandot.musicplayer.feature.library.ui.PlaylistSortMode { *; }
-keep enum com.quandot.musicplayer.core.designsystem.components.WebDavSortMode { *; }
-keep enum com.quandot.musicplayer.core.artwork.ArtResolutionBucket { *; }

# Keep Bluetooth codec model enums & constant names under -repackageclasses ''
-keep enum com.quandot.musicplayer.core.bluetooth.model.** { *; }

# Suppress harmless warnings for optional platform classes referenced by libraries
-dontwarn org.checkerframework.**
-dontwarn com.google.errorprone.annotations.**
-dontwarn javax.annotation.**
