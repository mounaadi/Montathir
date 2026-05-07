/*
 * SPDX-License-Identifier: AGPL-3.0-or-later OR PolyForm-Small-Business-1.0.0
 * Copyright (C) 2026 The Montathir project.
 */
package com.montathir.android.network

import android.content.Context
import android.util.Log
import com.montathir.android.model.CategoryDefinition
import com.montathir.android.model.JurisdictionAttestation
import com.montathir.android.model.JurisdictionDecision
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.Socket
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import kotlin.concurrent.thread

/** Tiny HTTPS POST helper. Fires Snooze/Ack callbacks against the
 *  source's webhook URL when the user taps a button on the alarm
 *  screen. Stdlib-only — no OkHttp dep.
 *
 *  TLS hardening:
 *   - **TLS 1.3 only.** Every callback socket refuses to negotiate
 *     pre-1.3 protocols. A relay or callback target that cannot speak
 *     1.3 is treated as compromised infrastructure.
 *   - **Hybrid post-quantum key exchange preferred** when the platform
 *     exposes ``SSLParameters.setNamedGroups`` (JDK 21+ / Android API
 *     35+). On older Android, the platform's BoringSSL default group
 *     ordering is used — modern Android already preferences
 *     ``X25519MLKEM768`` when available. */
object CallbackPoster {

    private const val TAG = "CallbackPoster"

    private val PREFERRED_GROUPS = arrayOf(
        "X25519MLKEM768", "X25519", "secp256r1", "secp384r1",
    )

    fun fireAsync(ctx: Context, url: String) {
        fireAsync(ctx, url, null)
    }

    fun fireAsync(ctx: Context, url: String, categoryDefinition: CategoryDefinition?) {
        fireAsync(ctx, url, categoryDefinition, null)
    }

    fun fireAsync(
        ctx: Context,
        url: String,
        categoryDefinition: CategoryDefinition?,
        actionId: String?,
    ) {
        thread(start = true, isDaemon = true, name = "Montathir-callback") {
            fire(ctx, url, categoryDefinition, actionId)
        }
    }

    fun fire(ctx: Context, url: String, categoryDefinition: CategoryDefinition?): Result {
        return fire(ctx, url, categoryDefinition, null)
    }

    fun fire(
        ctx: Context,
        url: String,
        categoryDefinition: CategoryDefinition?,
        actionId: String?,
    ): Result {
        val decision = if (
            actionId != null &&
            categoryDefinition?.requiresJurisdictionForAction(actionId) == true
        ) {
            categoryDefinition.thirdPartyApiDecision(
                actionId,
                JurisdictionAttestation.fromDevice(ctx),
            )
        } else {
            JurisdictionDecision.Allowed
        }
        if (decision is JurisdictionDecision.Denied) {
            Log.i(TAG, "regulated callback skipped by local policy")
            return Result.Refused("local policy")
        }
        return fire(url)
    }

    fun fire(url: String): Result {
        if (!url.startsWith("https://")) {
            Log.w(TAG, "refusing non-https callback URL: $url")
            return Result.Refused("non-https URL")
        }
        return try {
            val u = URL(url)
            val conn = u.openConnection() as HttpURLConnection
            if (conn is HttpsURLConnection) {
                conn.sslSocketFactory = TlsHardening.sharedSocketFactory
            } else {
                conn.disconnect()
                Log.w(TAG, "non-HTTPS connection from URL? refusing: $url")
                return Result.Refused("connection is not HTTPS")
            }
            // Refuse to follow ANY redirect — a callback target redirecting
            // an action POST to a different host means the operator's signed
            // envelope authorized one URL and the relay tried to reroute to
            // another. Treat as compromised.
            conn.instanceFollowRedirects = false
            try {
                conn.requestMethod = "POST"
                conn.connectTimeout = 10_000
                conn.readTimeout = 10_000
                conn.doOutput = true
                conn.setFixedLengthStreamingMode(0)
                conn.setRequestProperty("User-Agent", "Montathir-alarm/1.0")
                conn.setRequestProperty("Montathir-Action", "true")
                conn.connect()
                val code = conn.responseCode
                when {
                    code in 200..299 -> {
                        Log.i(TAG, "callback POST $url → $code")
                        Result.Ok(code)
                    }
                    code in 300..399 -> {
                        Log.w(TAG, "callback POST $url → $code (redirect refused)")
                        Result.Refused("redirect refused (HTTP $code)")
                    }
                    else -> {
                        Log.w(TAG, "callback POST $url → $code")
                        Result.Failed(code)
                    }
                }
            } finally {
                conn.disconnect()
            }
        } catch (e: Exception) {
            Log.w(TAG, "callback POST $url failed: ${e.message}")
            Result.Failed(-1, e)
        }
    }

    sealed class Result {
        data class Ok(val httpStatus: Int) : Result()
        data class Failed(val httpStatus: Int, val cause: Throwable? = null) : Result()
        data class Refused(val reason: String) : Result()
    }

    /** Wraps the platform default ``SSLSocketFactory`` and, on every
     *  socket it produces, (a) restricts enabled protocols to TLS 1.3
     *  and (b) sets a hybrid-PQ-preferring named-group order via
     *  ``SSLParameters.setNamedGroups`` when the underlying JDK exposes
     *  it. The fallback path is silent — older Android still gets TLS
     *  1.3-only sockets, just with the platform default group order. */
    private class TlsHardenedSocketFactory(
        private val delegate: SSLSocketFactory,
    ) : SSLSocketFactory() {

        companion object {
            val shared: TlsHardenedSocketFactory by lazy {
                val ctx = SSLContext.getInstance("TLSv1.3")
                ctx.init(null, null, null)
                TlsHardenedSocketFactory(ctx.socketFactory)
            }
        }

        private fun harden(socket: Socket): Socket {
            if (socket is SSLSocket) {
                socket.enabledProtocols = arrayOf("TLSv1.3")
                try {
                    val params = socket.sslParameters
                    val setNamedGroups = params.javaClass.getMethod(
                        "setNamedGroups", Array<String>::class.java,
                    )
                    setNamedGroups.invoke(params, PREFERRED_GROUPS)
                    socket.sslParameters = params
                } catch (_: NoSuchMethodException) {
                    // Older JDK / Android — named-group preference not
                    // available via JSSE; rely on platform default.
                } catch (_: Exception) {
                    // Group name unknown to the underlying TLS stack —
                    // safe to ignore; TLS 1.3 still enforced above.
                }
            }
            return socket
        }

        override fun getDefaultCipherSuites(): Array<String> = delegate.defaultCipherSuites
        override fun getSupportedCipherSuites(): Array<String> = delegate.supportedCipherSuites

        override fun createSocket(s: Socket, host: String, port: Int, autoClose: Boolean): Socket =
            harden(delegate.createSocket(s, host, port, autoClose))
        override fun createSocket(host: String, port: Int): Socket =
            harden(delegate.createSocket(host, port))
        override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int): Socket =
            harden(delegate.createSocket(host, port, localHost, localPort))
        override fun createSocket(host: InetAddress, port: Int): Socket =
            harden(delegate.createSocket(host, port))
        override fun createSocket(address: InetAddress, port: Int, localAddress: InetAddress, localPort: Int): Socket =
            harden(delegate.createSocket(address, port, localAddress, localPort))
    }
}
