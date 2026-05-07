# Changelog

## [Unreleased]

### Changed

- **License posture**: switched from AGPL-3.0+ single-license to
  dual-license **AGPL-3.0-or-later OR PolyForm-Small-Business-1.0.0**.
  Operator picks one in the first-launch welcome screen; choice is
  recorded in EncryptedSharedPreferences, changeable later via
  Settings → License. F-Droid builds grey out the PolyForm option
  with explanatory banner (F-Droid distributes only under AGPL).
- All `.kt` SPDX headers updated to the dual-license expression.

### Added

- `WelcomeActivity` + Compose `WelcomeScreen`: first-launch license
  picker with full license text bundled as app assets
  (`assets/LICENSE-AGPL-3.0.txt`, `assets/LICENSE-POLYFORM-SMALL-BUSINESS.md`).
  Operator can read the verbatim license text in a modal sheet
  before picking.
- `BuildEnv.isInstalledFromFdroid()` for F-Droid-build detection.
- Settings UI: License section showing currently-declared license +
  Change License button that re-opens WelcomeActivity.
- `Settings.declaredLicense` + `Settings.licenseDeclaredAt` fields
  in EncryptedSharedPreferences.
- `:app:checkNoGoogleServices` Gradle task: fails the build if any
  `com.google.android.gms`, `com.google.firebase`,
  `com.google.android.play`, or `com.google.mlkit` artifact lands on
  the runtime classpath. Hooked into `:app:check` so it runs on
  every CI build. Verified clean at this commit.
- GitHub Actions CI workflow at `.github/workflows/ci.yml` running on
  ubuntu-latest with JDK 21 + Android SDK 34 — runs
  `checkNoGoogleServices`, `testDebugUnitTest`, `assembleDebug`, and
  `lintDebug`.

### Security / wire-protocol

- **Reject adversarial Unicode at parse time (cross-impl).** Every string
  field in the envelope rejects bidi-override (`U+202A`-`U+202E`), bidi
  isolates (`U+2066`-`U+2069`), zero-width chars (`U+200B`-`U+200F`), and
  BOM (`U+FEFF`). Symmetric with `Montathir-core` (Python) and
  `Montathir-ios` (Swift). Implemented in
  `Envelope.kt::rejectAdversarialUnicode`. New tests in `EnvelopeTest.kt`.

### Fixed

- `Envelope.kt::fromJsonObject` previously used `optString` / `optBoolean`
  permissive parsers that silently coerced JSON null/numbers to strings
  and ints to bools. Now uses strict `requireStringField` /
  `requireBooleanField` helpers with explicit type checks.
- Hand-rolled `constantTimeEquals` replaced with audited stdlib
  `MessageDigest.isEqual`.
- `parseRfc3339` no longer regex-rewrites the input; uses the modern
  `Instant.parse` then `OffsetDateTime.parse` fallback chain.
- `CallbackPoster` enforces TLS 1.3 minimum (was: TLS 1.2 default).
  Hybrid PQ named-group preference (`X25519MLKEM768`) attempted via
  reflection on JDK 21+ / Android API 35+, with graceful fallback on
  older versions. Redirect handler refuses every 3xx outright.
- F-Droid carve-out banner copy in `WelcomeActivity` now has explicit
  "Technical reason" / "Policy reason" / "Action" sub-blocks instead
  of a single mixed paragraph.

## [1.0.0] — 2026-04-30

### Added

- Initial AGPL-3.0+ release.
- Reference Kotlin implementation of `Montathir.event/v1` envelope parsing
  + HMAC-SHA256 signature verification + replay-window check + nonce
  dedup.
- End-to-end encrypted transport wrapper: relays receive only
  `{"payload":"..."}`; clear envelope metadata stays inside the
  ciphertext and ntfy title/tag/priority/action metadata is rejected.
- Best-effort ntfy message deletion after the user finishes an
  ntfy-backed alarm.
- Canonical broadcast receiver (`com.montathir.android.RING`) — the load-
  bearing interop point for any signal source.
- Source adapter for the F-Droid ntfy app (re-broadcasts
  `io.heckel.ntfy.USER_ACTION` as canonical RING).
- AlarmService: foreground service with `USAGE_ALARM` MediaPlayer
  loop + wake lock + fullscreen Activity launch.
- AlarmActivity: lock-screen-overlay fullscreen UI with operator-
  defined action buttons (Snooze / Ack).
- NotificationDispatcher: per-category channels (security / outage /
  milestone / info / other) for non-alarm events.
- Settings + SettingsActivity: paste-pair UX for the source's
  pairing payload, EncryptedSharedPreferences for key storage.
- BootCompletedReceiver: re-creates notification channels on boot.
- CallbackPoster: stdlib HTTPS POST for snooze/ack callbacks.
- Robolectric test suite covering envelope validation, canonical-JSON
  byte-exact cross-implementation match, signature round-trip, replay-
  window enforcement, and forward-compat field/enum semantics.
- Auto-backup + device-transfer rules excluding the encrypted settings
  store — operator must re-pair on a new device.
