/*
 * SPDX-License-Identifier: AGPL-3.0-or-later OR PolyForm-Small-Business-1.0.0
 * Copyright (C) 2026 The Montathir project.
 *
 * Round-trip self-test for the UnifiedPush registration flow. After
 * the distributor returns an endpoint URL, we POST an opaque frame
 * containing a locally-signed test event to that
 * URL. If the distributor delivers it back through RingReceiver
 * within the timeout, we mark the registration as verified. The
 * receiver detects the self-test event after opening the frame,
 * verifying the signature, and matching its
 * `event_id` against `Settings.pendingSelfTestEventId`.
 *
 * The user-visible effect: registration shows "Verifying..." for ~10
 * seconds, then either "Verified" (success) or "Failed" (timeout /
 * delivery error). Operators can re-run the test from Settings.
 */
package com.montathir.android

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.util.Log
import com.montathir.android.model.Envelope
import com.montathir.android.model.EventEnvelope
import com.montathir.android.model.OpaqueFrame
import com.montathir.android.model.Settings
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

object UnifiedPushSelfTest {

    private const val TAG = "UnifiedPushSelfTest"
    const val SELF_TEST_TIMEOUT_MS = 10_000L

    /** Kick off a round-trip self-test. Returns true if the envelope
     *  was scheduled to POST; false if the receiver isn't paired (no
     *  HMAC key) or the endpoint URL is missing. The actual pass/fail
     *  result lands asynchronously in `Settings.unifiedPushVerified`
     *  once the distributor delivers back, or after the timeout. */
    fun start(ctx: Context): Boolean {
        val settings = Settings(ctx)
        val key = settings.hmacKeyBytes
        val endpoint = settings.unifiedPushEndpoint
        if (key == null) {
            Log.w(TAG, "self-test skipped: receiver not paired (no HMAC key)")
            return false
        }
        if (endpoint.isNullOrBlank() || !endpoint.startsWith("https://")) {
            Log.w(TAG, "self-test skipped: no https endpoint URL")
            return false
        }

        val eventId = UUID.randomUUID().toString().lowercase()
        val now = System.currentTimeMillis() / 1000
        val nonceBytes = ByteArray(24).also { SecureRandom().nextBytes(it) }
        val nonceB64 = Base64.encodeToString(nonceBytes, Base64.NO_WRAP)

        val unsigned = EventEnvelope(
            schema = Envelope.SCHEMA_V1,
            eventId = eventId,
            issuedAt = formatRfc3339(now),
            category = "info",
            severity = "day",
            tone = "informational",
            subject = "UnifiedPush self-test",
            summary = "Verifying round-trip delivery from this device " +
                "through the chosen distributor.",
            triggerAlarm = false,
            actions = emptyList(),
            nonce = nonceB64,
            signature = "",
        )
        val mac = Mac.getInstance("HmacSHA256").apply {
            init(SecretKeySpec(key, "HmacSHA256"))
        }
        val sigB64 = Base64.encodeToString(
            mac.doFinal(Envelope.canonicalJson(unsigned)),
            Base64.NO_WRAP,
        )
        val signed = unsigned.copy(signature = sigB64)
        val json = OpaqueFrame.sealJson(toJson(signed), key)

        // Mark pending BEFORE POSTing so the receiver thread can match
        // the inbound envelope's event_id even on very fast loopback.
        settings.pendingSelfTestEventId = eventId
        settings.unifiedPushVerified = false

        Thread({
            try {
                val conn = URL(endpoint).openConnection() as HttpURLConnection
                conn.requestMethod = "POST"
                conn.doOutput = true
                conn.connectTimeout = 5_000
                conn.readTimeout = 5_000
                conn.setRequestProperty("Content-Type", "text/plain; charset=utf-8")
                conn.outputStream.use { it.write(json.toByteArray(Charsets.UTF_8)) }
                val code = conn.responseCode
                Log.i(TAG, "self-test POST → $endpoint returned HTTP $code")
                conn.disconnect()
            } catch (e: Exception) {
                Log.w(TAG, "self-test POST failed: ${e.javaClass.simpleName}: ${e.message}")
            }
        }, "up-selftest-post").start()

        // Schedule timeout: if the receiver hasn't matched the event_id
        // within SELF_TEST_TIMEOUT_MS, treat the test as failed.
        Handler(Looper.getMainLooper()).postDelayed({
            val s = Settings(ctx)
            if (s.pendingSelfTestEventId == eventId && !s.unifiedPushVerified) {
                Log.w(TAG, "self-test timed out for event_id=$eventId; marking failed")
                s.pendingSelfTestEventId = null
            }
        }, SELF_TEST_TIMEOUT_MS)

        return true
    }

    private fun toJson(env: EventEnvelope): String {
        val obj = JSONObject().apply {
            put("schema", env.schema)
            put("event_id", env.eventId)
            put("issued_at", env.issuedAt)
            put("category", env.category)
            put("severity", env.severity)
            put("tone", env.tone)
            put("subject", env.subject)
            put("summary", env.summary)
            put("trigger_alarm", env.triggerAlarm)
            put("actions", org.json.JSONArray().also { arr ->
                for (a in env.actions) {
                    arr.put(JSONObject().apply {
                        put("id", a.id)
                        put("label", a.label)
                        put("callback_url", a.callbackUrl)
                    })
                }
            })
            put("nonce", env.nonce)
            put("signature", env.signature)
            env.subjectId?.let { put("subject_id", it) }
            env.sourceUrl?.let { put("source_url", it) }
        }
        return obj.toString()
    }

    private fun formatRfc3339(epochSeconds: Long): String {
        val sdf = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
        sdf.timeZone = TimeZone.getTimeZone("UTC")
        return sdf.format(Date(epochSeconds * 1000))
    }
}
