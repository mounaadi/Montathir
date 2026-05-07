/*
 * SPDX-License-Identifier: AGPL-3.0-or-later OR PolyForm-Small-Business-1.0.0
 * Copyright (C) 2026 The Montathir project.
 */
package com.montathir.android.ui

import android.content.Context
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.font.FontFamily
import com.montathir.android.R
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.montathir.android.model.BuildEnv
import com.montathir.android.model.LicenseId
import com.montathir.android.model.LicenseRepository
import com.montathir.android.model.Locales
import com.montathir.android.model.Settings
import com.montathir.android.model.Translation
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * License-selection welcome screen. Shown on first launch of the app
 * (before any pairing) and re-openable from Settings > License.
 *
 * Montathir is dual-licensed AGPL-3.0+ OR PolyForm Small Business
 * 1.0.0. The user picks one. The choice does NOT gate any technical
 * behavior - the same code runs the same way under either license.
 * It's a record of the legal terms the user has agreed to operate
 * under for this device's deployment.
 *
 * F-Droid carve-out: F-Droid only distributes under the AGPL-3.0+
 * side of the dual license (PolyForm is not OSI-approved and not
 * accepted by F-Droid). When the APK was installed via F-Droid, the
 * PolyForm option is greyed out and a banner explains why.
 */
class WelcomeActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val settings = Settings(applicationContext)
        val fdroid = BuildEnv.isInstalledFromFdroid(applicationContext)
        // Sync in-Compose locale state from the system so first
        // render uses the locale Android persisted last.
        LocaleState.syncFromSystem(applicationContext)
        setContent {
            com.montathir.android.ui.theme.MontathirTheme {
              LocalizedApp {
                WelcomeScreen(
                    settings = settings,
                    isFdroidBuild = fdroid,
                    onDone = {
                        // Persist the chosen locale to the system
                        // `LocaleManager` exactly once, here, as the
                        // activity transitions out. The activity
                        // transition's own pause/resume absorbs the
                        // ~65ms system pause/resume that the
                        // LocaleManager write triggers, so the user
                        // never sees a black flash from the persist.
                        // See `LocaleState.persistCurrentToSystem`.
                        LocaleState.persistCurrentToSystem(applicationContext)
                        // Route to SettingsActivity after the license is picked.
                        // FLAG_ACTIVITY_CLEAR_TOP + SINGLE_TOP guards the
                        // "change license from settings" flow: if Settings is
                        // already in the task stack, bring it forward instead
                        // of stacking a duplicate. The first-launch path
                        // creates a fresh Settings instance.
                        // Without this, finish()-only would leave the task
                        // stack empty (SettingsActivity finishes itself when
                        // it routes to WelcomeActivity), and the app would
                        // close as soon as the user picks a license.
                        startActivity(
                            android.content.Intent(this, SettingsActivity::class.java).apply {
                                addFlags(
                                    android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP or
                                    android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP
                                )
                            }
                        )
                        finish()
                    },
                )
              }  // end LocalizedApp
            }
        }
    }
}

// License assets now live under `assets/licenses/<tag>/<id>.{txt|md}`
// and are resolved via `LicenseRepository`. The English copies are the
// legally-binding texts; other locales fall through to a placeholder
// or to the verification-locale fallback (per `Boundary 5a` in
// CLAUDE.md). The flat `assets/LICENSE-*.{txt,md}` paths were removed
// in this change — the LicenseId enum is the single source of truth.

/** Onboarding step machine. The language picker is step 1 — the user
 *  reads the license in the language they chose, never in whatever
 *  the device's system locale happened to be (per CLAUDE.md "Language
 *  is part of onboarding"). The platform logo is shown on the
 *  license step itself. */
private enum class WelcomeStep { Language, License }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WelcomeScreen(
    settings: Settings,
    isFdroidBuild: Boolean,
    onDone: () -> Unit,
) {
    // If a license was previously declared (operator opening Welcome
    // from Settings → License), skip the language step — the user has
    // already used the app and the language picker lives in Settings.
    var step by remember {
        mutableStateOf(
            if (settings.declaredLicense != null) WelcomeStep.License
            else WelcomeStep.Language
        )
    }
    when (step) {
        WelcomeStep.Language -> LanguageOnboardingStep(
            onContinue = { step = WelcomeStep.License },
        )
        WelcomeStep.License -> LicenseOnboardingStep(
            settings = settings,
            isFdroidBuild = isFdroidBuild,
            onBackToLanguage = { step = WelcomeStep.Language },
            onDone = onDone,
        )
    }
}

