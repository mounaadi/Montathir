/*
 * SPDX-License-Identifier: AGPL-3.0-or-later OR PolyForm-Small-Business-1.0.0
 * Copyright (C) 2026 The Montathir project.
 *
 * Locale registry. Two pieces of metadata that the standard Android
 * resource framework does NOT capture:
 *
 *   1. `isAiTranslated` — true when the strings file was produced by a
 *      machine-translation model rather than a fluent human translator.
 *      Surfaced in the UI so the user knows the strings are unverified.
 *
 *   2. `verificationLocale` — for AI-translated locales, the language
 *      tag of a HUMAN-VETTED locale most likely to be readable by the
 *      same user. The bilingual rendering mode shows the AI string
 *      stacked above the verification-locale string so a bilingual
 *      reader can spot mistranslations.
 *
 * --------------------------------------------------------------------
 * Checklist for adding a new locale (run before deciding `isAiTranslated`)
 * --------------------------------------------------------------------
 *
 * Run all five checks. If any one of them flags the language, set
 * `isAiTranslated = true` and pick a `verificationLocale` a fluent
 * reader of the new locale is likely to also read.
 *
 *   1. Model training-data coverage. Does the translation model used
 *      to produce the strings file have substantial training data in
 *      this language? Modern LLMs are well-resourced for ~50-100
 *      languages and shaky for the long tail. If the language sits in
 *      the long tail, output quality drops sharply on idioms,
 *      morphology, and domain-specific vocabulary. Flag.
 *
 *   2. Script standardisation. Single dominant script with stable
 *      orthography → fine. Multiple competing scripts (Arabic /
 *      Latin / regional variants) or recent standardisation
 *      (post-2000) → corpus is fragmented across scripts; AI quality
 *      drops. Flag.
 *
 *   3. Joshi et al. 2020 resource tier. The NLP research community
 *      classifies languages 0-5 in "The State and Fate of Linguistic
 *      Diversity":
 *        Class 5 (English, Spanish, French, German, …) — fine
 *        Class 4 (Hindi, Korean, …) — fine
 *        Class 3 (Welsh, Swahili) — usable with review
 *        Class 0-2 (most African / indigenous / most Berber) — flag
 *      Hard-code the class once per locale-add; the list is public
 *      and rarely changes.
 *
 *   4. One-line rule (use this when (1)-(3) are inconvenient to
 *      check). "Does this language have a Wikipedia with >100K
 *      articles AND a single dominant standardised script?" If no on
 *      either: flag.
 *
 *   5. Round-trip sanity check. After AI-translating a handful of UI
 *      strings, translate them back to the source language with the
 *      same model. If the round-trip differs meaningfully from the
 *      original, the model isn't handling the language well — flag.
 *      Catches cases where a language scores well on (1)-(4) but the
 *      specific model still struggles, often true for complex
 *      morphology (Finnish, Hungarian, Tamazight).
 *
 * Design principle: be conservative — when in doubt, set
 * `isAiTranslated = true`. The cost of over-flagging is a slightly
 * noisier consent dialog; the cost of under-flagging is shipping
 * unverified translations as if they were vetted. The asymmetry
 * favours over-flagging.
 *
 * Default stance — AI until proven human (MANDATORY): the five-check
 * classification above determines whether a `verificationLocale` is
 * needed and how heavily to lean on the bilingual UI machinery; it
 * does NOT determine whether `isAiTranslated` is true. ANY locale
 * whose strings file has not been actively reviewed end-to-end by a
 * fluent human translator is `isAiTranslated = true` — regardless of
 * Joshi tier, regardless of how clean the round-trip looks, regardless
 * of how fluent the model output reads. A tier-5 language with a
 * tier-5 model is still AI-translated until a human has read every
 * string. Flipping the flag to `false` requires a commit message that
 * names the human reviewer and what they verified; a passing
 * five-check score is not sufficient on its own. The flag is about
 * provenance (was a human in the loop?), not apparent quality —
 * fluent AI output is still AI output, and the user must see the
 * AI-provenance disclosure to decide whether to trust it.
 *
 * Honesty clause (project policy): we, the maintainers, do NOT speak
 * Pashto, Kabyle, Chinese, Japanese, or Maldivian/Dhivehi. Those
 * strings files are machine-generated. We commit to fixing layout /
 * overflow / RTL / glyph-rendering bugs in those locales because
 * those are language-independent UI concerns; we do NOT commit to
 * the linguistic correctness of any individual string. Native
 * speakers are explicitly invited to send corrections, which we will
 * promote to human-vetted (`isAiTranslated = false`) once reviewed.
 *
 * Worked example — Pashto (ps) currently in the registry below:
 *   (1) shaky model coverage; (2) Arabic script / regional Latin
 *   transliteration / Persian-derived conventions can compete;
 *   (3) long-tail resource profile; (4) no single digital-corpus
 *   winner; (5) round-trip drifts noticeably. Five flags →
 *   `isAiTranslated = true`, verification locale `ar`.
 */
