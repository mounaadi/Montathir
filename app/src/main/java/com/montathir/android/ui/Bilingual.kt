/*
 * SPDX-License-Identifier: AGPL-3.0-or-later OR PolyForm-Small-Business-1.0.0
 * Copyright (C) 2026 The Montathir project.
 *
 * Bilingual rendering helper for AI-translated locales.
 *
 * `tr(R.string.X)` is a drop-in replacement for `stringResource(R.string.X)`
 * that returns either:
 *
 *   - the active-locale string alone (when the active locale is
 *     human-vetted, OR when the bilingual toggle is off);
 *   - the active-locale string followed by a newline and the
 *     verification-locale string (when the active locale is
 *     AI-translated AND the bilingual toggle is on).
 *
 * Existing `Text(...)` call sites need no other change — they render
 * the multi-line String as-is. The verification line is the human-vetted
 * Arabic translation in the current registry; it carries no separate
 * styling because that would require a different return type. Callers
 * that need to style the verification line independently (e.g. smaller
 * font, lower opacity) should use `BilingualText(R.string.X)` instead.
 *
 * Honesty clause: this layer makes the AI provenance visible by default;
 * it does NOT make AI translations correct. The maintainers do not
 * speak the AI-translated locale (currently Pashto, `ps`); we commit to
 * fixing layout/RTL/glyph bugs in this locale, not to the linguistic
 * accuracy of any individual string.
 */
package com.montathir.android.ui

import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.os.LocaleList
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.montathir.android.model.LocaleInfo
import com.montathir.android.model.Locales
import com.montathir.android.model.Settings

/**
 * Process-wide observable holder for the active locale tag.
 *
 * Picker call sites update this AFTER calling
 * `LocaleManager.setApplicationLocales(...)` — the system call
 * persists the choice across reboots and surfaces the per-app
 * Settings entry, but it would also recreate the activity
 * (default-cut to black, jarring) unless the activity declares
 * `android:configChanges="locale|layoutDirection"`. With the
 * configChanges flag set in the manifest, the activity is NOT
 * recreated; we own the in-Compose locale swap instead — a single-
 * frame recomposition with no animation, see `LocalizedApp` for the
 * rationale on why we removed the previous Crossfade.
 *
 * Initial value: the locale Android is already rendering against.
 * Re-read on every read site is fine because Compose subscribes to
 * the State via `value`.
 */
object LocaleState {
    val activeTag: MutableState<String?> = mutableStateOf(null)

    /** Sync from the system. Call once per Activity onCreate so the
     *  state reflects what the system has on disk (locale persists
     *  across app restarts). */
    fun syncFromSystem(ctx: Context) {
        val tag = ctx.getSystemService(LocaleManager::class.java)
            ?.applicationLocales
            ?.toLanguageTags()
            ?.takeIf { it.isNotEmpty() }
            ?.substringBefore(',')
        activeTag.value = tag
        // Pre-warm the configurationContext cache for every locale we
        // ship, on a background thread. The first build of a
        // configurationContext is the slow one — first AssetManager
        // open, first resource table parse for that locale. Doing
        // them once at startup means the first user-driven locale
        // change has a hot cache and renders in one frame, no
        // black flash. Failures are silent — pre-warming is a
        // perf optimisation, never a correctness boundary.
        runCatching {
            Locales.ALL.forEach { info ->
                contextCacheGet(ctx, info.tag)
                info.verificationLocale?.let { contextCacheGet(ctx, it) }
            }
        }
    }

    // -------- Config-context cache --------
    //
    // `createConfigurationContext` allocates an AssetManager and a
    // Resources object every call. `BilingualText`, `BilingualTextFixed`,
    // and `LanguagePickerOption` all call it indirectly (via
    // `localizedContext` / `stringInLocale`) on every recomposition
    // — for two locales each (vetted + AI). On a busy screen that's
    // dozens of allocations per frame. Caching by language code
    // collapses the cost to one allocation per locale per process
    // lifetime. Pre-warmed in `syncFromSystem` so the first user
    // tap also benefits.
    private val contextCache = mutableMapOf<String, Context>()

    fun contextCacheGet(base: Context, languageCode: String): Context {
        val key = languageCode
        contextCache[key]?.let { return it }
        val app = base.applicationContext
        val cfg = Configuration(app.resources.configuration)
        cfg.setLocales(LocaleList.forLanguageTags(languageCode))
        val built = app.createConfigurationContext(cfg)
        contextCache[key] = built
        return built
    }

