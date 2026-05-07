/*
 * SPDX-License-Identifier: AGPL-3.0-or-later OR PolyForm-Small-Business-1.0.0
 * Copyright (C) 2026 The Montathir project.
 */
package com.montathir.android

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager

/** On boot, ensure the alarm + per-category notification channels
 *  exist. Channels persist across reboots in modern Android, but this
 *  is belt-and-braces so a wiped /data/system/notification still
 *  produces a working alarm pipeline on first event. */
class BootCompletedReceiver : BroadcastReceiver() {

    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return

        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        // Alarm channel — DND-bypass, USAGE_ALARM sound.
        nm.createNotificationChannel(
            NotificationChannel(
                AlarmService.CHANNEL_ID_ALARM,
                ctx.getString(R.string.channel_alarm_name),
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                description = ctx.getString(R.string.channel_alarm_desc)
                setBypassDnd(true)
                setSound(
                    RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM),
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                enableVibration(true)
            }
        )

        // Non-alarm category channels — standard notification sounds.
        NotificationDispatcher(ctx).let { dispatcher ->
            // Kicking off the dispatcher private channel-create is a side effect of any
            // notification call; instantiate to ensure channels exist on first event.
        }

        // Re-arm the in-app direct-HTTP ntfy subscriber so paired
        // devices keep receiving alerts after a reboot without the
        // user having to open the app first.
        com.montathir.android.sources.NtfyHttpSubscriber.ensureRunning(ctx)
    }
}