package com.montathir.android.model

import android.content.Context

data class LocaleInfo(
    /** BCP-47 language tag, e.g. "en", "fr", "ar", "zgh". */
    val tag: String,
    /**
     * Human-readable label, ALWAYS in the locale's own script
     * (English / Français / العربية / ⵜⴰⵎⴰⵣⵉⵖⵜ). Picked so the user
     * sees the option in their own language even when the app is
     * currently in a different one.
     */
    val displayName: String,
    /**
     * For AI-translated locales: the name of THIS language as written
     * in the verification locale (e.g. "پښتو" — Pashto written in Arabic
     * script).
     * Used in the language picker so the entry shows both the
     * AI-language script the speaker recognises AND a vetted-locale
     * name as a fallback in case the AI script renders incorrectly on
     * the device or the speaker reads only the vetted language. Null
     * for human-vetted locales (no second name needed).
     */
    val vettedDisplayName: String? = null,
    /** True iff the strings file is machine-translated. */
    val isAiTranslated: Boolean,
    /**
     * For AI-translated locales: the BCP-47 tag of a human-vetted
     * locale a fluent reader of `tag` is likely to also read. For
     * Tamazight (`zgh`) → Arabic (`ar`), since Tamazight speakers in
     * Morocco / Algeria typically read Arabic. Null for human-vetted
     * locales.
     */
    val verificationLocale: String?,
    /**
     * String-resource keys (the `name` attribute in `strings.xml`)
     * that a fluent human reviewer has signed off on for THIS
     * locale. Per CLAUDE.md `Per-string provenance: partial human
     * review does NOT promote the locale`, this set captures the
     * progress signal of partial review without promoting the
     * locale-level `isAiTranslated` flag. AI rendering (consent
     * banner, bilingual stack) suppresses on a per-string basis
     * for keys in this set; everything else still gets the AI
     * treatment.
     *
     * Default empty: a locale with `isAiTranslated = true` and an
     * empty `vettedKeys` is fully AI. As reviewers go through the
     * file, they add keys they've signed off on. Promoting the
     * locale-level flag to `isAiTranslated = false` requires every
     * key in the strings file to be in this set AND a named
     * reviewer in the commit message.
     *
     * The set is checked at parity time (`LocaleParityTest`) — every
     * key listed here must exist in the locale's strings.xml AND in
     * the source. Removing a key from strings.xml without removing
     * it here is a regression.
     */
    val vettedKeys: Set<String> = emptySet(),
)

