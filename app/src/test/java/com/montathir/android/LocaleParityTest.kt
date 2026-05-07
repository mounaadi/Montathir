/*
 * SPDX-License-Identifier: AGPL-3.0-or-later OR PolyForm-Small-Business-1.0.0
 * Copyright (C) 2026 The Montathir project.
 *
 * Locale key-parity test. Enforces the rule from CLAUDE.md "Boundary 5
 * — Localisation + AI-translation provenance":
 *
 *   "Each locale must have parity on keys with the source locale —
 *    a missing key falls back to the source, which is correct
 *    under-the-hood but means the missing-key locale silently mixes
 *    scripts. Verify parity in CI."
 *
 * The test scans every `res/values-<lang>/strings.xml` against
 * `res/values/strings.xml` and asserts:
 *
 *   - Every key in the source locale exists in every other locale.
 *     Missing keys cause silent script-mixing at runtime (e.g. an
 *     Arabic UI suddenly showing one English fallback string in the
 *     middle of an Arabic screen). Fail-loudly at build time instead.
 *
 *   - Every key in a non-source locale also exists in the source.
 *     Stray keys mean the locale was edited in isolation and the
 *     source has drifted away from it; promote or remove explicitly,
 *     don't let the drift accumulate.
 *
 * Pure parsing — no Android framework needed; runs as a plain JUnit
 * test against the working tree's res/ directory.
 */
package com.montathir.android

