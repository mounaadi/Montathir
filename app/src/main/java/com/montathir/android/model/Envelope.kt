/*
 * Montathir-android — receiver app for the Montathir attention-event protocol.
 * Copyright (C) 2026  The Montathir project.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published
 * by the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */
package com.montathir.android.model

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONException
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import java.util.Base64

/** Reference Kotlin implementation of `Montathir.event/v1`. Mirrors the
 *  Python helper library in Montathir-protocol. Cross-implementation
 *  contract: the canonical-JSON byte sequence MUST match exactly. */
object Envelope {

    const val SCHEMA_V1 = "Montathir.event/v1"
    const val SCHEMA_KEYROLL_V1 = "Montathir.keyroll/v1"
    const val SCHEMA_TEST_V1 = "Montathir.test/v1"
    const val SCHEMA_DEPRECATION_V1 = "Montathir.deprecation/v1"

    const val MAX_SUBJECT_LEN = 120
    const val MAX_SUMMARY_LEN = 256
    const val MAX_ACTIONS = 8
    /** BCP-47 max realistic length: language (3) + script (4) +
     *  region (3) + variants/extensions = 35 in practice. Anything
     *  longer is suspicious. */
    const val MAX_LANG_LEN = 35
    const val REPLAY_WINDOW_SECONDS = 300L
    const val MAX_FUTURE_SKEW_SECONDS = 60L

    private val SUPPORTED_SCHEMAS = setOf(
        SCHEMA_V1, SCHEMA_KEYROLL_V1, SCHEMA_TEST_V1, SCHEMA_DEPRECATION_V1
    )

    private val UUID_V4_RE = Regex(
        "^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$",
        RegexOption.IGNORE_CASE,
    )

    /** Parse + validate a JSON-encoded envelope. Does NOT verify
     *  signature or freshness — call [verifySignature] and
     *  [verifyFreshness] separately. */
    @Throws(EnvelopeException::class)
    fun fromJson(json: String): EventEnvelope {
        val obj = try {
            JSONObject(json)
        } catch (e: JSONException) {
            throw EnvelopeException("not valid JSON", e)
        }
        return fromJsonObject(obj)
    }

    @Throws(EnvelopeException::class)
    fun fromJsonObject(obj: JSONObject): EventEnvelope {
        val schema = requireStringField(obj, "schema")
        if (schema !in SUPPORTED_SCHEMAS) {
            throw EnvelopeException("unsupported schema: $schema")
        }
        val eventId = requireStringField(obj, "event_id")
        if (!UUID_V4_RE.matches(eventId)) {
            throw EnvelopeException("event_id must be a UUIDv4")
        }
        val issuedAt = requireStringField(obj, "issued_at")
        val category = requireStringField(obj, "category")
        val severity = requireStringField(obj, "severity")
        val tone = requireStringField(obj, "tone")
        val subject = requireStringField(obj, "subject")
        if (subject.length > MAX_SUBJECT_LEN) {
            throw EnvelopeException("subject too long")
        }
        val summary = requireStringField(obj, "summary")
        if (summary.length > MAX_SUMMARY_LEN) {
            throw EnvelopeException("summary too long")
        }
        val triggerAlarm = requireBooleanField(obj, "trigger_alarm")
        val nonce = requireStringField(obj, "nonce")
        val signature = requireStringField(obj, "signature")

        val actionsArr = obj.optJSONArray("actions") ?: JSONArray()
        if (actionsArr.length() > MAX_ACTIONS) {
            throw EnvelopeException("too many actions (max $MAX_ACTIONS)")
        }
        val actions = mutableListOf<EnvelopeAction>()
        for (i in 0 until actionsArr.length()) {
            val a = actionsArr.optJSONObject(i)
                ?: throw EnvelopeException("action $i is not an object")
            val aid = requireStringField(a, "id", "action[$i].id")
            val label = requireStringField(a, "label", "action[$i].label")
            val cb = requireStringField(a, "callback_url", "action[$i].callback_url")
            if (!cb.startsWith("https://")) {
                throw EnvelopeException("action $i callback_url must be https")
            }
            actions.add(EnvelopeAction(aid, label, cb))
        }

        val subjectId = optionalStringField(obj, "subject_id")
        val sourceUrl = optionalStringField(obj, "source_url")
        if (sourceUrl != null && !sourceUrl.startsWith("https://")) {
            throw EnvelopeException("source_url must be https")
        }
        // BCP-47 language tag declared by the sender. Accepts both
        // 2-letter ISO-639-1 (`en`, `fr`) and 3-letter ISO-639-3
        // (`ps`, `arb`) language subtags, with optional region/
        // script suffixes (`fr-CA`, `zh-Hant-HK`). The receiver
        // surfaces this to the user as informational metadata —
        // never used for signature verification or routing.
        val lang = optionalStringField(obj, "lang")
        if (lang != null && lang.length > MAX_LANG_LEN) {
            throw EnvelopeException("lang too long (max $MAX_LANG_LEN)")
        }

        return EventEnvelope(
            schema = schema,
            eventId = eventId,
            issuedAt = issuedAt,
            category = category,
            severity = severity,
            tone = tone,
            subject = subject,
            summary = summary,
            triggerAlarm = triggerAlarm,
            actions = actions.toList(),
            nonce = nonce,
            signature = signature,
            subjectId = subjectId,
            sourceUrl = sourceUrl,
            lang = lang,
        )
    }

