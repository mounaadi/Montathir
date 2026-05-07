# Security policy

## Reporting a vulnerability

Email **security@<the maintainer's domain — set during repo
publication>**. Please don't open a public GitHub issue for security
reports.

You can expect:

- Initial response within 7 days
- Fix or mitigation plan within 30 days for high-severity issues
- Coordinated-disclosure timeline negotiated case-by-case

## Threat model (receiver-side)

Montathir-android is designed to remain safe under these assumptions:

1. **The push relay is semi-trusted.** It can see transport metadata
   such as topic, publish time, subscriber timing, IP addresses, and
   ciphertext size. It must not receive clear envelope metadata:
   event bodies are `{"payload":"..."}` encrypted end-to-end from the
   source to the receiver. The Android ntfy receivers drop messages
   that carry clear ntfy metadata such as title, tags, priority,
   click/action, or attachment fields.
   When an ntfy-backed alarm is handled, the receiver sends a
   best-effort `DELETE` for the message sequence to reduce client-side
   retention on the relay.
2. **The shared HMAC key is the only secret on the device.** Stored
   in `EncryptedSharedPreferences` (AES-256-GCM, hardware-backed when
   available). The transport AES-GCM key is derived from this shared
   key with HKDF-SHA256. A leaked key lets an attacker decrypt events
   and fire arbitrary events at the receiver, including ones with
   `trigger_alarm: true`.
   Mitigation: rotate via `Montathir.keyroll/v1` envelope from the source
   side.
3. **Auto-backup + device-transfer are disabled.** Operator must
   manually re-pair on a new device. Prevents accidentally syncing the
   HMAC key off-device via Google Drive or Quick Switch.
4. **Non-https callback URLs are refused** at envelope-parse time and
   again at HTTPS-POST time. Hard-line: receiver never makes a
   plaintext HTTP call.
5. **Replay window is enforced** — envelopes older than 5 minutes or
   more than 1 minute in the future are dropped silently.
6. **Nonce dedup** — duplicate envelopes (same nonce within 1 hour
   retention) are dropped silently. Prevents an attacker from re-
   broadcasting a captured envelope.
7. **The receiver makes one outbound HTTP request only:** the
   user-tapped callback URL on Snooze/Acknowledge. No telemetry, no
   crash reporting, no analytics.

## What Montathir-android is NOT designed to defend against

- A rooted / compromised Android device. If the kernel + ROM are
  hostile, the EncryptedSharedPreferences key can be read.
- A push-relay outage. Events are dropped at the relay; the receiver
  has no fallback channel. Operators concerned about this should
  configure a healthcheck on the source side (see Montathir-cve's
  `[healthcheck]` config).
- Shoulder-surfing the QR pairing payload. Pair in a private space.

## Cryptographic primitives

- **HMAC-SHA256** for envelope verification. Constant-time comparison
  via the canonical-JSON form.
- **AES-256-GCM** for end-to-end transport encryption. The relay sees
  only a single `payload` field whose value is a base64url frame
  containing version, nonce, ciphertext, and tag.
- **HKDF-SHA256** to derive the transport encryption key from the
  paired shared key under a protocol-specific context.
- **AES-256-GCM** for at-rest encryption of the HMAC key
  (`EncryptedSharedPreferences` via AndroidX Security, hardware-backed
  KeyStore when the device supports it).
- **TLS 1.2+** for outbound HTTPS POSTs (Android default; we don't
  pin certificates because the operator chooses any HTTPS endpoint).

## Disclosure history

(none yet)
