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
import android.net.Uri
import androidx.core.app.NotificationCompat
import com.montathir.android.model.EventEnvelope
import com.montathir.android.model.Settings

/** Renders non-alarm events (trigger_alarm=false) as ordinary
 *  notifications. Different channels per category so the operator can
 *  configure DND-bypass / sound separately for each. */
class NotificationDispatcher(private val ctx: Context) {

    fun showNonAlarm(env: EventEnvelope) {
        val settings = Settings(ctx)
        val internalChannel = Settings.internalChannelForEventCategory(env.category)
        if (!settings.isInternalChannelEnabled(internalChannel)) return

        ensureChannels()
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val (channelId, importance) = when (internalChannel) {
            Settings.INTERNAL_CHANNEL_MILESTONE -> CHANNEL_MILESTONE to NotificationCompat.PRIORITY_HIGH
            Settings.INTERNAL_CHANNEL_OUTAGE -> CHANNEL_OUTAGE to NotificationCompat.PRIORITY_HIGH
            Settings.INTERNAL_CHANNEL_SECURITY -> CHANNEL_SECURITY to NotificationCompat.PRIORITY_HIGH
            Settings.INTERNAL_CHANNEL_INFO -> CHANNEL_INFO to NotificationCompat.PRIORITY_DEFAULT
            else -> CHANNEL_OTHER to NotificationCompat.PRIORITY_DEFAULT
        }

        val tapIntent = env.sourceUrl?.let {
            Intent(Intent.ACTION_VIEW, Uri.parse(it)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val tapPi = tapIntent?.let {
            PendingIntent.getActivity(
                ctx, env.eventId.hashCode(), it,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        }

        val builder = NotificationCompat.Builder(ctx, channelId)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(env.subject)
            .setContentText(env.summary)
            .setStyle(NotificationCompat.BigTextStyle().bigText(env.summary))
            .setPriority(importance)
            .setAutoCancel(true)
        if (tapPi != null) builder.setContentIntent(tapPi)

        nm.notify(env.eventId.hashCode(), builder.build())
    }

    private fun ensureChannels() {
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val celebSound = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_NOTIFICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        val defaultSound = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)

        listOf(
            Triple(CHANNEL_MILESTONE, ctx.getString(R.string.channel_milestone_name),
                NotificationManager.IMPORTANCE_HIGH),
            Triple(CHANNEL_OUTAGE, ctx.getString(R.string.channel_outage_name),
                NotificationManager.IMPORTANCE_HIGH),
            Triple(CHANNEL_SECURITY, ctx.getString(R.string.channel_security_name),
                NotificationManager.IMPORTANCE_HIGH),
            Triple(CHANNEL_INFO, ctx.getString(R.string.channel_info_name),
                NotificationManager.IMPORTANCE_DEFAULT),
            Triple(CHANNEL_OTHER, ctx.getString(R.string.channel_other_name),
                NotificationManager.IMPORTANCE_DEFAULT),
        ).forEach { (id, name, importance) ->
            val ch = NotificationChannel(id, name, importance).apply {
                if (id == CHANNEL_MILESTONE) {
                    description = ctx.getString(R.string.channel_milestone_desc)
                    setSound(defaultSound, celebSound)
                } else {
                    description = ctx.getString(R.string.channel_generic_desc_format, name)
                    setSound(defaultSound, celebSound)
                }
            }
            nm.createNotificationChannel(ch)
        }
    }

    companion object {
        const val CHANNEL_MILESTONE = "Montathir-milestone"
        const val CHANNEL_OUTAGE = "Montathir-outage"
        const val CHANNEL_SECURITY = "Montathir-security"
        const val CHANNEL_INFO = "Montathir-info"
        const val CHANNEL_OTHER = "Montathir-other"
    }
}