/** Onboarding step 1: language picker. Renders the same option cards
 *  as Settings → Language (re-using `LanguagePickerOption`) so the
 *  user sees a consistent picker shape across the app. The AI-consent
 *  dialog routing is identical — picking an AI locale routes through
 *  the consent dialog before the locale change applies. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LanguageOnboardingStep(onContinue: () -> Unit) {
    val ctx = LocalContext.current
    val settings = remember(ctx) { Settings(ctx) }

    var pendingAiTag by remember { mutableStateOf<String?>(null) }
    var bilingualMode by remember { mutableStateOf(settings.bilingualMode) }
    val current = LocaleState.activeTag

    fun applyLocale(tag: String?) {
        // Welcome onboarding: only flip the in-Compose state. We do
        // NOT persist to the system `LocaleManager` here because
        // every system-level write triggers a brief pause/resume +
        // WindowInsets resync on the foreground activity (~65ms)
        // that paints the window background through as a black
        // flash. Persistence happens in `onDone()` — by then we're
        // transitioning out of WelcomeActivity into SettingsActivity,
        // and the activity transition's own pause/resume absorbs the
        // LocaleManager write invisibly. If the user kills the app
        // mid-onboarding the choice is lost, but onboarding is short
        // and the user re-picks on the next launch.
        LocaleState.apply(ctx, tag, persistToSystem = false)
    }

    val systemDefault = tr(R.string.settings_language_system)
    val englishLabel = tr(R.string.settings_language_english)
    val frenchLabel = tr(R.string.settings_language_french)
    val arabicLabel = tr(R.string.settings_language_arabic)
    val pashtoLabel = tr(R.string.settings_language_pashto)
    val kabyleLabel = tr(R.string.settings_language_kabyle)
    val chineseLabel = tr(R.string.settings_language_chinese)
    val japaneseLabel = tr(R.string.settings_language_japanese)
    val maldivianLabel = tr(R.string.settings_language_maldivian)
    val options = listOf<Triple<String?, String, Boolean>>(
        Triple(null, systemDefault, false),
        Triple("en", englishLabel, false),
        Triple("fr", frenchLabel, false),
        Triple("ar", arabicLabel, false),
        Triple("ps", pashtoLabel, true),
        Triple("kab", kabyleLabel, true),
        Triple("zh", chineseLabel, true),
        Triple("ja", japaneseLabel, true),
        Triple("dv", maldivianLabel, true),
    )

    Scaffold(
        topBar = {
            TopAppBar(title = {
                Text(
                    tr(R.string.welcome_language_step_title),
                    maxLines = 2,
                    style = MaterialTheme.typography.titleMedium,
                )
            })
        },
    ) { padding ->
      // Wrap the body in a SelectionContainer (same as Settings) so
      // long-press on any visible Text brings up the system copy
      // menu — operators sometimes need to quote a label exactly.
      // Buttons and clickable cards keep their normal tap behavior;
      // SelectionContainer only intercepts the long-press gesture
      // on Text composables.
      SelectionContainer {
        Column(
            modifier = Modifier
                .padding(padding)
                .padding(16.dp)
                .fillMaxSize()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                tr(R.string.welcome_language_step_body),
                style = MaterialTheme.typography.bodyMedium,
            )
            options.forEach { (tag, label, isAi) ->
                LanguagePickerOption(
                    tag = tag,
                    label = label,
                    isAi = isAi,
                    selected = current.value == tag,
                    onClick = {
                        if (isAi && tag != null) {
                            bilingualMode = settings.bilingualMode
                            pendingAiTag = tag
                        } else {
                            applyLocale(tag)
                        }
                    },
                )
            }
            Spacer(Modifier.height(8.dp))
            Button(
                onClick = onContinue,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    tr(R.string.welcome_language_continue),
                    maxLines = 4,
                    textAlign = TextAlign.Center,
                )
            }
        }
      }  // end SelectionContainer (Language step)
    }

    // AI-consent dialog reuses the same flow as the Settings picker.
    val pending = pendingAiTag
    if (pending != null) {
        val info = Locales.byTag(pending)
        val verifTag = info?.verificationLocale
        val aiName = info?.displayName ?: pending
        AlertDialog(
            onDismissRequest = { pendingAiTag = null },
            title = {
                if (verifTag != null) {
                    BilingualTextFixed(
                        id = R.string.ai_consent_title,
                        vettedTag = verifTag,
                        aiTag = pending,
                        style = MaterialTheme.typography.titleMedium,
                    )
                } else {
                    Text(tr(R.string.ai_consent_title))
                }
            },
            text = {
                val verifLabel = verifTag?.let { Locales.byTag(it)?.displayName } ?: ""
                Column(
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier
                        .heightIn(max = 480.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    // TOP: bilingual-mode toggle. Placed at the top
                    // so the user can flip the verification-locale
                    // fallback off before they read the dialog body
                    // (and see the body itself respect the toggle on
                    // the next frame). Saved to settings INSTANTLY on
                    // toggle so the choice persists even if the user
                    // dismisses the dialog with Cancel — the
                    // bilingual preference is independent of the
                    // locale-change confirmation. The same toggle is
                    // reachable any time afterwards from Settings →
                    // Language; the hint below makes that explicit.
                    if (verifTag != null) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                BilingualTextFixed(
                                    id = R.string.ai_consent_bilingual_label_format,
                                    vettedTag = verifTag,
                                    aiTag = pending,
                                    formatArgs = arrayOf(aiName, verifLabel),
                                    style = MaterialTheme.typography.titleSmall,
                                )
                                BilingualTextFixed(
                                    id = R.string.ai_consent_bilingual_help_format,
                                    vettedTag = verifTag,
                                    aiTag = pending,
                                    formatArgs = arrayOf(aiName, verifLabel),
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.padding(top = 4.dp),
                                )
                            }
                            Switch(
                                checked = bilingualMode,
                                onCheckedChange = {
                                    bilingualMode = it
                                    // Persist immediately so the
                                    // choice survives Cancel and is
                                    // visible on every subsequent
                                    // screen without waiting for
                                    // "Use anyway".
                                    settings.bilingualMode = it
                                },
                            )
                        }
                        BilingualTextFixed(
                            id = R.string.ai_consent_bilingual_settings_hint,
                            vettedTag = verifTag,
                            aiTag = pending,
                            style = MaterialTheme.typography.bodySmall.copy(
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            ),
                        )
                        androidx.compose.material3.HorizontalDivider()
                    }

                    if (verifTag != null) {
                        BilingualTextFixed(
                            id = R.string.ai_consent_body_format,
                            vettedTag = verifTag,
                            aiTag = pending,
                            formatArgs = arrayOf(aiName),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        if (info != null && Locales.shouldSurfaceAiDifficulty(ctx, info)) {
                            BilingualTextFixed(
                                id = R.string.ai_consent_difficulty_format,
                                vettedTag = verifTag,
                                aiTag = pending,
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    } else {
                        Text(ctx.getString(R.string.ai_consent_body_format, aiName))
                    }
                }
            },
            confirmButton = {
                // Buttons render bilingually (vetted + AI tags
                // interleaved) so the user reads them in BOTH the
                // verification locale they already understand AND
                // the AI locale they're about to adopt — never in
                // the locale they're currently leaving (which
                // would say "Cancel"/"Use anyway" in the OLD
                // language and miss the point of the consent).
                fun consentText(@androidx.annotation.StringRes id: Int): String {
                    return if (verifTag != null)
                        bilingualString(ctx, id, verifTag, pending)
                    else
                        ctx.getString(id)
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = { pendingAiTag = null },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(
                            consentText(R.string.ai_consent_cancel),
                            maxLines = 4,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        )
                    }
                    Button(
                        onClick = {
                            settings.bilingualMode = bilingualMode
                            val tag = pending
                            pendingAiTag = null
                            applyLocale(tag)
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(
                            consentText(R.string.ai_consent_use_anyway),
                            maxLines = 4,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        )
                    }
                }
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LicenseOnboardingStep(
    settings: Settings,
    isFdroidBuild: Boolean,
    onBackToLanguage: () -> Unit,
    onDone: () -> Unit,
) {
    var viewing by remember { mutableStateOf<LicenseId?>(null) }
    val current = settings.declaredLicense

    // Default tab: if a license is already declared, open on that tab
    // (so "Change license" from Settings re-opens to the current one);
    // otherwise default to AGPL — listed first in the dual-license
    // expression and the universally-pickable option.
    val initialTab = when (current) {
        Settings.LICENSE_POLYFORM -> 1
        else -> 0
    }
    var selectedTab by remember { mutableIntStateOf(initialTab) }

    Scaffold(
        topBar = {
            TopAppBar(title = {
                Text(
                    tr(R.string.welcome_activity_title),
                    maxLines = 2,
                    style = MaterialTheme.typography.titleMedium,
                )
            })
        },
    ) { padding ->
      // Same SelectionContainer rationale as the Language step:
      // long-press copy on any Text. Buttons keep their tap.
      SelectionContainer {
        Column(
            modifier = Modifier
                .padding(padding)
                .padding(16.dp)
                .fillMaxSize()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer,
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        trSingle(R.string.welcome_platform_local_name),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                    )
                    Text(
                        stringResource(R.string.welcome_platform_logo),
                        style = MaterialTheme.typography.displaySmall.copy(lineHeight = 46.sp),
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
            Text(
                tr(R.string.welcome_intro),
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                tr(R.string.welcome_change_hint),
                style = MaterialTheme.typography.bodySmall,
            )

            // Tab row — AGPL and PolyForm side-by-side. Each tab is
            // independently pickable; switching tabs does NOT commit a
            // license. The user must tap "Pick this" within a tab to
            // declare. Both tabs always show "Read full text" so
            // operators can read either license regardless of pick
            // eligibility.
            TabRow(selectedTabIndex = selectedTab) {
                Tab(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    text = {
                        TabLabel(
                            short = tr(R.string.welcome_agpl_short),
                            isCurrent = current == Settings.LICENSE_AGPL,
                            // AGPL is never banned on Android. The
                            // symmetric "(unavailable)" treatment fires
                            // on the iOS port when the binary is
                            // distributed through Apple's App Store /
                            // TestFlight (AGPL §7/§10 incompatible
                            // with App Store T&Cs); no Android
                            // distribution channel imposes the inverse.
                            isUnavailable = false,
                        )
                    },
                )
                Tab(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    text = {
                        TabLabel(
                            short = tr(R.string.welcome_polyform_short),
                            isCurrent = current == Settings.LICENSE_POLYFORM,
                            isUnavailable = isFdroidBuild,
                        )
                    },
                )
            }

            when (selectedTab) {
                0 -> LicenseCard(
                    title = tr(R.string.welcome_agpl_title),
                    shortDescription = tr(R.string.welcome_agpl_summary),
                    bestFit = tr(R.string.welcome_agpl_bestfit),
                    isCurrent = current == Settings.LICENSE_AGPL,
                    isEnabled = true,
                    onReadFull = { viewing = LicenseId.AGPL_3_0 },
                    onPick = {
                        settings.declaredLicense = Settings.LICENSE_AGPL
                        settings.licenseDeclaredAt = nowRfc3339()
                        onDone()
                    },
                )
                else -> LicenseCard(
                    title = tr(R.string.welcome_polyform_title),
                    shortDescription = tr(R.string.welcome_polyform_summary),
                    bestFit = tr(R.string.welcome_polyform_bestfit),
                    isCurrent = current == Settings.LICENSE_POLYFORM,
                    isEnabled = !isFdroidBuild,
                    disabledExplanation = if (isFdroidBuild) {
                        @Composable { FdroidPolyFormExplanation() }
                    } else null,
                    onReadFull = { viewing = LicenseId.POLYFORM_SMALL_BUSINESS_1_0_0 },
                    onPick = {
                        settings.declaredLicense = Settings.LICENSE_POLYFORM
                        settings.licenseDeclaredAt = nowRfc3339()
                        onDone()
                    },
                )
            }
        }
      }  // end SelectionContainer (License step)

        // Modal sheet showing full license text in a tabbed viewer:
        // English (legally binding) + active locale (reference only).
        viewing?.let { license ->
            val niceTitle = when (license) {
                LicenseId.AGPL_3_0 ->
                    tr(R.string.welcome_agpl_full_title)
                LicenseId.POLYFORM_SMALL_BUSINESS_1_0_0 ->
                    tr(R.string.welcome_polyform_full_title)
            }
            LicenseTabbedSheet(
                title = niceTitle,
                license = license,
                onDismiss = { viewing = null },
            )
        }
    }
}

/** Tab-label content: the license short name on one line, with an
 *  "(unavailable)" subline rendered ONLY when the license is banned
 *  on this build. Format is the same regardless of which license is
 *  banned — F-Droid (PolyForm), Apple App Store / TestFlight (AGPL on
 *  the future iOS port), or any other carve-out — so the visual
 *  pattern is consistent across both tabs. The "current" dot, when
 *  present, sits to the right of the text column. */
