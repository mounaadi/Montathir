/*
 * SPDX-License-Identifier: AGPL-3.0-or-later OR PolyForm-Small-Business-1.0.0
 * Copyright (C) 2026 The Montathir project.
 */
package com.montathir.android.model

import android.content.Context

/**
 * Build-environment introspection. Used by the welcome UI to grey out
 * the PolyForm Small Business 1.0.0 license option when this APK was
 * installed via F-Droid — F-Droid only distributes under the FOSS
 * AGPL-3.0+ side of the dual license, so the PolyForm option is not
 * reachable for those users from inside the app.
 *
 * Sideloaded APKs and APKs from the project's own GitHub Releases page
 * have an installer package name that is NOT F-Droid; for those users
 * the PolyForm option is enabled.
 */
object BuildEnv {

    /**
     * Case-insensitive regex matching the F-Droid client packages
     * (org.fdroid.fdroid + the privileged-extension variant). Uses a
     * regex (rather than a set-equality check) for two reasons:
     *
     *  1. Android allows package-name strings to differ in case in
     *     edge cases (rare, but documented in the OS source). A
     *     defensive case-insensitive match closes that gap without
     *     adding meaningful attack surface — `org.fdroid.*` is a
     *     namespace owned exclusively by the F-Droid project, so any
     *     case-variant is still F-Droid.
     *  2. The pattern is anchored (^...$) so partial-match attacks
     *     ("attackerorg.fdroid.fdroid.com") cannot fool the check.
     */
    val FDROID_INSTALLER_PATTERN: Regex = Regex(
        pattern = "^org\\.fdroid\\.fdroid(\\.privileged)?$",
        option = RegexOption.IGNORE_CASE,
    )

    /**
     * Pure decision function: given an installer package name, decide
     * whether this APK looks like an F-Droid install.
     *
     * Public so unit tests can exercise the decision logic without
     * needing to mock PackageManager. The Context-taking overload
     * below is what production code should call.
     */
    fun isFdroidInstaller(installer: String?): Boolean {
        if (installer.isNullOrEmpty()) return false
        return FDROID_INSTALLER_PATTERN.matches(installer)
    }

    /**
     * Returns true iff this APK was installed via the F-Droid client
     * (org.fdroid.fdroid) or its privileged-extension companion. Used
     * by the WelcomeScreen to disable the PolyForm option.
     *
     * If the lookup fails (F-Droid was uninstalled but the APK
     * remains, or the package manager rejects the query), returns
     * false — the user gets the PolyForm option, which is the safer
     * default ("informed choice").
     */
    fun isInstalledFromFdroid(ctx: Context): Boolean {
        val installer: String? = try {
            ctx.packageManager
                .getInstallSourceInfo(ctx.packageName)
                .installingPackageName
        } catch (_: Exception) {
            null
        }
        return isFdroidInstaller(installer)
    }
}
