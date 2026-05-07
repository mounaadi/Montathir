/*
 * SPDX-License-Identifier: AGPL-3.0-or-later OR PolyForm-Small-Business-1.0.0
 * Copyright (C) 2026 The Montathir project.
 */
package com.montathir.android

import com.montathir.android.model.BuildEnv
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * F-Droid-build detection — drives the "grey out PolyForm option" path
 * in the welcome UI.
 *
 * Tests the pure decision function (isFdroidInstaller(String?)) so we
 * don't depend on Robolectric's ShadowPackageManager API surface.
 * The Context-taking convenience overload (isInstalledFromFdroid)
 * delegates to this function, so coverage on the pure function
 * implies coverage on the production code path.
 */
class BuildEnvTest {

    @Test
    fun `null installer is NOT treated as F-Droid (sideload PolyForm available)`() {
        assertFalse(BuildEnv.isFdroidInstaller(null))
    }

    @Test
    fun `empty installer is NOT treated as F-Droid`() {
        assertFalse(BuildEnv.isFdroidInstaller(""))
    }

    @Test
    fun `org_fdroid_fdroid installer IS detected as F-Droid`() {
        assertTrue(BuildEnv.isFdroidInstaller("org.fdroid.fdroid"))
    }

    @Test
    fun `org_fdroid_fdroid_privileged installer IS detected as F-Droid`() {
        assertTrue(BuildEnv.isFdroidInstaller("org.fdroid.fdroid.privileged"))
    }

    @Test
    fun `play store installer is NOT F-Droid`() {
        assertFalse(BuildEnv.isFdroidInstaller("com.android.vending"))
    }

    @Test
    fun `amazon appstore installer is NOT F-Droid`() {
        assertFalse(BuildEnv.isFdroidInstaller("com.amazon.venezia"))
    }

    @Test
    fun `samsung galaxy store installer is NOT F-Droid`() {
        assertFalse(BuildEnv.isFdroidInstaller("com.sec.android.app.samsungapps"))
    }

    @Test
    fun `arbitrary unknown installer is NOT F-Droid (fail-safe to PolyForm available)`() {
        assertFalse(BuildEnv.isFdroidInstaller("com.example.someotherinstaller"))
    }

    @Test
    fun `case-insensitive match accepts uppercase fdroid variant`() {
        // The matcher uses a case-insensitive regex; org.fdroid.* is a
        // namespace exclusively owned by F-Droid, so any case variant
        // is still F-Droid.
        assertTrue(BuildEnv.isFdroidInstaller("ORG.FDROID.FDROID"))
        assertTrue(BuildEnv.isFdroidInstaller("Org.Fdroid.Fdroid"))
        assertTrue(BuildEnv.isFdroidInstaller("ORG.FDROID.FDROID.PRIVILEGED"))
    }

    @Test
    fun `regex is anchored — partial-match impostors do NOT match`() {
        // Trailing junk
        assertFalse(BuildEnv.isFdroidInstaller("org.fdroid.fdroid.com"))
        assertFalse(BuildEnv.isFdroidInstaller("org.fdroid.fdroid_evil"))
        // Leading junk
        assertFalse(BuildEnv.isFdroidInstaller("evilorg.fdroid.fdroid"))
        assertFalse(BuildEnv.isFdroidInstaller("attacker.org.fdroid.fdroid"))
        // Wrong segment count
        assertFalse(BuildEnv.isFdroidInstaller("org.fdroid"))
        assertFalse(BuildEnv.isFdroidInstaller("org.fdroid.fdroid.privileged.extra"))
    }
}