@Composable
private fun TabLabel(short: String, isCurrent: Boolean, isUnavailable: Boolean = false) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                short,
                color = if (isUnavailable) {
                    MaterialTheme.colorScheme.error
                } else {
                    androidx.compose.ui.graphics.Color.Unspecified
                },
            )
            if (isUnavailable) {
                Text(
                    tr(R.string.welcome_tab_unavailable),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
        if (isCurrent) {
            Spacer(Modifier.width(6.dp))
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .background(
                        color = MaterialTheme.colorScheme.primary,
                        shape = androidx.compose.foundation.shape.CircleShape,
                    ),
            )
        }
    }
}

/** Multi-block "why is PolyForm disabled here" explanation, shown
 *  inside the PolyForm card on F-Droid builds (instead of as a
 *  separate banner above the cards). Three labeled sections:
 *  Technical reason / Policy reason / Action. */
@Composable
private fun FdroidPolyFormExplanation() {
    Column(
        modifier = Modifier
            .padding(top = 4.dp)
            .background(
                color = MaterialTheme.colorScheme.errorContainer,
                shape = RoundedCornerShape(8.dp),
            )
            .padding(12.dp),
    ) {
        Text(
            tr(R.string.welcome_fdroid_title),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onErrorContainer,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            tr(R.string.welcome_fdroid_technical_label),
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onErrorContainer,
        )
        Text(
            tr(R.string.welcome_fdroid_technical_body),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onErrorContainer,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            tr(R.string.welcome_fdroid_policy_label),
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onErrorContainer,
        )
        Text(
            tr(R.string.welcome_fdroid_policy_body),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onErrorContainer,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            tr(R.string.welcome_fdroid_action_label),
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onErrorContainer,
        )
        Text(
            tr(R.string.welcome_fdroid_action_body),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onErrorContainer,
        )
    }
}

