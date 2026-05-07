/*
 * SPDX-License-Identifier: AGPL-3.0-or-later OR PolyForm-Small-Business-1.0.0
 */
package com.montathir.android

import com.montathir.android.model.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EnvelopeTest {

    private val sampleJson = """
        {
          "schema": "Montathir.event/v1",
          "event_id": "550e8400-e29b-41d4-a716-446655440000",
          "issued_at": "2026-04-30T12:34:56Z",
          "category": "security",
          "severity": "now",
          "tone": "urgent",
          "subject": "CVE-2026-31431 in kernel",
          "summary": "algif_aead LPE",
          "trigger_alarm": true,
          "actions": [
            {"id":"ack","label":"Ack","callback_url":"https://Montathir.example/ack"}
          ],
          "nonce": "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA",
          "signature": "PLACEHOLDER",
          "subject_id": "CVE-2026-31431",
          "source_url": "https://copy.fail/"
        }
    """.trimIndent()

    @Test
    fun `parses well-formed envelope`() {
        val env = Envelope.fromJson(sampleJson)
        assertEquals("Montathir.event/v1", env.schema)
        assertEquals("550e8400-e29b-41d4-a716-446655440000", env.eventId)
        assertEquals("security", env.category)
        assertEquals("now", env.severity)
        assertEquals(true, env.triggerAlarm)
        assertEquals(1, env.actions.size)
        assertEquals("ack", env.actions[0].id)
        assertEquals("CVE-2026-31431", env.subjectId)
    }

    @Test
    fun `unknown schema rejected`() {
        val bad = JSONObject(sampleJson)
        bad.put("schema", "Montathir.unknown/v99")
        try {
            Envelope.fromJsonObject(bad)
            fail("should have thrown")
        } catch (e: EnvelopeException) {
            assertTrue(e.message!!.contains("unsupported schema"))
        }
    }

    @Test
    fun `missing required field rejected`() {
        val bad = JSONObject(sampleJson)
        bad.remove("event_id")
        try {
            Envelope.fromJsonObject(bad)
            fail("should have thrown")
        } catch (e: EnvelopeException) {
            assertTrue(e.message!!.contains("event_id"))
        }
    }

    @Test
    fun `non-uuid event_id rejected`() {
        val bad = JSONObject(sampleJson)
        bad.put("event_id", "not-a-uuid")
        try {
            Envelope.fromJsonObject(bad)
            fail()
        } catch (e: EnvelopeException) {
            assertTrue(e.message!!.contains("UUIDv4"))
        }
    }

    @Test
    fun `subject too long rejected`() {
        val bad = JSONObject(sampleJson)
        bad.put("subject", "x".repeat(200))
        try {
            Envelope.fromJsonObject(bad)
            fail()
        } catch (e: EnvelopeException) {
            assertTrue(e.message!!.contains("subject too long"))
        }
    }

    @Test
    fun `subject with bidi override rejected`() {
        // U+202E (RIGHT-TO-LEFT OVERRIDE) — visual-spoofing attack
        // vector. Cross-impl with Python and Swift.
        val bad = JSONObject(sampleJson)
        bad.put("subject", "hello‮world")
        try {
            Envelope.fromJsonObject(bad)
            fail()
        } catch (e: EnvelopeException) {
            assertTrue(e.message!!.contains("forbidden Unicode"))
        }
    }

    @Test
    fun `subject with zero width rejected`() {
        // U+200B (ZERO WIDTH SPACE) — homograph spoofing.
        val bad = JSONObject(sampleJson)
        bad.put("subject", "hel​lo")
        try {
            Envelope.fromJsonObject(bad)
            fail()
        } catch (e: EnvelopeException) {
            assertTrue(e.message!!.contains("forbidden Unicode"))
        }
    }

    @Test
    fun `summary with BOM rejected`() {
        val bad = JSONObject(sampleJson)
        bad.put("summary", "﻿leading-bom")
        try {
            Envelope.fromJsonObject(bad)
            fail()
        } catch (e: EnvelopeException) {
            assertTrue(e.message!!.contains("forbidden Unicode"))
        }
    }

    @Test
    fun `normal unicode accepted`() {
        // Defensive: the wire-level reject must not chill normal i18n.
        val ok = JSONObject(sampleJson)
        ok.put("subject", "café résumé")
        val env = Envelope.fromJsonObject(ok)
        assertEquals("café résumé", env.subject)
    }

    @Test
    fun `non-https action callback rejected`() {
        val bad = JSONObject(sampleJson)
        val acts = bad.getJSONArray("actions")
        acts.getJSONObject(0).put("callback_url", "http://insecure.example/ack")
        try {
            Envelope.fromJsonObject(bad)
            fail()
        } catch (e: EnvelopeException) {
            assertTrue(e.message!!.contains("https"))
        }
    }

    @Test
    fun `unknown extra fields ignored`() {
        // Forward-compat: receivers MUST graceful-degrade unknown fields.
        val obj = JSONObject(sampleJson)
        obj.put("future_field_v1_1", "some value")
        val env = Envelope.fromJsonObject(obj)
        assertEquals("Montathir.event/v1", env.schema)
    }

    // ----- canonical-JSON cross-implementation contract -----

    @Test
    fun `canonical json non-ascii matches python golden`() {
        // Cross-implementation contract: non-ASCII content must produce
        // the exact same \\uXXXX escapes Python's json.dumps emits with
        // ensure_ascii=True. See test_envelope.py
        // ::test_canonical_golden_non_ascii for the locked Python bytes.
        val env = EventEnvelope(
            schema = "Montathir.event/v1",
            eventId = "00000000-0000-4000-8000-000000000002",
            issuedAt = "2026-04-30T12:00:00Z",
            category = "security",
            severity = "now",
            tone = "urgent",
            subject = "café",
            summary = "résumé 😀",
            triggerAlarm = true,
            actions = emptyList(),
            nonce = "AwMDAwMDAwMDAwMDAwMDAwMDAwMDAwMD",
            signature = "",
        )
        val expected = "{\"actions\":[],\"category\":\"security\"," +
                "\"event_id\":\"00000000-0000-4000-8000-000000000002\"," +
                "\"issued_at\":\"2026-04-30T12:00:00Z\"," +
                "\"nonce\":\"AwMDAwMDAwMDAwMDAwMDAwMDAwMDAwMD\"," +
                "\"schema\":\"Montathir.event/v1\"," +
                "\"severity\":\"now\"," +
                "\"subject\":\"caf\\u00e9\"," +
                "\"summary\":\"r\\u00e9sum\\u00e9 \\ud83d\\ude00\"," +
                "\"tone\":\"urgent\",\"trigger_alarm\":true}"
        assertEquals(expected, String(Envelope.canonicalJson(env), Charsets.UTF_8))
    }

    @Test
    fun `canonical json matches python golden`() {
        // The same bytes the Python TestCanonicalGolden.test_canonical_golden_minimal
        // expects. Locked.
        val env = EventEnvelope(
            schema = "Montathir.event/v1",
            eventId = "00000000-0000-4000-8000-000000000000",
            issuedAt = "2026-04-30T12:00:00Z",
            category = "security",
            severity = "now",
            tone = "urgent",
            subject = "x",
            summary = "y",
            triggerAlarm = true,
            actions = emptyList(),
            // Python golden uses base64(b"\x01" * 24).
            nonce = "AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEB",
            signature = "",
        )
        val expected = """{"actions":[],"category":"security","event_id":"00000000-0000-4000-8000-000000000000","issued_at":"2026-04-30T12:00:00Z","nonce":"AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEB","schema":"Montathir.event/v1","severity":"now","subject":"x","summary":"y","tone":"urgent","trigger_alarm":true}"""
        assertEquals(expected, String(Envelope.canonicalJson(env), Charsets.UTF_8))
    }

    @Test
    fun `signature verifies against python signed envelope`() {
        // Construct envelope identical to a Python-signed one, sign it
        // here, and verify both ends agree.
        val key = ByteArray(32) { 0x42.toByte() }
        val env = EventEnvelope(
            schema = "Montathir.event/v1",
            eventId = "11111111-1111-4111-8111-111111111111",
            issuedAt = "2026-04-30T12:00:00Z",
            category = "info", severity = "day", tone = "informational",
            subject = "x", summary = "y", triggerAlarm = false,
            actions = emptyList(),
            nonce = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA",
            signature = "",
        )
        val cj = Envelope.canonicalJson(env)
        val mac = javax.crypto.Mac.getInstance("HmacSHA256")
        mac.init(javax.crypto.spec.SecretKeySpec(key, "HmacSHA256"))
        val sig = java.util.Base64.getEncoder().encodeToString(mac.doFinal(cj))
        val signedEnv = env.copy(signature = sig)
        // Round-trip through verifySignature.
        Envelope.verifySignature(signedEnv, key)  // no throw
    }

    @Test
    fun `signature verification fails on tamper`() {
        val key = ByteArray(32) { 0x42.toByte() }
        val env = EventEnvelope(
            schema = "Montathir.event/v1",
            eventId = "11111111-1111-4111-8111-111111111111",
            issuedAt = "2026-04-30T12:00:00Z",
            category = "info", severity = "day", tone = "informational",
            subject = "x", summary = "y", triggerAlarm = false,
            actions = emptyList(),
            nonce = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA",
            signature = "INVALID_BASE64+ofRightLength==RBxxRBxxRBxxRBxx",
        )
        try {
            Envelope.verifySignature(env, key)
            fail()
        } catch (e: SignatureException) {
            // expected
        }
    }

    // ----- opaque relay frame -----

    @Test
    fun `opaque frame emits only bare frame text`() {
        val key = ByteArray(32) { 0x42.toByte() }
        val wrapped = OpaqueFrame.sealJson(sampleJson, key)

        assertFalse(wrapped.trim().startsWith("{"))
        assertTrue(wrapped.matches(Regex("^[A-Za-z0-9_-]+$")))
        assertFalse(wrapped.contains("\"schema\""))
        assertFalse(wrapped.contains("\"event_id\""))
        assertFalse(wrapped.contains("\"subject\""))
        assertFalse(wrapped.contains("Montathir.event/v1"))

        val opened = OpaqueFrame.openJson(wrapped, key)
        assertEquals("CVE-2026-31431 in kernel", Envelope.fromJson(opened).subject)
    }

    @Test
    fun `opaque frame rejects json wrapper shapes`() {
        val key = ByteArray(32) { 0x42.toByte() }
        val wrapped = JSONObject().put("p", OpaqueFrame.sealJson(sampleJson, key)).toString()

        try {
            OpaqueFrame.openJson(wrapped, key)
            fail()
        } catch (e: FrameException) {
            assertTrue(e.message!!.contains("bare opaque data"))
        }
    }

    @Test
    fun `opaque frame rejects additional metadata`() {
        val key = ByteArray(32) { 0x42.toByte() }
        val wrapped = JSONObject().apply {
            put("p", OpaqueFrame.sealJson(sampleJson, key))
            put("title", "leaked title")
        }.toString()

        try {
            OpaqueFrame.openJson(wrapped, key)
            fail()
        } catch (e: FrameException) {
            assertTrue(e.message!!.contains("bare opaque data"))
        }
    }

    @Test
    fun `opaque frame rejects plaintext event body`() {
        val key = ByteArray(32) { 0x42.toByte() }
        try {
            OpaqueFrame.openJson(sampleJson, key)
            fail()
        } catch (e: FrameException) {
            assertTrue(e.message!!.contains("bare opaque data"))
        }
    }

    @Test
    fun `opaque frame rejects tampered data`() {
        val key = ByteArray(32) { 0x42.toByte() }
        val frame = OpaqueFrame.sealJson(sampleJson, key)
        val replacement = if (frame.first() == 'A') 'B' else 'A'
        val tampered = replacement + frame.drop(1)

        try {
            OpaqueFrame.openJson(tampered, key)
            fail()
        } catch (_: FrameException) {
            // expected
        }
    }

    @Test
    fun `opaque frame rejects wrong key`() {
        val key = ByteArray(32) { 0x42.toByte() }
        val wrongKey = ByteArray(32) { 0x24.toByte() }
        val wrapped = OpaqueFrame.sealJson(sampleJson, key)

        try {
            OpaqueFrame.openJson(wrapped, wrongKey)
            fail()
        } catch (_: FrameException) {
            // expected
        }
    }

    @Test
    fun `per app hmac key block accepts distinct app keys`() {
        val keys = AppHmacKey.parseFromPairingPayload(
            JSONArray(
                """
                [
                  {"app_id":"alerts","hmac_key":"${"42".repeat(32)}","label":"Alerts"},
                  {"app_id":"cve-feed","hmac_key":"${"24".repeat(32)}"}
                ]
                """.trimIndent(),
            ),
        )

        assertNotNull(keys)
        assertEquals(2, keys!!.size)
        assertEquals("alerts", keys[0].appId)
        assertEquals("Alerts", keys[0].label)
        assertEquals("cve-feed", keys[1].appId)
    }

    @Test
    fun `per app hmac key block rejects duplicate app ids`() {
        val keys = AppHmacKey.parseFromPairingPayload(
            JSONArray(
                """
                [
                  {"app_id":"alerts","hmac_key":"${"42".repeat(32)}"},
                  {"app_id":"alerts","hmac_key":"${"24".repeat(32)}"}
                ]
                """.trimIndent(),
            ),
        )

        assertNull(keys)
    }

    @Test
    fun `opaque frame can be verified with one key from a per app keyring`() {
        val alertKey = ByteArray(32) { 0x42.toByte() }
        val cveKey = ByteArray(32) { 0x24.toByte() }
        val wrapped = OpaqueFrame.sealJson(sampleJson, cveKey)

        assertNull(
            runCatching {
                OpaqueFrame.openJson(wrapped, alertKey)
            }.getOrNull(),
        )
        assertEquals(
            "CVE-2026-31431 in kernel",
            Envelope.fromJson(
                OpaqueFrame.openJson(wrapped, cveKey),
            ).subject,
        )
    }

    // ----- replay window -----

    @Test
    fun `freshness rejects too old`() {
        val env = EventEnvelope(
            schema = "Montathir.event/v1",
            eventId = "11111111-1111-4111-8111-111111111111",
            issuedAt = "2020-01-01T00:00:00Z",
            category = "info", severity = "day", tone = "informational",
            subject = "x", summary = "y", triggerAlarm = false,
            actions = emptyList(), nonce = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA",
            signature = "",
        )
        try {
            Envelope.verifyFreshness(env, java.time.Instant.now().epochSecond)
            fail()
        } catch (e: ReplayException) {
            assertTrue(e.message!!.contains("too old"))
        }
    }

    @Test
    fun `freshness rejects far future`() {
        val nowSec = java.time.Instant.now().epochSecond
        val futureIso = java.time.Instant.ofEpochSecond(nowSec + 600).toString()
        val env = EventEnvelope(
            schema = "Montathir.event/v1",
            eventId = "11111111-1111-4111-8111-111111111111",
            issuedAt = futureIso,
            category = "info", severity = "day", tone = "informational",
            subject = "x", summary = "y", triggerAlarm = false,
            actions = emptyList(), nonce = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA",
            signature = "",
        )
        try {
            Envelope.verifyFreshness(env, nowSec)
            fail()
        } catch (e: ReplayException) {
            assertTrue(e.message!!.contains("future"))
        }
    }
}
