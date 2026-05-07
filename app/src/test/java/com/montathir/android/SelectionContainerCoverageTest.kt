/*
 * SPDX-License-Identifier: AGPL-3.0-or-later OR PolyForm-Small-Business-1.0.0
 * Copyright (C) 2026 The Montathir project.
 *
 * Locks the CLAUDE.md `Selection container everywhere (MANDATORY)`
 * rule at file-tree level: every Compose-hosting Activity in
 * `app/src/main/java/.../ui/` must reference `SelectionContainer`
 * inside its `setContent { ... }` block. Catches the failure mode
 * where a future Activity ships a Compose tree without the wrapper
 * and silently breaks long-press copy on every label it renders.
 *
 * The check is intentionally coarse — it scans for the *presence* of
 * `SelectionContainer` in any Activity that calls `setContent`. A
 * stricter "the SelectionContainer wraps the outermost content"
 * check would require AST parsing; the coarse check catches the only
 * failure mode this rule is trying to prevent (forgetting the wrapper
 * entirely) and is robust against composable extraction patterns
 * where the SelectionContainer lives in a private helper.
 */
package com.montathir.android

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SelectionContainerCoverageTest {

    private val uiDir = File("src/main/java/com/montathir/android/ui")

    @Test
    fun every_activity_with_setContent_uses_SelectionContainer() {
        require(uiDir.isDirectory) { "expected ${uiDir.absolutePath}" }
        val problems = mutableListOf<String>()
        uiDir.listFiles { f -> f.isFile && f.name.endsWith(".kt") }
            ?.sortedBy { it.name }
            ?.forEach { kt ->
                val text = kt.readText()
                val callsSetContent = text.contains("setContent {") ||
                    text.contains("setContent(")
                if (!callsSetContent) return@forEach
                if (!text.contains("SelectionContainer")) {
                    problems += "${kt.name}: calls setContent { ... } but does not " +
                        "reference SelectionContainer. Per CLAUDE.md " +
                        "`Selection container everywhere`, every Compose " +
                        "surface must wrap its content in a SelectionContainer."
                }
            }
        assertTrue(
            "SelectionContainer coverage violations:\n  " +
                problems.joinToString("\n  "),
            problems.isEmpty(),
        )
    }
}