@Composable
private fun LicenseCard(
    title: String,
    shortDescription: String,
    bestFit: String,
    isCurrent: Boolean,
    isEnabled: Boolean,
    disabledReason: String? = null,
    disabledExplanation: (@Composable () -> Unit)? = null,
    onReadFull: () -> Unit,
    onPick: () -> Unit,
) {
    Card(
        colors = if (isEnabled) CardDefaults.cardColors() else CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
        ),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // Disabled state: load-bearing "NOT AN OPTION" banner FIRST,
            // before the title or any descriptive text. The user sees it
            // immediately on switching to the tab. Includes the full
            // "F-Droid build detected" explanation directly underneath.
            if (!isEnabled) {
                Surface(
                    color = MaterialTheme.colorScheme.error,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "✕  ",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onError,
                        )
                        Text(
                            tr(R.string.welcome_card_not_an_option),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onError,
                        )
                    }
                }
                if (disabledExplanation != null) {
                    disabledExplanation()
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                )
                if (isCurrent) {
                    Spacer(Modifier.width(8.dp))
                    AssistChip(
                        onClick = {},
                        label = { Text(trSingle(R.string.welcome_card_currently_selected)) },
                        enabled = false,
                    )
                }
            }
            Text(
                shortDescription,
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                bestFit,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Medium,
            )
            if (disabledReason != null) {
                Text(
                    disabledReason,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            // Action row. When the license is enabled: side-by-side
            // "Read full text" + "Pick this". When disabled: full-width
            // "Read full text" (operators can always read either license)
            // and a clear "Cannot select on this build" status line in
            // place of the picker — no greyed-out button that might
            // invite a tap.
            if (isEnabled) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = onReadFull,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(
                            tr(R.string.welcome_card_read_full),
                            maxLines = 4,
                            textAlign = TextAlign.Center,
                        )
                    }
                    Button(
                        onClick = onPick,
                        enabled = true,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(
                            tr(
                                if (isCurrent) R.string.welcome_card_reconfirm
                                else R.string.welcome_card_pick
                            ),
                            maxLines = 4,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            } else {
                OutlinedButton(
                    onClick = onReadFull,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        tr(R.string.welcome_card_read_full_info),
                        maxLines = 4,
                        textAlign = TextAlign.Center,
                    )
                }
                Text(
                    tr(R.string.welcome_card_cannot_select),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp),
                )
            }
        }
    }
}