    /** Apply a locale change. Updates the in-Compose state
     *  synchronously so the UI reflects the user's choice on the
     *  very next frame.
     *
     *  `persistToSystem`: when true, also writes to the system
     *  `LocaleManager.applicationLocales` so the choice persists
     *  across reboots and surfaces under system Settings → Apps →
     *  Montathir → Language. When false, only the in-Compose state
     *  flips — the choice is in-process only until a later
     *  `persistCurrentToSystem(...)` call.
     *
     *  Why the option exists: every `LocaleManager.applicationLocales =
     *  list` write triggers a system pause/resume + WindowInsets
     *  resync on the activity (~65ms), even with `configChanges=
     *  "locale|layoutDirection"` declared. That pause/resume paints
     *  the window background through and reads as a "black flash"
     *  when it lands inside a foreground activity. The fix is to
     *  avoid the system write while the user is interacting with the
     *  language picker on the welcome screen, then persist once at
     *  onDone() — by then the activity is already transitioning out
     *  to SettingsActivity, so the pause/resume is masked by the
     *  activity transition the user expects anyway. */
    fun apply(ctx: Context, tag: String?, persistToSystem: Boolean = true) {
        activeTag.value = tag
        if (persistToSystem) {
            persistCurrentToSystem(ctx)
        }
    }

    /** Write the current `activeTag` to the system `LocaleManager`.
     *  Called either from `apply(persistToSystem = true)` or
     *  explicitly at the end of onboarding so the system catches up
     *  with the in-Compose choice in one go. The write is dispatched
     *  to a background thread so the synchronous IPC doesn't block
     *  the frame; the system's resulting pause/resume lands shortly
     *  after, but if this is called during an activity transition
     *  (finish() + startActivity(...)) the pause/resume the system
     *  is already doing for the transition absorbs it. */
    fun persistCurrentToSystem(ctx: Context) {
        val tag = activeTag.value
        val list = if (tag.isNullOrEmpty())
            LocaleList.getEmptyLocaleList()
        else
            LocaleList.forLanguageTags(tag)
        ioExecutor.execute {
            runCatching {
                ctx.getSystemService(LocaleManager::class.java)?.applicationLocales = list
            }
        }
    }

    /** Single-thread executor for serialised LocaleManager writes.
     *  Single-thread so rapid taps land in order; the system
     *  ultimately stores the last value either way, but a strict
     *  ordering avoids any edge case where two writes race and the
     *  system reports an older value. */
    private val ioExecutor: java.util.concurrent.ExecutorService =
        java.util.concurrent.Executors.newSingleThreadExecutor { r ->
            Thread(r, "Montathir-locale-writer").apply { isDaemon = true }
        }
}

/**
 * CompositionLocal that exposes the active-locale Context. `tr()`
 * reads from this — NOT from `LocalContext` — so that overriding
 * the locale in Compose does not also override `LocalContext`
 * (which would break every Compose API that walks up the Context
 * chain to find the hosting `ComponentActivity`:
 * `rememberLauncherForActivityResult`, lifecycle, saved-state, the
 * back dispatcher, etc.). The default falls through to the
 * Activity context when no `LocalizedApp` wrapper is present (e.g.
 * in @Composable previews).
 */
val LocalLocalizedContext: ProvidableCompositionLocal<Context?> =
    staticCompositionLocalOf { null }

