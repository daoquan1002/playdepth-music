/** PlaybackNotificationChannelSync — Creates and live-updates the playback NotificationChannel name for the active locale. */
@file:androidx.annotation.OptIn(UnstableApi::class)

package com.quandot.musicplayer.core.audio

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.DefaultMediaNotificationProvider

import com.quandot.musicplayer.R
import com.quandot.musicplayer.core.common.LocaleUtils

// ═══ Constants ═══
internal const val PLAYBACK_NOTIFICATION_CHANNEL_ID = DefaultMediaNotificationProvider.DEFAULT_CHANNEL_ID

// ═══ Pure Channel Sync Policies ═══
internal fun shouldUpdateNotificationChannelName(
    existingName: CharSequence?,
    targetName: String,
): Boolean = existingName?.toString() != targetName

// ═══ Channel Synchronizer ═══
internal object PlaybackNotificationChannelSync {

    private val syncLock = Any()

    @Volatile
    private var lastSyncedLanguageCode: String? = null

    fun sync(context: Context, forceChannelLookup: Boolean = true): Boolean {
        val appCtx = context.applicationContext ?: context
        val languageCode = LocaleUtils.getResolvedLanguageCode(appCtx)
        if (!forceChannelLookup && (lastSyncedLanguageCode == languageCode)) {
            return false
        }
        return synchronized(syncLock) {
            if (!forceChannelLookup && (lastSyncedLanguageCode == languageCode)) {
                return@synchronized false
            }
            val notificationManager = appCtx.getSystemService(NotificationManager::class.java)
                ?: return@synchronized false
            val localizedContext = LocaleUtils.getLocalizedContext(appCtx, languageCode)
            val targetName = localizedContext.getString(R.string.notification_channel_now_playing)
            val existing = notificationManager.getNotificationChannel(PLAYBACK_NOTIFICATION_CHANNEL_ID)
            if (!shouldUpdateNotificationChannelName(existing?.name, targetName)) {
                lastSyncedLanguageCode = languageCode
                return@synchronized false
            }
            val importance = existing?.importance ?: NotificationManager.IMPORTANCE_LOW
            val channel = NotificationChannel(
                PLAYBACK_NOTIFICATION_CHANNEL_ID,
                targetName,
                importance,
            ).apply {
                if ((existing == null) && (Build.VERSION.SDK_INT <= Build.VERSION_CODES.O_MR1)) {
                    setShowBadge(false)
                }
                existing?.description?.takeIf { it.isNotEmpty() }?.let { description = it }
            }
            notificationManager.createNotificationChannel(channel)
            lastSyncedLanguageCode = languageCode
            true
        }
    }
}