import com.montathir.android.model.Locales
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class LocaleParityTest {

    private val resDir = File("src/main/res")
    private val sourceTag = "values"

    @Test
    fun every_locale_has_the_same_keys_as_the_source() {
        require(resDir.isDirectory) { "expected res/ at ${resDir.absolutePath}" }

        val sourceKeys = readKeys(File(resDir, "$sourceTag/strings.xml"))
        require(sourceKeys.isNotEmpty()) {
            "source locale ($sourceTag/strings.xml) has zero keys; refusing to assert parity"
        }

        val problems = mutableListOf<String>()
        resDir.listFiles()
            ?.filter { it.isDirectory && it.name.startsWith("values-") }
            ?.sortedBy { it.name }
            ?.forEach { localeDir ->
                val stringsFile = File(localeDir, "strings.xml")
                if (!stringsFile.exists()) return@forEach  // not every values-X has strings
                val localeKeys = readKeys(stringsFile)
                val missing = sourceKeys - localeKeys
                val extra = localeKeys - sourceKeys
                if (missing.isNotEmpty()) {
                    problems += "${localeDir.name}: missing ${missing.size} key(s) " +
                        "present in source: ${missing.sorted()}"
                }
                if (extra.isNotEmpty()) {
                    problems += "${localeDir.name}: has ${extra.size} extra key(s) " +
                        "absent from source: ${extra.sorted()}"
                }
            }

        assertTrue(
            "Locale key-parity violations:\n  " + problems.joinToString("\n  "),
            problems.isEmpty(),
        )
    }

    @Test
    fun protocol_json_examples_are_not_translatable_resources() {
        val problems = mutableListOf<String>()
        resDir.listFiles()
            ?.filter { it.isDirectory && it.name.startsWith("values") }
            ?.sortedBy { it.name }
            ?.forEach { valuesDir ->
                val stringsFile = File(valuesDir, "strings.xml")
                if (!stringsFile.exists()) return@forEach
                val keys = readKeys(stringsFile)
                if ("settings_pair_payload_placeholder" in keys) {
                    problems += "${valuesDir.name}/strings.xml still exposes " +
                        "settings_pair_payload_placeholder. JSON protocol field " +
                        "names must be hardcoded English identifiers, not " +
                        "translatable resources."
                }
            }

        assertTrue(
            "Translatable protocol JSON placeholder violations:\n  " +
                problems.joinToString("\n  "),
            problems.isEmpty(),
        )
    }

    /**
     * Regression: every locale registered in `Locales.ALL` must have a
     * `strings.xml` at the directory Android's resource resolver
     * actually accepts for that tag. The trap this test exists to
     * catch: 3-letter ISO 639-3 codes MUST live under
     * `values-b+<tag>/`, not `values-<tag>/`. Bare `values-<tag>/`
     * is silently skipped by the resource resolver and the app falls
     * through to the default English values regardless of
     * `setApplicationLocales("<tag>")`. Two-letter ISO 639-1 codes
     * accept either form; we still enforce the bare form for
     * consistency. Tags carrying region/script subtags must use the
     * `b+` form.
     */
    @Test
    fun every_registered_locale_resolves_to_an_existing_strings_xml() {
        val problems = mutableListOf<String>()
        Locales.ALL.forEach { info ->
            val tag = info.tag
            val expectedDir = expectedValuesDirFor(tag)
            val expected = File(resDir, "$expectedDir/strings.xml")
            if (!expected.isFile) {
                problems += "locale '${tag}' (${info.displayName}): " +
                    "expected $expectedDir/strings.xml, missing"
            }
            // Catch the silent-fallthrough trap: if a 3-letter tag has
            // a bare `values-<tag>/` directory present, fail loudly.
            if (tag.length != 2) {
                val wrongDir = File(resDir, "values-$tag/strings.xml")
                if (wrongDir.isFile) {
                    problems += "locale '${tag}': bare values-$tag/ exists; " +
                        "Android silently ignores it for non-2-letter tags. " +
                        "Rename to values-b+$tag/."
                }
            }
        }
        assertTrue(
            "Locale directory naming violations:\n  " + problems.joinToString("\n  "),
            problems.isEmpty(),
        )
    }

    /**
     * Pair-test for the picker entry's 4-tier provenance stack: for
     * every AI-translated locale that declares a verification locale,
     * the `settings_language_ai_marker` resource must (a) exist in
     * BOTH the AI tag's strings.xml and the verification tag's
     * strings.xml, and (b) differ from each other and from the
     * default-locale value. If any of those resolves to the same
     * string, the 4-tier rendering collapses to a single line and the
     * AI-provenance disclosure stops being bilingual.
     */
    @Test
    fun ai_marker_resolves_distinctly_in_every_ai_locale_and_its_verification_locale() {
        val sourceMarker = readStringValue(
            File(resDir, "values/strings.xml"), "settings_language_ai_marker"
        )
        require(!sourceMarker.isNullOrBlank()) {
            "default settings_language_ai_marker is missing/blank"
        }
        val problems = mutableListOf<String>()
        Locales.ALL.filter { it.isAiTranslated && it.verificationLocale != null }.forEach { info ->
            val aiDir = expectedValuesDirFor(info.tag)
            val verifDir = expectedValuesDirFor(info.verificationLocale!!)
            val aiMarker = readStringValue(
                File(resDir, "$aiDir/strings.xml"), "settings_language_ai_marker"
            )
            val verifMarker = readStringValue(
                File(resDir, "$verifDir/strings.xml"), "settings_language_ai_marker"
            )
            if (aiMarker.isNullOrBlank()) {
                problems += "AI locale '${info.tag}': missing settings_language_ai_marker"
            }
            if (verifMarker.isNullOrBlank()) {
                problems += "verification locale '${info.verificationLocale}' " +
                    "(for AI '${info.tag}'): missing settings_language_ai_marker"
            }
            if (aiMarker != null && verifMarker != null && aiMarker == verifMarker) {
                problems += "AI '${info.tag}' and verification '${info.verificationLocale}' " +
                    "share the same marker text: '$aiMarker' — bilingual disclosure " +
                    "collapses to one line."
            }
            if (aiMarker != null && aiMarker == sourceMarker) {
                problems += "AI '${info.tag}' marker matches the default English string: " +
                    "'$aiMarker' — translation is missing or untranslated."
            }
        }
        assertTrue(
            "AI-marker bilingual contract violations:\n  " +
                problems.joinToString("\n  "),
            problems.isEmpty(),
        )
    }

    /**
     * Cross-check: every locale's `displayName` declared in
     * `Locales.kt` (the Kotlin string the picker renders as the
     * primary entry label) must match the locale's own
     * `settings_language_<X>` resource — otherwise the picker
     * disagrees with the in-app menu about what the language is
     * called.
     */
    @Test
    fun locale_displayname_matches_strings_resource() {
        val nameKey: (String) -> String? = { tag ->
            when (tag) {
                "en" -> "settings_language_english"
                "fr" -> "settings_language_french"
                "ar" -> "settings_language_arabic"
                "ps" -> "settings_language_pashto"
                "kab" -> "settings_language_kabyle"
                "zh" -> "settings_language_chinese"
                "ja" -> "settings_language_japanese"
                "dv" -> "settings_language_maldivian"
                else -> null
            }
        }
        val problems = mutableListOf<String>()
        Locales.ALL.forEach { info ->
            val key = nameKey(info.tag) ?: return@forEach
            val dir = expectedValuesDirFor(info.tag)
            val resVal = readStringValue(File(resDir, "$dir/strings.xml"), key)
            if (resVal != null && resVal != info.displayName) {
                problems += "locale '${info.tag}': Locales.displayName='${info.displayName}' " +
                    "but $dir/strings.xml[$key]='$resVal'"
            }
        }
        assertTrue(
            "Locale displayName / strings resource mismatch:\n  " +
                problems.joinToString("\n  "),
            problems.isEmpty(),
        )
    }

    /** English is the source-of-truth default and lives in bare
     *  `values/`, not `values-en/`. Two-letter tags get the legacy
     *  `values-<tag>/` form; everything else (3-letter, region/script
     *  subtags) requires the BCP-47 `values-b+<tag>/` form Android's
     *  resolver actually accepts. */
    /**
     * The difficulty asset must keep the registered 3-letter locale.
     */
    @Test
    fun registered_ai_locales_are_present_in_difficulty_data() {
        val difficultyFile = File("src/main/assets/locale_difficulty.json")
        require(difficultyFile.isFile) {
            "expected checked-in difficulty data at ${difficultyFile.absolutePath}"
        }
        val difficultyText = difficultyFile.readText()
        listOf("ps", "kab", "zh", "ja", "dv").forEach { tag ->
            assertTrue("$tag must be present in the checked-in source data", "\"$tag\"".let(difficultyText::contains))
        }
        assertTrue("English must be present in the checked-in source data", "\"en\"".let(difficultyText::contains))
    }

    /**
     * Per-string provenance integrity: every key listed in a
     * `LocaleInfo.vettedKeys` set must (a) exist in the source
     * `strings.xml` and (b) exist in the locale's own `strings.xml`.
     * If a vetted key disappears from one of those files, the
     * provenance record is stale and the rendering would silently
     * fall back to AI behavior (or to the source fallback) for a
     * key the maintainer recorded as human-vetted — exactly the
     * regression the per-string mechanism is meant to prevent.
     */
    @Test
    fun every_vetted_key_exists_in_source_and_in_its_locale() {
        val sourceKeys = readKeys(File(resDir, "values/strings.xml"))
        val problems = mutableListOf<String>()
        Locales.ALL.forEach { info ->
            if (info.vettedKeys.isEmpty()) return@forEach
            val dir = expectedValuesDirFor(info.tag)
            val file = File(resDir, "$dir/strings.xml")
            val localeKeys = if (file.isFile) readKeys(file) else emptySet()
            info.vettedKeys.forEach { key ->
                if (key !in sourceKeys) {
                    problems += "locale '${info.tag}': vettedKeys contains '$key' " +
                        "but the source values/strings.xml has no such key. " +
                        "Either the key was removed and `vettedKeys` is stale, " +
                        "or the entry is a typo."
                }
                if (key !in localeKeys) {
                    problems += "locale '${info.tag}': vettedKeys contains '$key' " +
                        "but $dir/strings.xml has no such key. The reviewer signed " +
                        "off on a translation that doesn't exist — the locale file " +
                        "must include every key marked vetted."
                }
            }
        }
        assertTrue(
            "vettedKeys integrity violations:\n  " + problems.joinToString("\n  "),
            problems.isEmpty(),
        )
    }

    /**
     * AI locales are maintained as a pair:
     *
     *   - the AI locale strings.xml, containing the machine-produced
     *     text for that locale;
     *   - the human-vetted verification locale strings.xml, containing
     *     the same keys in the fallback language shown underneath.
     *
     * The two files must stay structurally identical. AI locales keep
     * best-effort translations even when confidence is imperfect; the
     * uncertainty is disclosed in UI via the AI-language consent/banner
     * and bilingual fallback rendering, not by leaving controls blank.
     */
    @Test
    fun ai_locale_files_pair_with_verification_files() {
        val sourceValues = readStringEntries(File(resDir, "values/strings.xml"))
        val sourceKeys = sourceValues.keys
        val problems = mutableListOf<String>()

        Locales.ALL.filter { it.isAiTranslated }.forEach { info ->
            val verificationTag = info.verificationLocale
            if (verificationTag == null) {
                problems += "AI locale '${info.tag}' has no verificationLocale"
                return@forEach
            }

            val aiFile = File(resDir, "${expectedValuesDirFor(info.tag)}/strings.xml")
            val verificationFile = File(resDir, "${expectedValuesDirFor(verificationTag)}/strings.xml")
            if (!aiFile.isFile) {
                problems += "AI locale '${info.tag}': missing ${aiFile.path}"
                return@forEach
            }
            if (!verificationFile.isFile) {
                problems += "AI locale '${info.tag}': verification locale '$verificationTag' " +
                    "is missing ${verificationFile.path}"
                return@forEach
            }

            val aiValues = readStringEntries(aiFile)
            val verificationValues = readStringEntries(verificationFile)
            val aiKeys = aiValues.keys
            val verificationKeys = verificationValues.keys

            val aiMissing = sourceKeys - aiKeys
            val verificationMissing = sourceKeys - verificationKeys
            val aiExtra = aiKeys - sourceKeys
            val verificationExtra = verificationKeys - sourceKeys

            if (aiMissing.isNotEmpty()) {
                problems += "AI locale '${info.tag}': missing source key(s): ${aiMissing.sorted()}"
            }
            if (verificationMissing.isNotEmpty()) {
                problems += "verification locale '$verificationTag' for AI '${info.tag}': " +
                    "missing source key(s): ${verificationMissing.sorted()}"
            }
            if (aiExtra.isNotEmpty()) {
                problems += "AI locale '${info.tag}': extra key(s): ${aiExtra.sorted()}"
            }
            if (verificationExtra.isNotEmpty()) {
                problems += "verification locale '$verificationTag' for AI '${info.tag}': " +
                    "extra key(s): ${verificationExtra.sorted()}"
            }

            val pairDiff = aiKeys.symmetricDifference(verificationKeys)
            if (pairDiff.isNotEmpty()) {
                problems += "AI locale '${info.tag}' and verification '$verificationTag' " +
                    "do not have identical key sets; differing key(s): ${pairDiff.sorted()}"
            }
            (sourceKeys intersect aiKeys intersect verificationKeys).sorted().forEach { key ->
                val source = sourceValues.getValue(key)
                val ai = aiValues.getValue(key)
                if (!source.translatableFalse && !ai.translatableFalse && ai.text.isBlank()) {
                    problems += "AI locale '${info.tag}' key '$key' is blank. Keep a " +
                        "best-effort AI translation and rely on the AI disclosure + " +
                        "verification-language fallback to communicate uncertainty."
                }
            }
        }

        assertTrue(
            "AI locale pair violations:\n  " +
                problems.joinToString("\n  "),
            problems.isEmpty(),
        )
    }

    /**
     * Machine-readable AI-provenance marker pinning: every locale's
     * `strings.xml` file must carry the `@ai-generated: true` marker
     * in its leading comment block IFF `LocaleInfo.isAiTranslated`
     * is true for that locale, AND must NOT carry the marker when
     * the flag is false. The marker is the at-rest, grep-friendly
     * provenance flag — external auditors, package-store reviewers,
     * and downstream redistributors can find it without parsing
     * Kotlin source. Drift between the two surfaces is a regression:
     * either a maintainer flipped the Kotlin flag without updating
     * the XML, or vice versa.
     */
    @Test
    fun ai_generated_marker_is_pinned_to_LocaleInfo_isAiTranslated() {
        val markerRegex = Regex("""@ai-generated\s*:\s*true""")
        val problems = mutableListOf<String>()
        Locales.ALL.forEach { info ->
            val dir = expectedValuesDirFor(info.tag)
            val file = File(resDir, "$dir/strings.xml")
            if (!file.isFile) {
                problems += "locale '${info.tag}': $dir/strings.xml missing"
                return@forEach
            }
            val text = file.readText()
            val markerPresent = markerRegex.containsMatchIn(text)
            if (info.isAiTranslated && !markerPresent) {
                problems += "locale '${info.tag}': isAiTranslated=true in Locales.kt " +
                    "but $dir/strings.xml does NOT carry the '@ai-generated: true' " +
                    "marker. Add the marker block to the file's leading XML comment."
            }
            if (!info.isAiTranslated && markerPresent) {
                problems += "locale '${info.tag}': isAiTranslated=false in Locales.kt " +
                    "but $dir/strings.xml carries the '@ai-generated: true' marker. " +
                    "Either remove the marker (the locale was promoted) or flip " +
                    "Locales.kt to isAiTranslated=true."
            }
        }
        assertTrue(
            "AI-generated marker drift:\n  " + problems.joinToString("\n  "),
            problems.isEmpty(),
        )
    }

    private fun expectedValuesDirFor(tag: String): String = when {
        tag == "en" -> "values"
        tag.length == 2 && !tag.contains('-') && !tag.contains('+') -> "values-$tag"
        else -> "values-b+${tag.replace('-', '+')}"
    }

    private fun readStringValue(file: File, name: String): String? {
        if (!file.isFile) return null
        val doc = DocumentBuilderFactory.newInstance()
            .apply { isNamespaceAware = false }
            .newDocumentBuilder()
            .parse(file)
        val nodes = doc.getElementsByTagName("string")
        for (i in 0 until nodes.length) {
            val node = nodes.item(i)
            val nameAttr = node.attributes?.getNamedItem("name")?.nodeValue
            if (nameAttr == name) return node.textContent
        }
        return null
    }

    private data class StringEntry(
        val text: String,
        val translatableFalse: Boolean,
    )

    private fun readStringEntries(file: File): Map<String, StringEntry> {
        require(file.isFile) { "no strings.xml at ${file.absolutePath}" }
        val doc = DocumentBuilderFactory.newInstance()
            .apply { isNamespaceAware = false }
            .newDocumentBuilder()
            .parse(file)
        val nodes = doc.getElementsByTagName("string")
        return (0 until nodes.length).mapNotNull { i ->
            val node = nodes.item(i)
            val attrs = node.attributes ?: return@mapNotNull null
            val name = attrs.getNamedItem("name")?.nodeValue ?: return@mapNotNull null
            val translatableFalse = attrs.getNamedItem("translatable")?.nodeValue == "false"
            name to StringEntry(
                text = node.textContent ?: "",
                translatableFalse = translatableFalse,
            )
        }.toMap()
    }

    private fun Set<String>.symmetricDifference(other: Set<String>): Set<String> =
        (this - other) + (other - this)

    private fun readKeys(file: File): Set<String> {
        require(file.isFile) { "no strings.xml at ${file.absolutePath}" }
        val doc = DocumentBuilderFactory.newInstance()
            .apply { isNamespaceAware = false }
            .newDocumentBuilder()
            .parse(file)
        val nodes = doc.getElementsByTagName("string")
        return (0 until nodes.length)
            .mapNotNull { nodes.item(it).attributes?.getNamedItem("name")?.nodeValue }
            .toSet()
    }
}
