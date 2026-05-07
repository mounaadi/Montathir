/*
 * SPDX-License-Identifier: AGPL-3.0-or-later OR PolyForm-Small-Business-1.0.0
 * Copyright (C) 2026 The Montathir project.
 */
package com.montathir.android.model

import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.nio.charset.CodingErrorAction
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Relay-facing opaque frame.
 *
 * The push body is intentionally only a base64url encoding of encrypted
 * bytes. Base64 is not a confidentiality layer; it only carries binary
 * ciphertext through text-only push paths. No JSON wrapper is accepted,
 * so observers do not see a recognizable wrapper shape on the relay.
 *
 * All alarm metadata, including schema, event_id, category, subject,
 * summary, actions, nonce, signature, and lang, stays inside the
 * AES-GCM ciphertext. The receiver opens this frame into the
 * signed event JSON, then the canonical receiver runs the
 * regular freshness, HMAC, and nonce checks.
 */
object OpaqueFrame {

    private const val VERSION: Byte = 1
    private const val NONCE_BYTES = 12
    private const val TAG_BITS = 128
    private const val KEY_BYTES = 32
    private val CURRENT_SUITE = Suite(
        aad = "m1".toByteArray(StandardCharsets.US_ASCII),
        salt = "m1.s".toByteArray(StandardCharsets.US_ASCII),
        info = "m1.k".toByteArray(StandardCharsets.US_ASCII),
    )

    fun sealJson(plainJson: String, sharedKey: ByteArray): String {
        if (plainJson.isEmpty()) {
            throw FrameException("plain JSON must not be empty")
        }
        val nonce = ByteArray(NONCE_BYTES).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(
                Cipher.ENCRYPT_MODE,
                SecretKeySpec(deriveAeadKey(sharedKey, CURRENT_SUITE), "AES"),
                GCMParameterSpec(TAG_BITS, nonce),
            )
            updateAAD(CURRENT_SUITE.aad)
        }
        val ciphertext = cipher.doFinal(plainJson.toByteArray(StandardCharsets.UTF_8))
        val frame = ByteArray(1 + nonce.size + ciphertext.size)
        frame[0] = VERSION
        System.arraycopy(nonce, 0, frame, 1, nonce.size)
        System.arraycopy(ciphertext, 0, frame, 1 + nonce.size, ciphertext.size)

        return Base64.getUrlEncoder().withoutPadding().encodeToString(frame)
    }

    @Throws(FrameException::class)
    fun openJson(wrappedBody: String, sharedKey: ByteArray): String {
        val trimmed = wrappedBody.trim()
        if (trimmed.startsWith("{")) {
            throw FrameException("frame must be bare opaque data")
        }
        val frameText = trimmed
        if (frameText.isEmpty()) {
            throw FrameException("frame data must be a non-empty string")
        }

        val frame = try {
            Base64.getUrlDecoder().decode(frameText)
        } catch (e: IllegalArgumentException) {
            throw FrameException("frame data is not base64url", e)
        }
        if (frame.size <= 1 + NONCE_BYTES) {
            throw FrameException("frame too short")
        }
        if (frame[0] != VERSION) {
            throw FrameException("unsupported frame version")
        }
        val nonce = frame.copyOfRange(1, 1 + NONCE_BYTES)
        val ciphertext = frame.copyOfRange(1 + NONCE_BYTES, frame.size)

        val plaintext = openCiphertext(sharedKey, nonce, ciphertext)
        return decodeUtf8Strict(plaintext)
    }

    private fun openCiphertext(
        sharedKey: ByteArray,
        nonce: ByteArray,
        ciphertext: ByteArray,
    ): ByteArray {
        return try {
            Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(
                    Cipher.DECRYPT_MODE,
                    SecretKeySpec(deriveAeadKey(sharedKey, CURRENT_SUITE), "AES"),
                    GCMParameterSpec(TAG_BITS, nonce),
                )
                updateAAD(CURRENT_SUITE.aad)
            }.doFinal(ciphertext)
        } catch (e: AEADBadTagException) {
            throw FrameException("frame authentication failed", e)
        } catch (e: Exception) {
            throw FrameException("frame open failed: ${e.message}", e)
        }
    }

    private fun deriveAeadKey(sharedKey: ByteArray, suite: Suite): ByteArray {
        return hkdfSha256(
            inputKeyMaterial = sharedKey,
            salt = suite.salt,
            info = suite.info,
            outputBytes = KEY_BYTES,
        )
    }

    private fun hkdfSha256(
        inputKeyMaterial: ByteArray,
        salt: ByteArray,
        info: ByteArray,
        outputBytes: Int,
    ): ByteArray {
        val prk = hmacSha256(salt, inputKeyMaterial)
        val out = ByteArray(outputBytes)
        var previous = ByteArray(0)
        var offset = 0
        var counter = 1
        while (offset < outputBytes) {
            val mac = Mac.getInstance("HmacSHA256").apply {
                init(SecretKeySpec(prk, "HmacSHA256"))
                update(previous)
                update(info)
                update(counter.toByte())
            }
            previous = mac.doFinal()
            val n = minOf(previous.size, outputBytes - offset)
            System.arraycopy(previous, 0, out, offset, n)
            offset += n
            counter += 1
        }
        return out
    }

    private fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
        return Mac.getInstance("HmacSHA256").apply {
            init(SecretKeySpec(key, "HmacSHA256"))
        }.doFinal(data)
    }

    private fun decodeUtf8Strict(bytes: ByteArray): String {
        return try {
            StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString()
        } catch (e: Exception) {
            throw FrameException("frame plaintext is not UTF-8", e)
        }
    }

    private data class Suite(
        val aad: ByteArray,
        val salt: ByteArray,
        val info: ByteArray,
    )
}

class FrameException(msg: String, cause: Throwable? = null) : Exception(msg, cause)
