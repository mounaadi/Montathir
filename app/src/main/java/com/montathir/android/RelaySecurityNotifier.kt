/*
 * SPDX-License-Identifier: AGPL-3.0-or-later OR PolyForm-Small-Business-1.0.0
 * Copyright (C) 2026 The Montathir project.
 */
package com.montathir.android

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.montathir.android.model.Settings
import java.util.concurrent.atomic.AtomicLong

/** Loud local warning for malformed or hostile relay traffic.
 *
 * The notification is intentionally sanitized. It never includes topic,
 * message IDs, relay-supplied title/tags, raw payload, subject, summary,
 * or any other remote-controlled content.
 */
object RelaySecurityNotifier {

    private const val TAG = "RelaySecurityNotifier"
    private const val CHANNEL_ID = "Montathir-relay-security"
    private const val NOTIFICATION_ID = 0x51EC
    private const val ALERT_COOLDOWN_MS = 30_000L
    private val lastAlertAtMs = AtomicLong(0)

    enum class Reason(val statusText: String) {
        MALFORMED_STREAM("channel breach: malformed ntfy stream data"),
        CLEAR_METADATA("channel breach: clear ntfy metadata was attached"),
        INVALID_FRAME("channel breach: message was not a valid opaque frame"),
        MALFORMED_ENVELOPE("channel breach: opened frame was not a valid alert"),
        SIGNATURE_FAILED("channel breach: decrypted alert failed signature verification"),
    }

    fun post(ctx: Context, reason: Reason) {
        Log.w(TAG, reason.statusText)
        Settings(ctx).ntfyDirectStatus = ctx.getString(R.string.relay_security_status)
        val now = System.currentTimeMillis()
        val previous = lastAlertAtMs.get()
        if (now - previous < ALERT_COOLDOWN_MS) return
        if (!lastAlertAtMs.compareAndSet(previous, now)) return

        ensureChannel(ctx)
        val tap = PendingIntent.getActivity(
            ctx,
            0,
            Intent(ctx, com.montathir.android.ui.SettingsActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = NotificationCompat.Builder(ctx, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentTitle(ctx.getString(R.string.relay_security_notification_title))
            .setContentText(ctx.getString(R.string.relay_security_notification_text))
            .setStyle(
                NotificationCompat.BigTextStyle().bigText(
                    ctx.getString(R.string.relay_security_notification_big_text),
                ),
            )
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ERROR)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setContentIntent(tap)
            .setAutoCancel(true)
            .setOnlyAlertOnce(false)
            .build()

        try {
            NotificationManagerCompat.from(ctx).notify(NOTIFICATION_ID, notification)
        } catch (e: SecurityException) {
            Log.w(TAG, "POST_NOTIFICATIONS permission missing for relay security warning: ${e.message}")
        }
    }

    private fun ensureChannel(ctx: Context) {
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        val soundAttrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_NOTIFICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        val ch = NotificationChannel(
            CHANNEL_ID,
            ctx.getString(R.string.relay_security_channel_name),
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = ctx.getString(R.string.relay_security_channel_desc)
            setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION), soundAttrs)
            enableVibration(true)
        }
        nm.createNotificationChannel(ch)
    }
}
