/*
 * SPDX-License-Identifier: AGPL-3.0-or-later OR PolyForm-Small-Business-1.0.0
 * Copyright (C) 2026 The Montathir project.
 *
 * Robolectric-backed regression test for the Android resource resolver's
 * BCP-47 directory rules. Sister to LocaleParityTest, which checks the
 * file-tree shape; this test asserts that strings actually resolve at
 * the Android-resource layer (which is what the live app sees).
 *
 * The trap this test exists to catch: 3-letter ISO 639-3 codes in a
 * bare `values-<tag>/` directory are silently skipped by Android's
 * resource resolver. The app then falls through to the default
 * English values regardless of `setApplicationLocales`. Without
 * this test, the mistake is invisible until a user picks the locale
 * on a device.
 */
package com.montathir.android

import android.content.Context
import android.content.res.Configuration
import androidx.compose.material3.Text
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import com.montathir.android.model.Locales
import com.montathir.android.ui.LocaleState
import com.montathir.android.ui.LocalizedApp
import com.montathir.android.ui.trSingle
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
class LocaleResourceResolutionTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun localizedContext(tag: String): Context {
        val base = ApplicationProvider.getApplicationContext<Context>()
        val cfg = Configuration(base.resources.configuration)
        cfg.setLocale(Locale.forLanguageTag(tag))
        return base.createConfigurationContext(cfg)
    }

    @Test
    fun every_registered_locale_loads_its_own_app_name() {
        // Probe string: settings_paired_status is short, present in
        // every shipped locale, and translated distinctly in each.
        // app_name is a brand and not translated in fr, so it can't
        // serve as the probe.
        val source = ApplicationProvider.getApplicationContext<Context>()
        val sourceAppName = source.getString(R.string.settings_paired_status)
        val problems = mutableListOf<String>()
        Locales.ALL.forEach { info ->
            val resolved = localizedContext(info.tag).getString(R.string.settings_paired_status)
            if (info.tag == "en") {
                // Sanity: English path matches default.
                if (resolved != sourceAppName) {
                    problems += "en path returned '$resolved' but default is '$sourceAppName'"
                }
                return@forEach
            }
            if (resolved == sourceAppName) {
                problems += "locale '${info.tag}' fell through to the default app_name " +
                    "('$resolved'); strings.xml is not being resolved. " +
                    "Likely cause: directory uses bare values-${info.tag}/ instead " +
                    "of values-b+${info.tag}/ (for non-2-letter tags)."
            }
        }
        assertTrue(
            "Locale resource-resolution failures:\n  " + problems.joinToString("\n  "),
            problems.isEmpty(),
        )
    }

    @Test
    fun ai_marker_resolves_distinctly_in_ai_and_verification_locales() {
        val problems = mutableListOf<String>()
        Locales.ALL
            .filter { it.isAiTranslated && it.verificationLocale != null }
            .forEach { info ->
                val aiMarker = localizedContext(info.tag)
                    .getString(R.string.settings_language_ai_marker)
                val verifMarker = localizedContext(info.verificationLocale!!)
                    .getString(R.string.settings_language_ai_marker)
                if (aiMarker == verifMarker) {
                    problems += "AI locale '${info.tag}' and verification " +
                        "'${info.verificationLocale}' resolve to the same marker " +
                        "'$aiMarker' — picker bilingual disclosure collapses."
                }
                // Both must differ from the default to prove the resource
                // was actually loaded from the locale-specific directory.
                val defaultMarker = ApplicationProvider.getApplicationContext<Context>()
                    .getString(R.string.settings_language_ai_marker)
                if (aiMarker == defaultMarker) {
                    problems += "AI locale '${info.tag}' marker fell through to " +
                        "the default ('$defaultMarker') — strings.xml not resolved."
                }
            }
        assertTrue(
            "AI-marker resolution failures:\n  " + problems.joinToString("\n  "),
            problems.isEmpty(),
        )
    }

    /**
     * The 4-tier picker entry depends on `info.displayName` being
     * non-empty AND distinct from `info.vettedDisplayName`, otherwise
     * the top two tiers collapse and the user sees one name twice.
     */
    @Test
    fun ai_locale_display_pair_is_non_empty_and_distinct() {
        val problems = mutableListOf<String>()
        Locales.ALL.filter { it.isAiTranslated }.forEach { info ->
            if (info.displayName.isBlank()) {
                problems += "AI locale '${info.tag}': displayName is blank"
            }
            if (info.vettedDisplayName.isNullOrBlank()) {
                problems += "AI locale '${info.tag}': vettedDisplayName is null/blank " +
                    "— picker tier 2 (the verification-language label) is missing."
            }
            if (info.displayName == info.vettedDisplayName) {
                problems += "AI locale '${info.tag}': displayName equals vettedDisplayName " +
                    "('${info.displayName}') — picker tiers 1 and 2 collapse."
            }
        }
        assertTrue(
            "AI display-pair contract violations:\n  " + problems.joinToString("\n  "),
            problems.isEmpty(),
        )
    }

    @Test
    fun localized_app_refreshes_for_each_explicit_language_change() {
        LocaleState.activeTag.value = "en"
        composeRule.setContent {
            LocalizedApp {
                Text(trSingle(R.string.settings_language_title))
            }
        }

        composeRule.onNodeWithText("Language").assertIsDisplayed()

        composeRule.runOnIdle { LocaleState.activeTag.value = "fr" }
        composeRule.onNodeWithText("Langue").assertIsDisplayed()

        composeRule.runOnIdle { LocaleState.activeTag.value = "ar" }
        composeRule.onNodeWithText("اللغة").assertIsDisplayed()

        composeRule.runOnIdle { LocaleState.activeTag.value = "en" }
        composeRule.onNodeWithText("Language").assertIsDisplayed()
    }
}
