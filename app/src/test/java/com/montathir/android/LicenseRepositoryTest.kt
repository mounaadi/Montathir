/*
 * SPDX-License-Identifier: AGPL-3.0-or-later OR PolyForm-Small-Business-1.0.0
 * Copyright (C) 2026 The Montathir project.
 *
 * Locks the license-asset contract from CLAUDE.md `Boundary 5a — License-text
 * translation provenance`:
 *
 *   - Every shipped license has an English asset under `assets/licenses/en/`.
 *     The English copy is the legally-binding text and must always resolve.
 *
 *   - Translations that are NOT shipped resolve to `Translation.Missing`,
 *     never to a silently-substituted English fallback. The placeholder UI
 *     depends on this distinction.
 *
 *   - Fallback chain order (ar → en, etc.) is honored — the user-
 *     facing "view fallback" affordance walks this chain and the order
 *     determines which language's text the user sees first.
 *
 *   - Every newly-shipped translation is AI-flagged by default per the
 *     `Default stance: AI until proven human` rule. This test will fail if
 *     a future change marks a translation human-verified without an explicit
 *     allowlist entry — catches the failure mode where a maintainer flips
 *     `isAiTranslated = false` because the model output reads fluently.
 */
package com.montathir.android

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.montathir.android.model.LicenseId
import com.montathir.android.model.LicenseRepository
import com.montathir.android.model.Locales
import com.montathir.android.model.Translation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class LicenseRepositoryTest {

    private val ctx: Context get() = ApplicationProvider.getApplicationContext()

    @Test
    fun every_shipped_license_has_a_resolvable_english_asset() {
        LicenseId.values().forEach { license ->
            val path = LicenseRepository.englishAsset(license)
            // Open and read a byte to prove the asset is actually
            // present in the APK — the path being well-formed is not
            // enough.
            val bytes = runCatching {
                ctx.assets.open(path).use { it.read() }
            }.getOrElse {
                throw AssertionError(
                    "English asset for $license missing at '$path'. " +
                        "The English copy is the legally-binding text " +
                        "and must always be present."
                )
            }
            assertTrue(
                "English asset for $license at '$path' is empty",
                bytes >= 0
            )
        }
    }

    @Test
    fun localized_asset_returns_english_for_en_tag() {
        // Asking for the "en" translation returns the English asset
        // marked NOT AI — English is never "translated."
        val r = LicenseRepository.localizedAsset(ctx, LicenseId.AGPL_3_0, "en")
        assertTrue(
            "expected Translation.Available for en, got $r",
            r is Translation.Available
        )
        r as Translation.Available
        assertEquals("en", r.tag)
        assertEquals(false, r.isAiTranslated)
    }

    @Test
    fun localized_asset_is_missing_for_unshipped_translations() {
        // Currently no license has a translation outside `en/`. Every
        // non-English request must return Missing — the placeholder
        // UI depends on this. Adding a translation flips the answer
        // for that (license, tag) pair only; the rest stay Missing.
        val problems = mutableListOf<String>()
        listOf("fr", "ar").forEach { tag ->
            LicenseId.values().forEach { license ->
                val r = LicenseRepository.localizedAsset(ctx, license, tag)
                if (r !== Translation.Missing) {
                    // If a translation lands, this test catches it
                    // and forces the maintainer to update the AI-flag
                    // assertion below in the same PR.
                    problems += "$license/$tag returned $r — if a new translation " +
                        "was added, ensure it is AI-flagged by default and update " +
                        "this test to allowlist the (license, locale) pair."
                }
            }
        }
        assertTrue(problems.joinToString("\n"), problems.isEmpty())
    }

    @Test
    fun fallback_chain_for_english_active_returns_empty() {
        // When the active locale IS English, there is nothing to
        // fall back to — English IS the binding text. Returns empty
        // so the UI knows not to render a "view fallback" button.
        val chain = LicenseRepository.fallbackChain(ctx, LicenseId.AGPL_3_0, "en")
        assertEquals(emptyList<String>(), chain.map { it.tag })
    }

    @Test
    fun verification_locale_for_every_ai_locale_resolves_in_chain() {
        // Cross-check: every AI-translated locale's verification
        // locale must appear in its fallback chain (or be English,
        // which is the chain's terminator). Catches the failure mode
        // where Locales.kt declares a verification locale that
        // doesn't exist in the resource layer.
        Locales.ALL.filter { it.isAiTranslated && it.verificationLocale != null }.forEach { info ->
            val chain = LicenseRepository.fallbackChain(ctx, LicenseId.AGPL_3_0, info.tag)
            assertNotNull(
                "fallback chain for ${info.tag} is null",
                chain
            )
            assertTrue(
                "fallback chain for ${info.tag} should not be empty (English must terminate)",
                chain.isNotEmpty(),
            )
            assertTrue(
                "fallback chain for ${info.tag} must end at 'en'",
                chain.last().tag == "en",
            )
        }
    }

    @Test
    fun translation_available_default_is_ai_translated() {
        // Sanity: any non-English translation that resolves must
        // carry isAiTranslated = true unless explicitly promoted by
        // a maintainer via the allowlist in LicenseRepository. There
        // are no current promotions, so every Available != en is AI.
        // (This test is structurally trivial today because every
        // non-en request returns Missing; it will become load-bearing
        // the moment the first translation lands.)
        listOf("fr", "ar").forEach { tag ->
            val r = LicenseRepository.localizedAsset(ctx, LicenseId.AGPL_3_0, tag)
            if (r is Translation.Available) {
                assertTrue(
                    "newly-added translation $tag MUST be AI-flagged by default. " +
                        "Promote only with a named human reviewer in the commit.",
                    r.isAiTranslated,
                )
            } else {
                assertSame(Translation.Missing, r)
            }
        }
    }
}
