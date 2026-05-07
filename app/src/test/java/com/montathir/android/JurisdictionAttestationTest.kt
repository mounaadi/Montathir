/*
 * SPDX-License-Identifier: AGPL-3.0-or-later OR PolyForm-Small-Business-1.0.0
 */
package com.montathir.android

import com.montathir.android.model.CategoryDefinition
import com.montathir.android.model.JurisdictionAttestation
import com.montathir.android.model.JurisdictionDecision
import com.montathir.android.model.JurisdictionDenialReason
import com.montathir.android.model.RegionObservation
import com.montathir.android.model.RegionSignalSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class JurisdictionAttestationTest {

    @Test
    fun `crypto category action is denied when SIM country matches blocked region`() {
        val attestation = JurisdictionAttestation(
            observations = listOf(
                RegionObservation("DZ", RegionSignalSource.SIM_COUNTRY),
            ),
        )
        val category = jurisdictionCategory("crypto")

        val decision = category.thirdPartyApiDecision(
            actionId = "crypto_shim",
            attestation = attestation,
        )

        assertTrue(decision is JurisdictionDecision.Denied)
        val denial = decision as JurisdictionDecision.Denied
        assertEquals(JurisdictionDenialReason.BLOCKED_REGION, denial.reason)
        assertEquals(setOf("DZ"), denial.matchedRegions)
    }

    @Test
    fun `prediction market category action is denied when SIM country matches blocked region`() {
        val attestation = JurisdictionAttestation(
            observations = listOf(
                RegionObservation("DZ", RegionSignalSource.SIM_COUNTRY),
            ),
        )
        val category = jurisdictionCategory("prediction_market")

        val decision = category.thirdPartyApiDecision(
            actionId = "prediction_market_shim",
            attestation = attestation,
        )

        assertTrue(decision is JurisdictionDecision.Denied)
        val denial = decision as JurisdictionDecision.Denied
        assertEquals(JurisdictionDenialReason.BLOCKED_REGION, denial.reason)
        assertEquals(setOf("DZ"), denial.matchedRegions)
    }

    @Test
    fun `non regulated category does not run jurisdiction decision`() {
        val attestation = JurisdictionAttestation(
            observations = listOf(
                RegionObservation("DZ", RegionSignalSource.SIM_COUNTRY),
            ),
        )
        val category = jurisdictionCategory("incident")

        val decision = category.thirdPartyApiDecision(
            actionId = "crypto_shim",
            attestation = attestation,
        )

        assertEquals(JurisdictionDecision.Allowed, decision)
    }

    private fun jurisdictionCategory(id: String): CategoryDefinition {
        return CategoryDefinition(
            id = id,
            label = id,
            restrictedIn = emptySet(),
            actionBlockedIn = setOf("DZ"),
            needsJurisdictionActions = emptySet(),
        )
    }
}
