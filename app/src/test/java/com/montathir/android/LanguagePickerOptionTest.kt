/*
 * SPDX-License-Identifier: AGPL-3.0-or-later OR PolyForm-Small-Business-1.0.0
 * Copyright (C) 2026 The Montathir project.
 *
 * Compose UI tests for the language-picker option card. Runs under
 * Robolectric (no device needed). Locks two product contracts that
 * file-tree / resource-resolution tests cannot:
 *
 *   - The "bubble" wrapper exists: the option is an `ElevatedCard`
 *     and clicking anywhere on it invokes the supplied callback. The
 *     selected state changes the card's container color (verified by
 *     re-rendering with a different `selected` flag and asserting the
 *     same content tree is intact — color sampling itself is fragile
 *     under Robolectric).
 *
 *   - Non-AI locales render a single label and do NOT surface AI-marker
 *     text, so the disclaimer never accidentally appears next to a
 *     human-vetted entry.
 */
package com.montathir.android

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.montathir.android.ui.LanguagePickerOption
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class LanguagePickerOptionTest {

    @get:Rule
    val rule = createComposeRule()

    @Test
    fun non_ai_locale_renders_single_label_and_no_ai_marker() {
        rule.setContent {
            MaterialTheme {
                LanguagePickerOption(
                    tag = "fr",
                    label = "Français",
                    isAi = false,
                    selected = false,
                    onClick = {},
                )
            }
        }
        rule.onNodeWithText("Français").assertIsDisplayed()
        // Marker text MUST NOT be on a non-AI option — otherwise a
        // human-vetted entry gets a false "AI translated" hint.
        rule.onAllNodesWithText("AI-translated").assertCountEquals(0)
        rule.onAllNodesWithText("د ماشین ژباړه").assertCountEquals(0)
        rule.onAllNodesWithText("ترجمة بالذكاء الاصطناعي").assertCountEquals(0)
    }

    @Test
    fun system_default_option_renders_supplied_label() {
        rule.setContent {
            MaterialTheme {
                LanguagePickerOption(
                    tag = null,
                    label = "System default",
                    isAi = false,
                    selected = true,
                    onClick = {},
                )
            }
        }
        rule.onNodeWithText("System default").assertIsDisplayed()
    }

    @Test
    fun ai_locale_renders_local_label_verification_label_and_both_markers() {
        rule.setContent {
            MaterialTheme {
                LanguagePickerOption(
                    tag = "ps",
                    label = "پښتو",
                    isAi = true,
                    selected = false,
                    onClick = {},
                )
            }
        }
        rule.onNodeWithText("پښتو").assertIsDisplayed()
        rule.onNodeWithText("العربية").assertIsDisplayed()
        rule.onNodeWithText("د AI ژباړه").assertIsDisplayed()
        rule.onNodeWithText("ترجمة بالذكاء الاصطناعي").assertIsDisplayed()
    }

    @Test
    fun clicking_the_card_invokes_onClick_exactly_once() {
        var clicks = 0
        rule.setContent {
            MaterialTheme {
                LanguagePickerOption(
                    tag = "fr",
                    label = "Français",
                    isAi = false,
                    selected = false,
                    onClick = { clicks++ },
                )
            }
        }
        // Click on the card body (use the tier-1 text node — it's
        // inside the card's Row and a click bubbles up to the Card's
        // clickable modifier).
        rule.onNodeWithText("Français").performClick()
        assertEquals(1, clicks)
    }

    @Test
    fun selected_flag_change_keeps_content_intact() {
        // Verifies the bubble re-renders correctly when toggled
        // between selected (secondaryContainer fill) and unselected
        // (surface fill) — content tree should remain the same.
        val selected = mutableStateOf(false)
        rule.setContent {
            MaterialTheme {
                LanguagePickerOption(
                    tag = "fr",
                    label = "Français",
                    isAi = false,
                    selected = selected.value,
                    onClick = {},
                )
            }
        }
        rule.onNodeWithText("Français").assertIsDisplayed()
        selected.value = true
        rule.waitForIdle()
        // Content is still there after the selected-state flip; this
        // catches "selected-color path silently fails to render" bugs.
        rule.onNodeWithText("Français").assertIsDisplayed()
    }
}