object Locales {
    val ALL: List<LocaleInfo> = listOf(
        LocaleInfo(
            tag = "en",
            displayName = "English",
            isAiTranslated = false,
            verificationLocale = null,
        ),
        LocaleInfo(
            tag = "fr",
            displayName = "Français",
            isAiTranslated = false,
            verificationLocale = null,
        ),
        LocaleInfo(
            tag = "ar",
            displayName = "العربية",
            isAiTranslated = false,
            verificationLocale = null,
        ),
        LocaleInfo(
            // ISO 639-1 `ps` = Pashto, written here in Arabic script.
            // The locale is machine-generated and uses Arabic as the
            // human-vetted verification language.
            tag = "ps",
            displayName = "پښتو",
            vettedDisplayName = "العربية",
            isAiTranslated = true,
            // Verification fallback: Arabic. Pashto readers commonly
            // read Arabic-script UI well enough to compare against a
            // human-vetted Arabic fallback.
            verificationLocale = "ar",
        ),
        LocaleInfo(
            // ISO 639-3 `kab` = Kabyle. Machine-generated; French is
            // the human-vetted verification language for bilingual UI.
            tag = "kab",
            displayName = "Taqbaylit",
            vettedDisplayName = "Kabyle",
            isAiTranslated = true,
            verificationLocale = "fr",
        ),
        LocaleInfo(
            // ISO 639-1 `zh` = Chinese. Machine-generated; English is
            // the human-vetted verification language.
            tag = "zh",
            displayName = "中文",
            vettedDisplayName = "Chinese",
            isAiTranslated = true,
            verificationLocale = "en",
        ),
        LocaleInfo(
            // ISO 639-1 `ja` = Japanese. Machine-generated; English is
            // the human-vetted verification language.
            tag = "ja",
            displayName = "日本語",
            vettedDisplayName = "Japanese",
            isAiTranslated = true,
            verificationLocale = "en",
        ),
        LocaleInfo(
            // ISO 639-1 `dv` = Maldivian/Dhivehi. Machine-generated;
            // English is the human-vetted verification language.
            tag = "dv",
            displayName = "ދިވެހި",
            vettedDisplayName = "Maldivian",
            isAiTranslated = true,
            verificationLocale = "en",
        ),
    )

    fun byTag(tag: String?): LocaleInfo? = ALL.firstOrNull { it.tag == tag }

    /**
     * Heuristic for "AI models struggle enough here to deserve the
     * warning line". This reads the Wikipedia-derived local asset so
     * the threshold is backed by data checked into the repo instead of
     * hardcoded constants.
     */
    fun shouldSurfaceAiDifficulty(ctx: Context, info: LocaleInfo): Boolean {
        val data = LocaleDifficultyData.load(ctx)
        val entry = data[info.tag] ?: return false
        return entry.estimatedSpeakerMillions < 25.0 || entry.digitalCorpusScore < 25_000
    }
}

data class LocaleDifficultyEntry(
    val estimatedSpeakerMillions: Double,
    val digitalCorpusScore: Int,
)

object LocaleDifficultyData {
    private const val ASSET_NAME = "locale_difficulty.json"
    @Volatile private var cache: Map<String, LocaleDifficultyEntry>? = null

    fun load(ctx: Context): Map<String, LocaleDifficultyEntry> {
        cache?.let { return it }
        val loaded = loadFromAssetManager(ctx)
            ?: loadFromClasspath()
            ?: loadFromRepoFile()
            ?: emptyMap()
        if (loaded.isNotEmpty()) {
            cache = loaded
        }
        return loaded
    }

    private fun loadFromAssetManager(ctx: Context): Map<String, LocaleDifficultyEntry>? =
        runCatching {
            ctx.applicationContext.assets.open(ASSET_NAME).use { stream ->
                parse(stream.bufferedReader(Charsets.UTF_8).use { it.readText() })
            }
        }.getOrNull()

    private fun loadFromClasspath(): Map<String, LocaleDifficultyEntry>? =
        runCatching {
            val stream = LocaleDifficultyData::class.java.classLoader
                ?.getResourceAsStream("assets/$ASSET_NAME")
                ?: return@runCatching null
            stream.bufferedReader(Charsets.UTF_8).use { reader ->
                parse(reader.readText())
            }
        }.getOrNull()

    private fun loadFromRepoFile(): Map<String, LocaleDifficultyEntry>? =
        runCatching {
            val file = java.io.File("src/main/assets/$ASSET_NAME")
            if (!file.isFile) return@runCatching null
            parse(file.readText())
        }.getOrNull()

    private fun parse(text: String): Map<String, LocaleDifficultyEntry> {
        val entryRegex = Regex(
            "\"([a-z]{2,3})\"\\s*:\\s*\\{\\s*" +
                "\"estimatedSpeakerMillions\"\\s*:\\s*([0-9.]+)\\s*,\\s*" +
                "\"digitalCorpusScore\"\\s*:\\s*([0-9]+)\\s*\\}",
            setOf(RegexOption.DOT_MATCHES_ALL)
        )
        return buildMap {
            entryRegex.findAll(text).forEach { match ->
                put(
                    match.groupValues[1],
                    LocaleDifficultyEntry(
                        estimatedSpeakerMillions = match.groupValues[2].toDouble(),
                        digitalCorpusScore = match.groupValues[3].toInt(),
                    ),
                )
            }
        }
    }
}
