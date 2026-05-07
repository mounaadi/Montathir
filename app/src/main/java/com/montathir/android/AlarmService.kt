/*
 * SPDX-License-Identifier: AGPL-3.0-or-later OR PolyForm-Small-Business-1.0.0
 * Copyright (C) 2026 The Montathir project.
 */
package com.montathir.android

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import com.montathir.android.model.Envelope
import com.montathir.android.model.EventEnvelope
import com.montathir.android.ui.AlarmActivity

/** Foreground service that loops the alarm sound (USAGE_ALARM) and shows
 *  a fullscreen lock-screen Activity. Stops when the user hits Snooze
 *  or Acknowledge in AlarmActivity. */
class AlarmService : Service() {

    private var mediaPlayer: MediaPlayer? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var currentEnvelopeJson: String? = null
    private var currentNtfyDeleteUrl: String? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val raw = intent?.getStringExtra(RingReceiver.EXTRA_ENVELOPE_JSON)
        if (raw == null) {
            Log.w(TAG, "AlarmService started without envelope_json; stopping")
            stopSelf()
            return START_NOT_STICKY
        }
        currentEnvelopeJson = raw
        currentNtfyDeleteUrl = intent.getStringExtra(RingReceiver.EXTRA_NTFY_DELETE_URL)
        val env = try {
            Envelope.fromJson(raw)
        } catch (e: Exception) {
            Log.w(TAG, "AlarmService got invalid envelope: ${e.message}")
            stopSelf()
            return START_NOT_STICKY
        }

