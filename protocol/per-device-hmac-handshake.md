# Per-device HMAC handshake (Android + iOS + macOS + Windows + Linux)

## Context

Today the pairing payload (QR / paste) carries the raw HMAC key in the clear:

```
{version:1, push_url, hmac_key:<hex>, label}
```

Anyone who photographs the QR has the shared secret forever. The user's ask: derive the per-device HMAC key via a handshake so the key never touches the wire, and tolerate a passive eavesdropper. "Like WhatsApp" — i.e., per-device identity backed by hardware-bound keys, key established by exchange not by transmission. Library-first; no hand-rolled crypto.

Outcome we want: each paired device has its own HMAC key, derived during enrollment, never sent in either direction. The QR carries the *operator's identity public key* and a single-use bootstrap token — both fine to leak (pubkey is public; bootstrap token is one-shot and auth-bound).

## Design — Authenticated key exchange via libsodium

### Wire protocol (`pairing v2`)

**Pairing payload (QR):**
```
{ version: 2,
  push_url,
  enroll_url,                  // new: operator HTTP endpoint
  operator_kx_pub: <32B b64>,  // operator's long-term X25519 key (libsodium kx)
  bootstrap_token: <24B b64>,  // single-use, server-side TTL ~10 min
  label }
```

**Pairing payload (QR) — final v2 shape:**
```
{ version: 2,
  push_url,
  enroll_url,
  operator_kem_pub:  <32B b64>,  // operator's HPKE recipient X25519 key
  operator_sign_pub: <32B b64>,  // operator's Ed25519 envelope-signing PUBLIC key
  bootstrap_token:   <24B b64>,  // single-use, hard-bound to expiry below
  expires_at:        <RFC3339>,  // hard expiry, default now+60s, max now+5min
  label }
```

**QR is ephemeral by construction.** Default `expires_at` is 60 seconds from generation, max 5 minutes (operator-configurable for slow-pairing scenarios — accessibility, hand-typing, dim screens). The expiry is server-enforced AND device-pre-checked: a device that scans an expired QR refuses to even POST, displaying "QR has expired (issued at \<T1\>, expired at \<T2\>). Ask operator for a fresh one." The operator's `Montathir-cli pair` command shows a live countdown and auto-rotates if the user re-displays without scanning.

**Enrollment (single POST):**

```
POST {enroll_url}/v2/enroll
Content-Type: application/octet-stream
Body: HPKE-Auth-mode-seal(
  recipient_pub  = operator_kem_pub,
  sender_priv    = device_kx_priv,           // device's static X25519 (hardware-bound where possible)
  info           = "Montathir/v2/enroll/req",
  associated_data = bootstrap_token,
  plaintext      = canonical_json({
      device_kx_pub: <32B b64>,              // device's static pub (binds device identity)
      bootstrap_token,                       // bound to AAD; rejects swapped tokens
      device_label,
      app_version,
      platform: "android" | "ios" | "macos" | "windows" | "linux",
      hardware_tier: "strongbox" | "tee" | "se" | "tpm" | "software"
  }))
```

Operator processing — **two-phase commit with grace-window contention detection**:
1. `bootstrap_token` exists AND `now < expires_at` → otherwise return **410 Gone** with body `{reason: "expired", expired_at: <T2>}` (NOT opaque — the device must show this loudly so the user knows to ask for a fresh QR).
2. HPKE-open with `operator_kem_priv`. Failure (wrong sender_priv, wrong AAD, tampered ciphertext) → 400 with body `{reason: "decrypt_failed"}` and a high-severity audit event (this means someone POSTed to the enrollment endpoint with malformed crypto — either a buggy client or an attacker probing).
3. Decrypted `bootstrap_token` matches the URL-supplied one → otherwise 400 + audit (token-mismatch is an active-attack signal).
4. **Stage** the enrollment under the token (CAS: `token_state: unused → staged-by-<device_kx_pub>`). If CAS fails because the token is already `staged` or `committed`, this is a contention event — see step 7.
5. Wait `GRACE_WINDOW_MS` (default 5000 ms) for any second enrollment attempt on the same token.
6. If no second attempt arrives during the grace window: CAS `staged → committed`, then sign + return the delegation (steps below).
7. **If a second attempt DOES arrive during the grace window** (or any time before `expires_at`): both attempts are aborted. CAS `staged → contested`. Both devices receive **409 Conflict** with body `{reason: "contested", first_seen_at: <T>, total_attempts: <N>}` plus a hardware-signed counter-signature so the device can't be tricked by a fake-409 from a passive MITM. Operator emits a **CRITICAL** audit event AND pushes a notification to every already-paired device on this operator: "QR pairing collision detected at \<T\>. The QR you generated was used by two parties within \<5s\>. Verify the device you intended to pair is still in your possession; generate a fresh QR before retrying." Token is permanently burned even though no enrollment succeeded.
8. Operator's hardware-resident Ed25519 signing key signs the **device delegation**:
   - `delegation = ed25519_sign(sk = operator_sign_priv, msg = canonical_json({device_kx_pub, paired_at, label, valid_until, enrollment_token_used: <hash(bootstrap_token)>}))`
9. Operator persists `(device_kx_pub → label, paired_at, hardware_tier_reported, delegation)` in the active-devices list. **No symmetric secret is stored.**

**Why two-phase + grace window:** if the operator commits on first-arrival (no grace), an attacker who races and wins gets a delegation immediately and the legitimate device just sees "409 — already used." That's loud, but the attacker is now silently paired. With the grace window, ANY second arrival within 5s of the first — regardless of which is legit — abort BOTH and force a fresh QR. The cost is 5 seconds of pairing latency in the happy path; the gain is that an attacker who races the legit user **cannot get paired without the legit user knowing** (the legit user's device also sees the 409 and the same alert text). The grace window is short enough that human-pace attacks (someone manually scanning a photographed QR seconds later) are caught; it does not protect against a sub-5s automated race, but in that scenario both devices fail loudly and the user sees something is wrong on their device too.

Operator response:
```
200 OK
Body: HPKE-Auth-mode-seal(
  recipient_pub  = device_kx_pub,
  sender_priv    = operator_kem_priv,
  info           = "Montathir/v2/enroll/resp",
  associated_data = bootstrap_token,
  plaintext      = canonical_json({
      delegation:           <signed-delegation b64>,
      operator_sign_pub:    <32B b64>,                  // echo for pinning verification
      server_timestamp,
      banner_for_user:      "<localized text or null>"  // operator-provided welcome / disclosure text
  }))
```

Device processing — **every failure is loud, no silent retries**:
1. HPKE-open with its own `device_kx_priv`. Failure → **full-screen modal**: "Operator response could not be verified. This may indicate a man-in-the-middle attack on your enrollment. Do NOT retry on this network. Reference: \<guid\>." (Never silently retry — silent retry on HPKE failure would mask an active attacker who is replacing operator responses.)
2. Verify `operator_sign_pub` in the response matches the QR-pinned value byte-for-byte. Mismatch → **full-screen modal**: "The operator's signing key in the response does NOT match the QR. This is a strong indicator of an active attack. Abort. Reference: \<guid\>."
3. Verify the delegation: `ed25519_verify(operator_sign_pub, canonical_json({device_kx_pub, paired_at, label, valid_until, enrollment_token_used: <hash>}), delegation)`. Failure → **full-screen modal** (same shape as step 2).
4. Branch on HTTP status of the operator response:
   - **200 OK** → persist `operator_sign_pub`, delegation, pairing metadata. Show "Pairing complete with \<label\>".
   - **410 Gone** (token expired) → modal: "This QR code expired \<duration\> ago. Ask the operator for a fresh one. Reference: \<guid\>."
   - **409 Conflict** (contention detected) → modal with red alarm icon: "**Pairing failed: QR collision.** Your QR code was used by another device within seconds of you scanning it. This may mean someone photographed your QR and tried to pair their own device. **Do NOT retry with this QR.** Generate a fresh one and verify the device you're pairing is in your possession. Reference: \<guid\>." Verify the operator's counter-signature on the 409 body before showing the modal (so a passive MITM cannot fake a contention message to scare the user off a legit pairing).
   - **400 Bad Request** (decrypt or token mismatch) → modal: "Operator rejected the enrollment as malformed. This may indicate tampering. Reference: \<guid\>."
   - **5xx / network error** → retry-with-backoff up to 3 times, then modal: "Cannot reach operator at \<URL\>. Check the address or your network. Reference: \<guid\>."
