/*
 * SPDX-License-Identifier: AGPL-3.0-or-later OR PolyForm-Small-Business-1.0.0
 * Copyright (C) 2026 The Montathir project.
 */
package com.montathir.android.sources

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import com.montathir.android.RelaySecurityNotifier
import com.montathir.android.RingReceiver
import com.montathir.android.model.Settings
import com.montathir.android.network.TlsHardening
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.HttpsURLConnection
import kotlin.concurrent.thread
import kotlin.math.min

/** Foreground service that subscribes directly to an ntfy.sh topic
 *  (or self-hosted ntfy server) over HTTPS, **without requiring the
 *  ntfy Android app to be installed.**
 *
 *  The operator's `push_url` is both (a) the URL the operator POSTs
 *  envelopes to and (b) the URL receivers GET to subscribe. ntfy
 *  serves a streaming newline-delimited JSON feed at
 *  `<push_url>/json`; this service maintains a long-lived TLS 1.3
 *  connection there, parses each incoming message, and re-broadcasts
 *  the envelope as the canonical `com.montathir.android.RING` Intent.
 *  `RingReceiver` does the HMAC + replay validation as it does for
 *  every other source adapter — there is exactly one validation
 *  point on the ingress side regardless of how the envelope arrived.
 *
 *  Why a foreground service: Android kills background long-polls
 *  aggressively (Doze, App Standby, App Hibernation). A foreground
 *  service with a persistent low-priority notification is the only
 *  legal way to maintain a long-lived TCP connection across the
 *  app-lifecycle states the alarm needs to survive. The notification
 *  is intentionally low-key (channel = info, no sound, no vibration)
 *  — the alarm channel rings when an envelope actually arrives, this
 *  channel only says "I'm listening."
 *
 *  TLS posture: every socket goes through `TlsHardening.shared
 *  SocketFactory` per the project-wide `TLS 1.3 minimum, hybrid
 *  post-quantum key exchange preferred` rule. No `verify=False`
 *  escape hatch.
 *
 *  Loop shape: connect → read NDJSON until EOF / IOException → close
 *  → exponential backoff (1s, 2s, 4s, 8s, capped at 60s) → reconnect.
 *  A 4xx response (404 / 405 / 410) is interpreted as "this push_url
 *  is not an ntfy topic" — the service stops itself and surfaces the
 *  reason in `Settings.ntfyDirectStatus` so the operator can see it.
 */
class NtfyHttpSubscriber : Service() {

    companion object {
        private const val TAG = "NtfyHttpSubscriber"
        private const val NOTIFICATION_ID = 0x6E66 // "nf" — distinct from alarm channel ids
        private const val CHANNEL_ID = "ntfy-direct-listener"

        private const val MAX_LINE_BYTES = 64 * 1024
        private const val INITIAL_BACKOFF_MS = 1_000L
        private const val MAX_BACKOFF_MS = 60_000L
        private val FORBIDDEN_CLEAR_METADATA_FIELDS = setOf(
            "title",
            "tags",
            "priority",
            "click",
            "icon",
            "attach",
            "filename",
            "actions",
            "email",
            "delay",
            "markdown",
        )
        // Read timeout slightly larger than ntfy's keepalive (30s).
        // ntfy emits a `{"event":"keepalive"}` line every ~30s on
        // an idle topic; if we don't see one in this window the
        // connection is presumed dead and we reconnect.
        private const val READ_TIMEOUT_MS = 45_000

        /** Start the service iff the operator has paired and ntfy
         *  direct subscribe is enabled. Idempotent — Android merges
         *  duplicate startService calls. */
        fun ensureRunning(ctx: Context) {
            val s = Settings(ctx)
            if (!s.isPaired) return
            if (!s.ntfyDirectEnabled) return
            val intent = Intent(ctx, NtfyHttpSubscriber::class.java)
            ContextCompat.startForegroundService(ctx, intent)
        }

        /** Stop the service. Used on unpair / explicit toggle off. */
        fun stop(ctx: Context) {
            ctx.stopService(Intent(ctx, NtfyHttpSubscriber::class.java))
        }
    }

