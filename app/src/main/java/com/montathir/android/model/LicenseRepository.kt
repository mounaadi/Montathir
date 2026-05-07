/*
 * SPDX-License-Identifier: AGPL-3.0-or-later OR PolyForm-Small-Business-1.0.0
 * Copyright (C) 2026 The Montathir project.
 *
 * Licence-text loader with locale fallback.
 *
 * Per CLAUDE.md `Boundary 5a — License-text translation provenance`:
 *
 *   - Only the English text is legally binding. Translations exist for
 *     comprehension only. Every license has a guaranteed `en` asset.
 *
 *   - When a translation does not exist for the active locale, walk the
 *     fallback chain: <active> → <verificationLocale> → en. The chain
 *     mirrors the bilingual-rendering chain in `Locales.kt` so the user
 *     sees the same fallback shape they already learned from the UI.
 *
 *   - The repository never returns a "translated" string that is
 *     actually English. Callers ask for the English asset explicitly via
 *     `englishAsset(...)` and ask for the translated asset via
 *     `localizedAsset(...)`; if `localizedAsset(...)` returns
 *     `Translation.Missing`, the caller renders a placeholder, NOT the
 *     fallback content disguised as a translation. Callers that want to
 *     show a fallback can ask for it explicitly via
 *     `fallbackAsset(...)`.
 *
 * The resolver is asset-path-only — it does not load bytes. Reading
 * from `assets/` happens at the call site so this class stays a pure
 * function of (license, locale).
 */
package com.montathir.android.model

import android.content.Context

/** Stable IDs for the licenses this app ships. */
enum class LicenseId(val canonicalAsset: String) {
    AGPL_3_0(canonicalAsset = "agpl-3.0.txt"),
    POLYFORM_SMALL_BUSINESS_1_0_0(canonicalAsset = "polyform-sb-1.0.0.md"),
}

/** Outcome of asking for a localized translation. */
sealed class Translation {
    /** A translated asset exists at the given path. */
    data class Available(
        val assetPath: String,
        val tag: String,
        /**
         * True iff the translation is AI-generated (not human-vetted).
         * Per the `Default stance: AI until proven human` rule, this
         * is the default for any newly-added translation; flipping it
         * requires a named human reviewer in the commit log.
         */
        val isAiTranslated: Boolean,
    ) : Translation()

    /** No translation exists for the requested locale. The caller MUST
     *  render a placeholder rather than silently substituting a
     *  fallback as if it were the requested translation. */
    data object Missing : Translation()
}

object LicenseRepository {

    /** Asset path of the English (legally-binding) text for this
     *  license. Always present; if missing, the app build is broken
     *  and we want to crash loudly rather than render an empty tab. */
    fun englishAsset(license: LicenseId): String =
        "licenses/en/${license.canonicalAsset}"

    /**
     * Asset path of the translation for the given locale, or
     * `Translation.Missing` when no translation is shipped. Callers
     * that want a "best-effort" rendering walk the chain themselves
     * via `fallbackChain(...)` rather than letting this method
     * silently substitute.
     */
    fun localizedAsset(ctx: Context, license: LicenseId, tag: String): Translation {
        if (tag == "en") {
            // English is the binding text, not a translation.
            return Translation.Available(
                assetPath = englishAsset(license),
                tag = "en",
                isAiTranslated = false,
            )
        }
        val candidate = "licenses/$tag/${license.canonicalAsset}"
        return if (assetExists(ctx, candidate)) {
            // Default stance: AI until a human reviewer is named for
            // this license-locale pair. Mirrors the Locales.kt rule.
            // No license translation is currently human-verified, so
            // every non-en path is AI.
            val isAi = !isHumanVerified(license, tag)
            Translation.Available(candidate, tag, isAiTranslated = isAi)
        } else {
            Translation.Missing
        }
    }

    /**
     * Fallback chain for "best comprehension" rendering when the
     * active locale has no translation: active tag → its
     * `verificationLocale` → en. Returns every entry that actually
     * exists, in fallback order. Used by the placeholder UI to offer
     * the next-best comprehension aid alongside the
     * "no translation in <X>" notice.
     */
    fun fallbackChain(
        ctx: Context,
        license: LicenseId,
        activeTag: String,
    ): List<Translation.Available> {
        val ordered = LinkedHashSet<String>()
        ordered += activeTag
        Locales.byTag(activeTag)?.verificationLocale?.let { ordered += it }
        ordered += "en"
        return ordered.mapNotNull { tag ->
            val r = localizedAsset(ctx, license, tag)
            (r as? Translation.Available)?.takeIf { it.tag != activeTag }
        }
    }

    /** Membership of the human-verified set for a (license, locale)
     *  pair. The empty set is the default. Promote a translation by
     *  adding its pair here in the same PR that records the fluent
     *  reviewer's name in the commit message. */
    private fun isHumanVerified(license: LicenseId, tag: String): Boolean = false

    private fun assetExists(ctx: Context, path: String): Boolean = runCatching {
        ctx.assets.open(path).close()
        true
    }.getOrElse { false }
}
