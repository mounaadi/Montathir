/*
 * SPDX-License-Identifier: AGPL-3.0-or-later OR PolyForm-Small-Business-1.0.0
 * Copyright (C) 2026 The Montathir project.
 */
package com.montathir.android.sources

import android.net.Uri
import android.util.Log
import com.montathir.android.network.TlsHardening
import java.net.HttpURLConnection
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import kotlin.concurrent.thread

/** Best-effort deletion of the ntfy sequence backing a finished alarm.
 *
 * ntfy deletes by sequence ID at `DELETE /<topic>/<sequence_id>`.
 * For ordinary publishes, the random message `id` can be used as the
 * sequence ID for later update/delete calls.
 */
object NtfyMessageDeleter {

    private const val TAG = "NtfyMessageDeleter"

    fun deleteAsync(deleteUrl: String?) {
        if (deleteUrl.isNullOrBlank()) return
        thread(start = true, isDaemon = true, name = "Montathir-ntfy-delete") {
            delete(deleteUrl)
        }
    }

    fun delete(deleteUrl: String) {
        if (!deleteUrl.startsWith("https://")) {
            Log.w(TAG, "refusing non-https ntfy delete URL")
            return
        }
        try {
            val conn = URL(deleteUrl).openConnection() as HttpURLConnection
            if (conn is HttpsURLConnection) {
                conn.sslSocketFactory = TlsHardening.sharedSocketFactory
            } else {
                conn.disconnect()
                Log.w(TAG, "ntfy delete URL did not open HTTPS connection")
                return
            }
            conn.instanceFollowRedirects = false
            conn.requestMethod = "DELETE"
            conn.connectTimeout = 10_000
            conn.readTimeout = 10_000
            conn.doOutput = false
            val code = conn.responseCode
            if (code in 200..299) {
                Log.i(TAG, "ntfy delete succeeded")
            } else {
                Log.w(TAG, "ntfy delete returned HTTP $code")
            }
            conn.disconnect()
        } catch (e: Exception) {
            Log.w(TAG, "ntfy delete failed: ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    fun deleteUrlForPushUrl(pushUrl: String?, sequenceId: String?): String? {
        val seq = sequenceId?.takeIf { it.isNotBlank() } ?: return null
        val raw = pushUrl?.takeIf { it.startsWith("https://") } ?: return null
        val topicUri = try {
            val uri = Uri.parse(raw.trimEnd('/'))
            val segments = uri.pathSegments
            val topicSegments = if (segments.lastOrNull() == "json") {
                segments.dropLast(1)
            } else {
                segments
            }
            if (topicSegments.isEmpty()) return null
            uri.buildUpon()
                .path(topicSegments.joinToString(prefix = "/", separator = "/"))
                .fragment(null)
                .build()
        } catch (e: Exception) {
            Log.w(TAG, "could not derive ntfy topic URL: ${e.message}")
            return null
        }
        return topicUri.buildUpon().appendPath(seq).build().toString()
    }
}
