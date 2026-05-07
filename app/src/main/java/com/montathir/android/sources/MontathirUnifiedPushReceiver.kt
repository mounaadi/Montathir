/*
 * SPDX-License-Identifier: AGPL-3.0-or-later OR PolyForm-Small-Business-1.0.0
 * Copyright (C) 2026 The Montathir project.
 *
 * UnifiedPush source adapter — receives messages from any UnifiedPush
 * distributor the user has installed (Sunup, NextPush, ntfy with the
 * UP plug-in, Conversations, etc.) and re-broadcasts them as the
 * canonical `com.montathir.android.RING` intent. The receiver validates
 * + dispatches; this adapter only moves bytes between APIs.
 *
 * Coexists with NtfyBroadcastReceiver. Both adapters can run at once;
 * RingReceiver's nonce-cache dedups any envelope that arrives via
 * both paths. The two transports are not mutually exclusive — the
 * user picks whichever delivery mechanism is available on their phone.
 *
 * No GMS / no Firebase: UnifiedPush is the FOSS-aligned alternative
 * to FCM. The connector library is Apache-2.0 and pulls zero
 * Google-Play-Services artifacts.
 */
package com.montathir.android.sources

import android.content.Context
import android.content.Intent
import android.util.Log
import com.montathir.android.RingReceiver
import com.montathir.android.model.Settings
import org.unifiedpush.android.connector.MessagingReceiver
import org.unifiedpush.android.connector.data.PublicKeySet
import org.unifiedpush.android.connector.data.PushEndpoint
import org.unifiedpush.android.connector.data.PushMessage

class MontathirUnifiedPushReceiver : MessagingReceiver() {

    companion object {
        private const val TAG = "MontathirUnifiedPushReceiver"
    }

    /** Push message arrived. Re-broadcast as the canonical RING intent
     *  so RingReceiver runs its full validation chain: decrypt, parse,
     *  paired check, freshness, signature, nonce, dispatch.
     *
     *  Self-test detection happens inside RingReceiver after the
     *  opaque body has been opened and the signed event has been
     *  verified. */
    override fun onMessage(context: Context, message: PushMessage, instance: String) {
        val raw = try {
            String(message.content, Charsets.UTF_8)
        } catch (e: Exception) {
            Log.w(TAG, "non-UTF-8 message dropped: ${e.message}")
            return
        }
        if (raw.isEmpty()) {
            Log.w(TAG, "empty message dropped")
            return
        }
        Log.i(TAG, "received UnifiedPush message (instance=$instance, ${raw.length} bytes); forwarding to RingReceiver")
        val ring = Intent(RingReceiver.ACTION_RING).apply {
            setPackage(context.packageName)
            putExtra(RingReceiver.EXTRA_ENVELOPE_JSON, raw)
        }
        context.sendBroadcast(ring)
    }

    /** Distributor assigned us an endpoint URL. Persist it, then
     *  immediately kick off a round-trip self-test so the UI can show
     *  Verified/Failed instead of just "registered, hope it works". */
    override fun onNewEndpoint(context: Context, endpoint: PushEndpoint, instance: String) {
        Log.i(TAG, "UnifiedPush endpoint registered (instance=$instance): ${endpoint.url}")
        val settings = Settings(context)
        settings.unifiedPushEndpoint = endpoint.url
        settings.unifiedPushVerified = false
        // Auto-trigger self-test. If the receiver isn't paired yet
        // (no HMAC key), the helper logs and returns silently; the
        // user can re-run the test from Settings after pairing.
        com.montathir.android.UnifiedPushSelfTest.start(context)
    }

    /** Distributor unregistered us (user removed app from distributor,
     *  distributor uninstalled, etc.). Clear the stored endpoint. */
    override fun onUnregistered(context: Context, instance: String) {
        Log.i(TAG, "UnifiedPush unregistered (instance=$instance)")
        Settings(context).unifiedPushEndpoint = null
    }

    /** Registration failed permanently — distributor refused, or no
     *  distributor available. Clear endpoint so the UI shows
     *  "not registered". */
    override fun onRegistrationFailed(
        context: Context,
        reason: org.unifiedpush.android.connector.FailedReason,
        instance: String,
    ) {
        Log.w(TAG, "UnifiedPush registration failed (instance=$instance): $reason")
        Settings(context).unifiedPushEndpoint = null
    }
}
