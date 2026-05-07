/*
 * SPDX-License-Identifier: AGPL-3.0-or-later OR PolyForm-Small-Business-1.0.0
 * Copyright (C) 2026 The Montathir project.
 *
 * AlarmNotifier — posts the full-screen-intent alarm notification
 * directly from the broadcast receiver. This avoids the Android 12+
 * BAL (Background Activity Launch) restriction that blocks
 * `startForegroundService` calls from background BroadcastReceivers.
 *
 * The Android-blessed alarm-clock pattern is:
 *   1. Receiver posts a notification with `setFullScreenIntent(...)`,
 *      `IMPORTANCE_HIGH` channel, `CATEGORY_ALARM`, alarm-class sound.
 *   2. System wakes the screen and launches the full-screen-intent
 *      Activity over the lock screen.
 *   3. The Activity (which IS in the foreground) starts the
 *      foreground AlarmService for sustained MediaPlayer + wake lock.
 *
 * On Android 14+ this requires the `USE_FULL_SCREEN_INTENT` permission
 * (declared in AndroidManifest.xml) AND the user-granted "Use full-
 * screen intents" toggle under Settings -> Apps -> Montathir ->
 * Special permissions. New installs may need to grant it manually.
 */
package com.montathir.android

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.net.Uri
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.montathir.android.model.EventEnvelope
import com.montathir.android.model.Settings
import com.montathir.android.ui.AlarmActivity
import com.montathir.android.ui.LocaleState

object AlarmNotifier {


    const val NOTIFICATION_ID = 0xA1A4D
    const val CHANNEL_ID_ALARM = "Montathir-alarm-active"
    private const val TAG = "AlarmNotifier"

