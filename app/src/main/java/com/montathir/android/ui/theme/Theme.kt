/*
 * SPDX-License-Identifier: AGPL-3.0-or-later OR PolyForm-Small-Business-1.0.0
 * Copyright (C) 2026 The Montathir project.
 *
 * Montathir color theme.
 *
 * Three color schemes:
 *   - Light: Material3 default light (used when the system is in
 *     light mode).
 *   - Dark: Material3 default dark (used when the system is in dark
 *     mode and the OLED override is OFF).
 *   - OLED: dark scheme with every surface pinned to pure `Color.Black`
 *     (#000000). On AMOLED / OLED panels this saves battery and
 *     makes "dark" actually look dark — Material's default dark
 *     surface is a near-black gray which is visibly grey on AMOLED.
 *     The user toggles OLED on/off from Settings; it has effect only
 *     when the system is in dark mode.
 *
 * The wrapping `MontathirTheme` is a drop-in replacement for the
 * `MaterialTheme { ... }` block at every Activity's `setContent`.
 */
package com.montathir.android.ui.theme

import android.content.Context
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.material3.Typography
import com.montathir.android.R
import com.montathir.android.model.Settings

/** Pure-black-surface variant of Material's dark scheme for AMOLED /
 *  OLED screens. Every surface tier collapses to `Color.Black` so a
 *  full-dark UI is genuinely off pixels on OLED hardware. The
 *  on-color tokens (text, icons) keep Material's defaults so contrast
 *  ratios stay readable against pure black. */
private fun oledColorScheme(): ColorScheme {
    return darkColorScheme(
        primary = Color(0xFF19E6FF),
        onPrimary = Color(0xFF001F24),
        primaryContainer = Color(0xFF003A43),
        onPrimaryContainer = Color(0xFFB8F6FF),
        secondary = Color(0xFFFF4FD8),
        onSecondary = Color(0xFF350026),
        secondaryContainer = Color(0xFF5C0047),
        onSecondaryContainer = Color(0xFFFFD7F3),
        tertiary = Color(0xFFFFC857),
        onTertiary = Color(0xFF2B1B00),
        tertiaryContainer = Color(0xFF4A3400),
        onTertiaryContainer = Color(0xFFFFDEA0),
        error = Color(0xFFFF6B6B),
        onError = Color(0xFF3A0000),
        errorContainer = Color(0xFF4A0505),
        onErrorContainer = Color(0xFFFFDAD6),
        background = Color.Black,
        onBackground = Color(0xFFE6F8FF),
        surface = Color.Black,
        onSurface = Color(0xFFE6F8FF),
        surfaceVariant = Color(0xFF101010),
        onSurfaceVariant = Color(0xFFC3D7DE),
        surfaceTint = Color.Black,
        outline = Color(0xFF3C626B),
        outlineVariant = Color(0xFF1F3F46),
        surfaceContainerLowest = Color.Black,
        surfaceContainerLow = Color(0xFF03070A),
        surfaceContainer = Color(0xFF061014),
        surfaceContainerHigh = Color(0xFF0A171C),
        surfaceContainerHighest = Color(0xFF102229),
    )
}

private fun darkNoirColorScheme(): ColorScheme {
    return darkColorScheme(
        primary = Color(0xFF7DEBFF),
        onPrimary = Color(0xFF00363D),
        primaryContainer = Color(0xFF004E59),
        onPrimaryContainer = Color(0xFFB8F6FF),
        secondary = Color(0xFFEFA8DD),
        onSecondary = Color(0xFF4C143F),
        secondaryContainer = Color(0xFF663057),
        onSecondaryContainer = Color(0xFFFFD7F3),
        tertiary = Color(0xFFE6C36A),
        onTertiary = Color(0xFF3C2F00),
        tertiaryContainer = Color(0xFF594500),
        onTertiaryContainer = Color(0xFFFFE08A),
        background = Color(0xFF071014),
        surface = Color(0xFF071014),
        surfaceVariant = Color(0xFF14272E),
        surfaceContainerLowest = Color(0xFF03080A),
        surfaceContainerLow = Color(0xFF09151A),
        surfaceContainer = Color(0xFF0C1B21),
        surfaceContainerHigh = Color(0xFF13262D),
        surfaceContainerHighest = Color(0xFF1B323B),
        errorContainer = Color(0xFF4A0505),
    )
}

private val ibmPlexFamily = FontFamily(
    Font(R.font.ibm_plex_sans_arabic_regular, FontWeight.Normal),
    Font(R.font.ibm_plex_sans_regular, FontWeight.Normal),
    Font(R.font.ibm_plex_sans_arabic_bold, FontWeight.Bold),
    Font(R.font.ibm_plex_sans_bold, FontWeight.Bold),
)

private fun ibmPlexTypography(): Typography {
    val base = Typography()
    fun TextStyle.plex() = copy(fontFamily = ibmPlexFamily)
    return Typography(
        displayLarge = base.displayLarge.plex(),
        displayMedium = base.displayMedium.plex(),
        displaySmall = base.displaySmall.plex(),
        headlineLarge = base.headlineLarge.plex(),
        headlineMedium = base.headlineMedium.plex(),
        headlineSmall = base.headlineSmall.plex(),
        titleLarge = base.titleLarge.plex(),
        titleMedium = base.titleMedium.plex(),
        titleSmall = base.titleSmall.plex(),
        bodyLarge = base.bodyLarge.plex(),
        bodyMedium = base.bodyMedium.plex(),
        bodySmall = base.bodySmall.plex(),
        labelLarge = base.labelLarge.plex(),
        labelMedium = base.labelMedium.plex(),
        labelSmall = base.labelSmall.plex(),
    )
}

/**
 * Montathir theme wrapper. Picks one of three Material3 color schemes
 * based on (a) whether the system is in dark mode and (b) whether
 * the user has the OLED override enabled in Settings.
 *
 * Reads `Settings.oledBlackMode` lazily — the first composition
 * after a Settings flip will pick up the new value because Compose
 * recomposes when a State that participates in a flag read changes
 * (here we re-read on every composition, which is cheap because
 * Settings reads from a SharedPreferences-backed property; for a
 * frequent change pattern we'd want a State-backed mirror, but the
 * theme flips via Activity recreation on the toggle anyway).
 */
@Composable
fun MontathirTheme(content: @Composable () -> Unit) {
    val ctx = LocalContext.current
    val settings = remember(ctx) { Settings(ctx) }
    val scheme = when (settings.themeMode) {
        Settings.THEME_LIGHT -> lightColorScheme()
        Settings.THEME_DARK -> darkNoirColorScheme()
        Settings.THEME_OLED -> oledColorScheme()
        else -> if (isSystemInDarkTheme()) darkNoirColorScheme() else lightColorScheme()
    }
    MaterialTheme(
        colorScheme = scheme,
        typography = ibmPlexTypography(),
        content = content,
    )
}
