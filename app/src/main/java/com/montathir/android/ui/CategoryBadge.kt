/*
 * SPDX-License-Identifier: AGPL-3.0-or-later OR PolyForm-Small-Business-1.0.0
 * Copyright (C) 2026 The Montathir project.
 */
package com.montathir.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.montathir.android.model.CategoryDefinition

/** Renders a category badge for an alert.
 *
 *  When the active region is in the operator-declared `restrictedIn`
 *  list for this category, the badge renders monochrome and faded to
 *  signal the legal fragility honestly. The alarm itself is
 *  unaffected — this is honest disclosure, not enforcement, per the
 *  client-side-only design: the operator never learns the user's
 *  region; the receiver simply renders what the operator said.
 *  [forceRestricted] is used when a regulated action is denied by the
 *  higher-confidence local jurisdiction attestation gate; it greys the
 *  badge even if the user manually selected "Global" in the
 *  disclosure-only region picker.
 *
 *  When [definition] is null (operator did not declare categories at
 *  pairing time, or the envelope's category id isn't in the declared
 *  list), the badge falls back to the raw [rawCategory] string with
 *  no graying — the receiver doesn't second-guess the operator's
 *  free-form value.
 *
 *  This composable is rendered against a strong-color background
 *  (the alarm screen's red surface). Colors are tuned for that
 *  surface; reuse on other surfaces should pass an alternate
 *  [containerColor] / [contentColor] pair.
 */
@Composable
fun CategoryBadge(
    rawCategory: String,
    definition: CategoryDefinition?,
    activeRegion: String,
    modifier: Modifier = Modifier,
    forceRestricted: Boolean = false,
    containerColor: Color = Color.White,
    contentColor: Color = Color.White,
) {
    val label = definition?.label ?: rawCategory
    val restricted = forceRestricted || definition?.isRestrictedIn(activeRegion) == true
    // Restricted: ~60% reduction in both fill and ink, signalling
    // "this category exists but is legally fragile in your region."
    // Unrestricted: ordinary chip — visible but not loud.
    val fillAlpha = if (restricted) 0.06f else 0.18f
    val borderAlpha = if (restricted) 0.20f else 0.45f
    val textAlpha = if (restricted) 0.55f else 1.0f
    Text(
        text = label.uppercase(),
        color = contentColor.copy(alpha = textAlpha),
        style = MaterialTheme.typography.labelLarge,
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(containerColor.copy(alpha = fillAlpha))
            .border(
                width = 1.dp,
                color = containerColor.copy(alpha = borderAlpha),
                shape = RoundedCornerShape(8.dp),
            )
            .padding(horizontal = 10.dp, vertical = 4.dp),
    )
}
