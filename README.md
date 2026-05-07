# Montathir-android

Pronunciation: Montathir rhymes with "gear". Say it as `al-mun-ta-dhir`.

[![License: AGPL v3](https://img.shields.io/badge/License-AGPL_v3-blue.svg)](https://www.gnu.org/licenses/agpl-3.0)
[![License: PolyForm Small Business 1.0.0](https://img.shields.io/badge/License-PolyForm_Small_Business_1.0.0-green.svg)](https://polyformproject.org/licenses/small-business/1.0.0/)

> **Dual-licensed** — [AGPL-3.0-or-later](LICENSE) **or** [PolyForm Small
> Business 1.0.0](LICENSE-POLYFORM-SMALL-BUSINESS.md). The AGPL layer
> preserves source-sharing obligations for network use; the PolyForm
> layer preserves the commercial-use boundary for the project as
> shipped. F-Droid distributes only under AGPL-3.0+ (its FOSS-only
> requirement); the PolyForm option is selectable only on non-F-Droid
> builds (sideload or GitHub Releases). The app's first-launch welcome
> screen presents the choice and greys out PolyForm when the install
> came from F-Droid.

The architecture is split into a Go orchestrator, isolated Python
workers on desktop, and Android/iOS mobile clients that handle local
attestation and QR/text out-of-band handoff.

The Go server/node is user-owned or self-hosted by default. Montathir
ships the protocol, local controls, attestation primitives, and safe
defaults; it does not operate the user's restricted feeds, account
access, crypto-specific monitoring, or prediction-market content in the
baseline architecture. Public source release, public binaries,
local-only alerting, and user-owned server operation do not require KYC.

Reference Android receiver for the [Montathir attention-event protocol](
https://github.com/Montathir-io/Montathir). Validates inbound
`Montathir.event/v1` envelopes and rings a true OS-level alarm
(`AlarmManager` + `USAGE_ALARM` + fullscreen lock-screen Activity)
when `trigger_alarm: true`.

## Works without Google Play Services

This app has **zero** dependencies on `com.google.android.gms`,
`com.google.firebase`, `com.google.android.play`, or `com.google.mlkit`.
Verified at build time by `./gradlew :app:checkNoGoogleServices`,
which fails the build if any such artifact lands on the runtime
classpath. Suitable for GrapheneOS, LineageOS without GApps, /e/OS,
Volla OS, F-Droid-only installs, or any other de-Googled Android
environment.

The transport layer is push-relay-agnostic: ntfy (FOSS, available on
F-Droid) is the documented default; UnifiedPush is supported via its
own re-broadcast adapter; you can write a 50-line adapter for any
other push transport that doesn't require GMS.

## Features

- **True alarm-clock UX** — sound looped via MediaPlayer with
  `USAGE_ALARM`, foreground service holding a wake lock, fullscreen
  Activity over the lock screen. DND-bypass via the dedicated
  notification channel (operator enables on first run).
- **Signal-agnostic** — the load-bearing receiver is the canonical
  `com.montathir.android.RING` BroadcastReceiver. Source adapters for ntfy
  (via `io.heckel.ntfy.USER_ACTION`) and (future) UnifiedPush re-fire
  the canonical broadcast. Anyone can integrate a new push transport
  by writing a small re-broadcast adapter.
- **HMAC-signed** — every envelope's signature is verified against the
  shared key paired during setup (`Montathir init` / `Montathir-cve init`
  prints the pairing payload). Unsigned or wrongly-signed envelopes
  are silently dropped.
- **Per-category notification channels** — non-alarm events land in
  category-specific channels (security / outage / milestone / info /
  other) so the operator can configure each independently in Android
  settings.
- **Local jurisdiction attestation for regulated callbacks** —
  operators can declare an `action_blocked_in` jurisdiction list per
  category, then opt specific function/action ids into that check with
  `needs_jurisdiction_actions`. The receiver only runs this check for
  the `crypto` and `prediction_market` categories. The built-in
  `crypto_shim` and `prediction_market_shim` actions are always
  treated as jurisdiction-sensitive when one of those categories has
  `action_blocked_in`. The phone evaluates local SIM, mobile-network
  country, locale/language tags, timezone, local VPN transport state,
  best-effort WireGuard/OpenVPN interface hints, system proxy settings,
  and an MTU-below-1500 tunnel hint only on Wi-Fi/Ethernet.
  The rule is high-confidence for jurisdiction: ambiguous region
  signals do not become a blocked-region match, and one jurisdiction
  is not mistaken for another because of a single IP, language,
  timezone, tunnel, proxy, or cellular-MTU hint. When the region is
  uncertain and a VPN/tunnel/proxy hint is present, the action is held
  for a local retry. Denied operator actions are greyed out and
  disabled; the alarm can still be stopped.
- **Replay-window enforcement** — envelopes older than 5 minutes or
  more than 1 minute in the future are rejected.
- **Nonce dedup** — duplicate envelopes (same nonce within 1 hour) are
  dropped.

## Install

### F-Droid (recommended)

```
F-Droid → Search "Montathir Alarm" → Install
```

(F-Droid metadata under `metadata/` will be live once published.)

### Build from source

Prerequisites:

- JDK 21 (`sudo dnf install -y java-21-openjdk-devel` on Fedora)
- Android SDK with platform `android-34` and build-tools `34.0.0`
  (`sdkmanager 'platform-tools' 'platforms;android-34' 'build-tools;34.0.0'`)
- `ANDROID_HOME` exported

```sh
git clone https://github.com/Montathir-io/Montathir-android
cd Montathir-android
./gradlew assembleRelease
# APK lands at app/build/outputs/apk/release/app-release-unsigned.apk
# Sign + zipalign per Android's docs to get a publishable APK.
```

## Pair with a signal source

The signal-source side (`Montathir` CLI or `Montathir-cve init`) prints a
pairing JSON payload like:

```json
{
  "version": 1,
  "push_url": "https://ntfy.sh/abc123",
  "hmac_key": "<64 hex chars>",
  "label": "my-host",
  "categories": [
    {
      "id": "crypto",
      "label": "Crypto",
      "restricted_in": ["DZ"],
      "action_blocked_in": ["DZ"],
      "needs_jurisdiction_actions": ["crypto_shim"],
      "restriction_reasons": {
        "DZ": "Virtual currency actions are unavailable in Algeria."
      }
    }
  ]
}
```

Open Montathir Alarm on the phone → paste the payload into the Settings
field → tap **Pair**. The app stores the URL + HMAC key in
EncryptedSharedPreferences and starts listening for events.

Push transports carry only an encrypted wrapper:

```json
{"payload":"<base64url encrypted frame>"}
```

The signed `Montathir.event/v1` envelope lives inside that ciphertext.
Do not set ntfy titles, tags, priority, actions, attachments, or click
metadata for Montathir pushes; the Android receiver rejects those fields
because they would put alert metadata back into the relay layer.

When an alarm received through ntfy is handled, the receiver sends a
best-effort `DELETE` to the ntfy sequence backing that message. Senders
should publish with a stable ntfy sequence ID when possible; otherwise
the receiver falls back to the ntfy message ID.

## Threat model

- The HMAC key is the only secret on the device. Stored in
  `EncryptedSharedPreferences` (AES-256-GCM, hardware-backed when
  available). The transport encryption key is derived from it with
  HKDF-SHA256.
- Push relays see only topic/time/IP/ciphertext-size transport
  metadata. The envelope itself is encrypted end-to-end as a single
  `payload` value before it reaches ntfy or UnifiedPush.
- Auto-backup + device-transfer disabled — operator MUST re-pair on a
  new device. (See `app/src/main/res/xml/data_extraction_rules.xml`.)
- Non-https callback URLs are rejected by both `Envelope.fromJson`
  validation and `CallbackPoster`.
- The receiver process holds no other secrets and makes no network
  requests except outbound HTTPS POST to the operator-configured
  callback URL when the user taps Snooze/Acknowledge or another
  operator-defined action.
- Regulated callback checks are local-only from the operator's
  perspective. The app never sends a jurisdiction attestation, score,
  denial reason, blocked/legal status, or alternate denial callback to
  the operator or callback URL. If the local gate denies an action, no
  callback POST is sent, which is indistinguishable from the user not
  choosing that action.
- Jurisdiction attestation is opt-in per function/action and limited
  to the `crypto` and `prediction_market` categories. A category with
  `action_blocked_in` does not run the attestation unless the tapped
  action id appears in `needs_jurisdiction_actions` or in the built-in
  sensitive-action list. The current built-in entries are
  `crypto_shim` and `prediction_market_shim`.
- Jurisdiction matching is point-based. A configured blocked
  jurisdiction must reach 100 local points before an action is treated
  as unavailable: SIM country is 100; mobile-network country is 70 and
  needs 30 points of same-region local corroboration. Public-IP
  country observations can be scored when an explicit regional-check
  flow supplies them, but alarm display and callback taps do not run a
  network lookup by themselves. Timezone, locale country, and
  BCP-47 language region share one capped 30-point corroboration
  bucket, so language or timezone alone cannot block. If a different
  SIM country is present, it suppresses weaker hints for the blocked
  region.
- Tunnel/proxy retry is scored separately from jurisdiction. Android
  VPN transport is 100 points, WireGuard/OpenVPN interface evidence is
  90, system HTTP/SOCKS proxy settings are 80, a generic tunnel
  interface is 60, and MTU below 1500 is 30 only on Wi-Fi/Ethernet.
  The retry threshold is 30, but it is evaluated only after no blocked
  jurisdiction reached 100 and no clear non-blocked jurisdiction
  reached 100.
- VPN connection attestation is local-only and fail-open. Android
  exposes whether the active network is a VPN; WireGuard/OpenVPN
  recognition is a best-effort hint from local interface names such as
  `wg0`, `tun0`, or OpenVPN-named adapters. If those checks are
  inconclusive, an active-network MTU below 1500 is treated as a
  tunnel hint only on Wi-Fi or Ethernet, because cellular networks can
  legitimately run below 1500. A tunnel hint is never a jurisdiction
  match and cannot create a blocked-region decision by itself; it only
  asks for a local retry when the jurisdiction result is otherwise
  uncertain.
- Public-IP lookups are not run silently from the alarm screen or the
  callback path. If an explicit regional-check flow uses one, it must
  use a fixed HTTPS GET with no request body, no query string, and no
  headers carrying SIM, locale, timezone, VPN, category, action,
  operator, blocked/legal status, or user data. If the lookup is
  unavailable or inconclusive, the gate fails open.

## Architecture

```
ntfy push → ntfy app → broadcast(io.heckel.ntfy.USER_ACTION)
                          ↓
            NtfyBroadcastReceiver re-broadcasts as RING
                          ↓
            RingReceiver:
              - decrypt transport payload
              - parse envelope (Montathir.event/v1)
              - verify HMAC + replay window + nonce dedup
              - dispatch
                ↓
        ╭───────┴───────╮
        ↓               ↓
    trigger_alarm     trigger_alarm
       =true            =false
        ↓               ↓
   AlarmService    NotificationDispatcher
   - foreground    - per-category channel
   - USAGE_ALARM   - tap → source_url
   - wake lock
   - fullscreen
   AlarmActivity
        ↓
   user taps Snooze / Ack
        ↓
   local jurisdiction gate
     - denied: no callback POST
     - allowed: continue
        ↓
   CallbackPoster.fire(callback_url)
   stops AlarmService
```

## Testing

```sh
./gradlew test
```

Robolectric tests in `app/src/test/java/com/montathir/android/` cover:

- Envelope parsing + validation (every required field, length caps,
  https-only URLs, regex constraints).
- Canonical-JSON byte-exact match against the Python helper library's
  golden output (cross-implementation contract from
  `INTEROP.md` §4).
- HMAC signature round-trip (sign → verify) + signature-mismatch
  rejection.
- Replay-window: too-old + far-future envelopes both rejected.
- Forward-compat: unknown extra fields ignored, unknown enum values
  graceful-degraded.

## License

AGPL-3.0+. See [LICENSE](LICENSE). Forks and modifications must
publish source — including network-use derivatives.

## Status

Ships against `Montathir.event/v1`. Future protocol versions will be
additive where possible; breaking changes get the 12-month deprecation
window per `INTEROP.md` §5.