/**
 * Wrap a Compose tree so that:
 *
 *   - `tr(...)` and any other resource lookup that reads from
 *     `LocalLocalizedContext` resolves strings against the current
 *     `LocaleState.activeTag` (not the activity's frozen resources).
 *
 *   - Switching locale is a single-frame Compose recomposition: when
 *     `LocaleState.activeTag` flips, `remember(tag, baseCtx)` rebuilds
 *     the localized Context, the `CompositionLocalProvider` re-emits
 *     the new value, and the inner content recomposes against the new
 *     resources. No `Activity.recreate()` (the activity declares
 *     `configChanges="locale|layoutDirection"` in the manifest), no
 *     `Crossfade`. **Why no Crossfade:** an earlier draft wrapped the
 *     content in `Crossfade(tween(300))`, which produced an
 *     intermittent perceived dim flash because at the midpoint of the
 *     tween both layers sit at ~50% alpha — when source and target
 *     locale render identical or near-identical content (e.g. System
 *     Default → English on an English device, or English → English
 *     reload), the user sees the same text fading down to ~75%
 *     brightness then back up. With Crossfade removed, content swaps
 *     within a single frame; no overlap, no dim.
 *
 *   - `LocalContext` is left untouched so that `rememberLauncher
 *     ForActivityResult`, `LocalLifecycleOwner`, the saved-state
 *     registry, and every other CompositionLocal that walks up the
 *     Context chain to find the hosting `ComponentActivity` keeps
 *     working. An earlier version overrode `LocalContext` and
 *     crashed at QR-launcher creation time with
 *     "No ActivityResultRegistryOwner was provided…" — see the
 *     regression-test comment in `LocaleResourceResolutionTest`.
 *
 * Place this directly inside each Activity's `setContent { ... }`
 * (and inside the theme), wrapping the `SelectionContainer`. Order:
 * theme → LocalizedApp → SelectionContainer → screen content.
 */
@Composable
fun LocalizedApp(content: @Composable () -> Unit) {
    val baseCtx = LocalContext.current
    val tag = LocaleState.activeTag.value
    // Explicit app-language choices always get an explicit localized
    // configuration context. Do NOT reuse `baseCtx` for explicit
    // English just because the device language is English: after a
    // prior French selection, Android may have updated the Activity's
    // resources in-place while configChanges prevents recreation. If
    // explicit English reuses that Activity context, English screens
    // can keep rendering French until the next Activity restart.
    // System default is the only path that intentionally uses baseCtx.
    val explicitTag = tag?.takeIf { it.isNotEmpty() }
    val target = explicitTag ?: "system"
    val localized = remember(explicitTag, baseCtx) {
        explicitTag?.let { localizedContext(baseCtx, it) } ?: baseCtx
    }
    androidx.compose.runtime.key(target) {
        CompositionLocalProvider(LocalLocalizedContext provides localized) {
            content()
        }
    }
}

/** Read the BCP-47 language tag of the locale Android is currently
 *  resolving resources against. Reads through the system
 *  `LocaleManager` directly — minSdk 33 makes the platform API
 *  available on every supported release without an AppCompat
 *  back-port. */
internal fun activeLocaleTag(ctx: Context): String? =
    ctx.getSystemService(LocaleManager::class.java)
        ?.applicationLocales
        ?.toLanguageTags()
        ?.takeIf { it.isNotEmpty() }
        ?.substringBefore(',')

/** The active-locale `LocaleInfo` (or null when the active locale isn't
 *  in our registry, which happens when the user is on the system
 *  default and the system locale isn't one we ship). Reads through
 *  `LocaleState.activeTag` so that a Compose-level locale flip is
 *  picked up on the next recomposition without needing an activity
 *  recreation. */
@Composable
fun activeLocaleInfo(): LocaleInfo? = Locales.byTag(LocaleState.activeTag.value)

/** Build a `Context` whose `getString(...)` resolves against the given
 *  BCP-47 language tag, regardless of what the app's active locale is.
 *  Used to fetch the verification-locale string for bilingual rendering.
 *
 *  Implementation note: uses `Configuration.setLocales(LocaleList)`
 *  (not `setLocale(Locale)`) AND always derives from the application
 *  context (not the possibly-already-overridden inner Context). The
 *  `LocaleList` form is the BCP-47-correct path for 3-letter ISO 639-3
 *  codes like `ps` — `setLocale(Locale.forLanguageTag("ps"))` was
 *  observed to occasionally fail to resolve `values-b+ps/` resources
 *  when the base Context was already a configurationContext (the
 *  consent-dialog showed only Arabic instead of bilingual Arabic +
 *  Pashto because the Pashto lookup returned the English fallback,
 *  which `BilingualTextFixed` then suppressed as "ai equals empty").
 *  Anchoring on `applicationContext` ensures we override a clean base
 *  config every time. */
private fun localizedContext(base: Context, tag: String): Context =
    LocaleState.contextCacheGet(base, tag)