        // Cancel the interim notification AlarmNotifier posted from
        // RingReceiver — we're about to take over with our own
        // foreground notification, and two notifications for the
        // same alarm would just be visual noise. The user-facing
        // chip count drops from 2 to 1.
        AlarmNotifier.cancelAlarm(this)
        startForeground(NOTIFICATION_ID, buildOngoingNotification(env, raw, currentNtfyDeleteUrl))
        acquireWakeLock()
        startAlarmSound()
        // No `launchFullscreenActivity` here: AlarmService is started
        // FROM AlarmActivity, so the activity is already up. Re-
        // launching with FLAG_ACTIVITY_NEW_TASK | CLEAR_TASK would
        // clobber the live activity and lose its state.
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        // STOP_FOREGROUND_DETACH leaves the notification visible
        // after the foreground state ends. The user pressed "Stop
        // alarm" → sound stops, but the notification stays as a
        // record of the event ("Montathir alarm — handled") so the
        // operator's subject/summary remain glanceable in the
        // shade, and the user can swipe it away when ready. Without
        // this, stopForeground(true) would yank the notification
        // along with the foreground state and the user loses the
        // record.
        if (android.os.Build.VERSION.SDK_INT >= 24) {
            stopForeground(STOP_FOREGROUND_DETACH)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(false)
        }
        super.onDestroy()
        releaseAlarmSound()
        releaseWakeLock()
        // Update the now-detached notification: remove the FSI
        // (don't relaunch the alarm screen on tap), drop the
        // ongoing flag (let user swipe away), drop INSISTENT (any
        // residual sound stops). The text is preserved so the
        // operator's subject/summary stay visible.
        currentEnvelopeJson?.let { raw ->
            try {
                val env = Envelope.fromJson(raw)
                val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                val notif = androidx.core.app.NotificationCompat.Builder(this, CHANNEL_ID_SUMMARY)
                    .setSmallIcon(android.R.drawable.ic_dialog_alert)
                    .setContentTitle(env.subject)
                    .setContentText(env.summary)
                    .setStyle(androidx.core.app.NotificationCompat.BigTextStyle().bigText(env.summary))
                    .setPriority(androidx.core.app.NotificationCompat.PRIORITY_DEFAULT)
                    .setCategory(androidx.core.app.NotificationCompat.CATEGORY_ALARM)
                    // Stays in the shade as a record. Not ongoing
                    // (user can swipe to dismiss when they've
                    // processed it); not auto-cancel (tapping to
                    // glance does NOT dismiss — only an explicit
                    // swipe does, otherwise the user loses the
                    // record on the first tap).
                    .setOngoing(false)
                    .setAutoCancel(false)
                    .setOnlyAlertOnce(true)
                    .build()
                nm.notify(NOTIFICATION_ID, notif)
            } catch (_: Exception) {}
        }
    }

    // --------------------------------------------------------------
    // Sound
    // --------------------------------------------------------------

    private fun startAlarmSound() {
        // Use the user's picked alarm tone if set, else the system
        // default alarm tone. We do NOT bundle our own siren — that
        // would be a stranger's sound playing on the user's device,
        // distinct from every other alarm-clock app, and prone to
        // sounding like a security false-positive. Standard
        // RingtoneManager fallback chain keeps us aligned with the
        // user's system-level alarm tone preference.
        val settings = com.montathir.android.model.Settings(this)
        val uri = AlarmNotifier.resolveAlarmSoundUri(settings)
        val mp = MediaPlayer()
        mp.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
        )
        try {
            mp.setDataSource(this, uri)
            mp.isLooping = true
            mp.prepare()
            mp.start()
        } catch (e: Exception) {
            Log.w(TAG, "alarm sound failed to start: ${e.message}", e)
            mp.release()
            return
        }
        mediaPlayer = mp
    }

    private fun releaseAlarmSound() {
        mediaPlayer?.let {
            try { it.stop() } catch (_: Exception) {}
            it.release()
        }
        mediaPlayer = null
    }

    // --------------------------------------------------------------
    // Wake lock
    // --------------------------------------------------------------

    private fun acquireWakeLock() {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        val wl = pm.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "Montathir-alarm:AlarmService",
        )
        wl.setReferenceCounted(false)
        wl.acquire(MAX_RING_DURATION_MS)
        wakeLock = wl
    }

    private fun releaseWakeLock() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
    }

    // --------------------------------------------------------------
    // Notification + fullscreen launch
    // --------------------------------------------------------------

    /** AlarmService gets its OWN silent channel separate from the
     *  channel `AlarmNotifier` posts on for the initial alert.
     *
     *  Why two channels: the entry-point notification (AlarmNotifier)
     *  is a heads-up + sound + DND-bypass alert that wakes the screen
     *  via FullScreenIntent. Once `AlarmActivity` is open, the user
     *  has been alerted; from that point the SOUND comes from the
     *  `MediaPlayer` running inside this service (looping the user's
     *  alarm tone with USAGE_ALARM attrs), and the foreground-service
     *  notification is purely visual + tap-to-reopen.
     *
     *  The bug this fixes: when the channel sound is shared between
     *  the entry notification and the foreground service notification,
     *  closing `AlarmActivity` brings the foreground notification
     *  back into a heads-up state, and Android replays the channel
     *  sound — the user heard the notification ring AGAIN on close.
     *  A silent channel for the foreground notification breaks that
     *  loop: the MediaPlayer remains the only sound source, and
     *  closing the activity does not re-ring. */
    private fun ensureChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CHANNEL_ID_PERSIST) == null) {
            val ch = NotificationChannel(
                CHANNEL_ID_PERSIST,
                getString(R.string.channel_alarm_name),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = getString(R.string.channel_alarm_desc)
                setSound(null, null)        // sound lives in MediaPlayer
                enableVibration(false)
                setShowBadge(false)
            }
            nm.createNotificationChannel(ch)
        }
        if (nm.getNotificationChannel(CHANNEL_ID_SUMMARY) == null) {
            val ch = NotificationChannel(
                CHANNEL_ID_SUMMARY,
                getString(R.string.channel_alarm_name),
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply {
                description = getString(R.string.channel_alarm_desc)
                setSound(null, null)        // post-stop record, no sound
                enableVibration(false)
                setShowBadge(true)
            }
            nm.createNotificationChannel(ch)
        }
    }

    private fun buildOngoingNotification(
        env: EventEnvelope,
        rawJson: String,
        ntfyDeleteUrl: String?,
    ): android.app.Notification {
        val fullscreenIntent = Intent(this, AlarmActivity::class.java).apply {
            putExtra(RingReceiver.EXTRA_ENVELOPE_JSON, rawJson)
            putExtra(RingReceiver.EXTRA_NTFY_DELETE_URL, ntfyDeleteUrl)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
        }
        val pi = PendingIntent.getActivity(
            this,
            0,
            fullscreenIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID_PERSIST)
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentTitle(env.subject)
            .setContentText(env.summary)
            .setStyle(NotificationCompat.BigTextStyle().bigText(env.summary))
            // PRIORITY_LOW + IMPORTANCE_LOW silent channel: notification
            // shows in the shade as a persistent record, does NOT
            // pop a heads-up banner that would re-trigger sound.
            // The MediaPlayer is the sound; this notification is
            // the visual + the tap-to-reopen affordance.
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setOngoing(true)
            .setAutoCancel(false)
            .setOnlyAlertOnce(true)
            .setFullScreenIntent(pi, true)
            .setContentIntent(pi)
            .build()
    }

    private fun launchFullscreenActivity(rawJson: String) {
        val intent = Intent(this, AlarmActivity::class.java).apply {
            putExtra(RingReceiver.EXTRA_ENVELOPE_JSON, rawJson)
            putExtra(RingReceiver.EXTRA_NTFY_DELETE_URL, currentNtfyDeleteUrl)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
        }
        startActivity(intent)
    }

    companion object {
        private const val TAG = "AlarmService"
        const val NOTIFICATION_ID = 0xA1A4D
        const val CHANNEL_ID_ALARM = "Montathir-alarm-active"
        // Distinct silent channel for the foreground-service
        // notification — see `ensureChannel` for the why. The
        // sound-bearing channel `CHANNEL_ID_ALARM` stays as the
        // entry-point alert that AlarmNotifier posts.
        const val CHANNEL_ID_PERSIST = "Montathir-alarm-persist"
        // Post-stop summary channel. IMPORTANCE_DEFAULT (so it
        // surfaces in the main shade section, not the silent
        // section where the user has to scroll to find it) but
        // sound = null + vibration off (the alarm just stopped;
        // re-ringing on the summary post would be wrong). The
        // post-stop notification represents a record of the
        // event — the user wants to glance at it later in the
        // shade, dismiss it by swipe when they have processed
        // it, and have it not be hidden in a "silent" pile.
        const val CHANNEL_ID_SUMMARY = "Montathir-alarm-summary"
        // Hard cap on alarm duration — 2 hours. Past this, system kills
        // the wake lock; user can always re-trigger by another envelope.
        const val MAX_RING_DURATION_MS = 2L * 60L * 60L * 1000L
    }
}
