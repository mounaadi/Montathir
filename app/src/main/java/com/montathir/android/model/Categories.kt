/*
 * SPDX-License-Identifier: AGPL-3.0-or-later OR PolyForm-Small-Business-1.0.0
 * Copyright (C) 2026 The Montathir project.
 */
package com.montathir.android.model

import org.json.JSONArray
import org.json.JSONObject

/** Operator-issued category metadata, declared once in the pairing
 *  payload's optional `categories` array. The receiver renders alert
 *  badges using these definitions; the operator is the source of
 *  truth for which categories exist and which jurisdictions consider
 *  any of them legally restricted.
 *
 *  Shape (in the pairing JSON):
 *  ```
 *  "categories": [
 *    { "id": "crypto",  "label": "Crypto", "restricted_in": ["DZ"],
 *      "action_blocked_in": ["DZ"],
 *      "needs_jurisdiction_actions": ["crypto_shim"],
 *      "restriction_reasons": { "DZ": "Virtual currency restricted locally" } },
 *    { "id": "incident", "label": "Incident" },
 *    { "id": "news",     "label": "Market news" }
 *  ]
 *  ```
 *
 *  The receiver looks up [EventEnvelope.category] against the stored
 *  list to find the operator's display label and the operator's set
 *  of regions in which the category is legally fragile. The user's
 *  region is detected client-side ([Settings.effectiveRegion]); when
 *  the active region appears in [restrictedIn] for a category, the
 *  badge renders monochrome at reduced opacity to disclose the
 *  fragility honestly. The alarm itself is unaffected by
 *  `restricted_in` — graying is disclosure, not enforcement.
 *
 *  `action_blocked_in` is different: it can gate third-party action
 *  callbacks (the POSTs sent when the user taps an operator-defined
 *  action), but only for the crypto and prediction-market categories,
 *  and only for action ids listed in `needs_jurisdiction_actions` or
 *  in the receiver's built-in jurisdiction-action list. The check runs
 *  entirely on device against [JurisdictionAttestation], before any
 *  callback URL is contacted.
 *  Region matching is high-confidence: a configured jurisdiction only
 *  blocks when the local signals support that jurisdiction strongly.
 *  Ambiguous, missing, or contradictory region signals do not become
 *  a blocked-region match. If the region is uncertain and a local
 *  VPN/tunnel hint is present, the action is held for a local retry
 *  without telling the operator why no callback was sent. No
 *  jurisdiction attestation, score, reason, or legal/blocked status
 *  is serialized back to the operator.
 *
 *  [restrictedReasons] carries operator-supplied free text explaining
 *  WHY a region is restricted, keyed by ISO-3166-1 alpha-2 region
 *  code. Optional; absent or unmapped regions get no reason text.
 *  Reasons are operator copy and travel through verbatim — the
 *  receiver never localises them, since the operator is the only
 *  party that knows what is sensitive in their jurisdiction. Reasons
 *  are length-capped and bidi-stripped on parse, like every other
 *  operator-supplied user-facing string.
 *
 *  Per CLAUDE.md `Threat-model posture`: every input from the
 *  pairing payload is treated as untrusted. [tryParse] enforces
 *  shape, length caps, allowlisted character sets for ids, and
 *  ISO-3166-1 alpha-2 shape for region codes. Any malformed entry
 *  causes the whole `categories` block to be rejected (operator
 *  must re-issue a clean pairing payload), per the fail-closed
 *  default for pairing config.
 */