/** Interleave a vetted-locale string and an AI-locale string
 *  paragraph by paragraph. Splits both on the paragraph separator
 *  ("\n\n", which is what our strings.xml resources use to break
 *  paragraphs) and emits the vetted/AI pairs stacked top-to-bottom.
 *  When the paragraph counts disagree (e.g. the AI collapsed two
 *  paragraphs into one) we fall back to a whole-string stack so
 *  neither half is silently truncated.
 *
 *  Two separators are used so the result reads correctly on both
 *  body-prose and tight-surface (button, single-line) sinks:
 *
 *    - INNER (within a pair, vetted → ai): single newline `\n`. A
 *      pair always renders as two lines: vetted on top, ai below.
 *    - OUTER (between pairs): paragraph break `\n\n`. Multi-pair
 *      stacks get a visible gap between pairs.
 *
 *  Why this matters: an earlier version used `\n\n` for both
 *  separators, which produced THREE rendered lines for a single-pair
 *  stack ("vetted", empty, "ai"). On tight surfaces that cap
 *  rendering at `maxLines = 2` (button labels, in particular), only
 *  the first two lines fit — vetted + empty — and the AI half was
 *  silently clipped. That manifested as the AI-consent dialog
 *  buttons rendering only the Arabic vetted text on Pashto, with
 *  the Pashto half missing. Using `\n` between vetted and ai of
 *  the same pair gives the expected two-line render on any tight
 *  surface, while preserving the two-paragraph gap between pairs
 *  on body-prose surfaces.
 *
 *  The AI / active-locale half is intentionally listed FIRST in
 *  every pair, with the verification-locale half SECOND, per the
 *  CLAUDE.md "Bilingual rendering: active locale always on top,
 *  verification language smaller and faded underneath" rule. The
 *  user picked the active locale because that's what they want to
 *  read; the verification language is a fallback / confidence
 *  signal, visually demoted (smaller, faded) on widgets that style
 *  per-line. On surfaces that render the result as a single `Text`
 *  with no per-line styling, the order alone still encodes the
 *  hierarchy: active first, verification second. */
private fun interleaveByParagraph(vetted: String, ai: String): String {
    val paraSep = "\n\n"
    val vettedParas = vetted.split(paraSep)
    val aiParas = ai.split(paraSep)
    if (vettedParas.size != aiParas.size) {
        return "$ai$paraSep$vetted"
    }
    val innerSep = "\n"
    return buildString {
        for (i in aiParas.indices) {
            if (i > 0) append(paraSep)
            append(aiParas[i])
            append(innerSep)
            append(vettedParas[i])
        }
    }
}

/**
 * Single-locale variant of `tr(...)`. Returns the active locale's
 * string with NO bilingual interleaving, regardless of locale
 * provenance or bilingual-mode setting. Use this on tight UI
 * surfaces where the bilingual stack breaks layout: button labels,
 * `TopAppBar` titles, single-line tab captions, and any other slot
 * where the rendered text must fit one or two short lines. Body
 * copy and prose stay on `tr(...)` / `BilingualText(...)` so the
 * AI provenance disclosure surfaces where the reader has room to
 * verify against the vetted text. The picker-option entries
 * deliberately render BOTH names (Pashto + Arabic) via custom
 * stacking — they're not affected by this helper.
 */
@Composable
fun trSingle(@StringRes id: Int, vararg formatArgs: Any): String {
    val resCtx = LocalLocalizedContext.current ?: LocalContext.current
    return if (formatArgs.isEmpty()) resCtx.getString(id)
    else resCtx.getString(id, *formatArgs)
}

/**
 * Drop-in replacement for `stringResource(@StringRes id)`. Returns the
 * AI-locale string alone when bilingual mode is off or the active
 * locale is human-vetted. When the active locale is AI-translated and
 * bilingual mode is on, returns the verification-locale string with
 * the AI string interleaved paragraph-by-paragraph (Arabic para 1,
 * Pashto para 1, Arabic para 2, Pashto para 2, …) so the reader can
 * cross-check each paragraph against its human-vetted source.
 */
