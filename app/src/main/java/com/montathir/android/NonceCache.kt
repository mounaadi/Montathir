/*
 * SPDX-License-Identifier: AGPL-3.0-or-later OR PolyForm-Small-Business-1.0.0
 * Copyright (C) 2026 The Montathir project.
 */
package com.montathir.android

import android.content.Context
import org.json.JSONObject

/** Tiny SharedPreferences-backed cache of (nonce, event_id) tuples we've
 *  seen recently. Used by RingReceiver to drop replays + duplicate
 *  re-broadcasts. Auto-prunes entries older than 1 hour.
 *
 *  Not encrypted — nonce + event_id alone aren't secrets. */
class NonceCache(ctx: Context) {

    private val prefs = ctx.getSharedPreferences("Montathir-nonce-cache", Context.MODE_PRIVATE)

    /** Returns true if the (nonce, eventId) tuple was NOT previously seen
     *  within the retention window. Records this observation as a side
     *  effect. */
    fun markFresh(nonce: String, eventId: String): Boolean {
        val key = "$eventId|$nonce"
        val now = System.currentTimeMillis() / 1000
        if (prefs.contains(key)) {
            return false
        }
        prune(now)
        prefs.edit().putLong(key, now).apply()
        return true
    }

    private fun prune(nowEpochSec: Long) {
        val cutoff = nowEpochSec - RETENTION_SECONDS
        val toRemove = prefs.all.entries
            .filter { (it.value as? Long ?: 0L) < cutoff }
            .map { it.key }
        if (toRemove.isEmpty()) return
        val ed = prefs.edit()
        toRemove.forEach { ed.remove(it) }
        ed.apply()
    }

    companion object {
        const val RETENTION_SECONDS = 3600L
    }
}
