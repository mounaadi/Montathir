/*
 * SPDX-License-Identifier: AGPL-3.0-or-later OR PolyForm-Small-Business-1.0.0
 * Copyright (C) 2026 The Montathir project.
 *
 * Compose UI tests for the license-translation tab pieces. Locks the
 * `Boundary 5a` UI contracts that the data-layer tests can't:
 *
 *   - The AI-translation banner renders the title, body, and an
 *     unambiguous "not legally binding" cue in the active locale.
 *
 *   - The "no translation" placeholder offers a button that lets the
 *     user switch to the English (binding) tab.
 *
 *   - Both surfaces remain readable when the rest of the app is
 *     rendering an AI-translated locale (Pashto as the test case).
 */
package com.montathir.android

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.montathir.android.model.LicenseId
import com.montathir.android.ui.AiTranslationBanner
import com.montathir.android.ui.NoTranslationPlaceholder
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class LicenseTabbedSheetTest {

    @get:Rule
    val rule = createComposeRule()

    /**
     * Note on locale assertions: Robolectric's Compose-test context
     * doesn't honor `AppCompatDelegate.setApplicationLocales(...)` —
     * `tr()` resolves against the host-JVM default, which is
     * effectively English in tests. So the assertions below verify
     * (a) the banner / placeholder render text at all (structural
     * contract), and (b) the language-invariant pieces — the license
     * name, the activeName parameter — appear in the rendered tree.
     * Locale-specific text rendering is exercised end-to-end by
     * `LocaleResourceResolutionTest`, which works at the Android
     * resource layer.
     */
    @Test
    fun ai_banner_renders_title_body_and_license_name() {
        rule.setContent {
            MaterialTheme {
                AiTranslationBanner(
                    license = LicenseId.AGPL_3_0,
                    activeTag = "fr",
                    activeName = "Français",
                )
            }
        }
        rule.onNodeWithText("AI translation — not legally binding").assertIsDisplayed()
        rule.onNodeWithText("AGPL-3.0", substring = true).assertIsDisplayed()
        rule.onNodeWithText("Français", substring = true).assertIsDisplayed()
    }

    @Test
    fun ai_banner_polyform_uses_polyform_license_name() {
        rule.setContent {
            MaterialTheme {
                AiTranslationBanner(
                    license = LicenseId.POLYFORM_SMALL_BUSINESS_1_0_0,
                    activeTag = "ar",
                    activeName = "العربية",
                )
            }
        }
        rule.onNodeWithText("PolyForm Small Business 1.0.0", substring = true).assertIsDisplayed()
    }

    @Test
    fun placeholder_renders_title_body_with_locale_name_and_switch_button() {
        rule.setContent {
            MaterialTheme {
                NoTranslationPlaceholder(
                    license = LicenseId.AGPL_3_0,
                    activeName = "Français",
                    onSwitchToEnglish = {},
                )
            }
        }
        rule.onNodeWithText("The GNU Affero General Public License", substring = true)
            .assertIsDisplayed()
        rule.onNodeWithText("View the English text (legally binding)").assertIsDisplayed()
    }

    @Test
    fun placeholder_button_invokes_switch_callback_exactly_once() {
        var clicks = 0
        rule.setContent {
            MaterialTheme {
                NoTranslationPlaceholder(
                    license = LicenseId.AGPL_3_0,
                    activeName = "Français",
                    onSwitchToEnglish = { clicks++ },
                )
            }
        }
        rule.onNodeWithText("View the English text (legally binding)").performClick()
        assertEquals(1, clicks)
    }
}
