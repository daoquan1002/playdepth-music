/** LocaleChangedReceiver — Refreshes the playback notification channel and active service provider when locale changes. */
package com.quandot.musicplayer.core.audio

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

// ═══ Pure Policy Helpers ═══
internal fun shouldHandleLocaleBroadcast(
    action: String?,
    targetPackage: String?,
    selfPackage: String,
): Boolean = (action == Intent.ACTION_LOCALE_CHANGED) &&
    ((targetPackage == null) || (targetPackage == selfPackage))

// ═══ System Locale Broadcast Receiver ═══
class LocaleChangedReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val targetPackage = intent.getStringExtra(Intent.EXTRA_PACKAGE_NAME)
        if (!shouldHandleLocaleBroadcast(intent.action, targetPackage, context.packageName)) {
            return
        }
        PlaybackNotificationChannelSync.sync(context, forceChannelLookup = true)
        PlaybackService.onLocaleChanged()
    }
}