@Composable
fun tr(@StringRes id: Int, vararg formatArgs: Any): String {
    // Resource lookup goes through `LocalLocalizedContext` (set by
    // `LocalizedApp`), falling back to the activity context when
    // there's no wrapper (e.g. previews). `LocalContext` is NOT
    // touched here — it must remain the Activity for activity-result,
    // lifecycle, saved-state, and back-dispatcher lookups to work.
    val resCtx = LocalLocalizedContext.current ?: LocalContext.current
    val ctxForSettings = LocalContext.current
    // IMPORTANT: getString(id, *emptyArray) STILL invokes String.format
    // and throws MissingFormatArgumentException on strings that
    // legitimately contain a `%1$s` template the caller intends to
    // substitute later via String.format. Only invoke the formatting
    // overload when args are actually present; otherwise return the
    // raw template.
    val primary = if (formatArgs.isEmpty()) resCtx.getString(id) else resCtx.getString(id, *formatArgs)

    val info = activeLocaleInfo() ?: return primary
    if (!info.isAiTranslated || info.verificationLocale == null) return primary
    // Per-string provenance: even on an AI-flagged locale, a key in
    // the locale's `vettedKeys` has been reviewed by a fluent human
    // and rendered single-language (no bilingual stack). Per CLAUDE.md
    // `Per-string provenance: partial human review does NOT promote
    // the locale`.
    if (resourceEntryName(resCtx, id) in info.vettedKeys) return primary

    val settings = remember(ctxForSettings) { Settings(ctxForSettings) }

    return runCatching {
        val verifCtx = localizedContext(ctxForSettings, info.verificationLocale)
        val vetted = if (formatArgs.isEmpty()) verifCtx.getString(id) else verifCtx.getString(id, *formatArgs)
        if (primary.isBlank()) return@runCatching vetted
        if (!settings.bilingualMode) return@runCatching primary
        if (vetted == primary) primary else interleaveByParagraph(vetted, primary)
    }.getOrDefault(primary)
}

/** Resolve a string resource id to its `name` attribute (the key in
 *  `strings.xml`). Used by per-string provenance lookups against
 *  `LocaleInfo.vettedKeys`. Returns null if the resource id doesn't
 *  resolve — defensive against pruned or merged resources. */
internal fun resourceEntryName(ctx: Context, @StringRes id: Int): String? = runCatching {
    ctx.resources.getResourceEntryName(id)
}.getOrNull()

/** Non-composable variant for code paths that already hold a Context
 *  (e.g. notification builders, broadcast receivers). Bilingual mode is
 *  honored but `getApplicationLocales()` is the source of truth either
 *  way. */
fun tr(ctx: Context, @StringRes id: Int, vararg formatArgs: Any): String {
    // IMPORTANT: getString(id, *emptyArray) STILL invokes String.format
    // and throws MissingFormatArgumentException on strings that
    // legitimately contain a `%1$s` template the caller intends to
    // substitute later via String.format. Only invoke the formatting
    // overload when args are actually present; otherwise return the
    // raw template.
    val primary = if (formatArgs.isEmpty()) ctx.getString(id) else ctx.getString(id, *formatArgs)
    val info = Locales.byTag(activeLocaleTag(ctx)) ?: return primary
    if (!info.isAiTranslated || info.verificationLocale == null) return primary
    val settings = Settings(ctx)
    return runCatching {
        val verifCtx = localizedContext(ctx, info.verificationLocale)
        val vetted = if (formatArgs.isEmpty()) verifCtx.getString(id) else verifCtx.getString(id, *formatArgs)
        if (primary.isBlank()) return@runCatching vetted
        if (!settings.bilingualMode) return@runCatching primary
        if (vetted == primary) primary else interleaveByParagraph(vetted, primary)
    }.getOrDefault(primary)
}

/** Read a single string resource in an explicitly-named locale,
 *  regardless of the app's currently-active locale. Used by the
 *  AI-consent dialog, which must render its disclaimer in BOTH the
 *  verification locale (Arabic) and the AI locale being adopted
 *  (Pashto), so the user sees the warning in a language they can
 *  read no matter which language the app is currently in. */
fun stringInLocale(
    ctx: Context,
    @StringRes id: Int,
    localeTag: String,
    vararg formatArgs: Any,
): String {
    val lctx = localizedContext(ctx, localeTag)
    return if (formatArgs.isEmpty()) lctx.getString(id) else lctx.getString(id, *formatArgs)
}

/** Render a string in two named locales, vetted-first and
 *  interleaved paragraph-by-paragraph. Use when the active-locale
 *  routing of `tr()` is the wrong fit — chiefly the AI-consent
 *  dialog, which must always show the vetted+AI pair regardless of
 *  what the app's current locale is. */