    private val running = AtomicBoolean(false)
    private var worker: Thread? = null
    @Volatile private var currentConn: HttpURLConnection? = null
    @Volatile private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        Log.i(TAG, "onCreate")
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Log.i(TAG, "onStartCommand startId=$startId")
        try {
            startForegroundIfPossible()
        } catch (e: Throwable) {
            Log.e(TAG, "startForeground failed", e)
            stopSelf()
            return START_NOT_STICKY
        }
        if (running.compareAndSet(false, true)) {
            worker = thread(start = true, isDaemon = false, name = "ntfy-direct") {
                Log.i(TAG, "worker thread starting")
                try {
                    runLoop()
                } catch (e: Throwable) {
                    Log.e(TAG, "runLoop crashed", e)
                }
                Log.i(TAG, "worker thread exiting")
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        running.set(false)
        try { currentConn?.disconnect() } catch (_: Throwable) {}
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        super.onDestroy()
    }

    private fun startForegroundIfPossible() {
        val notif = buildNotification("Watching the selected inbox.")
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(
                NOTIFICATION_ID,
                notif,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } else {
            startForeground(NOTIFICATION_ID, notif)
        }
    }

    private fun runLoop() {
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "local-monitor:ntfy-subscriber",
        ).also { it.setReferenceCounted(false) }

        var backoff = INITIAL_BACKOFF_MS
        while (running.get()) {
            val pushUrl = Settings(applicationContext).pushUrl
            if (pushUrl.isNullOrBlank()) {
                Log.i(TAG, "no pushUrl, idling")
                Thread.sleep(5_000)
                continue
            }
            val subscribeUrl = deriveSubscribeUrl(pushUrl)
            if (subscribeUrl == null) {
                Log.w(TAG, "pushUrl '$pushUrl' is not an ntfy-shape URL; not subscribing")
                Settings(applicationContext).ntfyDirectStatus =
                    "push URL does not look like an ntfy topic"
                stopSelf()
                return
            }
            try {
                wakeLock?.acquire(60 * 60 * 1000L /* 1 hr cap; renewed on reconnect */)
                connectAndStream(subscribeUrl)
                // Clean EOF (server closed); reset backoff and reconnect immediately.
                backoff = INITIAL_BACKOFF_MS
            } catch (e: Stop4xx) {
                Log.w(TAG, "ntfy server returned ${e.status}: ${e.body}; stopping subscriber")
                Settings(applicationContext).ntfyDirectStatus =
                    "ntfy returned HTTP ${e.status} — push URL probably is not an ntfy topic"
                stopSelf()
                return
            } catch (e: Exception) {
                Log.w(TAG, "ntfy stream broke: ${e.javaClass.simpleName}: ${e.message}")
                Settings(applicationContext).ntfyDirectStatus =
                    "reconnecting in ${backoff / 1000}s (${e.javaClass.simpleName})"
            } finally {
                try { currentConn?.disconnect() } catch (_: Throwable) {}
                currentConn = null
                wakeLock?.let { if (it.isHeld) it.release() }
            }
            if (!running.get()) break
            Thread.sleep(backoff)
            backoff = min(backoff * 2, MAX_BACKOFF_MS)
        }
    }

    private fun connectAndStream(subscribeUrl: String) {
        val url = URL(subscribeUrl)
        val conn = (url.openConnection() as HttpURLConnection).apply {
            if (this is HttpsURLConnection) {
                sslSocketFactory = TlsHardening.sharedSocketFactory
            }
            connectTimeout = 15_000
            readTimeout = READ_TIMEOUT_MS
            requestMethod = "GET"
            setRequestProperty("Accept", "application/x-ndjson, application/json")
            // Tell ntfy we want the full message body in JSON form (not
            // just headers). The default JSON stream already includes
            // the body in the `message` field; keep no-cache to refuse
            // any proxy from interleaving stale data.
            setRequestProperty("Cache-Control", "no-cache")
            instanceFollowRedirects = false
            doInput = true
            doOutput = false
        }
        currentConn = conn
        Settings(applicationContext).ntfyDirectStatus = "connecting…"
        conn.connect()
        val status = conn.responseCode
        if (status in 400..499) {
            val body = try {
                conn.errorStream?.bufferedReader()?.readText()?.take(200)
            } catch (_: Throwable) { null }
            throw Stop4xx(status, body ?: "(no body)")
        }
        if (status !in 200..299) {
            throw RuntimeException("unexpected HTTP $status from ntfy")
        }
        Settings(applicationContext).ntfyDirectStatus = "connected — listening"
        BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { rd ->
            while (running.get()) {
                val line = readLineCapped(rd) ?: break
                if (line.isBlank()) continue
                handleLine(line)
            }
        }
    }

