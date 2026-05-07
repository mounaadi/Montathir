/*
 * SPDX-License-Identifier: AGPL-3.0-or-later OR PolyForm-Small-Business-1.0.0
 * Copyright (C) 2026 The Montathir project.
 */
package com.montathir.android.network

import java.net.InetAddress
import java.net.Socket
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/** Project-wide TLS-1.3-hardened SSL socket factory.
 *
 *  Single source of truth for outbound TLS in this app: every HTTPS
 *  socket — callback POSTs (`CallbackPoster`), ntfy direct subscribe
 *  (`NtfyHttpSubscriber`), UnifiedPush self-test, and any future
 *  outbound HTTPS — flows through this factory. Centralizing avoids
 *  the failure mode where one helper hardens TLS and another
 *  silently doesn't, per CLAUDE.md `Defense in depth is mandatory`.
 *
 *  Hardening applied to every socket produced:
 *
 *    - **TLS 1.3 only.** Pre-1.3 negotiation is refused at the
 *      socket level (`enabledProtocols = arrayOf("TLSv1.3")`).
 *    - **Hybrid post-quantum key exchange preferred** when the
 *      platform exposes ``SSLParameters.setNamedGroups`` (JDK 21+
 *      / Android API 35+) — per CLAUDE.md `Hybrid post-quantum
 *      cryptography (scoped)`. The reflection-based call falls
 *      back silently to the platform default group order on older
 *      runtimes; modern Android BoringSSL already preferences
 *      ``X25519MLKEM768`` when available, so the floor is still
 *      hybrid-PQ where the OS supports it.
 */
object TlsHardening {

    private val PREFERRED_GROUPS = arrayOf(
        "X25519MLKEM768", "X25519", "secp256r1", "secp384r1",
    )

    /** Process-wide shared factory. Lazy + idempotent so multiple
     *  callers don't race on `SSLContext.init`. */
    val sharedSocketFactory: SSLSocketFactory by lazy {
        val ctx = SSLContext.getInstance("TLSv1.3")
        ctx.init(null, null, null)
        Hardened(ctx.socketFactory)
    }

    private class Hardened(
        private val delegate: SSLSocketFactory,
    ) : SSLSocketFactory() {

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
                    // available via JSSE; rely on platform default
                    // (which on modern Android is already hybrid-PQ).
                } catch (_: Exception) {
                    // Group name unknown to the underlying TLS stack —
                    // safe to ignore; TLS 1.3 is still enforced above.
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