    /** Ensure the alarm notification channel exists with the right
     *  importance + sound + DND-bypass. Idempotent.
     *
     *  Notification channels are largely immutable after creation. When
     *  the user picks a new alarm sound, we delete-and-recreate the
     *  channel so the new sound takes effect on the next post. */
    fun ensureChannel(ctx: Context, alarmSoundUri: Uri) {
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        // Pull every user-facing string through the localized context
        // so notification chrome (channel name + description, public
        // placeholder copy) renders in the user's chosen language —
        // not the system default. Without this wrap, RingReceiver
        // runs under the application context whose Resources
        // configuration tracks the system locale, not the per-app
        // override. Compose UI uses the same wrap via
        // `LocalLocalizedContext`; aligning here keeps the chrome
        // consistent across surfaces.
        val lctx = localizedAppContext(ctx)
        val expectedName = lctx.getString(R.string.channel_alarm_name)
        val existing = nm.getNotificationChannel(CHANNEL_ID_ALARM)
        // Recreate when sound or display name has drifted (locale
        // change, sound pick). Channels are mostly immutable post-
        // creation; delete+recreate is the only way the new name
        // and sound take effect.
        val needsRecreate = existing != null && (
            existing.sound != alarmSoundUri ||
            existing.name?.toString() != expectedName
        )
        if (needsRecreate) {
            nm.deleteNotificationChannel(CHANNEL_ID_ALARM)
        }
        if (nm.getNotificationChannel(CHANNEL_ID_ALARM) == null) {
            val ch = NotificationChannel(
                CHANNEL_ID_ALARM,
                expectedName,
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                description = lctx.getString(R.string.channel_alarm_desc)
                setBypassDnd(true)
                setSound(
                    alarmSoundUri,
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                enableVibration(true)
                vibrationPattern = longArrayOf(0, 1000, 1000)
                lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
            }
            nm.createNotificationChannel(ch)
        }
    }

    /** Post the full-screen-intent alarm notification. Returns true if
     *  posted; false if POST_NOTIFICATIONS permission missing on
     *  Android 13+ or the notification system is unavailable. */
    fun postAlarm(
        ctx: Context,
        env: EventEnvelope,
        rawJson: String,
        ntfyDeleteUrl: String? = null,
    ): Boolean {
        val settings = Settings(ctx)
        val soundUri = resolveAlarmSoundUri(settings)
        ensureChannel(ctx, soundUri)
        // Locale-overridden context for chrome (`public_alarm_*`).
        // The operator-supplied `subject` and `summary` stay in the
        // language the operator wrote them in; only the receiver-
        // owned chrome is localized to the user.
        val lctx = localizedAppContext(ctx)

        val fullscreenIntent = Intent(ctx, AlarmActivity::class.java).apply {
            putExtra(RingReceiver.EXTRA_ENVELOPE_JSON, rawJson)
            putExtra(RingReceiver.EXTRA_NTFY_DELETE_URL, ntfyDeleteUrl)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
        }
        val pi = PendingIntent.getActivity(
            ctx, env.eventId.hashCode(),
            fullscreenIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        // Lock-screen visibility: when settings.hideOnLockScreen is true,
        // post with VISIBILITY_PRIVATE so the system shows a generic
        // "Montathir - ALARM" placeholder on the lock screen instead of
        // the actual subject/summary. The full subject/summary remain
        // visible AFTER the user unlocks. The alarm sound and full-
        // screen-intent wake still fire — only the descriptive text
        // visibility on the lock screen is gated.
        val visibility = if (settings.hideOnLockScreen) {
            NotificationCompat.VISIBILITY_PRIVATE
        } else {
            NotificationCompat.VISIBILITY_PUBLIC
        }

        val notif = NotificationCompat.Builder(ctx, CHANNEL_ID_ALARM)
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentTitle(env.subject)
            .setContentText(env.summary)
            .setStyle(NotificationCompat.BigTextStyle().bigText(env.summary))
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setOngoing(true)
            .setAutoCancel(false)
            .setVisibility(visibility)
            // The "public" view shown in the lock-screen shade when
            // VISIBILITY_PRIVATE is in effect — generic, no subject/summary.
            .setPublicVersion(
                NotificationCompat.Builder(ctx, CHANNEL_ID_ALARM)
                    .setSmallIcon(android.R.drawable.ic_dialog_alert)
                    .setContentTitle(lctx.getString(R.string.public_alarm_title))
                    .setContentText(lctx.getString(R.string.public_alarm_text))
                    .setCategory(NotificationCompat.CATEGORY_ALARM)
                    .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                    .build()
            )
            // Full-screen-intent: the Android-sanctioned way to wake
            // the screen and launch UI from a background broadcast
            // receiver. `true` second arg = "high priority" (system
            // promotes to fullscreen on lock screen).
            .setFullScreenIntent(pi, true)
            .setContentIntent(pi)
            .build()
            .apply {
                // FLAG_INSISTENT loops the channel sound for as long as
                // the notification is active. Combined with the
                // alarm-tone sound and USAGE_ALARM audio attrs, this
                // gives a continuous siren until the user dismisses
                // or acts.
                flags = flags or android.app.Notification.FLAG_INSISTENT
            }

        return try {
            NotificationManagerCompat.from(ctx).notify(NOTIFICATION_ID, notif)
            Log.i(TAG, "alarm notification posted for ${env.eventId}")
            true
        } catch (e: SecurityException) {
            Log.w(TAG, "POST_NOTIFICATIONS permission missing: ${e.message}")
            false
        }
    }

    /** Cancel any active alarm notification. Called from AlarmActivity
     *  when the user acts (snooze/ack) or dismisses. */
    fun cancelAlarm(ctx: Context) {
        NotificationManagerCompat.from(ctx).cancel(NOTIFICATION_ID)
    }

    /** Build a context whose Resources are configured for the user's
     *  active locale (the per-app override set via the language
     *  picker). When no override is set, returns the input context
     *  unchanged so system-locale resolution applies.
     *
     *  Necessary because RingReceiver / AlarmNotifier run outside
     *  the Activity stack — the application context's Resources
     *  configuration tracks the system locale by default, not the
     *  per-app override `LocaleManager.applicationLocales` records.
     *  Calling `getString` on the unwrapped context produces system-
     *  locale chrome regardless of the user's pick (notification
     *  channel name, public-alarm placeholder, etc.).
     */
    private fun localizedAppContext(ctx: Context): Context {
        val lm = ctx.getSystemService(android.app.LocaleManager::class.java) ?: return ctx
        val tag = lm.applicationLocales
            ?.toLanguageTags()
            ?.takeIf { it.isNotEmpty() }
            ?.substringBefore(',')
            ?: return ctx
        Log.i(TAG, "localizing notification chrome to locale tag '$tag'")
        return runCatching { LocaleState.contextCacheGet(ctx, tag) }.getOrDefault(ctx)
    }

    /** Resolve the alarm sound URI, with a chain of fallbacks so we
     *  always end up with something playable:
     *    1. User's pick (`Settings.alarmSoundUri`)
     *    2. System default alarm tone
     *    3. System default notification tone (last resort) */
    fun resolveAlarmSoundUri(settings: Settings): Uri {
        val userPick = settings.alarmSoundUri?.let { runCatching { Uri.parse(it) }.getOrNull() }
        if (userPick != null) return userPick
        return RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            ?: Uri.EMPTY
    }
}