/**
 * Tabbed license viewer.
 *
 *   - Tab 0: English — the legally-binding text. Always present, the
 *     default-selected tab on open. Caption underneath: "Legally
 *     binding" so the user can't miss which tab carries weight.
 *   - Tab 1: Active locale — reference only. If a translation exists
 *     for the active locale (currently none — all locale tabs render
 *     the placeholder), shown with a persistent AI-translation banner
 *     above the body. Tab caption: "Reference only".
 *
 * Per CLAUDE.md `Boundary 5a`: the English tab is the default; the
 * legally-significant accept gate elsewhere always references the
 * English text; no off-site links are rendered inside the sheet.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LicenseTabbedSheet(
    title: String,
    license: LicenseId,
    onDismiss: () -> Unit,
) {
    val ctx = LocalContext.current
    val activeTag = LocaleState.activeTag.value ?: "en"
    val activeInfo = Locales.byTag(activeTag)
    val activeName = activeInfo?.displayName ?: activeTag
    val isActiveEnglish = activeTag == "en"
    val translation = remember(license, activeTag) {
        LicenseRepository.localizedAsset(ctx, license, activeTag)
    }
    val englishAsset = remember(license) { LicenseRepository.englishAsset(license) }
    val englishText = remember(englishAsset) { readAsset(ctx, englishAsset) }

    var selectedTab by remember { mutableIntStateOf(0) }  // 0 = English (default).

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
      // Selection container so users can long-press to copy any
      // span of license text — the legally-binding body is the
      // most worth-copying surface in the app (operators routinely
      // need to quote license clauses).
      SelectionContainer {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            Text(
                title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.height(8.dp))

            // Tabs only render when there is something other than
            // English to switch to. When the user is already on
            // English, a single content area is enough — adding a
            // tab row would imply a second tab that doesn't exist.
            // `Modifier.weight(1f)` on each Tab + `maxLines = 2 +
            // textAlign = Center` on every label so non-Latin
            // scripts (Arabic, Pashto) that wrap to two lines lay
            // out symmetrically inside their half-width slots.
            if (!isActiveEnglish) {
                TabRow(selectedTabIndex = selectedTab) {
                    Tab(
                        selected = selectedTab == 0,
                        onClick = { selectedTab = 0 },
                        text = {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier.padding(vertical = 4.dp),
                            ) {
                                Text(
                                    tr(R.string.license_tab_english_label),
                                    maxLines = 2,
                                    textAlign = TextAlign.Center,
                                )
                                Text(
                                    tr(R.string.license_tab_english_caption),
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 2,
                                    textAlign = TextAlign.Center,
                                )
                            }
                        },
                    )
                    Tab(
                        selected = selectedTab == 1,
                        onClick = { selectedTab = 1 },
                        text = {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier.padding(vertical = 4.dp),
                            ) {
                                Text(
                                    activeName,
                                    maxLines = 2,
                                    textAlign = TextAlign.Center,
                                )
                                Text(
                                    tr(R.string.license_tab_local_caption),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.error,
                                    maxLines = 2,
                                    textAlign = TextAlign.Center,
                                )
                            }
                        },
                    )
                }
                Spacer(Modifier.height(8.dp))
            }

            // Body sized as a fraction of the screen so it adapts
            // to phone height — the previous fixed 600dp cap looked
            // cramped on tall phones and overflowed on short ones.
            // The license is *prose*, not code: drop the monospace
            // font and bump the size to `bodyMedium` (14sp).
            // Monospace fallback chains on Android typically lack
            // Arabic and Pashto glyphs, so picking the system's
            // proportional default keeps the script consistent
            // across the whole body.
            val configuration = LocalConfiguration.current
            val bodyMaxHeight = (configuration.screenHeightDp * 0.65f).dp
            Box(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .heightIn(max = bodyMaxHeight)
                    .background(
                        MaterialTheme.colorScheme.surfaceVariant,
                        RoundedCornerShape(8.dp),
                    )
                    .clip(RoundedCornerShape(8.dp))
                    .padding(horizontal = 14.dp, vertical = 12.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                if (isActiveEnglish || selectedTab == 0) {
                    // English tab — the legally-binding text, no
                    // banner needed.
                    Text(
                        englishText,
                        style = MaterialTheme.typography.bodyMedium.copy(
                            lineHeight = 22.sp,
                        ),
                    )
                } else {
                    // Active-locale tab. Two cases:
                    //   1. Translation.Available — render the
                    //      translation under the AI banner (never
                    //      currently reached; here for when human-
                    //      reviewed translations land).
                    //   2. Translation.Missing — render the
                    //      "no translation" placeholder + the offer
                    //      to view the English (binding) text.
                    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        AiTranslationBanner(
                            license = license,
                            activeTag = activeTag,
                            activeName = activeName,
                        )
                        when (translation) {
                            is Translation.Available -> {
                                val body = remember(translation.assetPath) {
                                    readAsset(ctx, translation.assetPath)
                                }
                                Text(
                                    body,
                                    style = MaterialTheme.typography.bodyMedium.copy(
                                        lineHeight = 22.sp,
                                    ),
                                )
                            }
                            Translation.Missing -> NoTranslationPlaceholder(
                                license = license,
                                activeName = activeName,
                                onSwitchToEnglish = { selectedTab = 0 },
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(8.dp))
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.align(Alignment.End),
            ) {
                Text(
                    tr(R.string.welcome_close),
                    maxLines = 4,
                    textAlign = TextAlign.Center,
                )
            }
        }
      }  // end SelectionContainer (LicenseTabbedSheet)
    }
}

/** Pinned-to-top banner shown on every license-translation tab. Says
 *  in plain language: this is AI-translated, NOT legally binding,
 *  English is the only binding text. Carries the FSF unofficial-
 *  translation disclaimer for AGPL. Renders in the same red
 *  `errorContainer` style as the AI-active locale banner so the
 *  visual association is instant. */