fun bilingualString(
    ctx: Context,
    @StringRes id: Int,
    vettedTag: String,
    aiTag: String,
    vararg formatArgs: Any,
): String {
    val vetted = stringInLocale(ctx, id, vettedTag, *formatArgs)
    val ai = stringInLocale(ctx, id, aiTag, *formatArgs)
    if (ai.isBlank()) return vetted
    if (vetted == ai) return vetted
    return interleaveByParagraph(vetted, ai)
}

/** RTL/LTR map for the locales we ship. Pashto (ps) and Maldivian
 *  (dv) are RTL; Arabic is RTL. Keeping the
 *  table local so the composable doesn't reach into Android's CLDR
 *  database for a two-row lookup. */
private fun layoutDirectionFor(tag: String?): LayoutDirection = when (tag) {
    "ar", "ps", "dv" -> LayoutDirection.Rtl
    else -> LayoutDirection.Ltr
}

/**
 * Bilingual rendering composable — replaces `Text(tr(R.string.X))` at
 * call sites where the bilingual stack needs visual differentiation.
 *
 *   - Human-vetted active locale OR bilingual mode off → renders one
 *     `Text` with the active-locale string in the supplied `style`.
 *   - AI active locale + bilingual mode on → renders a `Column` of
 *     paragraph pairs. Each pair is two stacked `Text`s: vetted on
 *     top in the supplied `style`, AI underneath in
 *     `secondaryStyle` (defaults to `bodySmall` + 0.7-alpha
 *     onSurface). Tight spacing within a pair, larger spacing
 *     between pairs so paragraph boundaries are obvious.
 *
 * Each `Text` is wrapped in a `CompositionLocalProvider` that pins
 * the layout direction to its locale's natural one (RTL for Arabic,
 * LTR for Pashto / English / French). Without this, an Arabic line
 * inside a Pashto screen would inherit the screen's LTR direction and
 * left-align right-to-left text, which looks broken.
 *
 * Use this composable for body copy, descriptions, banner text, and
 * any place where the bilingual stack needs to read as TWO things
 * rather than one wall of text. Buttons, single-word labels, and
 * picker entries with custom layouts can stay on `Text(tr(...))`.
 */