    private fun readLineCapped(rd: BufferedReader): String? {
        val sb = StringBuilder()
        while (true) {
            val ch = rd.read()
            if (ch == -1) return if (sb.isEmpty()) null else sb.toString()
            if (ch == '\n'.code) return sb.toString()
            sb.append(ch.toChar())
            if (sb.length > MAX_LINE_BYTES) {
                throw RuntimeException("ntfy line exceeded $MAX_LINE_BYTES bytes")
            }
        }
    }

    private fun handleLine(line: String) {
        val obj = try {
            JSONObject(line)
        } catch (_: Exception) {
            Log.w(TAG, "non-JSON ntfy line, dropping (${line.take(80)})")
            RelaySecurityNotifier.post(
                applicationContext,
                RelaySecurityNotifier.Reason.MALFORMED_STREAM,
            )
            return
        }
        val event = obj.optString("event")
        when (event) {
            "open", "keepalive", "" -> return
            "poll_request" -> return
            "message_delete", "message_clear" -> return
            "message" -> { /* fall through */ }
            else -> {
                Log.w(TAG, "unknown ntfy event '$event', dropping")
                RelaySecurityNotifier.post(
                    applicationContext,
                    RelaySecurityNotifier.Reason.MALFORMED_STREAM,
                )
                return
            }
        }
        val message = obj.optString("message")
        if (message.isEmpty()) {
            Log.w(TAG, "ntfy message event with empty body")
            RelaySecurityNotifier.post(
                applicationContext,
                RelaySecurityNotifier.Reason.MALFORMED_STREAM,
            )
            return
        }
        val leakedField = FORBIDDEN_CLEAR_METADATA_FIELDS.firstOrNull {
            hasClearMetadataField(obj, it)
        }
        if (leakedField != null) {
            Log.w(TAG, "ntfy message carried clear metadata field '$leakedField'; dropping")
            RelaySecurityNotifier.post(
                applicationContext,
                RelaySecurityNotifier.Reason.CLEAR_METADATA,
            )
            return
        }
        // Hand off to RingReceiver — same canonical RING broadcast
        // every other source adapter funnels through. RingReceiver
        // opens the opaque body, then applies HMAC + replay
        // window + nonce-cache + adversarial-unicode rejection
        // regardless of how we got here.
        val ring = Intent(RingReceiver.ACTION_RING).apply {
            setPackage(packageName)
            putExtra(RingReceiver.EXTRA_ENVELOPE_JSON, message)
            putExtra(
                RingReceiver.EXTRA_NTFY_DELETE_URL,
                NtfyMessageDeleter.deleteUrlForPushUrl(
                    Settings(applicationContext).pushUrl,
                    obj.optString("sequence_id").ifBlank { obj.optString("id") },
                ),
            )
        }
        sendBroadcast(ring)
    }

    private fun hasClearMetadataField(obj: JSONObject, name: String): Boolean {
        if (!obj.has(name) || obj.isNull(name)) return false
        if (name == "title") {
            val title = obj.optString("title")
            val topic = obj.optString("topic")
            return title.isNotBlank() && title != topic
        }
        return true
    }

    private fun deriveSubscribeUrl(pushUrl: String): String? {
        // Trim trailing slash and append /json. ntfy accepts either
        // form. If the URL already ends with /json, leave it.
        val trimmed = pushUrl.trimEnd('/')
        if (!trimmed.startsWith("https://")) return null
        return if (trimmed.endsWith("/json")) trimmed else "$trimmed/json"
    }

    private fun ensureChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                "ntfy direct listener",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "Persistent connection to your operator's push relay so " +
                    "alerts arrive even when the app is in the background."
                setShowBadge(false)
                enableVibration(false)
                setSound(null, null)
            }
            nm.createNotificationChannel(ch)
        }
    }

    private fun buildNotification(text: String): Notification {
        val tap = PendingIntent.getActivity(
            this, 0,
            Intent(this, com.montathir.android.ui.SettingsActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val builder = if (Build.VERSION.SDK_INT >= 26) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        return builder
            .setContentTitle("Signal Desk")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(tap)
            .build()
    }

    private class Stop4xx(val status: Int, val body: String) : RuntimeException()
}

private object ContextCompat {
    fun startForegroundService(ctx: Context, intent: Intent) {
        if (Build.VERSION.SDK_INT >= 26) {
            ctx.startForegroundService(intent)
        } else {
            @Suppress("DEPRECATION")
            ctx.startService(intent)
        }
    }
}