@Composable
internal fun AiTranslationBanner(
    license: LicenseId,
    activeTag: String,
    activeName: String,
) {
    val licenseName = when (license) {
        LicenseId.AGPL_3_0 -> "AGPL-3.0"
        LicenseId.POLYFORM_SMALL_BUSINESS_1_0_0 -> "PolyForm Small Business 1.0.0"
    }
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        shape = RoundedCornerShape(8.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(
                tr(R.string.license_ai_banner_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                tr(R.string.license_ai_banner_body_format, licenseName, activeName),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
        }
    }
}

/** Rendered when no full translation exists for the active locale.
 *  Sits below the AI-translation banner. Shows a short, plain-language
 *  description of the specific license in the active locale so the
 *  user reads something substantive in their language, then offers the
 *  English (legally binding) text as the next step. The AI banner above
 *  already states that the rendering is unofficial and points the user
 *  at the English tab; repeating that here would duplicate it. */
@Composable
internal fun NoTranslationPlaceholder(
    license: LicenseId,
    activeName: String,
    onSwitchToEnglish: () -> Unit,
) {
    val descriptionRes = when (license) {
        LicenseId.AGPL_3_0 -> R.string.license_description_agpl
        LicenseId.POLYFORM_SMALL_BUSINESS_1_0_0 -> R.string.license_description_polyform
    }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            tr(descriptionRes),
            style = MaterialTheme.typography.bodyMedium.copy(
                lineHeight = 22.sp,
            ),
        )
        Button(onClick = onSwitchToEnglish, modifier = Modifier.fillMaxWidth()) {
            Text(
                tr(R.string.license_view_english),
                maxLines = 2,
                textAlign = TextAlign.Center,
            )
        }
    }
}

private fun readAsset(ctx: Context, name: String): String =
    runCatching {
        ctx.assets.open(name).bufferedReader(Charsets.UTF_8).use { it.readText() }
    }.getOrElse { ctx.getString(R.string.welcome_asset_load_error_format, name, it.message ?: "") }

private fun nowRfc3339(): String {
    val sdf = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
        timeZone = TimeZone.getTimeZone("UTC")
    }
    return sdf.format(Date())
}