5. Persisted state on success: `operator_sign_pub`, the delegation, and the pairing metadata. **No HMAC key is stored, derived, or referenced.** Envelope verification from this point uses Ed25519 only.

**Already-paired devices receive contention notifications.** Step 7 of operator processing pushes a high-severity envelope (signed normally with the operator's Ed25519 key, so devices verify it via the standard path) to every device on the operator's active list when a contention is detected. The envelope category is `pairing_contention` (new envelope type, treated by every receiver as severity=NOW with full-screen modal): "Pairing collision detected at \<T\>. A QR you generated was used by two parties simultaneously. If you only intended to pair one device, the other attempt was likely an attacker. Inspect your active-devices list with `Montathir-cli devices` and unpair anything you don't recognize."

The HPKE exchange is purely for transport confidentiality of the enrollment metadata (so a passive observer cannot link `device_kx_pub` to `bootstrap_token` to operator identity). The trust anchor is the QR-delivered `operator_sign_pub`. The device's hardware-bound X25519 key is what makes the enrollment-time secrecy strong; the device's lack-of-any-symmetric-key is what makes runtime forgery impossible regardless of device compromise.

### Why this stops a passive eavesdropper

- The wire carries only `device_kx_pub`, `device_eph_pub`, `bootstrap_token`, and AEAD ciphertexts.
- `hmac_key` is the output of X25519 DH between two private keys, neither of which is on the wire.
- An observer would need to break X25519 to recover any key — equivalent to the security of every TLS 1.3 / Signal / WireGuard handshake.
- Forward secrecy from the ephemeral half: even if `operator_kx_priv` or `device_kx_priv` leaks later, past enrollment ciphertexts stay confidential.

### Why this resists active MITM

- `operator_kx_pub` is delivered out-of-band via QR (the photograph IS the trust anchor — same model as Signal's safety numbers, WhatsApp's QR pairing).
- `bootstrap_token` is single-use + AEAD-bound + atomic-CAS on the server, so an attacker who races the device gets one chance and either wins (and locks the legitimate device out, which the operator notices on next QR scan) or loses (and gets nothing).
- Device's static pubkey is pinned at first enrollment (TOFU); operator rejects subsequent enrollments for the same `device_kx_pub` unless the operator explicitly re-issues a token.

---

## Library picks

The Noise Protocol Framework would be the standard choice for this shape, but the survey shows all three Noise libraries have serious maintenance gaps (Python: dissononce/noiseprotocol last touched 2019–2020; Swift: no production-quality option). Per Library-First + Dependency-Rigor (active maintenance + security-critical-project pedigree), Noise loses the bake-off here.

**libsodium** wins on every axis: all three platforms have first-party-quality bindings, libsodium itself is depended on by Signal, WireGuard, Tor, ZeroMQ, and Matrix, and `crypto_kx` is a single documented call that does the X25519 + HKDF derivation. The remaining "protocol" is one AEAD seal per direction with a documented salt/info/AD construction — no novel state machine.

| Platform | Library | License | Pedigree |
|---|---|---|---|
| Python (`Montathir-core` or `Montathir-cli`) | **PyNaCl** | Apache-2.0 | Maintained by `pyca` (same group as `cryptography`); used by Mastodon, Matrix-Synapse, salt, certbot ecosystem. |
| Android (Kotlin) | **lazysodium-android** | MPL-2.0 ⚠️ | **License conflict — see below.** Alternative: **Tink** (`HybridEncrypt` HPKE primitive, Apache-2.0, already on classpath via `androidx.security`). |
| iOS (Swift) | **swift-sodium** | ISC | Maintained by Frank Denis (libsodium upstream author); first-party-quality. |

**License caveat — lazysodium-android is MPL-2.0**, which violates the project's "permissive only (MIT/BSD/Apache-2.0/ISC), compatible with both AGPL+ and PolyForm-SB" rule. Two acceptable resolutions:

- **(A) Use Google Tink's HPKE primitive on Android** (`HybridEncrypt`/`HybridDecrypt` with `DHKEM_X25519_HKDF_SHA256` + `HKDF_SHA256` + `CHACHA20_POLY1305`). Tink is Apache-2.0, already on the classpath, and HPKE (RFC 9180) gives the same authenticated-KEM construction — actually a better-spec'd standard than rolling our own KX wrapper. Slight protocol divergence from the libsodium-symmetric spec above, but every primitive is RFC-pinned. **Recommended.**
- **(B) Vendor libsodium directly via JNI** — Apache-2.0, but adds an NDK build step. Heavier.

Either way, **Python and iOS use libsodium via their permissively-licensed bindings; Android uses Tink HPKE.** The wire protocol becomes "HPKE single-shot" on the device→operator side instead of `crypto_kx`, which is actually cleaner: HPKE has a published RFC and Tink + pyca/cryptography + CryptoKit-on-iOS-via-`HPKE` (iOS 17+) all implement it.

**Revised primitive choice (final):** **HPKE (RFC 9180), mode = Auth, KEM = DHKEM(X25519, HKDF-SHA256), KDF = HKDF-SHA256, AEAD = ChaCha20-Poly1305.**

- Python: `cryptography>=42` has `HPKE` in `cryptography.hazmat.primitives.asymmetric.hpke`.
- Android: Tink `HybridEncrypt`/`HybridDecrypt` with the matching HPKE suite.
- iOS: `CryptoKit.HPKE` (iOS 17+ — the project floor is iOS 16, so either bump to iOS 17 or use `swift-crypto`'s HPKE backport which is Apache-2.0).

This collapses the design to "HPKE Auth-mode seal/open, twice (request and response)" — both sides authenticate via static keys, the bootstrap_token is the AAD that binds the exchange, and the derived `hmac_key` comes from a final HKDF over the HPKE exporter secret.

### Hardware-binding of the static private keys

| Platform | Storage | Notes |
|---|---|---|
| Android | Existing `EncryptedSharedPreferences` (Tink-backed; `MasterKey` already StrongBox-backed where the device supports it) for the X25519 private key. The HMAC key continues to live where it does today. Add `setRequestStrongBoxBacked(true)` to the `MasterKey.Builder` (best-effort; falls through to TEE on devices without StrongBox). |
| iOS | New `Settings.swift` field; private key wrapped via Keychain with `kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly` + `SecAccessControl(.privateKeyUsage, [.userPresence] optional)`. For Secure-Enclave-bound key, use `SecKeyCreateRandomKey` with `kSecAttrTokenIDSecureEnclave` (P256 only on SE; if X25519 hardware-binding required, fall back to Keychain non-SE). Document the SE/non-SE fork in the file header. |
| macOS | Same Keychain APIs as iOS (`SecKeyCreateRandomKey`, `SecAccessControl`); no Secure Enclave on Intel Macs (silently fall back to non-SE Keychain), Secure Enclave available on Apple Silicon and T2 Macs. Same Swift code path as iOS — platform fork is one runtime check (`SecureEnclave.isAvailable`). |
| Windows | OS-native: **DPAPI** (`CryptProtectData` / `CryptUnprotectData`) wrapping a file at `%APPDATA%\Montathir\keystore.bin`. DPAPI is per-user, machine-bound by default, and unwrapping requires the same Windows account on the same machine. Optional hardening: bind to TPM via NCrypt (CNG) `MS_PLATFORM_KEY_STORAGE_PROVIDER` for non-exportable storage. |
| Linux | OS-native: **Secret Service** (libsecret / DBus) — used by GNOME-Keyring, KWallet, KeePassXC. Falls back to `~/.config/Montathir/keystore.enc` encrypted with a passphrase-derived key (Argon2id) if no Secret Service is available (server / minimal-WM environments — common). |

`hmac_key` itself stays in the existing encrypted-prefs / Keychain slot — no behavioral change downstream of enrollment.

---

## Hardware-binding the verification path — chosen design

**Two changes ship together.** First, envelope authentication switches from HMAC-SHA256 to **Ed25519 signatures** at the protocol layer — this eliminates the on-device secret entirely, so the "nobody can steal the verification material" property holds structurally on every platform (there is literally nothing to extract from the device but a public key). Second, the per-device X25519 enrollment keypair (still load-bearing for the transport-confidentiality of the enrollment exchange) is **hardware-bound on a best-effort basis with loud disclosure** when the platform does not support it.

### Layer 1 — Envelope auth: HMAC → Ed25519 (mandatory wire-protocol bump)

| Side | Library | Notes |
|---|---|---|
| `Montathir-core` (Python signing) | `cryptography.hazmat.primitives.asymmetric.ed25519` | Same dep already added for HPKE — zero new packages. Envelope schema gets `version: 2` with `signature` field as 64-byte Ed25519 sig instead of 32-byte HMAC tag. v1 envelopes still verify for backward-compat. |
| Android (verify-only) | Tink `PublicKeyVerify` with `Ed25519PublicKeyManager`, OR `java.security.Signature.getInstance("Ed25519")` (API 33+, available since `minSdk = 33`) | Device only stores operator's 32-byte public key — no secret material. |
| iOS / macOS (verify-only) | `CryptoKit.Curve25519.Signing.PublicKey.isValidSignature(_:for:)` | First-party, no dep. Apple SE never enters this path because there is no secret to protect. |
| Rust desktop (verify-only) | `ed25519-dalek` (BSD-3, dalek-cryptography) | Used by Solana, Substrate, Zcash — strong security-critical-project pedigree. |

The operator's public key is delivered via the existing v2 pairing payload (one new field: `operator_sign_pub: <32B b64>`). Devices verify every envelope against this pinned key; rotation is a re-pairing event.

### Layer 2 — Operator signing key: best-effort hardware, loud disclosure on fallback

Operator host tries hardware in order, falls through on missing capability. **There is no refuse-to-start.** Every degradation surfaces a persistent, non-dismissible warning to the operator — the same pattern as the AI-translation banner.

| Tier | Mechanism | Banner text on operator UI / Montathir-cli startup |
|---|---|---|
| **1. Hardware token (best)** | YubiKey 5+ Ed25519 via OpenPGP applet (`python-gnupg` + smartcard) or PIV slot (YubiKey 5.7+); SoftHSM/YubiHSM/CloudHSM via PKCS#11 (`python-pkcs11`); TPM 2.0 via `python-tpm2-pytss`. Abstracted behind a `SigningBackend` interface. | *(no banner — this is the intended path)* |
| **2. OS keystore** | macOS Keychain / Windows DPAPI / Linux Secret Service. Key never appears on disk in cleartext, but extractable by anyone with the operator's user account. | "Your signing key is in the OS keystore, not a hardware token. **Anyone who logs into this user account can forge alerts to your devices.** Add a YubiKey or TPM to harden this. Reference: \<guid\>" |
| **3. Passphrase-encrypted file** | Argon2id-derived KEK over an on-disk file at `~/.config/Montathir/signing-key.enc`. | "Your signing key is in a passphrase-encrypted file. **Anyone with this file and your passphrase can forge alerts.** Add a YubiKey, TPM, or move to OS keystore to harden this. Reference: \<guid\>" |
| **4. Plaintext file (worst, opt-in only)** | `~/.config/Montathir/signing-key.bin` mode 0600. Only entered via `--signing-key-plaintext-i-understand-the-risk` flag. | "**WARNING — UNSAFE:** Your signing key is on disk in cleartext. Anyone with read access to this file (root, backup processes, malware) can forge alerts. This mode is for testing only. Reference: \<guid\>" |

Refuse-to-start only on tier-4 without the explicit acknowledgement flag. Every tier emits the banner on every cli/server startup AND in the audit log on every signing operation; the banner does not become dismissible just because the operator has read it once.

### Layer 3 — Device enrollment X25519 keypair: best-effort hardware, loud disclosure on fallback

Same principle on the device. The X25519 keypair used during enrollment HPKE is hardware-bound where the platform supports it, software-stored with a banner where it doesn't.

| Platform | Tier | Mechanism | Banner if degraded |
|---|---|---|---|
| **Android** | StrongBox | `KeyGenParameterSpec` + `setIsStrongBoxBacked(true)` + `KEY_ALGORITHM_XDH` (X25519, API 33+) | *(none — supported on most Pixel 3+ and recent Samsung/Xiaomi flagships)* |
| **Android** | TEE | StrongBox unavailable; fall back to TEE (`setIsStrongBoxBacked(false)`) | "Your device's enrollment key is in TEE, not StrongBox. Hardware extraction is harder but not impossible. Reference: \<guid\>" *(low-urgency banner in Settings, not blocking)* |
| **Android** | Software | Pre-API-33 path or no Keystore (shouldn't happen on minSdk 33) | refuse-to-start path; this is structural, not user-config |
| **iOS / macOS Apple Silicon** | Secure Enclave | P-256 keypair in SE (X25519 not supported in SE; use SE P-256 for the KEK protecting the X25519 key in Keychain) | *(none on Apple Silicon)* |
| **macOS Intel** | Software-only | T2 chip on some 2018-2020 Intel Macs has SE; pre-T2 Macs have nothing | "Your Mac has no Secure Enclave. The enrollment key is encrypted in the login keychain only. Reference: \<guid\>" |
| **iOS jailbroken** | Software (forced) | Detect jailbreak; SE wrapping is no longer trustworthy | "Jailbreak detected. Hardware key protection is bypassed. Verification still works but the enrollment key is exposed. Reference: \<guid\>" |
| **Windows** | TPM 2.0 | NCrypt CNG with `MS_PLATFORM_KEY_STORAGE_PROVIDER` | *(none if TPM 2.0 present)* |
| **Windows** | DPAPI fallback | No TPM (rare on Win11) | "No TPM detected. Enrollment key is DPAPI-encrypted only — extractable by anyone with your Windows password. Reference: \<guid\>" |
| **Linux** | TPM 2.0 | `tss-esapi` crate via Parsec abstraction | *(none if TPM 2.0 present)* |
| **Linux** | Secret Service | No TPM, GNOME-Keyring / KWallet present | "No TPM detected. Enrollment key is in the desktop keyring — extractable by any process running as your user. Reference: \<guid\>" |
| **Linux** | Passphrase file | No TPM, no Secret Service (server / minimal env) | "No TPM, no keyring. Enrollment key is in a passphrase-encrypted file. Anyone with the file and your passphrase can decrypt past enrollment exchanges (no forgery — Ed25519 still protects that). Reference: \<guid\>" |

### Why this composition works

- **Forgery resistance is structural, not best-effort.** Because envelope auth is Ed25519, the device has no secret that, if stolen, would let an attacker forge alerts. The "you cannot steal the verification material" property holds on every platform regardless of what tier the device is on, because there is no verification material to steal — only the operator's public key, which is public.
- **Transport confidentiality of past enrollments is best-effort.** The X25519 enrollment key is what protects the *contents* of the enrollment exchange (the device's identity, the operator's response). If that key is software-only on the device, an attacker who steals the disk image can decrypt past enrollment payloads — but they still cannot forge alerts going forward, because forgery requires the operator's signing key, not the device's enrollment key.
- **The operator-side fallback is the larger blast radius.** A compromised operator host with a software-stored signing key DOES allow forgery, hence the louder banner and the explicit acknowledgement flag for tier 4. The CLI prompts the operator at first-run with a brief explainer of each tier.

### Degraded-mode disclosure rule (general)

This pattern — best-effort with loud disclosure — applies wherever the security floor depends on environmental capability the operator/user cannot universally guarantee: hardware tokens, TPM presence, SE presence, jailbreak/root status. The shape is always: try the best tier, fall through on missing capability, show a persistent banner naming the residual risk in plain terms ("anyone who X can Y"). Never silently degrade. Never refuse-to-start unless the only remaining tier is unambiguously unsafe (cleartext-on-disk for the operator signing key) AND the user has not opted in. The banner copy follows the existing AI-translation-banner template: red `errorContainer` styling, names the failure mode in plain language, ends with a Reference GUID for support correlation.

This rule does not apply to wire-protocol invariants (TLS 1.3 minimum, MD5 ban, memory-safety ban, no-exceptional-access-paths) — those are code-write rules, not environmental forks.

---

## Critical files

### Android
- `app/src/main/java/com/montathir/android/model/Settings.kt` — add `kxStaticPrivateKey`, `kxStaticPublicKey`, `pairingVersion`; bump MasterKey to request StrongBox.
- `app/src/main/java/com/montathir/android/model/PairingPayload.kt` *(new)* — strict parser for v2 payload; v1 path stays unchanged for compatibility.
- `app/src/main/java/com/montathir/android/network/EnrollmentClient.kt` *(new)* — Tink `HybridEncrypt`/`HybridDecrypt` HPKE seal/open; reuses TLS 1.3 + hybrid-PQ socket factory from `CallbackPoster.TlsHardenedSocketFactory`.
- `app/src/main/java/com/montathir/android/ui/QrScannerActivity.kt` + `WelcomeActivity.kt` + `SettingsActivity.kt` — branch on `version` field; v2 triggers the enrollment flow before persisting.
- `gradle/libs.versions.toml` — bump `tink` to a version with HPKE (≥1.13).

### iOS
- `Sources/MontathirAlarm/Models/Settings.swift` — mirror of the Android changes; new fields for KX keypair.
- `Sources/MontathirAlarm/Models/PairingPayload.swift` *(new)* — strict v2 parser.
- `Sources/MontathirAlarm/Network/EnrollmentClient.swift` *(new)* — HPKE via `CryptoKit.HPKE` (iOS 17+) or `swift-crypto`'s HPKE (Apache-2.0, iOS 16-compatible).
- `Sources/MontathirAlarm/Network/CallbackPoster.swift` — no change yet (callback signing is a separate follow-up).
- `Package.swift` — add `swift-crypto` if staying on iOS 16; otherwise iOS 17 floor and use `CryptoKit` directly.

### macOS

Extend the iOS Swift Package — `Package.swift` adds `.macOS(.v13)` alongside `.iOS(.v16)`. Same `Sources/MontathirAlarm/*` code, with two platform forks:

- `Models/Settings.swift` — Keychain access groups differ (macOS uses keychain-access-groups entitlement); `SecureEnclave.isAvailable` runtime check covers the Intel-Mac fork.
- `Network/PushSubscriber.swift` *(new for macOS)* — replaces ntfy-iOS-app integration with a direct WebSocket subscriber to the operator's ntfy server (`wss://server/topic/json`), since macOS doesn't have an ntfy bridge app the way Android/iOS do. Background socket maintained by a `LaunchAgent` plist for autostart.
- UI: SwiftUI menu-bar app (`MenuBarExtra`, macOS 13+) — minimal: status, "View paired operator", "Re-pair", "Quit". Alarm UI piggybacks on `UNUserNotificationCenter` critical alerts (requires entitlement) for screen-locked ringing.

No new dependencies beyond what iOS already adds (`swift-crypto` for HPKE if staying on iOS-16-floor).

### Windows + Linux (cross-platform desktop receiver) — **new repo `Montathir-desktop`**

**Recommended stack: Rust** (per CLAUDE.md memory-safety mandate, "Rust preferred"). One codebase, three platform builds via cargo.

| Concern | Crate | License | Pedigree |
|---|---|---|---|
| HPKE | `hpke` (RustCrypto) | MIT/Apache-2.0 | Used by Cloudflare for HPKE in production; RustCrypto org maintains constant-time implementations. |
| TLS 1.3 + hybrid PQ | `rustls` + `rustls-post-quantum` | Apache-2.0/ISC/MIT | Used by Cloudflare (`pingora`), AWS (`s2n-quic` integrates), Mozilla. |
| WebSocket subscribe (ntfy) | `tokio-tungstenite` | MIT | RustCrypto-adjacent maintainers; widely deployed. |
| Native notifications | `notify-rust` | MIT/Apache-2.0 | Cross-platform (XDG / Win RT Toast / NSUserNotification). |
| OS keychain | `keyring` | MIT/Apache-2.0 | Wraps DPAPI (Win) / Secret Service (Linux) / Keychain (macOS — unused on macOS since we use the Swift app there). |
| System tray + minimal UI | `tray-icon` + `egui` | MIT/Apache-2.0 | `egui` is used by `rerun.io`, `rust-analyzer` GUI. |
| JSON | `serde` + `serde_json` | MIT/Apache-2.0 | Universal Rust standard. |
| Audio (alarm sound) | `rodio` | Apache-2.0/MIT | Cross-platform PortAudio-style abstraction. |

Crate root carries `#![forbid(unsafe_code)]` per the CLAUDE.md Rust memory-safety rule. Any required `unsafe` (e.g., for `tray-icon`'s win32 calls) gets isolated to a single named module with explicit justification in the commit message.

**Push transport on desktop:** the operator already runs an ntfy server (or uses ntfy.sh). Desktop subscribes directly via `wss://server/topic/json`, no platform push integration. Reconnect-with-backoff on socket drop; resubscribe with `since=<last_message_id>` so envelopes that arrived during a disconnect are still verified and rung.

**Alarm UI on desktop:** windowed full-screen alarm activity on alarm trigger — `egui` window with `set_always_on_top(true)`, audio loop via `rodio`, system notification via `notify-rust` as a fallback for the user-locked-screen case. The desktop has no equivalent of Android's screen-lock + boot semantics, so the autostart story is per-platform: Windows `HKCU\...\Run` registry key, Linux XDG `autostart`, macOS LaunchAgent (for the Swift macOS app — Rust app not used there).

#### Alternative: Kotlin Compose Multiplatform Desktop

Same protocol code as `Montathir-android` (extract a `:shared-protocol` Kotlin module that compiles to Android + JVM Desktop). HPKE via Tink (already approved). Native notifications via `dorkbox/Notify`. OS keychain via JNA wrapping each platform's API. Tradeoff: bundles a JVM (~80 MB binary footprint vs Rust's ~15 MB), not memory-safe at the JVM-runtime level (the JVM itself is C++), but reuses 100% of the Android protocol code.

This is a real choice with no obviously dominant answer — see open question 4.

### Python (`Montathir-core` / `Montathir-cli`)
- `Montathir-core/src/Montathir/event.py` — no change to envelope signing.
- `Montathir-core/src/Montathir/enrollment.py` *(new)* — HPKE via `cryptography.hazmat.primitives.asymmetric.hpke`. Adds `cryptography>=42` to `Montathir-core` requirements (departure from stdlib-only stance — see open question).
- `Montathir-cli/src/Montathir_cli/cli.py` — `pair` subcommand emits v2 payload (operator KX pub + bootstrap token), prints enroll URL.
- `Montathir-cli/src/Montathir_cli/enroll_server.py` *(new)* — small HTTPS handler (stdlib `http.server` + `ssl`) for `/v2/enroll`. CSP-strict, single endpoint, fail-closed.

---

## Plan-Mode audits — REDONE for the final design (Ed25519 + best-effort hardware + ephemeral QR + bilateral loud failure)

### 1. Security audit
- **Wire confidentiality of enrollment:** HPKE Auth-mode (RFC 9180) protects the enrollment exchange. Passive observer sees only ephemeral KEM outputs + AEAD ciphertext + the operator's KEM public key (already public via QR).
- **Forgery resistance at runtime:** Ed25519 envelope auth. **No symmetric secret exists on any device** — there is nothing extractable that would let an attacker forge envelopes. A jailbroken / rooted / disk-imaged device yields only the operator's public key (public by definition) and the operator-signed delegation (which only proves *this device* was paired — not signing capability). The "even with hardware access, you can't forge" property holds structurally on every platform.
- **Active MITM during enrollment:** out-of-band QR delivery of `operator_sign_pub` AND `operator_kem_pub` is the trust anchor. Step 2 of device processing pins both bytes from the QR; any mismatch in the response triggers the full-screen modal with no retry path.
- **Replay of enrollment:** `bootstrap_token` is single-use AND short-lived (60s default). Two-phase commit with 5s grace window means even a sub-second race does not silently win.
- **Race attacks (the photographed-QR threat model):** addressed by the bilateral loud-failure rule — both contending parties get 409 + hardware-signed counter-sig, all already-paired devices get a NOW-severity push, operator gets CRITICAL audit. Token is burned even though no enrollment succeeded. An attacker with a photographed QR cannot silently pair; the legit user always learns.
- **Sub-5s automated race attacks:** if both attempts arrive in the grace window, BOTH are rejected. The attacker still cannot win silently. The cost is the legit user must re-issue a QR (60s of operator time), which is acceptable.
- **Ephemeral QR vs operator-recovery scenarios:** TTL is short by default (60s), bounded above (5 min for accessibility / hand-typing). Re-display of an expired QR is a no-op; the operator's CLI auto-rotates. The operator's signing key is never embedded in the QR itself — only public material — so QR theft never compromises forgery capability.
- **Operator-side blast radius if signing key is compromised:** a stolen operator signing key allows full envelope forgery against all paired devices. This is the largest single-point-of-failure in the design. Mitigated by hardware-binding the signing key (best-effort with loud disclosure on fallback). The plaintext-key tier requires explicit `Montathir_PLAINTEXT_SIGNING_KEY_I_UNDERSTAND_THE_RISK=1` env var — never silent. Rotation procedure: operator generates a new signing key, signs a `key_rotation` envelope with the old key referencing the new pubkey, every device re-pins on receipt.
- **Bootstrap-token brute-force:** 24 random bytes (192 bits). Infeasible to enumerate. CSPRNG-sourced (`secrets.token_bytes(24)` per CLAUDE.md crypto-RNG rule).
- **Endpoint enumeration on `/v2/enroll`:** distinct status codes per failure class (400 / 409 / 410) are a deliberate trade — the device-side loud-failure requirement requires the device to know *why* it failed in order to display the right modal text. The token itself is the secret; revealing usage state to a token-holder is not an oracle leak. Unauthenticated probes (no token in URL) get 404. Bad-token probes get 410 (expired-or-unknown collapsed into one — does not distinguish "never-existed" from "expired") so an attacker cannot enumerate which tokens were ever issued.
- **Audit completeness:** every enrollment attempt (success, expired, contested, decrypt-failed, token-mismatch, server-error) emits an audit event with GUID. Contention events are CRITICAL severity. Operator-side degraded-tier startup emits a `signing_backend_degraded` audit on every server boot — not just first boot.
- **Logging hygiene:** Ed25519 private key bytes never logged anywhere. Bootstrap_token is logged only as `sha256(token)[:16]` for correlation. HPKE keys never logged. Banner text contains only the operator's *public* identifiers (label, tier name).

### 2. CLAUDE.md audit
- *Threat-model posture (every peer is malicious):* operator treats every enrollment POST as hostile (strict parser, contention-aware, hardware-signed contention response). Device treats every operator response as hostile until HPKE-open AND pinned-pubkey-match AND delegation-verify all succeed. Bilateral loud-failure rule means a compromised peer cannot achieve a silent outcome.
- *Compatibility requirement:* v1 envelopes (HMAC) still verify for pre-migration paired devices. v2 envelopes (Ed25519) are opt-in via the v2 pairing flow. Existing v1-paired devices keep working until they re-pair.
- *Smartphone usability:* the user-visible happy path is unchanged (scan QR → tap accept → "Pairing complete"). The new-and-loud parts only fire on actual problems (expired QR, contention, MITM signal). Modals are full-screen with bilingual text per the existing AI-locale rules; banners follow the AI-translation-banner template (errorContainer, persistent, Reference GUID).
- *Library-First:* every primitive is library-backed. Ed25519 via CryptoKit (Apple) / Tink + java.security (Android, API 33+) / cryptography (Python) / ed25519-dalek (Rust). HPKE via CryptoKit / Tink / cryptography / hpke crate. Hardware abstraction via OS APIs (StrongBox, SE, TPM 2.0 via tss-esapi, DPAPI, Secret Service). Zero hand-rolled crypto.
- *Dependency-Rigor:* every new dep is on the security-critical-project transitive graph. ed25519-dalek used by Solana / Substrate / Zcash. tss-esapi by Parsec / CNCF. cryptography already approved.
- *Atomic operations:* bootstrap_token state machine (`unused → staged → committed | contested`) uses CAS at every transition. Two-phase commit ensures no partially-committed enrollment. Crash mid-enroll: stage row times out at expires_at and is garbage-collected; no half-paired device.
- *Logging hygiene:* see security audit above.
- *Fail-closed at trust boundaries, fail-soft elsewhere:* every cryptographic failure on the device is full-screen modal + no silent retry (auth/integrity = trust boundary). Network errors get 3-retry backoff (network = non-trust, transient). Distinction is explicit in device step 4.
- *Atomic operations mandate:* delegation persistence on device is `tmpfile + rename` so a crash mid-write doesn't leave a half-written delegation.
- *No exceptional access paths:* `/v2/enroll` is one route, decorated by signing-backend availability check; no debug-skip flags; no env-var bypass on the enrollment side. Operator's degraded-tier disclosure does NOT bypass the auth boundary — it just changes which tier holds the signing key.
- *Login-page silence:* not applicable (no login page in the receiver apps).
- *No internal state in user-visible text:* modal text names user-readable causes ("QR collision", "operator signing key mismatch") — never internal field names, file paths, or HPKE/Ed25519 jargon. Reference GUID is the only opaque token surfaced.
- *Co-fate check on monitoring:* the `pairing_contention` notification flows over the SAME push channel that paired devices use for normal envelopes. If that push channel is broken, the contention alert is delayed — same failure mode as the alarm channel itself. Mitigated by queueing the alert and replaying on reconnect (named in the bilateral-loud-failure rule). The operator-side audit log is independent of the device push channel, so the operator sees contention even if devices are unreachable.
- *Solo-dev structural residual risk:* operator-side hardware key requirement is best-effort because solo-dev operators may not all have YubiKeys. The disclosure-on-fallback design preserves the maximum-security posture for users who have hardware while not turning the project into a "you must buy a YubiKey to use this" gate.
- *Team-mode delta:* if Montathir gains multi-operator deployments, the contention notification must also flow to the OTHER operators' devices, not just the issuing operator's. Currently scoped to one-operator-per-deployment.
- *Atomic operations + Logging hygiene + Audit-content-server-side-only:* the device's persisted enrollment state is `(operator_sign_pub, delegation, label, paired_at, hardware_tier)`. None of this is reachable from the network; existing receivers don't expose any HTTP surface. Audit GUID-only on user-visible failure messages.

### 3. HRLR-gate-emphasized audit
| Path | Risk surface | Concrete attack prevented | Already covered upstream? | Library? | Verdict |
|---|---|---|---|---|---|
| Ed25519 sign on operator | Crypto misuse, key handling | Forgery of envelopes | Replaces HMAC entirely, which is structurally weaker | CryptoKit / Tink / pyca / dalek | **SHIP** |
| Ed25519 verify on every device | Crypto misuse | Acceptance of forged envelopes | n/a (this is the feature) | Same libs | **SHIP** |
| HPKE seal/open during enrollment | Crypto misuse | Passive recovery of enrollment metadata | No (v1 had no enrollment crypto at all — key was in QR) | CryptoKit / Tink / pyca / hpke crate | **SHIP** |
| Two-phase commit + grace window | Race window, TOCTOU | Silent attacker-wins-the-race during pairing | No | DB transaction primitive | **SHIP** |
| Hardware-token integration (operator) | New deps (yubikey/pkcs11/tpm2-pytss) | Software signing-key extraction | Best-effort hardening; no claim of upstream coverage | yubikey-manager + python-pkcs11 + tpm2-pytss (all maintained, security-critical-project pedigree via Parsec/CNCF) | **SHIP** with refuse-to-start only on cleartext-without-acknowledgement |
| Hardware-keystore integration (devices) | OS-API surface | Software extraction of enrollment key | Best-effort; falls through with disclosure | StrongBox / SE / TPM via OS APIs | **SHIP** |
| Bilateral contention notification | New envelope category, push semantics | Silent successful pairing by attacker | No | Existing envelope + push primitives | **SHIP** |
| Hardware-signed 409 response | Operator must sign rejection responses | Passive MITM faking-409 to scare off legit retry | No | Existing Ed25519 sign/verify | **SHIP** |
| Jailbreak detection (iOS) | Best-effort heuristic, defeatable | Implicit trust in SE on a jailbroken device | No (jailbreak detection is best-effort everywhere) | iOSSecuritySuite or hand-rolled list of known indicators | **SHIP** as best-effort + banner; not load-bearing |
| Tier-name in enrollment payload | Self-reported field, can be lied-about | Operator believes a fake tier | n/a (tier is informational, not load-bearing for security; the security comes from Ed25519, not the tier) | n/a | **SHIP** with explicit "self-reported, not attestable" comment |
| Banner / modal i18n | New strings in every locale | Banner unintelligible to non-English users | No (per CLAUDE.md i18n rules) | tr() helper, follow AI-locale rules | **SHIP** |

No path scores high-risk-low-reward. The gate passes.

**Cross-cutting note:** the elimination of the on-device symmetric secret REMOVES a high-risk surface from the v1 design (HMAC key materialized in app memory). This is a net attack-surface reduction even though new code lands. Ed25519 verify is a smaller and more-audited primitive than HMAC + HPKE-derived-key-import + per-platform-keystore-wrapping.

### 4. Adversarial review (steel-man)
- **Build-vs-buy:** Signal / WhatsApp use exactly this shape (public-key authenticated devices, ephemeral QR, contention detection in some forms). We're using IETF-standard primitives (RFC 8032 Ed25519, RFC 9180 HPKE) with first-party library implementations on every target. The "buy" answer IS the standard.
- **Known failure mode we're hand-waving #1 — Push-channel reliability for contention notifications.** If a paired device is offline at the moment of contention, it sees the alert only on next reconnect. An attacker who races could silently use the won-pair window to send forged content — except they can't, because they don't have the operator's signing key. The worst they can do is *receive* envelopes meant for the legit user (still bad — privacy breach, but not the forgery scenario). Mitigated by queueing-and-replay; the legit user does eventually see the alert. Documented residual risk.
- **Known failure mode we're hand-waving #2 — Sub-5s automated race attack:** an attacker who can POST within milliseconds of the legit user *could* still win the CAS by being slightly faster (both stages get aborted). The cost is "no enrollment succeeds; both sides see contention modal." Acceptable — neither attacker nor legit user gets paired silently.
- **Known failure mode we're hand-waving #3 — Operator with cleartext signing key:** this tier exists because some users will need it (testing, CI, deployments without hardware). The acknowledgement env var is the only safeguard against accidental use. If the user sets the env var thoughtlessly, they have a forge-anything signing key in cleartext. Best mitigation: the banner mentions every tier by name in its disclosure text so the user knows what they downgraded from.
- **Fragile assumption #1:** the operator runs an enrollment endpoint at all. New requirement on operator infrastructure (`Montathir-server`). Documented in the resolved-decisions list.
- **Fragile assumption #2:** the device can determine its hardware tier at runtime. Android `KeyInfo.isInsideSecureHardware()` is reliable; iOS `SecureEnclave.isAvailable` is reliable; Windows TPM detection is reliable; Linux TPM detection works but is occasionally noisy on virtualized hosts. The tier-name field is self-reported and not security-load-bearing — even if a device lies, the security property (Ed25519, no on-device secret) holds.
- **Fragile assumption #3:** the contention grace window of 5 seconds is "tuned for human-pace racing attacks." A faster attacker still triggers contention but succeeds at causing both sides to abort — annoying for the legit user but not a forgery. Window is configurable per-deployment.

### 5. Cleverness self-rating
**Score: 5/10.** Higher than the original (4/10) because the contention-detection state machine and the hardware-signed 409 response add real protocol surface. Still well below the 7/10 redesign threshold:
- Ed25519 envelope auth is boring (it's just "verify a signature against a pinned key" — exactly how every modern protocol does it).
- HPKE for enrollment is boring (single-shot RFC 9180 Auth mode, two calls per side).
- The two-phase commit is the standard distributed-systems primitive (CAS + grace window + abort-on-second). Not novel.
- The hardware-signed 409 is the cleverest piece — using the operator's existing signing key to authenticate a rejection. But it's a one-line use of `ed25519_sign(...)` over a pre-defined message, not a novel construction.
- The bilateral notification is "send an envelope of a new type" — reuses every existing primitive.

The state-machine-on-the-server is the area to scrutinize most. Mitigation: the `unused → staged → committed | contested` machine is four states and three transitions, all visible in one function. Per the transparency-over-complexity rule, it should be provable correct in <30 seconds of review.

### 6. What did you almost build (final)
- **Noise XX (dissononce / noise-java / swift-libp2p-noise).** Rejected: all three libs fail Dependency-Rigor.
- **lazysodium-android.** Rejected: MPL-2.0 license.
- **HMAC-SHA256 with hardware-bound HMAC key per platform (Option A from the earlier draft).** Rejected: structurally impossible on Apple SE; would have required honest "iOS users have lower security" disclosure that the user wanted to avoid by going to the cleaner Ed25519 design.
- **Refuse-to-start when operator has no hardware token.** Rejected per user's call: best-effort + loud disclosure preserves usability without lying about the security floor.
- **Opaque-404 on every enrollment failure (per the original CLAUDE.md style for cross-role probing).** Rejected: bilateral loud-failure requires the device to know *why* it failed. The token-holder is by definition authorized to know token state; this is not an oracle leak. Opaque codes are kept for the unauthenticated-probe path (no token at all).
- **Skip the grace window and commit on first arrival.** Rejected: this loses the bilateral-loud-failure property — an attacker who wins by 1ms gets silently paired and the legit user just sees "already used, retry." With the grace window, ANY second arrival within 5s aborts both.
- **One-time-only contention notification (don't queue if devices offline).** Rejected: a paired device that misses the alert because it was offline is exactly the case where we'd silently lose the security property. Queue-and-replay on reconnect is mandatory.
- **Single-shot QR with no expiry (let the user invalidate manually).** Rejected: a user who generates a QR for a slow-pairing scenario and forgets about it leaves a permanent enrollment hole. 60s default + 5min max forces conscious time-bounded windows.
- **Per-device unique signing key on operator (rotate signing key per device-pair).** Considered for forward-secrecy on the signing axis. Rejected for v2 — adds significant operator-side key-management overhead. Schedule for v3 if the threat model demands it.
- **Wire-protocol attestation (operator demands signed attestation from the device's TEE proving the enrollment key really is hardware-resident).** Rejected for v2 — Android Key Attestation + iOS DeviceCheck would prevent the "device lies about its tier" failure mode but adds substantial cross-platform complexity. Tier reporting stays self-reported with a "not attestable" comment in the wire-protocol doc. Scheduled for a future hardening pass.

---

## CLAUDE.md additions (to apply after exiting plan mode)

The design above codifies several principles that should propagate into `CLAUDE.md` so future changes (in this repo and sibling repos) honor them. Each is phrased in the existing CLAUDE.md `MANDATORY` + `Why:` + `How to apply:` style.

1. **Degraded-mode disclosure (MANDATORY).** Where a security floor depends on environmental capability (hardware token, TPM, Secure Enclave, jailbreak/root status, OS keystore availability) the codebase MUST try the best tier, fall through gracefully on missing capability, and surface a persistent banner naming the residual risk in plain user-readable language. Never silently degrade. Never refuse-to-start unless the only remaining tier is unambiguously unsafe AND the user has not opted in. Banner copy follows the AI-translation-banner template (`errorContainer` styling, persistent, Reference GUID). Does NOT apply to wire-protocol invariants (TLS 1.3, MD5 ban, memory-safety) — those are code-write rules, not environmental forks. **Why:** environmental capability is a property the user often cannot control (no TPM in this laptop, no SE in this Intel Mac); refuse-to-start would punish users without making them more secure. Silent degradation is worse — it hides the loss of security from the user. The disclosure-banner pattern preserves the maximum-security posture for users who have the hardware while telling the truth to users who don't.

2. **No silent failure on pairing / enrollment / re-keying (MANDATORY).** Every cryptographic failure on the device side surfaces as a full-screen modal with a named cause (HPKE-fail, key-mismatch, token-expired, contention, server-error) and a Reference GUID. No "please retry" toast. No silent backoff loop on cryptographic failure. Network-only errors (5xx, timeout) get a bounded retry-with-backoff (3 attempts) before surfacing. Trust-boundary failures (HPKE-open, signature-verify, pinned-key mismatch) get ZERO silent retries. **Why:** silent retry on a cryptographic failure masks an active attacker who is replacing operator responses; the user must see the failure to know they are under attack. Trust-boundary failures are by definition adversarial signal, not transient noise.

3. **Bilateral loud-failure on contention / collision (MANDATORY).** When two parties attempt to use the same single-use credential (pairing token, enrollment ticket, recovery code), the system MUST: (a) reject BOTH attempts atomically, (b) burn the credential, (c) deliver a hardware-signed rejection to BOTH contending parties so a passive MITM cannot fake the rejection to discourage the legit retry, (d) push a CRITICAL audit event to the operator, (e) push a NOW-severity notification to every already-paired device on the same operator AND queue-and-replay it if the device is offline. **No party may be unaware of a contention.** **Why:** the dangerous failure mode is "attacker silently wins a race and pairs"; silent loss of the race by the legit user means the legit user does not know to investigate. Queue-and-replay prevents the silently-offline-during-contention edge case.

4. **Ephemeral single-use credentials by default (MANDATORY).** Pairing tokens, enrollment tickets, recovery codes, and any other single-use authentication credential MUST carry a hard `expires_at` field, default ≤60 seconds, max ≤5 minutes (configurable per-deployment within those bounds). Server-enforced AND device-pre-checked (the device refuses to even POST an expired credential). Re-display of an expired credential is a no-op; the issuer must explicitly re-issue. **Why:** unbounded-lifetime credentials accumulate as latent vulnerabilities — the user who generated one in 2025 and forgot about it has a forever-valid pairing hole. Short hard expiry forces conscious time-bounded windows.

5. **No symmetric authentication secrets on receiver devices (MANDATORY for v2 envelope auth).** Receiver devices (Android, iOS, macOS, desktop) MUST verify message authenticity via public-key signatures (Ed25519 in v2; future PQ schemes when libraries land), not symmetric MAC. The device's persisted authentication state is the operator's *public* key + an operator-signed delegation; no shared secret exists on the device. **Why:** structurally satisfies "even with hardware access, you cannot forge messages" on every platform — including platforms where hardware-bound symmetric keys are impossible (Apple Secure Enclave). Eliminates a high-risk surface (HMAC key materialized in app RAM at verify time) with a smaller and more-widely-audited primitive (Ed25519 verify).

6. **Operator signing keys: best-effort hardware, refuse-to-start only on cleartext-without-acknowledgement (MANDATORY for operator-side software).** Operator-side processes that hold long-term signing keys MUST attempt hardware-token / HSM / TPM / OS-keystore in order, fall through on missing capability, and surface a tier-named banner on every startup AND in the audit log on every signing operation. The cleartext-on-disk tier is the only refuse-to-start case, and only without explicit `*_I_UNDERSTAND_THE_RISK=1` env-var opt-in. **Why:** the operator-side signing key is the largest single-point-of-failure (its compromise allows full forgery). Hardware-binding it where possible is the strongest mitigation; loud disclosure where impossible is the second-strongest; silent operation on a software-stored key is the failure mode this rule prevents.

7. **Status-code transparency for token-holder failures (clarification to the existing opaque-404 rule).** The CLAUDE.md `cross-role probing returns 404 (opaque)` rule applies to *unauthenticated probes* and *cross-role enumeration attempts*. It does NOT apply to a request that already proves possession of a single-use credential — for those requests, the system MAY return distinct status codes per failure class (400 / 409 / 410) so the legit credential-holder knows *why* their attempt failed and can show the right modal text. Token-holder requests are by definition authorized to know token state; this is not an oracle leak. The opaque-404 path is reserved for the no-token / wrong-token-format case. **Why:** the bilateral loud-failure rule above requires devices to know failure causes to display correct modals; over-applying opacity to authenticated-by-token requests collapses the safety property.

These additions belong in `Montathir-android/CLAUDE.md` (the file that is in scope for this repo) AND should propagate to the sibling repos' CLAUDE.md files (`Montathir-core`, `Montathir-cli`, `Montathir-server`, `Montathir-ios`, `Montathir-desktop`) as those repos are touched. The Degraded-mode disclosure rule and the No-symmetric-secrets rule are project-wide; the others are receiver-side or operator-side specific but worth the cross-repo consistency.

---

## Verification

### Unit tests
- **Cross-platform contract test** — golden-bytes fixture file (`fixtures/enrollment_v2/`) with a fixed operator keypair, fixed device keypair, fixed ephemeral, fixed bootstrap token, and the expected enrollment ciphertext + derived HMAC key. Each platform's test must produce byte-identical output. (Same pattern as `EnvelopeTest.kt` for v1.)
- **Strict parser tests** — v2 payload rejects: wrong version, missing field, oversized field (>1KiB), unknown field, malformed b64, wrong-length pubkey.
- **Replay test** — second enroll with the same `bootstrap_token` returns 404.
- **Active-MITM test** — operator with WRONG `operator_kx_priv` cannot open the device's ciphertext (HPKE-open fails); operator with right key can.
- **Backwards-compat test** — v1 QR payloads still parse and pair correctly.

### Manual end-to-end
1. Operator: `Montathir-cli pair --version 2 --label "Test phone"` → prints v2 QR.
2. Android device: scan QR → consent dialog → tap accept → "Pairing complete" toast.
3. Android: confirm `Settings` shows the new pairing label and that `getString("hmac_key_hex")` returns a value that does NOT appear anywhere in the QR.
4. iOS: same flow, same assertion against Keychain.
5. Operator: send a normal alarm envelope. Both devices verify and ring.
6. Operator: `Montathir-cli pair-list` → shows the device pubkey + label (not the HMAC key).

### Regression locks
- `LocaleParityTest`-equivalent: `PairingV2WireContractTest` asserts the JSON field set + ordering; a future field addition that breaks Python/Kotlin/Swift parity fails the build.
- `tests/test_regression.py::TestNoHmacKeyOnWire` asserts that `Montathir-cli pair --version 2`'s emitted JSON does NOT contain any field whose name matches `hmac_key|hmac|secret|mac_key`.

---

## Resolved decisions

1. **Enrollment endpoint** lives in a **new repo `Montathir-server`**. Single-purpose HTTPS service hosting `/v2/enroll`. Stdlib `http.server` over `ssl.SSLContext` per CLAUDE.md (TLS 1.3 min, hybrid PQ best-effort). Strict parser, fail-closed, opaque 404s, audit GUID on every attempt.
2. **`Montathir-core` adds `cryptography>=42`** as its first runtime dep. Both HPKE (enrollment) and Ed25519 (envelope sign/verify) live in `Montathir-core/src/Montathir/`. Departure from stdlib-only stance, justified by Library-First.
3. **iOS 17 / macOS 14 floor.** Use built-in `CryptoKit.HPKE` and `CryptoKit.Curve25519.Signing`. Zero new deps.
4. **Desktop = Rust** for Windows + Linux. macOS uses the Swift app. Rust stack: `hpke` + `ed25519-dalek` + `rustls` + `tokio-tungstenite` + `notify-rust` + `keyring` + `tss-esapi` (TPM) + `tray-icon` + `egui` + `rodio`. `#![forbid(unsafe_code)]` at crate root.
5. **Envelope auth changes from HMAC-SHA256 to Ed25519** (envelope schema `version: 2`). v1 (HMAC) envelopes still verify for backward-compat with pre-migration paired devices. v2 envelopes carry a 64-byte Ed25519 signature over the canonical JSON, verified against the operator's pinned public key. **No symmetric secret on any device, ever.**
6. **Operator-side signing key: best-effort hardware, loud disclosure on fallback, never refuse-to-start** (except cleartext-on-disk without explicit `--i-understand-the-risk` flag). Backend tiers: hardware token (YubiKey/HSM/TPM) → OS keystore → passphrase-encrypted file → cleartext-acknowledged. Each tier below "hardware" emits a persistent banner on every CLI startup AND in the audit log on every signing op. Backend abstraction: `Montathir-server/src/Montathir_server/signing_backend.py` with one class per tier; pluggable via `Montathir_SIGNING_BACKEND` env var with auto-detect default.
7. **Device-side enrollment X25519 keypair: best-effort hardware, loud disclosure on fallback.** Per-platform tier table in the Hardware-binding section above. Banner UI follows the existing AI-translation-banner pattern (red `errorContainer`, persistent, includes Reference GUID).
8. **Degraded-mode disclosure rule** is the codified general principle: try the best tier, fall through gracefully, never silently degrade, always show a persistent banner naming the residual risk in plain user-readable language. Refuse-to-start is reserved for unambiguously-unsafe modes that the user has not explicitly opted into.
9. **QR is genuinely ephemeral.** Default TTL = 60 seconds, max 5 minutes. Hard `expires_at` field in the QR payload, server-enforced at every step AND device-pre-checked before POSTing. Operator CLI shows a live countdown and auto-rotates if not scanned in time. Re-displaying an expired QR is a no-op — operator must re-issue.
10. **No silent failure on enrollment, ever.** Two-phase commit on the operator (5-second grace window). Any contention — two devices using the same token within the window — aborts BOTH attempts, burns the token, and pushes a CRITICAL audit event AND a `pairing_contention` envelope to every already-paired device. The contending devices each receive a 409 with a hardware-signed counter-signature so a passive MITM cannot fake-409 a legitimate enrollment to discourage retry. Every device-side enrollment failure surfaces as a full-screen modal with named cause (HPKE-fail, key-mismatch, token-expired, contention, server-error) and a Reference GUID — no "please retry" toast that the user might miss, no silent backoff loop on cryptographic failure.

11. **Contention notifications are bilateral and total — every device involved or potentially affected gets a loud signal:**
    - **Both contending (newly-trying-to-pair) devices** receive **HTTP 409** with the hardware-signed contention payload → full-screen modal with red alarm icon. Neither attempt succeeds; both users see the same message; neither can be silently paired.
    - **Every already-paired device** on the same operator receives a `pairing_contention` envelope (severity = NOW, full-screen alarm UI, audible sound) so the operator's other devices know an enrollment collision happened on a QR the operator generated. The notification names the QR's `label`, the timestamp, and the count of contending devices, and instructs the user to inspect the operator's active-devices list.
    - **The operator's CLI / server-side dashboard** flashes a CRITICAL audit row + (if running interactively) prints a red banner: "PAIRING CONTENTION on QR \<label\> at \<T\>. Both attempts rejected. Generate a fresh QR if you still need to pair a device." The CRITICAL audit event includes both device fingerprints (hashed `device_kx_pub`s) so the operator can correlate to network logs if an investigation is needed.
    - **No party gets to be unaware.** The two contending parties cannot silently succeed (both 409); the existing paired devices cannot miss the event (push notification with NOW severity rings the alarm); the operator cannot miss the event (CRITICAL audit + interactive banner). If the push channel to a paired device is currently broken, the contention notification is queued and replayed on next reconnect — the device sees the alert as soon as it next boots / reconnects, with the original timestamp preserved.

## Updated Critical Files (delta from earlier section)

### `Montathir-core` additions
- `Montathir-core/src/Montathir/event.py` — envelope schema gains `version: 2` branch; signs/verifies via Ed25519. Old HMAC path stays for v1.
- `Montathir-core/src/Montathir/signing.py` *(new)* — abstract `SigningBackend` interface (`sign(msg) -> sig`, `public_key() -> bytes`, `tier_name() -> str`); used by `Montathir-server` and any operator tool that signs envelopes.

### `Montathir-server` (new repo)
- `signing_backend/yubikey.py` — `python-gnupg` + smartcard for OpenPGP-applet Ed25519, OR `ykman` + PIV slot for YubiKey 5.7+.
- `signing_backend/pkcs11.py` — `python-pkcs11` for SoftHSM / YubiHSM / CloudHSM Ed25519.
- `signing_backend/tpm2.py` — `tpm2-pytss` for TPM 2.0 Ed25519 (`TPM_ALG_ECDSA` curve `TPM_ECC_NIST_P256` is widely supported; Ed25519 in TPM is spec-defined but not all chips ship it — backend probes and falls through).
- `signing_backend/oskeystore.py` — `keyring` Python lib (cross-platform: Keychain / DPAPI / Secret Service).
- `signing_backend/passphrase.py` — Argon2id KDF + AES-256-GCM-wrapped Ed25519 key on disk.
- `signing_backend/plaintext.py` — file mode 0600, Ed25519 raw bytes; refuses to load without `Montathir_PLAINTEXT_SIGNING_KEY_I_UNDERSTAND_THE_RISK=1`.
- `app.py` — single `/v2/enroll` route; auto-detects signing backend on startup; banner emitted to stderr + audit log on every degraded-tier startup.

### Android additions
- `app/src/main/java/com/montathir/android/model/Envelope.kt` — add v2 verify path (`Signature.getInstance("Ed25519")`). Keep v1 HMAC path.
- `app/src/main/java/com/montathir/android/model/Settings.kt` — replace `hmacKeyHex` field with `operatorSignPub` (32B b64), `operatorDelegation` (signed bytes), `pairingVersion` (Int).
- `app/src/main/java/com/montathir/android/security/EnrollmentKey.kt` *(new)* — generates X25519 keypair via `KeyPairGenerator.getInstance("XDH", "AndroidKeyStore")` with `KeyGenParameterSpec` requesting StrongBox; reports `tier_name` for the enrollment payload.
- `app/src/main/java/com/montathir/android/ui/HardwareTierBanner.kt` *(new)* — persistent red banner shown in Settings when device is below StrongBox tier; localized via `tr()`.

### iOS / macOS additions
- `Sources/MontathirAlarm/Models/Envelope.swift` — v2 verify via `Curve25519.Signing.PublicKey.isValidSignature`.
- `Sources/MontathirAlarm/Security/EnrollmentKey.swift` *(new)* — SE-backed P-256 KEK protecting an X25519 keypair in Keychain (X25519 not directly SE-resident, P-256-wrapped); reports `tier_name`.
- `Sources/MontathirAlarm/UI/HardwareTierBanner.swift` *(new)* — SwiftUI banner; mirror of Android banner.
- Jailbreak detection: `Sources/MontathirAlarm/Security/Jailbreak.swift` *(new)* — best-effort heuristic check; on detect, sets device tier to "software" and fires the banner.

### Rust desktop additions
- `Montathir-desktop/src/security/enrollment_key.rs` — TPM 2.0 path via `tss-esapi` (Linux/Win); fallback to OS keychain via `keyring`; fallback to passphrase file. Reports `tier_name`.
- `Montathir-desktop/src/ui/hardware_banner.rs` — `egui` persistent banner widget, shown in main window header when below TPM tier.

## Updated Verification (delta)

- **Envelope v1↔v2 contract test** — golden fixtures for both versions; v2 fixture pins canonical-JSON bytes, Ed25519 signature, and operator pubkey. Cross-platform byte-identical assertion (Python / Kotlin / Swift / Rust).
- **Hardware-tier reporting test** — each platform's enrollment payload includes the correct `hardware_tier` string; matches what the operator persisted.
- **Banner-fires test** — Robolectric (Android) / Swift UI test (iOS) / `egui` test harness (Rust): banner widget appears when tier is below the platform's max, hidden when at max.
- **Operator-tier downgrade test** — start `Montathir-server` with each tier; assert correct banner text on stderr + audit row.
- **Plaintext-tier opt-in test** — `Montathir-server` refuses to load plaintext key without env-var; loads with env-var; emits the loudest banner.
- **No-symmetric-secret regression lock** — `tests/test_regression.py::TestNoHmacKeyOnDeviceV2` greps every v2-paired device's persisted state for any field whose name matches `hmac_key|secret|mac_key|shared_secret`. Fails if any v2 code path persists symmetric material.
