/*
 * SPDX-License-Identifier: AGPL-3.0-or-later OR PolyForm-Small-Business-1.0.0
 * Copyright (C) 2026 The Montathir project.
 */
package com.montathir.android

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.montathir.android.model.Envelope
import com.montathir.android.model.EnvelopeException
import com.montathir.android.model.FrameException
import com.montathir.android.model.OpaqueFrame
import com.montathir.android.model.ReplayException
import com.montathir.android.model.Settings
import com.montathir.android.model.SignatureException

/** Canonical broadcast receiver. The load-bearing interop point.
 *
 * Fires when ANY signal source broadcasts `com.montathir.android.RING` with
 * an `envelope_json` extra containing the opaque relay body.
 * Source adapters (NtfyBroadcastReceiver, UnifiedPush, direct ntfy
 * subscription) all funnel through this receiver.
 *
 * Validates: opaque body, schema, HMAC signature, replay window,
 * nonce dedup. Then dispatches to AlarmService when trigger_alarm=true,
 * or shows a regular notification when false.
 */
class RingReceiver : BroadcastReceiver() {

    companion object {
        const val ACTION_RING = "com.montathir.android.RING"
        const val EXTRA_ENVELOPE_JSON = "envelope_json"
        const val EXTRA_NTFY_DELETE_URL = "ntfy_delete_url"
        private const val TAG = "RingReceiver"
        // Bound on stored nonces — older are auto-pruned.
        private const val NONCE_RETENTION_SECONDS = 3600L
    }

    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action != ACTION_RING) {
            Log.w(TAG, "ignoring broadcast with action ${intent.action}")
            return
        }
        val raw = intent.getStringExtra(EXTRA_ENVELOPE_JSON)
        if (raw.isNullOrEmpty()) {
            Log.w(TAG, "broadcast missing envelope_json extra")
            return
        }
        if (raw.length > 16_384) {
            Log.w(TAG, "envelope_json too large (${raw.length} bytes); rejecting")
            return
        }

        val settings = Settings(ctx)
        if (!settings.isPaired) {
            Log.w(TAG, "receiver is not paired; dropping envelope")
            return
        }

        val keyCandidates = settings.hmacKeyCandidates
        if (keyCandidates.isEmpty()) {
            Log.w(TAG, "no HMAC keys configured")
            return
        }

        var matchedAppId: String? = null
        var matchedKey: ByteArray? = null
        val envelopeJson = keyCandidates.firstNotNullOfOrNull { candidate ->
            try {
                val decrypted = OpaqueFrame.openJson(
                    raw,
                    candidate.keyBytes,
                )
                matchedAppId = candidate.appId
                matchedKey = candidate.keyBytes
                decrypted
            } catch (_: FrameException) {
                null
            }
        } ?: run {
            Log.w(TAG, "opaque relay body rejected by every configured app key")
            RelaySecurityNotifier.post(ctx, RelaySecurityNotifier.Reason.INVALID_FRAME)
            return
        }
        val key = matchedKey ?: return
        if (envelopeJson.length > 16_384) {
            Log.w(TAG, "decrypted envelope too large (${envelopeJson.length} bytes); rejecting")
            return
        }

        val env = try {
            Envelope.fromJson(envelopeJson)
        } catch (e: EnvelopeException) {
            Log.w(TAG, "envelope parse failed: ${e.message}")
            RelaySecurityNotifier.post(ctx, RelaySecurityNotifier.Reason.MALFORMED_ENVELOPE)
            return
        }

        // 1. Replay window.
        try {
            Envelope.verifyFreshness(env, System.currentTimeMillis() / 1000)
        } catch (e: ReplayException) {
            Log.w(TAG, "envelope freshness rejected: ${e.message}")
            return
        }

        // 2. Signature.
        try {
            Envelope.verifySignature(env, key)
        } catch (e: SignatureException) {
            Log.w(TAG, "signature verification failed for app key $matchedAppId: ${e.message}")
            RelaySecurityNotifier.post(ctx, RelaySecurityNotifier.Reason.SIGNATURE_FAILED)
            return
        }

        settings.pendingSelfTestEventId?.let { pending ->
            if (env.eventId == pending) {
                Log.i(TAG, "self-test envelope verified (event_id=${env.eventId}); marking UnifiedPush verified")
                settings.unifiedPushVerified = true
                settings.pendingSelfTestEventId = null
                return
            }
        }

        // 3. Nonce dedup.
        val nonceCache = NonceCache(ctx)
        if (!nonceCache.markFresh(env.nonce, env.eventId)) {
            Log.i(TAG, "duplicate nonce/event_id — dropping ${env.eventId}")
            return
        }

        // 4. Dispatch.
        val ntfyDeleteUrl = intent.getStringExtra(EXTRA_NTFY_DELETE_URL)
        if (env.triggerAlarm) {
            // Post a full-screen-intent notification (the Android-blessed
            // alarm-clock pattern). The notification's channel has
            // IMPORTANCE_HIGH + USAGE_ALARM audio + bypass-DND + INSISTENT
            // sound loop; the system wakes the screen and launches
            // AlarmActivity over the lock screen. This avoids the
            // Android 12+ BAL restriction that blocks
            // startForegroundService() from background broadcast
            // receivers.
            Log.i(TAG, "posting alarm notification for ${env.eventId} subject='${env.subject}'")
            val ok = AlarmNotifier.postAlarm(ctx, env, envelopeJson, ntfyDeleteUrl)
            if (!ok) {
                Log.w(TAG, "alarm notification not posted (likely missing POST_NOTIFICATIONS or USE_FULL_SCREEN_INTENT permission)")
            }
            // Optional: when `Settings.fullScreenWhenScreenOn` is on
            // AND the phone's screen is currently interactive, launch
            // `AlarmActivity` directly — Android suppresses FSI to a
            // heads-up notification on an unlocked screen, which is
            // less intrusive than the alarm-clock takeover the
            // operator wanted. Broadcast receivers retain
            // background-activity-launch eligibility for ~10s after
            // onReceive, so the startActivity call here is allowed
            // by Android's BAL rules. Locked-screen alarms continue
            // through the FSI path above; this covers the screen-on
            // case only, no double-trigger.
            val pm = ctx.getSystemService(android.os.PowerManager::class.java)
            if (settings.fullScreenWhenScreenOn && pm?.isInteractive == true) {
                Log.i(TAG, "screen-on takeover enabled — launching AlarmActivity for ${env.eventId}")
                val direct = Intent(ctx, com.montathir.android.ui.AlarmActivity::class.java).apply {
                    putExtra(EXTRA_ENVELOPE_JSON, envelopeJson)
                    putExtra(EXTRA_NTFY_DELETE_URL, ntfyDeleteUrl)
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP
                }
                try {
                    ctx.startActivity(direct)
                } catch (e: SecurityException) {
                    // BAL eligibility expired or some OEM lockdown —
                    // fall through; the notification path already
                    // posted, the user still gets the alert.
                    Log.w(TAG, "direct AlarmActivity launch denied: ${e.message}")
                }
            }
        } else {
            Log.i(TAG, "showing non-alarm notification for ${env.eventId}")
            NotificationDispatcher(ctx).showNonAlarm(env)
        }
    }
}
