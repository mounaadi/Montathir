/*
 * SPDX-License-Identifier: AGPL-3.0-or-later OR PolyForm-Small-Business-1.0.0
 * Copyright (C) 2026 The Montathir project.
 */
package com.montathir.android.model

import android.content.Context
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import org.json.JSONArray
import org.json.JSONObject

/** App-side settings: per-source-app HMAC keys, push-relay URL the
 *  receiver uses for outbound snooze/ack callbacks, etc. Stored in
 *  EncryptedSharedPreferences (AES-256-GCM via AndroidX Security). */
class Settings(private val ctx: Context) {

    // Encrypted prefs hold actual secrets — HMAC key, push URL, pairing
    // label. Lazy because EncryptedSharedPreferences requires
    // AndroidKeyStore which JVM unit tests don't provide; everything
    // tested in unit tests goes through `licensePrefs` instead.
    private val prefs by lazy {
        val masterKey = MasterKey.Builder(ctx)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        EncryptedSharedPreferences.create(
            ctx,
            "Montathir-alarm-settings",
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }

    // License declaration is NOT a secret — it's a record of which set
    // of legal terms the operator agreed to. Stored in a regular,
    // unencrypted SharedPreferences so it's testable on the JVM
    // (Robolectric) and so we don't pretend to encrypt non-secrets.
    private val licensePrefs =
        ctx.getSharedPreferences("Montathir-alarm-license", Context.MODE_PRIVATE)

    var pushUrl: String?
        get() = prefs.getString("push_url", null)
        set(value) { prefs.edit().putString("push_url", value).apply() }

    /** HMAC shared key, hex-encoded for safe SharedPreferences storage. */
    var hmacKeyHex: String?
        get() = prefs.getString("hmac_key_hex", null)
        set(value) {
            val edit = prefs.edit()
            if (value.isNullOrBlank()) edit.remove("hmac_key_hex")
            else edit.putString("hmac_key_hex", value)
            edit.apply()
        }

    /** Per-source-app HMAC keys. New pairing payloads should use
     *  `apps: [{app_id, hmac_key, label?}, ...]` so each sending app
     *  has its own secret. The legacy top-level `hmac_key` remains as
     *  a compatibility fallback for existing operators. */
    var appHmacKeysJson: String?
        get() = prefs.getString("app_hmac_keys_json", null)
        set(value) {
            val edit = prefs.edit()
            if (value.isNullOrBlank()) edit.remove("app_hmac_keys_json")
            else edit.putString("app_hmac_keys_json", value)
            edit.apply()
        }

    var pairingLabel: String?
        get() = prefs.getString("label", null)
        set(value) { prefs.edit().putString("label", value).apply() }

    /** Operator's declared license for this deployment.
     *  One of LICENSE_AGPL or LICENSE_POLYFORM (see companion). */
    var declaredLicense: String?
        get() = licensePrefs.getString("declared_license", null)
        set(value) { licensePrefs.edit().putString("declared_license", value).apply() }

    /** RFC3339 timestamp the license was declared. */
    var licenseDeclaredAt: String?
        get() = licensePrefs.getString("license_declared_at", null)
        set(value) { licensePrefs.edit().putString("license_declared_at", value).apply() }

    /** User-chosen alarm tone URI (from the system ringtone picker,
     *  scoped to RingtoneManager.TYPE_ALARM). null = use the system
     *  default alarm tone (`RingtoneManager.getDefaultUri(TYPE_ALARM)`).
     *  Stored as a string to avoid taking a hard dep on Uri at the
     *  Settings layer; consumers parse with Uri.parse(). Lives in the
     *  unencrypted prefs (it's a system-ringtone URI, not a secret). */
    var alarmSoundUri: String?
        get() = licensePrefs.getString("alarm_sound_uri", null)
        set(value) {
            if (value.isNullOrBlank()) {
                licensePrefs.edit().remove("alarm_sound_uri").apply()
            } else {
                licensePrefs.edit().putString("alarm_sound_uri", value).apply()
            }
        }

    /** Event ID of the most recently fired UnifiedPush self-test. The
     *  receiver consumes envelopes whose event_id matches this value
     *  by marking ``unifiedPushVerified = true`` instead of broadcasting
     *  RING — the round-trip proves the distributor delivers reliably. */
    var pendingSelfTestEventId: String?
        get() = licensePrefs.getString("up_pending_selftest_id", null)
        set(value) {
            if (value.isNullOrBlank()) {
                licensePrefs.edit().remove("up_pending_selftest_id").apply()
            } else {
                licensePrefs.edit().putString("up_pending_selftest_id", value).apply()
            }
        }

    /** True once the UnifiedPush registration has passed a round-trip
     *  self-test (we POSTed a signed envelope to the assigned endpoint
     *  and the distributor delivered it back to us within the timeout).
     *  Reset to false on each new registration / change-distributor. */
    var unifiedPushVerified: Boolean
        get() = licensePrefs.getBoolean("up_verified", false)
        set(value) { licensePrefs.edit().putBoolean("up_verified", value).apply() }

    /** UnifiedPush endpoint URL the active distributor assigned to this
     *  receiver, or null when not registered. The operator's signal
     *  source POSTs envelopes to this URL; the distributor delivers
     *  them to MontathirUnifiedPushReceiver, which re-broadcasts as
     *  the canonical RING intent. Lives in the unencrypted prefs
     *  because the URL is not a secret on its own — the HMAC key (in
     *  encrypted prefs) is what authenticates the envelope. */
    var unifiedPushEndpoint: String?
        get() = licensePrefs.getString("unifiedpush_endpoint", null)
        set(value) {
            if (value.isNullOrBlank()) {
                licensePrefs.edit().remove("unifiedpush_endpoint").apply()
            } else {
                licensePrefs.edit().putString("unifiedpush_endpoint", value).apply()
            }
        }

    /** When true (default), alarm subject/summary are hidden on the
     *  lock screen until the user authenticates (PIN/biometric). The
     *  alarm still rings + the screen wakes; only the descriptive
     *  content is gated behind the keyguard. Action buttons (Snooze /
     *  Ack / custom) ALWAYS require keyguard dismissal regardless of
     *  this setting — the toggle only governs CONTENT visibility, not
     *  ACTION authorization. The notification posted to the system
     *  shade also picks up VISIBILITY_PRIVATE when this is true so
     *  the lock-screen shade preview hides the body too. */
    var hideOnLockScreen: Boolean
        get() = licensePrefs.getBoolean("hide_on_lock_screen", true)
        set(value) { licensePrefs.edit().putBoolean("hide_on_lock_screen", value).apply() }

    /** Bilingual rendering mode for AI-translated locales. When true,
     *  every Text() rendered through the `tr()` helper shows the
     *  AI-translated string with the human-vetted verification-locale
     *  string stacked underneath in smaller secondary text. No effect
     *  when the active locale is human-vetted (it's already correct).
     *  Default true so the user always sees the verification line on
     *  first install of an AI-translated locale; the AI-consent dialog
     *  pre-checks the toggle to match this default but the user can
     *  uncheck it before applying. */
    var bilingualMode: Boolean
        get() = licensePrefs.getBoolean("bilingual_mode", true)
        set(value) { licensePrefs.edit().putBoolean("bilingual_mode", value).apply() }

    /** Visual theme mode. One of THEME_LIGHT, THEME_DARK, or THEME_OLED. */
    var themeMode: String
        get() = licensePrefs.getString("theme_mode", THEME_OLED) ?: THEME_OLED
        set(value) {
            val normalized = when (value) {
                THEME_LIGHT, THEME_DARK, THEME_OLED -> value
                else -> THEME_OLED
            }
            licensePrefs.edit().putString("theme_mode", normalized).apply()
        }

    /** Backward-compatible OLED accessor for older call sites. */
    var oledBlackMode: Boolean
        get() = themeMode == THEME_OLED
        set(value) { themeMode = if (value) THEME_OLED else THEME_DARK }

    /** When true, an alarm-class envelope (`trigger_alarm=true`)
     *  launches the full-screen `AlarmActivity` directly even when
     *  the phone's screen is already on, in addition to the standard
     *  full-screen-intent notification path that fires on a locked
     *  screen. Default false because Android's default behaviour for
     *  FSI on an unlocked screen is a heads-up notification (less
     *  intrusive); enabling this opts into a true alarm-clock-style
     *  takeover regardless of screen state.
     *
     *  Why off by default: a takeover that interrupts whatever the
     *  user is doing on an awake phone is genuinely intrusive, and
     *  the heads-up + alarm sound combination is usually loud enough
     *  to grab attention. Operators / users who depend on the alarm
     *  reaching them within seconds (medical, on-call) flip this on. */
    var fullScreenWhenScreenOn: Boolean
        get() = licensePrefs.getBoolean("full_screen_when_screen_on", false)
        set(value) {
            licensePrefs.edit().putBoolean("full_screen_when_screen_on", value).apply()
        }

    /** Master switch for the in-app direct-HTTP ntfy subscriber
     *  (`NtfyHttpSubscriber`). When true (default), the receiver
     *  maintains its own long-lived TLS 1.3 connection to
     *  `<pushUrl>/json` and processes envelopes directly — no
     *  external ntfy app required. When false, the legacy path
     *  (the F-Droid ntfy app's `USER_ACTION` broadcast) is the
     *  only ntfy ingress; the user is responsible for installing
     *  + configuring ntfy themselves.
     *
     *  Disabling this is the operator's manual override for two
     *  cases: (a) `pushUrl` is a UnifiedPush endpoint, not an ntfy
     *  topic — the subscriber would loop on 4xx responses, better
     *  to silence it; (b) battery / data is more constrained than
     *  alert latency. */
    var ntfyDirectEnabled: Boolean
        get() = licensePrefs.getBoolean("ntfy_direct_enabled", true)
        set(value) { licensePrefs.edit().putBoolean("ntfy_direct_enabled", value).apply() }

    /** Last-observed status of `NtfyHttpSubscriber` — surfaced in
     *  Settings so the operator can see whether the connection is
     *  healthy without scraping logcat. Written by the service,
     *  read by the UI. Free-form short string. */
    var ntfyDirectStatus: String?
        get() = licensePrefs.getString("ntfy_direct_status", null)
        set(value) {
            val edit = licensePrefs.edit()
            if (value.isNullOrBlank()) edit.remove("ntfy_direct_status")
            else edit.putString("ntfy_direct_status", value)
            edit.apply()
        }

    /** User-selected push channel option. This is a local UI choice:
     *  it does not change the signed envelope format and is not sent
     *  to the operator. It controls which Settings option is checked
     *  and whether the direct ntfy listener should be active. */
    var pushChannelChoice: String
        get() = licensePrefs.getString("push_channel_choice", null)
            ?: if (unifiedPushEndpoint.isNullOrBlank()) {
                PUSH_CHANNEL_NTFY
            } else {
                PUSH_CHANNEL_UNIFIED_PUSH
            }
        set(value) {
            val normalized = when (value) {
                PUSH_CHANNEL_NTFY, PUSH_CHANNEL_UNIFIED_PUSH -> value
                else -> PUSH_CHANNEL_NTFY
            }
            licensePrefs.edit().putString("push_channel_choice", normalized).apply()
            ntfyDirectEnabled = normalized == PUSH_CHANNEL_NTFY
        }

    /** User-enabled non-alarm internal notification channels.
     *  Alarm delivery is intentionally not part of this set: alarm
     *  envelopes must still ring even when ordinary notification
     *  categories are muted locally. */
    var enabledInternalChannels: Set<String>
        get() {
            val stored = licensePrefs.getStringSet("enabled_internal_channels", null)
                ?: return DEFAULT_ENABLED_INTERNAL_CHANNELS
            return stored.filterTo(mutableSetOf()) { it in DEFAULT_ENABLED_INTERNAL_CHANNELS }
        }
        set(value) {
            val normalized = value.filterTo(mutableSetOf()) {
                it in DEFAULT_ENABLED_INTERNAL_CHANNELS
            }
            licensePrefs.edit()
                .putStringSet("enabled_internal_channels", normalized)
                .apply()
        }

    fun isInternalChannelEnabled(channel: String): Boolean =
        channel in enabledInternalChannels

    fun setInternalChannelEnabled(channel: String, enabled: Boolean) {
        if (channel !in DEFAULT_ENABLED_INTERNAL_CHANNELS) return
        enabledInternalChannels = if (enabled) {
            enabledInternalChannels + channel
        } else {
            enabledInternalChannels - channel
        }
    }

    /** Operator-issued category definitions from the pairing payload's
     *  optional `categories` array. Persisted as the JSON-array text
     *  in encrypted prefs (same trust level as `pushUrl` / `hmacKeyHex`
     *  — it's pairing config, signed by the act of pairing rather than
     *  per-message). null/blank means the operator did not declare
     *  categories; the receiver renders no badges and grays nothing.
     *
     *  Per the client-side-only graying design, the user's region is
     *  NEVER serialized into this; the operator declares which regions
     *  flag each category, and the receiver compares against the
     *  device-local [effectiveRegion] at render time. */
    var categoriesJson: String?
        get() = prefs.getString("categories_json", null)
        set(value) {
            if (value.isNullOrBlank()) {
                prefs.edit().remove("categories_json").apply()
            } else {
                prefs.edit().putString("categories_json", value).apply()
            }
        }

    /** Parsed view over [categoriesJson]. Empty list when the operator
     *  did not declare categories or persisted state is malformed. */
    val categoryDefinitions: List<CategoryDefinition>
        get() = CategoryDefinition.parseList(categoriesJson)

    /** Find the operator's definition for an envelope's `category`
     *  field. Returns null when the operator did not declare this id
     *  (or did not declare categories at all); callers render a
     *  fallback badge with the raw string and no graying. */
    fun categoryDefinitionFor(envelopeCategory: String): CategoryDefinition? =
        categoryDefinitions.firstOrNull { it.id == envelopeCategory }

    /** User-controlled region used by the badge graying logic. Three
     *  states the UI surfaces:
     *
     *  - null  → use the system locale country (default)
     *  - ""    → "global" / no graying ever (user opted out)
     *  - "DZ", "FR", "MA", … → explicit two-letter ISO-3166-1 alpha-2
     *
     *  Stored unencrypted (it's not a secret; same disclosure level
     *  as the active locale, which the system itself reveals). */
    var regionOverride: String?
        get() = licensePrefs.getString("region_override", null)
        set(value) {
            val edit = licensePrefs.edit()
            if (value == null) {
                edit.remove("region_override")
            } else {
                edit.putString("region_override", value)
            }
            edit.apply()
        }

    /** Effective region for the badge-graying decision: explicit
     *  override if set (including the empty-string opt-out), otherwise
     *  the system locale's country. The empty string is the explicit
     *  signal "do not gray" — categories are rendered uniformly.
     *
     *  The graying check ([CategoryDefinition.isRestrictedIn]) treats
     *  the empty string as "no restrictions match," so the empty-
     *  string override naturally disables graying without a special
     *  case in the UI. */
    val effectiveRegion: String
        get() = regionOverride ?: java.util.Locale.getDefault().country

    val isLicenseDeclared: Boolean
        get() = !declaredLicense.isNullOrBlank()

    val isPaired: Boolean
        get() = !pushUrl.isNullOrBlank() && hmacKeyCandidates.isNotEmpty()

    /** Backward-compatible accessor: returns the first usable key.
     *  Prefer [hmacKeyCandidates] for receive paths so every app gets
     *  its own key instead of forcing all sources through one secret. */
    val hmacKeyBytes: ByteArray?
        get() = hmacKeyCandidates.firstOrNull()?.keyBytes

    val hmacKeyCandidates: List<HmacKeyCandidate>
        get() {
            val appKeys = AppHmacKey.parseList(appHmacKeysJson)
                .map { HmacKeyCandidate(it.appId, it.label, hexToBytes(it.keyHex)) }
            if (appKeys.isNotEmpty()) return appKeys
            return hmacKeyHex
                ?.let { listOf(HmacKeyCandidate(LEGACY_APP_ID, pairingLabel, hexToBytes(it))) }
                .orEmpty()
        }

    /** Apply a pairing payload from `Montathir init` / `Montathir-cve init`.
     *  Legacy format:
     *  `{"version":1,"push_url":"https://...","hmac_key":"hex","label":"..."}`
     *
     *  Per-app format:
     *  `{"version":1,"push_url":"https://...","apps":[{"app_id":"cve","hmac_key":"hex"}]}` */
    fun applyPairingPayload(json: String): PairingResult {
        val obj = try {
            JSONObject(json)
        } catch (e: Exception) {
            return PairingResult.Error("payload is not JSON: ${e.message}")
        }
        val v = obj.optInt("version", -1)
        if (v != 1) return PairingResult.Error("unsupported pairing version: $v")
        val url = obj.optString("push_url")
            .takeIf { it.isNotEmpty() && it.startsWith("https://") }
            ?: return PairingResult.Error("invalid push_url")
        val label = obj.optString("label").takeIf { it.isNotEmpty() }
        val appsArr = when {
            obj.has("apps") && obj.has("app_keys") ->
                return PairingResult.Error("use either apps or app_keys, not both")
            obj.has("apps") -> obj.optJSONArray("apps")
            obj.has("app_keys") -> obj.optJSONArray("app_keys")
            else -> null
        }
        val appKeys = if (appsArr != null) {
            AppHmacKey.parseFromPairingPayload(appsArr)
                ?: return PairingResult.Error("invalid apps key block")
        } else {
            emptyList()
        }
        val legacyKeyHex = if (appKeys.isEmpty()) {
            val keyHex = obj.optString("hmac_key").takeIf { it.matches(HEX_RE) }
                ?: return PairingResult.Error("invalid hmac_key (must be lowercase hex)")
            if (keyHex.length < MIN_HMAC_KEY_HEX_LEN) {
                return PairingResult.Error("hmac_key too short (>=16 bytes / 32 hex chars)")
            }
            keyHex
        } else {
            null
        }

        // Optional operator-issued category list. Absent → no badges
        // rendered (the receiver does not invent categories). Present
        // but malformed → fail-closed: reject the pairing rather than
        // strip out the bad block, so the operator notices and re-issues
        // a clean payload (per CLAUDE.md `Fail-Closed Mandate` —
        // pairing config is a trust boundary).
        val categoriesArr = obj.optJSONArray("categories")
        val categoriesPersist: String? = if (categoriesArr != null) {
            val parsed = CategoryDefinition.parseFromPairingPayload(categoriesArr)
                ?: return PairingResult.Error("invalid categories block")
            CategoryDefinition.toJsonString(parsed)
        } else null
        pushUrl = url
        hmacKeyHex = legacyKeyHex
        appHmacKeysJson = if (appKeys.isEmpty()) null else AppHmacKey.toJsonString(appKeys)
        pairingLabel = label
        categoriesJson = categoriesPersist
        // Kick the in-app direct-HTTP ntfy subscriber so the user
        // doesn't have to install a separate ntfy app for the route
        // to work. No-op if `ntfyDirectEnabled` is false (operator
        // opted out) or the URL turns out not to be ntfy-shaped
        // (the service self-stops on 4xx).
        com.montathir.android.sources.NtfyHttpSubscriber.ensureRunning(ctx)
        return PairingResult.Ok(label = label, pushUrl = url)
    }

    fun unpair() {
        com.montathir.android.sources.NtfyHttpSubscriber.stop(ctx)
        prefs.edit().clear().apply()
        licensePrefs.edit().clear().apply()
    }

    private fun hexToBytes(s: String): ByteArray {
        val out = ByteArray(s.length / 2)
        for (i in out.indices) {
            out[i] = ((Character.digit(s[2 * i], 16) shl 4)
                    + Character.digit(s[2 * i + 1], 16)).toByte()
        }
        return out
    }

    sealed class PairingResult {
        data class Ok(val label: String?, val pushUrl: String) : PairingResult()
        data class Error(val message: String) : PairingResult()
    }

    companion object {
        /** SPDX identifier — "AGPL-3.0-or-later". */
        const val LICENSE_AGPL = "AGPL-3.0-or-later"
        /** SPDX identifier — "PolyForm-Small-Business-1.0.0". */
        const val LICENSE_POLYFORM = "PolyForm-Small-Business-1.0.0"
        const val THEME_LIGHT = "light"
        const val THEME_DARK = "dark"
        const val THEME_OLED = "oled"
        const val PUSH_CHANNEL_NTFY = "ntfy"
        const val PUSH_CHANNEL_UNIFIED_PUSH = "unified_push"
        const val INTERNAL_CHANNEL_MILESTONE = "milestone"
        const val INTERNAL_CHANNEL_OUTAGE = "outage"
        const val INTERNAL_CHANNEL_SECURITY = "security"
        const val INTERNAL_CHANNEL_INFO = "info"
        const val INTERNAL_CHANNEL_OTHER = "other"
        val DEFAULT_ENABLED_INTERNAL_CHANNELS: Set<String> = setOf(
            INTERNAL_CHANNEL_MILESTONE,
            INTERNAL_CHANNEL_OUTAGE,
            INTERNAL_CHANNEL_SECURITY,
            INTERNAL_CHANNEL_INFO,
            INTERNAL_CHANNEL_OTHER,
        )
        const val LEGACY_APP_ID = "legacy"
        private const val MIN_HMAC_KEY_HEX_LEN = 32
        private val HEX_RE = Regex("^[0-9a-f]+$")

        fun internalChannelForEventCategory(category: String): String =
            when (category) {
                INTERNAL_CHANNEL_MILESTONE -> INTERNAL_CHANNEL_MILESTONE
                INTERNAL_CHANNEL_OUTAGE -> INTERNAL_CHANNEL_OUTAGE
                INTERNAL_CHANNEL_SECURITY -> INTERNAL_CHANNEL_SECURITY
                INTERNAL_CHANNEL_INFO -> INTERNAL_CHANNEL_INFO
                else -> INTERNAL_CHANNEL_OTHER
            }
    }
}

data class HmacKeyCandidate(
    val appId: String,
    val label: String?,
    val keyBytes: ByteArray,
)

data class AppHmacKey(
    val appId: String,
    val keyHex: String,
    val label: String?,
) {
    companion object {
        private const val MAX_APPS = 32
        private const val MAX_LABEL_LEN = 64
        private const val MIN_HMAC_KEY_HEX_LEN = 32
        private val APP_ID_RE = Regex("^[a-z0-9][a-z0-9_.-]{0,63}$")
        private val HEX_RE = Regex("^[0-9a-f]+$")

        fun parseList(json: String?): List<AppHmacKey> {
            if (json.isNullOrBlank()) return emptyList()
            return runCatching {
                parseArray(JSONArray(json), strict = false)
            }.getOrNull().orEmpty()
        }

        fun parseFromPairingPayload(arr: JSONArray): List<AppHmacKey>? =
            parseArray(arr, strict = true)

        fun toJsonString(keys: List<AppHmacKey>): String {
            val arr = JSONArray()
            for (key in keys) {
                val obj = JSONObject()
                obj.put("app_id", key.appId)
                obj.put("hmac_key", key.keyHex)
                key.label?.let { obj.put("label", it) }
                arr.put(obj)
            }
            return arr.toString()
        }

        private fun parseArray(arr: JSONArray, strict: Boolean): List<AppHmacKey>? {
            if (arr.length() == 0 || arr.length() > MAX_APPS) return null
            val out = mutableListOf<AppHmacKey>()
            val seen = mutableSetOf<String>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: return if (strict) null else out
                val parsed = parseOne(obj) ?: return if (strict) null else out
                if (!seen.add(parsed.appId)) return null
                out += parsed
            }
            return out.toList()
        }

        private fun parseOne(obj: JSONObject): AppHmacKey? {
            val appId = obj.optString("app_id").takeIf { APP_ID_RE.matches(it) }
                ?: return null
            val keyHex = obj.optString("hmac_key").takeIf { HEX_RE.matches(it) }
                ?: return null
            if (keyHex.length < MIN_HMAC_KEY_HEX_LEN || keyHex.length % 2 != 0) return null
            val label = obj.optString("label").takeIf { it.isNotEmpty() }?.let {
                if (it.length > MAX_LABEL_LEN || !isSafeLabel(it)) return null
                it
            }
            return AppHmacKey(appId = appId, keyHex = keyHex, label = label)
        }

        private fun isSafeLabel(s: String): Boolean {
            for (cp in s.codePoints()) {
                if (
                    cp < 0x20
                    || cp in 0x202A..0x202E
                    || cp in 0x2066..0x2069
                    || cp in 0x200B..0x200F
                    || cp == 0xFEFF
                ) return false
            }
            return true
        }
    }
}