data class CategoryDefinition(
    val id: String,
    val label: String,
    val restrictedIn: Set<String>,
    val restrictedReasons: Map<String, String> = emptyMap(),
    val actionBlockedIn: Set<String> = emptySet(),
    val needsJurisdictionActions: Set<String> = emptySet(),
) {
    /** True when this category is flagged as legally fragile in
     *  [region] by the operator that issued the pairing. */
    fun isRestrictedIn(region: String): Boolean =
        region.isNotEmpty() && (region in restrictedIn || region in actionBlockedIn)

    fun requiresJurisdictionForAction(actionId: String): Boolean =
        id in JURISDICTION_CHECKED_CATEGORY_IDS &&
            actionBlockedIn.isNotEmpty() &&
            actionId in (needsJurisdictionActions + BUILT_IN_NEEDS_JURISDICTION_ACTIONS)

    /** Decision for third-party action callback POSTs on this
     *  category. Existing category definitions without an action
     *  policy preserve the old behavior (callbacks are allowed after
     *  envelope signature / keyguard checks). Even when a category
     *  has `action_blocked_in`, the attestation runs only for action
     *  ids tagged by [requiresJurisdictionForAction]. */
    fun thirdPartyApiDecision(
        actionId: String,
        attestation: JurisdictionAttestation,
    ): JurisdictionDecision {
        if (!requiresJurisdictionForAction(actionId)) {
            return JurisdictionDecision.Allowed
        }
        return when (val assessment = attestation.unlockAssessment(actionBlockedIn)) {
            is JurisdictionUnlockAssessment.Blocked -> JurisdictionDecision.Denied(
                reason = JurisdictionDenialReason.BLOCKED_REGION,
                observedRegions = attestation.regions,
                matchedRegions = assessment.matchedRegions,
            )
            JurisdictionUnlockAssessment.NeedsVpnDisabled -> JurisdictionDecision.Denied(
                reason = JurisdictionDenialReason.VPN_RETRY_REQUIRED,
                observedRegions = attestation.regions,
            )
            JurisdictionUnlockAssessment.Passed,
            JurisdictionUnlockAssessment.Inconclusive,
            JurisdictionUnlockAssessment.MockLocationDetected -> JurisdictionDecision.Allowed
        }
    }

    /** Operator-supplied reason for restricting this category in
     *  [region], or `null` when no reason was declared. The text is
     *  the operator's verbatim copy — never run through [tr]. */
    fun reasonFor(region: String): String? =
        restrictedReasons[region]?.takeIf { it.isNotEmpty() }

    companion object {
        const val MAX_LABEL_LEN = 32
        const val MAX_CATEGORIES = 32
        const val MAX_REASON_LEN = 256
        private val ID_RE = Regex("^[a-z0-9][a-z0-9_.-]{0,31}$")
        private val REGION_RE = Regex("^[A-Z]{2}$")

        /** Parse the persisted JSON-array string back into a list.
         *  Returns an empty list on null/blank/malformed input —
         *  callers degrade gracefully (no badges) rather than fail. */
        fun parseList(json: String?): List<CategoryDefinition> {
            if (json.isNullOrBlank()) return emptyList()
            return try {
                val arr = JSONArray(json)
                val out = mutableListOf<CategoryDefinition>()
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    tryParse(obj)?.let(out::add)
                }
                out.toList()
            } catch (_: Exception) {
                emptyList()
            }
        }

        /** Serialize a list to a stable JSON string for persistence. */
        fun toJsonString(defs: List<CategoryDefinition>): String {
            val arr = JSONArray()
            for (d in defs) {
                val obj = JSONObject()
                obj.put("id", d.id)
                obj.put("label", d.label)
                if (d.restrictedIn.isNotEmpty()) {
                    val regions = JSONArray()
                    // Sorted for byte-stable output.
                    for (r in d.restrictedIn.sorted()) regions.put(r)
                    obj.put("restricted_in", regions)
                }
                if (d.actionBlockedIn.isNotEmpty()) {
                    val regions = JSONArray()
                    for (r in d.actionBlockedIn.sorted()) regions.put(r)
                    obj.put("action_blocked_in", regions)
                }
                if (d.needsJurisdictionActions.isNotEmpty()) {
                    val actions = JSONArray()
                    for (a in d.needsJurisdictionActions.sorted()) actions.put(a)
                    obj.put("needs_jurisdiction_actions", actions)
                }
                if (d.restrictedReasons.isNotEmpty()) {
                    val reasons = JSONObject()
                    // Sorted region keys for byte-stable output —
                    // matches the ordering of the regions array above.
                    for (region in d.restrictedReasons.keys.sorted()) {
                        reasons.put(region, d.restrictedReasons[region])
                    }
                    obj.put("restriction_reasons", reasons)
                }
                arr.put(obj)
            }
            return arr.toString()
        }

        /** Strict-parse the `categories` array out of a fresh pairing
         *  payload. Returns null on ANY structural failure so the
         *  pairing flow can fail closed (the user retries with a clean
         *  payload from the operator). Distinct from [parseList],
         *  which is lenient about persisted state for forward-compat. */
        fun parseFromPairingPayload(arr: JSONArray): List<CategoryDefinition>? {
            if (arr.length() > MAX_CATEGORIES) return null
            val out = mutableListOf<CategoryDefinition>()
            val seenIds = mutableSetOf<String>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: return null
                val def = tryParse(obj) ?: return null
                if (!seenIds.add(def.id)) return null  // duplicate id
                out.add(def)
            }
            return out
        }

        private fun tryParse(obj: JSONObject): CategoryDefinition? {
            val id = obj.optString("id").takeIf { it.isNotEmpty() } ?: return null
            if (!ID_RE.matches(id)) return null
            val label = obj.optString("label").takeIf { it.isNotEmpty() } ?: return null
            if (label.length > MAX_LABEL_LEN) return null
            if (!isSafeUserFacingText(label)) return null
            val restricted = parseRegionSet(obj, "restricted_in") ?: return null
            val actionBlocked = parseRegionSet(obj, "action_blocked_in") ?: return null
            val needsJurisdictionActions =
                parseActionIdSet(obj, "needs_jurisdiction_actions") ?: return null
            // restriction_reasons is optional — when present, every
            // key must be a valid region code AND must appear in
            // restricted_in (a reason for a region we're not actually
            // restricting is incoherent and rejected fail-closed so
            // the operator notices the typo). Each value is bounded
            // and bidi-stripped, same as the label.
            val reasonsObj = obj.optJSONObject("restriction_reasons")
            val reasons: Map<String, String> = if (reasonsObj != null) {
                val m = mutableMapOf<String, String>()
                val keys = reasonsObj.keys()
                while (keys.hasNext()) {
                    val region = keys.next()
                    if (!REGION_RE.matches(region)) return null
                    if (region !in restricted) return null
                    val text = reasonsObj.optString(region)
                    if (text.isEmpty()) return null
                    if (text.length > MAX_REASON_LEN) return null
                    if (!isSafeUserFacingText(text)) return null
                    m[region] = text
                }
                m.toMap()
            } else emptyMap()
            return CategoryDefinition(
                id = id,
                label = label,
                restrictedIn = restricted,
                restrictedReasons = reasons,
                actionBlockedIn = actionBlocked,
                needsJurisdictionActions = needsJurisdictionActions,
            )
        }

        private fun parseRegionSet(obj: JSONObject, key: String): Set<String>? {
            if (!obj.has(key) || obj.isNull(key)) return emptySet()
            val arr = obj.optJSONArray(key) ?: return null
            val s = mutableSetOf<String>()
            for (j in 0 until arr.length()) {
                val code = arr.optString(j)
                if (!REGION_RE.matches(code)) return null
                s.add(code)
            }
            return s.toSet()
        }

        private fun parseActionIdSet(obj: JSONObject, key: String): Set<String>? {
            if (!obj.has(key) || obj.isNull(key)) return emptySet()
            val arr = obj.optJSONArray(key) ?: return null
            val s = mutableSetOf<String>()
            for (j in 0 until arr.length()) {
                val id = arr.optString(j)
                if (!ID_RE.matches(id)) return null
                s.add(id)
            }
            return s.toSet()
        }

        /** Reject control / bidi-override / zero-width chars in any
         *  operator-supplied user-facing string. Same primitive used
         *  on labels and on signed envelope content fields. Extracted
         *  so labels and reasons share one canonical implementation
         *  rather than two near-copies of the same loop. */
        private fun isSafeUserFacingText(s: String): Boolean {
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

        val JURISDICTION_CHECKED_CATEGORY_IDS: Set<String> =
            setOf("crypto", "prediction_market")

        val BUILT_IN_NEEDS_JURISDICTION_ACTIONS: Set<String> =
            setOf("crypto_shim", "prediction_market_shim")
    }
}
