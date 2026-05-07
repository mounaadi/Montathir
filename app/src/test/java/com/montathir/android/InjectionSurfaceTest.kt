/*
 * SPDX-License-Identifier: AGPL-3.0-or-later OR PolyForm-Small-Business-1.0.0
 * Copyright (C) 2026 The Montathir project.
 *
 * Static regression for major injection sinks. The goal is not to
 * prove perfect sanitation; it is to fail loudly if production code
 * starts invoking obvious high-risk interpreters on attacker-controlled
 * strings without an explicit review.
 */
package com.montathir.android

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class InjectionSurfaceTest {

    private val mainJavaDir = File("src/main/java")
    private val allowedCommentHints = listOf(
        "SqliteAssetHelper", // library name, not a sink
        "Html.fromHtml", // mentioned in policy docs
        "loadDataWithBaseURL", // mentioned in policy docs
    )

    @Test
    fun production_sources_do_not_invoke_obvious_injection_sinks() {
        require(mainJavaDir.isDirectory) { "expected ${mainJavaDir.absolutePath}" }
        val patterns = listOf(
            Regex("""\bexecSQL\s*\("""),
            Regex("""\brawQuery\s*\("""),
            Regex("""\bfromHtml\s*\("""),
            Regex("""\bloadDataWithBaseURL\s*\("""),
            Regex("""\bloadData\s*\("""),
            Regex("""\bWebView\b"""),
            Regex("""\bshell=True\b"""),
            Regex("""\bPopen\s*\("""),
            Regex("""\beval\s*\("""),
            Regex("""\bexec\s*\("""),
            Regex("""\bpickle\.loads\s*\("""),
            Regex("""\byaml\.load\s*\("""),
            Regex("""\bsubprocess\b"""),
        )

        val problems = mutableListOf<String>()
        mainJavaDir.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .forEach { file ->
                val lines = file.readLines()
                lines.forEachIndexed { index, line ->
                    val trimmed = line.trimStart()
                    if (trimmed.startsWith("//") || trimmed.startsWith("*")) return@forEachIndexed
                    if (allowedCommentHints.any { trimmed.contains(it) }) return@forEachIndexed
                    patterns.forEach { pattern ->
                        if (pattern.containsMatchIn(line)) {
                            problems += "${file.relativeTo(mainJavaDir)}:${index + 1}: $line"
                        }
                    }
                }
            }

        assertTrue(
            "Injection-surface violations:\n  " + problems.joinToString("\n  "),
            problems.isEmpty(),
        )
    }
}
