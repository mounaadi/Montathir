/*
 * SPDX-License-Identifier: AGPL-3.0-or-later OR PolyForm-Small-Business-1.0.0
 * Copyright (C) 2026 The Montathir project.
 */
package com.montathir.android.sources

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.montathir.android.RelaySecurityNotifier
import com.montathir.android.RingReceiver
import com.montathir.android.model.Settings

/** Source adapter: catches the broadcast that the F-Droid ntfy app
 *  fires when the operator subscribes to a Montathir topic with
 *  `actions=broadcast` configured.
 *
 *  The ntfy app's broadcast looks like:
 *      action: io.heckel.ntfy.USER_ACTION
 *      extras:
 *        action: <name of the operator-defined action, e.g. "Montathir">
 *        message: <the ntfy message body>
 *        title:   <ntfy notification title; rejected unless it only repeats topic>
 *        topic:   <ntfy topic name>
 *
 *  This adapter rejects clear metadata extras, copies the `message`
 *  extra into a canonical RING broadcast, and re-fires. RingReceiver
 *  opens the opaque body and does the actual HMAC + replay validation. */
class NtfyBroadcastReceiver : BroadcastReceiver() {

    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action != ACTION_NTFY_USER) {
            return
        }
        val body = intent.getStringExtra("message")
        if (body.isNullOrEmpty()) {
            Log.w(TAG, "ntfy broadcast missing 'message' extra; skipping")
            RelaySecurityNotifier.post(ctx, RelaySecurityNotifier.Reason.MALFORMED_STREAM)
            return
        }
        val leakedField = FORBIDDEN_CLEAR_METADATA_EXTRAS.firstOrNull {
            hasClearMetadataLeak(intent, it)
        }
        if (leakedField != null) {
            Log.w(TAG, "ntfy broadcast carried clear metadata extra '$leakedField'; skipping")
            RelaySecurityNotifier.post(ctx, RelaySecurityNotifier.Reason.CLEAR_METADATA)
            return
        }
        // Re-broadcast as the canonical RING envelope-bearing intent.
        val ring = Intent(RingReceiver.ACTION_RING).apply {
            setPackage(ctx.packageName)
            putExtra(RingReceiver.EXTRA_ENVELOPE_JSON, body)
            putExtra(
                RingReceiver.EXTRA_NTFY_DELETE_URL,
                NtfyMessageDeleter.deleteUrlForPushUrl(
                    Settings(ctx).pushUrl,
                    intent.getStringExtra("sequence_id")
                        ?: intent.getStringExtra("id"),
                ),
            )
        }
        ctx.sendBroadcast(ring)
    }

    companion object {
        const val ACTION_NTFY_USER = "io.heckel.ntfy.USER_ACTION"
        private const val TAG = "NtfyBroadcastReceiver"
        private val FORBIDDEN_CLEAR_METADATA_EXTRAS = setOf(
            "title",
            "tags",
            "priority",
            "click",
            "icon",
            "attach",
            "filename",
            "actions",
        )

        @Suppress("DEPRECATION")
        private fun hasClearMetadataLeak(intent: Intent, name: String): Boolean {
            val value = intent.extras?.get(name) ?: return false
            if (name == "title") {
                val title = value.toString()
                val topic = intent.getStringExtra("topic")
                return title.isNotBlank() && title != topic
            }
            return when (value) {
                is CharSequence -> value.isNotBlank()
                is Collection<*> -> value.isNotEmpty()
                is Array<*> -> value.isNotEmpty()
                else -> true
            }
        }
    }
}
