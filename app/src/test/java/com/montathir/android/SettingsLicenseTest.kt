/*
 * SPDX-License-Identifier: AGPL-3.0-or-later OR PolyForm-Small-Business-1.0.0
 * Copyright (C) 2026 The Montathir project.
 */
package com.montathir.android

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.montathir.android.model.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Locks the Settings license-persistence contract for the dual-license
 * welcome UI. The `declaredLicense` and `licenseDeclaredAt` fields live
 * in a regular (unencrypted) SharedPreferences (because the license
 * choice is not a secret, it's a record), separately from the encrypted
 * prefs that hold the actual pairing secrets (HMAC key, push URL).
 *
 * This test class only exercises the unencrypted license-prefs path so
 * it works in JVM unit tests under Robolectric without needing
 * AndroidKeyStore. Encrypted-prefs interactions (pairing, unpair) are
 * covered by the existing instrumented Robolectric tests on the actual
 * pairing flow + manual end-to-end testing.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SettingsLicenseTest {

    private lateinit var ctx: Context
    private lateinit var settings: Settings

    @Before
    fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        // Clear the unencrypted license prefs only — bypass unpair()
        // which would force-initialize the encrypted prefs (and fail
        // because AndroidKeyStore isn't available in JVM unit tests).
        ctx.getSharedPreferences("Montathir-alarm-license", Context.MODE_PRIVATE)
            .edit().clear().apply()
        settings = Settings(ctx)
    }

    @Test
    fun `declaredLicense is null on a fresh install`() {
        assertNull(settings.declaredLicense)
        assertNull(settings.licenseDeclaredAt)
        assertFalse(settings.isLicenseDeclared)
    }

    @Test
    fun `picking AGPL persists across Settings instances`() {
        settings.declaredLicense = Settings.LICENSE_AGPL
        settings.licenseDeclaredAt = "2026-05-01T08:00:00Z"

        // Re-instantiate to verify persistence.
        val reread = Settings(ctx)
        assertEquals(Settings.LICENSE_AGPL, reread.declaredLicense)
        assertEquals("2026-05-01T08:00:00Z", reread.licenseDeclaredAt)
        assertTrue(reread.isLicenseDeclared)
    }

    @Test
    fun `picking PolyForm persists across Settings instances`() {
        settings.declaredLicense = Settings.LICENSE_POLYFORM
        settings.licenseDeclaredAt = "2026-05-01T08:00:00Z"

        val reread = Settings(ctx)
        assertEquals(Settings.LICENSE_POLYFORM, reread.declaredLicense)
        assertTrue(reread.isLicenseDeclared)
    }

    @Test
    fun `change-license overwrites the prior choice`() {
        settings.declaredLicense = Settings.LICENSE_AGPL
        settings.licenseDeclaredAt = "2026-05-01T08:00:00Z"

        settings.declaredLicense = Settings.LICENSE_POLYFORM
        settings.licenseDeclaredAt = "2026-06-01T09:00:00Z"

        val reread = Settings(ctx)
        assertEquals(Settings.LICENSE_POLYFORM, reread.declaredLicense)
        assertEquals("2026-06-01T09:00:00Z", reread.licenseDeclaredAt)
    }

    @Test
    fun `setting declaredLicense to null clears it`() {
        settings.declaredLicense = Settings.LICENSE_AGPL
        settings.declaredLicense = null

        val reread = Settings(ctx)
        assertNull(reread.declaredLicense)
        assertFalse(reread.isLicenseDeclared)
    }

    @Test
    fun `LICENSE_AGPL constant is the SPDX identifier`() {
        assertEquals("AGPL-3.0-or-later", Settings.LICENSE_AGPL)
    }

    @Test
    fun `LICENSE_POLYFORM constant is the SPDX identifier`() {
        assertEquals("PolyForm-Small-Business-1.0.0", Settings.LICENSE_POLYFORM)
    }

    @Test
    fun `isLicenseDeclared honors blank string as not declared`() {
        // Robolectric / SharedPreferences will preserve empty string
        // as a stored value; isLicenseDeclared treats blank/empty as
        // "not declared" so an accidental blank write doesn't gate
        // the welcome-screen redirect.
        settings.declaredLicense = ""
        assertFalse(settings.isLicenseDeclared)
    }

    @Test
    fun `push channel defaults to ntfy and keeps direct listener enabled`() {
        assertEquals(Settings.PUSH_CHANNEL_NTFY, settings.pushChannelChoice)
        assertTrue(settings.ntfyDirectEnabled)
    }

    @Test
    fun `selecting UnifiedPush disables direct ntfy listener`() {
        settings.pushChannelChoice = Settings.PUSH_CHANNEL_UNIFIED_PUSH

        val reread = Settings(ctx)
        assertEquals(Settings.PUSH_CHANNEL_UNIFIED_PUSH, reread.pushChannelChoice)
        assertFalse(reread.ntfyDirectEnabled)
    }

    @Test
    fun `selecting ntfy enables direct ntfy listener`() {
        settings.pushChannelChoice = Settings.PUSH_CHANNEL_UNIFIED_PUSH
        settings.pushChannelChoice = Settings.PUSH_CHANNEL_NTFY

        val reread = Settings(ctx)
        assertEquals(Settings.PUSH_CHANNEL_NTFY, reread.pushChannelChoice)
        assertTrue(reread.ntfyDirectEnabled)
    }

    @Test
    fun `internal notification channels default to enabled`() {
        assertEquals(Settings.DEFAULT_ENABLED_INTERNAL_CHANNELS, settings.enabledInternalChannels)
        assertTrue(settings.isInternalChannelEnabled(Settings.INTERNAL_CHANNEL_SECURITY))
    }

    @Test
    fun `muting an internal notification channel persists`() {
        settings.setInternalChannelEnabled(Settings.INTERNAL_CHANNEL_INFO, false)

        val reread = Settings(ctx)
        assertFalse(reread.isInternalChannelEnabled(Settings.INTERNAL_CHANNEL_INFO))
        assertTrue(reread.isInternalChannelEnabled(Settings.INTERNAL_CHANNEL_SECURITY))
    }

    @Test
    fun `event categories map to known internal channels`() {
        assertEquals(
            Settings.INTERNAL_CHANNEL_OUTAGE,
            Settings.internalChannelForEventCategory("outage"),
        )
        assertEquals(
            Settings.INTERNAL_CHANNEL_OTHER,
            Settings.internalChannelForEventCategory("operator-custom"),
        )
    }
}
