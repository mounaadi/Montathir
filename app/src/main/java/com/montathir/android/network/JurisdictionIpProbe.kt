/*
 * SPDX-License-Identifier: AGPL-3.0-or-later OR PolyForm-Small-Business-1.0.0
 * Copyright (C) 2026 The Montathir project.
 */
package com.montathir.android.network

import android.content.Context
import com.montathir.android.model.JurisdictionAttestation
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import org.json.JSONObject

/** Public-IP country lookup for regulated third-party action gates.
 *
 *  This is deliberately not an attestation upload. The request is a
 *  fixed HTTPS GET to a country endpoint with no query string, no
 *  request body, and no headers carrying SIM, locale, timezone, VPN,
 *  category, action, blocked/legal status, or any operator data. The
 *  endpoint necessarily sees the public IP address used for the
 *  ordinary lookup; everything else stays on device and the parsed
 *  country code is kept only in memory for the current decision.
 */
object JurisdictionIpProbe {

    private const val CONNECT_TIMEOUT_MS = 2_500
    private const val READ_TIMEOUT_MS = 2_500
    private const val MAX_BODY_BYTES = 2_048

    private val DEFAULT_ENDPOINTS = listOf(
        "https://ipapi.co/country/",
        "https://api.country.is/",
        "https://ipwho.is/",
    )

    fun attestationWithPublicIp(ctx: Context): JurisdictionAttestation {
        val local = JurisdictionAttestation.fromDevice(ctx)
        return local.withPublicIpRegions(publicIpRegions())
    }

    fun publicIpRegions(): Set<String> =
        DEFAULT_ENDPOINTS.firstNotNullOfOrNull { endpoint ->
            fetchCountry(endpoint)?.let { setOf(it) }
        } ?: emptySet()

    private fun fetchCountry(endpoint: String): String? =
        runCatching {
            val conn = URL(endpoint).openConnection() as HttpURLConnection
            if (conn is HttpsURLConnection) {
                conn.sslSocketFactory = TlsHardening.sharedSocketFactory
            } else {
                conn.disconnect()
                return@runCatching null
            }
            try {
                conn.instanceFollowRedirects = false
                conn.requestMethod = "GET"
                conn.connectTimeout = CONNECT_TIMEOUT_MS
                conn.readTimeout = READ_TIMEOUT_MS
                conn.useCaches = false
                conn.setRequestProperty("Accept", "text/plain, application/json")
                conn.setRequestProperty("User-Agent", "Montathir-alarm/1.0")
                val code = conn.responseCode
                if (code !in 200..299) return@runCatching null
                countryFromResponse(readLimited(conn.inputStream))
            } finally {
                conn.disconnect()
            }
        }.getOrNull()

    internal fun countryFromResponse(body: String): String? {
        val text = body.trim()
        JurisdictionAttestation.normalizeRegion(text)?.let { return it }
        return runCatching {
            val obj = JSONObject(text)
            listOf("country_code", "country")
                .firstNotNullOfOrNull { key ->
                    JurisdictionAttestation.normalizeRegion(obj.optString(key))
                }
        }.getOrNull()
    }

    private fun readLimited(input: InputStream): String =
        input.use { stream ->
            val out = ByteArray(MAX_BODY_BYTES)
            var offset = 0
            while (offset < out.size) {
                val n = stream.read(out, offset, out.size - offset)
                if (n <= 0) break
                offset += n
            }
            out.decodeToString(endIndex = offset)
        }
}