    /** Compute the canonical-JSON byte sequence for signing/verification.
     *  MUST match the Python reference implementation byte-for-byte. */
    fun canonicalJson(env: EventEnvelope): ByteArray {
        // Sort all keys lexicographically; recursively sort sub-object keys;
        // omit `signature` from the output.
        val map = sortedMapOf<String, Any?>(
            "actions" to env.actions.map {
                sortedMapOf<String, Any?>(
                    "callback_url" to it.callbackUrl,
                    "id" to it.id,
                    "label" to it.label,
                )
            },
            "category" to env.category,
            "event_id" to env.eventId,
            "issued_at" to env.issuedAt,
            "nonce" to env.nonce,
            "schema" to env.schema,
            "severity" to env.severity,
            "subject" to env.subject,
            "summary" to env.summary,
            "tone" to env.tone,
            "trigger_alarm" to env.triggerAlarm,
        )
        env.subjectId?.let { map["subject_id"] = it }
        env.sourceUrl?.let { map["source_url"] = it }
        env.lang?.let { map["lang"] = it }
        return jsonSerialize(map).toByteArray(StandardCharsets.UTF_8)
    }

    /** Verify HMAC-SHA256 signature against the shared key.
     *  Throws SignatureException on mismatch. */
    @Throws(SignatureException::class)
    fun verifySignature(env: EventEnvelope, sharedKey: ByteArray) {
        val expected = try {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(sharedKey, "HmacSHA256"))
            mac.doFinal(canonicalJson(env))
        } catch (e: Exception) {
            throw SignatureException("HMAC computation failed: ${e.message}", e)
        }
        val received = try {
            Base64.getDecoder().decode(env.signature)
        } catch (e: IllegalArgumentException) {
            throw SignatureException("signature is not valid base64", e)
        }
        // ``MessageDigest.isEqual`` is the audited stdlib constant-time
        // byte comparator. It returns false for length mismatch and runs
        // in time independent of the position of the first differing byte.
        if (!MessageDigest.isEqual(expected, received)) {
            throw SignatureException("signature mismatch")
        }
    }

    /** Reject envelopes outside the replay window per INTEROP.md §3. */
    @Throws(ReplayException::class)
    fun verifyFreshness(env: EventEnvelope, nowEpochSec: Long) {
        val issued = parseRfc3339(env.issuedAt)
            ?: throw ReplayException("issued_at not RFC3339")
        val delta = nowEpochSec - issued
        if (delta > REPLAY_WINDOW_SECONDS) {
            throw ReplayException("envelope too old: ${delta}s > $REPLAY_WINDOW_SECONDS")
        }
        if (delta < -MAX_FUTURE_SKEW_SECONDS) {
            throw ReplayException(
                "envelope from the future: ${-delta}s ahead of receiver clock",
            )
        }
    }

    // ----- helpers -----

    private fun jsonSerialize(value: Any?): String {
        return when (value) {
            null -> "null"
            is Boolean -> if (value) "true" else "false"
            is Number -> value.toString()
            is String -> jsonString(value)
            is Map<*, *> -> {
                val sb = StringBuilder("{")
                value.entries.forEachIndexed { i, e ->
                    if (i > 0) sb.append(',')
                    sb.append(jsonString(e.key.toString()))
                    sb.append(':')
                    sb.append(jsonSerialize(e.value))
                }
                sb.append('}').toString()
            }
            is List<*> -> {
                val sb = StringBuilder("[")
                value.forEachIndexed { i, v ->
                    if (i > 0) sb.append(',')
                    sb.append(jsonSerialize(v))
                }
                sb.append(']').toString()
            }
            else -> throw IllegalArgumentException("unserializable type: ${value::class}")
        }
    }

    private fun jsonString(s: String): String {
        val sb = StringBuilder("\"")
        for (c in s) {
            when (c) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                '\b' -> sb.append("\\b")
                '' -> sb.append("\\f")
                else -> if (c.code < 0x20 || c.code >= 0x7f) {
                    // Match Python's ``json.dumps(..., ensure_ascii=True)``
                    // byte-for-byte: every non-printable AND every non-ASCII
                    // codepoint becomes \uXXXX (lowercase hex). For non-BMP
                    // characters, Kotlin String iteration yields UTF-16
                    // surrogate halves, which produces the same surrogate-
                    // pair escape Python emits (e.g. "😀" → 😀).
                    sb.append(String.format("\\u%04x", c.code))
                } else {
                    sb.append(c)
                }
            }
        }
        sb.append('"')
        return sb.toString()
    }

    private fun parseRfc3339(s: String): Long? {
        // ``Instant.parse`` accepts the ``Z``/``UTC`` form. ``OffsetDateTime``
        // covers the explicit-offset form (``+05:30``). Try both rather than
        // rewriting the input with a regex — the regex was brittle and the
        // colon-strip is unnecessary on modern JVMs.
        return try {
            java.time.Instant.parse(s).epochSecond
        } catch (_: java.time.format.DateTimeParseException) {
            try {
                java.time.OffsetDateTime.parse(s).toEpochSecond()
            } catch (_: java.time.format.DateTimeParseException) {
                null
            }
        } catch (_: Exception) {
            null
        }
    }

    // ----- strict field readers (no silent type coercion) -----

    @Throws(EnvelopeException::class)
    private fun requireStringField(
        obj: JSONObject, name: String, displayName: String = name,
    ): String {
        if (!obj.has(name) || obj.isNull(name)) {
            throw EnvelopeException("missing required field: $displayName")
        }
        val v = obj.get(name)
        if (v !is String) {
            throw EnvelopeException(
                "field $displayName must be a JSON string, got ${v::class.java.simpleName}"
            )
        }
        if (v.isEmpty()) {
            throw EnvelopeException("$displayName must not be empty")
        }
        rejectAdversarialUnicode(displayName, v)
        return v
    }

    /** Reject bidi-override / bidi-isolate / zero-width / BOM code
     *  points per INTEROP.md §3. Senders MUST sanitize before signing;
     *  receivers MUST reject. The reject is symmetric across the
     *  Python, Kotlin, and Swift implementations of Montathir.event/v1. */
    @Throws(EnvelopeException::class)
    private fun rejectAdversarialUnicode(name: String, value: String) {
        for (cp in value.codePoints()) {
            if (
                cp in 0x202A..0x202E    // LRE/RLE/PDF/LRO/RLO
                || cp in 0x2066..0x2069 // LRI/RLI/FSI/PDI
                || cp in 0x200B..0x200F // ZWSP/ZWNJ/ZWJ/LRM/RLM
                || cp == 0xFEFF         // BOM/ZWNBSP
            ) {
                throw EnvelopeException(
                    "$name contains forbidden Unicode U+%04X (bidi-override / zero-width / BOM)".format(cp)
                )
            }
        }
    }

    @Throws(EnvelopeException::class)
    private fun requireBooleanField(obj: JSONObject, name: String): Boolean {
        if (!obj.has(name) || obj.isNull(name)) {
            throw EnvelopeException("missing required field: $name")
        }
        val v = obj.get(name)
        if (v !is Boolean) {
            throw EnvelopeException(
                "field $name must be a JSON boolean, got ${v::class.java.simpleName}"
            )
        }
        return v
    }

    @Throws(EnvelopeException::class)
    private fun optionalStringField(obj: JSONObject, name: String): String? {
        if (!obj.has(name) || obj.isNull(name)) return null
        val v = obj.get(name)
        if (v !is String) {
            throw EnvelopeException(
                "field $name must be a JSON string or null, got ${v::class.java.simpleName}"
            )
        }
        return v.takeIf { it.isNotEmpty() }
    }
}

data class EventEnvelope(
    val schema: String,
    val eventId: String,
    val issuedAt: String,
    val category: String,
    val severity: String,
    val tone: String,
    val subject: String,
    val summary: String,
    val triggerAlarm: Boolean,
    val actions: List<EnvelopeAction>,
    val nonce: String,
    val signature: String,
    val subjectId: String? = null,
    val sourceUrl: String? = null,
    /** BCP-47 language tag the sender declared (`en`, `fr-CA`,
     *  `ps`, `zh-Hant`, …). Receiver-side metadata only — never
     *  used for signature verification or routing. */
    val lang: String? = null,
)

data class EnvelopeAction(
    val id: String,
    val label: String,
    val callbackUrl: String,
)

class EnvelopeException(msg: String, cause: Throwable? = null) : Exception(msg, cause)
class SignatureException(msg: String, cause: Throwable? = null) : Exception(msg, cause)
class ReplayException(msg: String, cause: Throwable? = null) : Exception(msg, cause)