@Composable
fun BilingualText(
    @StringRes id: Int,
    vararg formatArgs: Any,
    modifier: Modifier = Modifier,
    style: TextStyle = LocalTextStyle.current,
    secondaryStyle: TextStyle? = null,
) {
    // See `tr()` — resource lookup goes through
    // `LocalLocalizedContext`; `LocalContext` stays the Activity so
    // Settings (which holds an EncryptedSharedPrefs handle keyed on
    // application context) keeps working.
    val resCtx = LocalLocalizedContext.current ?: LocalContext.current
    val ctx = LocalContext.current
    val info = activeLocaleInfo()
    val settings = remember(ctx) { Settings(ctx) }

    val primary = if (formatArgs.isEmpty()) resCtx.getString(id) else resCtx.getString(id, *formatArgs)
    val activeDir = layoutDirectionFor(info?.tag)

    // Single-language path: human-vetted locale OR bilingual off OR
    // verification missing OR THIS specific key is in the locale's
    // `vettedKeys` (per-string provenance, see CLAUDE.md
    // `Per-string provenance: partial human review does NOT promote
    // the locale`).
    val keyName = resourceEntryName(resCtx, id)
    val keyIsVetted = info != null && keyName != null && keyName in info.vettedKeys
    if (info == null
        || !info.isAiTranslated
        || info.verificationLocale == null
        || !settings.bilingualMode
        || keyIsVetted) {
        CompositionLocalProvider(LocalLayoutDirection provides activeDir) {
            Text(text = primary, style = style, modifier = modifier)
        }
        return
    }

    val verifTag = info.verificationLocale
    val verifDir = layoutDirectionFor(verifTag)
    val vetted = runCatching {
        val verifCtx = createConfigurationContextFor(ctx, verifTag)
        if (formatArgs.isEmpty()) verifCtx.getString(id) else verifCtx.getString(id, *formatArgs)
    }.getOrDefault(primary)

    if (primary.isBlank()) {
        CompositionLocalProvider(LocalLayoutDirection provides verifDir) {
            Text(text = vetted, style = style, modifier = modifier)
        }
        return
    }

    if (vetted == primary) {
        CompositionLocalProvider(LocalLayoutDirection provides activeDir) {
            Text(text = primary, style = style, modifier = modifier)
        }
        return
    }

    val sep = "\n\n"
    val vettedParas = vetted.split(sep)
    val aiParas = primary.split(sep)
    val pairs: List<Pair<String, String>> = if (vettedParas.size == aiParas.size) {
        vettedParas.zip(aiParas)
    } else {
        // Paragraph-count mismatch: fall back to a single pair so
        // neither half is silently truncated.
        listOf(vetted to primary)
    }

    // Secondary style: drop one typography step + dim alpha. Use
    // bodySmall as the floor so sizes don't collapse below readable.
    val secondary = secondaryStyle ?: MaterialTheme.typography.bodySmall.copy(
        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
    )

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        pairs.forEach { (vettedPara, aiPara) ->
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                // Active locale (AI) on TOP, primary `style`. Per
                // CLAUDE.md `Bilingual rendering: active locale
                // always on top, verification language smaller and
                // faded underneath`. BIDI-wrapped via FSI/PDI so a
                // paragraph that starts with a digit or Latin
                // punctuation isn't mis-classified by the Unicode
                // BIDI algorithm.
                CompositionLocalProvider(LocalLayoutDirection provides activeDir) {
                    Text(
                        text = "⁨${aiPara}⁩",
                        style = style,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                // Verification locale BELOW, secondary style
                // (smaller + faded).
                CompositionLocalProvider(LocalLayoutDirection provides verifDir) {
                    Text(
                        text = "⁨${vettedPara}⁩",
                        style = secondary,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}

/** Bilingual variant whose vetted+AI pair is fixed by tags rather than
 *  the active locale — mirror of `bilingualString(...)` at the
 *  composable layer. Used by the AI-consent dialog whose disclaimer
 *  must render in the verification locale + AI locale regardless of
 *  what locale is currently active. */
@Composable
fun BilingualTextFixed(
    @StringRes id: Int,
    vettedTag: String,
    aiTag: String,
    formatArgs: Array<out Any> = emptyArray(),
    modifier: Modifier = Modifier,
    style: TextStyle = LocalTextStyle.current,
    secondaryStyle: TextStyle? = null,
) {
    val ctx = LocalContext.current
    val vetted = runCatching {
        val c = createConfigurationContextFor(ctx, vettedTag)
        if (formatArgs.isEmpty()) c.getString(id) else c.getString(id, *formatArgs)
    }.getOrDefault("")
    val ai = runCatching {
        val c = createConfigurationContextFor(ctx, aiTag)
        if (formatArgs.isEmpty()) c.getString(id) else c.getString(id, *formatArgs)
    }.getOrDefault("")

    val vettedDir = layoutDirectionFor(vettedTag)
    val aiDir = layoutDirectionFor(aiTag)

    if (vetted == ai || vetted.isEmpty() || ai.isEmpty()) {
        val singleText = vetted.ifEmpty { ai }
        CompositionLocalProvider(LocalLayoutDirection provides vettedDir) {
            Text(text = singleText, style = style, modifier = modifier)
        }
        return
    }

    val sep = "\n\n"
    val vettedParas = vetted.split(sep)
    val aiParas = ai.split(sep)
    val pairs = if (vettedParas.size == aiParas.size) vettedParas.zip(aiParas)
                else listOf(vetted to ai)

    val secondary = secondaryStyle ?: MaterialTheme.typography.bodySmall.copy(
        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
    )

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        pairs.forEach { (vettedPara, aiPara) ->
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                // AI / active locale TOP, primary style.
                // Verification BELOW, secondary (smaller + faded).
                // Per CLAUDE.md `Bilingual rendering: active locale
                // always on top`.
                CompositionLocalProvider(LocalLayoutDirection provides aiDir) {
                    Text(text = aiPara, style = style)
                }
                CompositionLocalProvider(LocalLayoutDirection provides vettedDir) {
                    Text(text = vettedPara, style = secondary)
                }
            }
        }
    }
}

/** Internal helper — same as `localizedContext` but exposed for the
 *  composable variants above. Pure read-side; safe to call repeatedly. */
private fun createConfigurationContextFor(base: Context, tag: String): Context =
    localizedContext(base, tag)
