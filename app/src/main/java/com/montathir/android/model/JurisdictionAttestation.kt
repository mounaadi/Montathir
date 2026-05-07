/*
 * SPDX-License-Identifier: AGPL-3.0-or-later OR PolyForm-Small-Business-1.0.0
 * Copyright (C) 2026 The Montathir project.
 */
package com.montathir.android.model

import android.Manifest
import android.app.LocaleManager
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.telephony.TelephonyManager
import java.net.NetworkInterface
import java.net.Proxy
import java.net.ProxySelector
import java.net.URI
import java.util.Locale

/** Jurisdiction attestation used to gate regulated callbacks.
 *
 *  This is deliberately NOT a device identifier: no GPS, no
 *  advertising ID, no account identifier, and no persistence. The
 *  attestation is reconstructed in memory each time a regulated
 *  third-party action is evaluated.
 *
 *  The decision rule treats noisy signals as hints, not identity. A
 *  configured jurisdiction blocks only with high-confidence support.
 *  VPN/tunnel evidence can ask for a local retry only when the
 *  jurisdiction is otherwise uncertain. This avoids the specific
 *  false-positive class where a device in one jurisdiction is treated
 *  as being in another because a weak signal (language, IP, tunnel, or
 *  roaming cell network) points at a configured blocked jurisdiction.
 *
 *  The attestation never travels to the operator. Public-IP country
 *  lookups, when used, are represented only as country observations;
 *  no local SIM / locale / VPN / timezone data is sent in those
 *  requests.
 */
data class JurisdictionAttestation(
    val observations: List<RegionObservation>,
    val languageTags: Set<String> = emptySet(),
    val vpnActive: Boolean = false,
    val vpnConnection: VpnConnectionAttestation = VpnConnectionAttestation(active = vpnActive),
    val proxyConnection: ProxyConnectionAttestation = ProxyConnectionAttestation(),
    val mockLocationDetected: Boolean = false,
) {
    val regions: Set<String> =
        observations.map { it.region }.toSet()

    fun withPublicIpRegions(regions: Set<String>): JurisdictionAttestation {
        val extra = regions.mapNotNull { normalizeRegion(it) }
            .map { RegionObservation(it, RegionSignalSource.PUBLIC_IP_COUNTRY) }
        return copy(observations = (observations + extra).distinct())
    }

    /** Point-based jurisdiction score for one ISO-3166-1 alpha-2
     *  region. The score is deliberately conservative:
     *
     *  - SIM country is 100 points and reaches the action threshold
     *    by itself.
     *  - A different SIM country suppresses weaker IP / roaming /
     *    locale hints for the requested region.
     *  - Mobile-network country or public-IP country is 70 points and
     *    needs a same-region local corroboration signal to reach 100.
     *  - Locale, timezone, or BCP-47 language region is a capped
     *    30-point corroboration bucket. It cannot block alone.
     *  - Public IP contributes no points when a VPN/proxy hint is
     *    active, because the network path is not trustworthy enough
     *    to identify a jurisdiction.
    */
    fun jurisdictionConfidenceScore(region: String): JurisdictionConfidenceScore {
        val normalized = normalizeRegion(region)
            ?: return JurisdictionConfidenceScore(
                region = "",
                total = 0,
                signals = emptyList(),
            )
        val simRegions = regionsFrom(RegionSignalSource.SIM_COUNTRY)
        if (normalized in simRegions) {
            return JurisdictionConfidenceScore(
                region = normalized,
                total = JURISDICTION_ACTION_THRESHOLD,
                signals = listOf(
                    JurisdictionScoreSignal(
                        source = JurisdictionScoreSource.SIM_COUNTRY,
                        points = JURISDICTION_ACTION_THRESHOLD,
                    ),
                ),
            )
        }
        if (simRegions.isNotEmpty() && normalized !in simRegions) {
            return JurisdictionConfidenceScore(
                region = normalized,
                total = 0,
                signals = emptyList(),
            )
        }

        val signals = mutableListOf<JurisdictionScoreSignal>()
        if (hasRegion(RegionSignalSource.NETWORK_COUNTRY, normalized)) {
            signals += JurisdictionScoreSignal(
                source = JurisdictionScoreSource.MOBILE_NETWORK_COUNTRY,
                points = REGION_NETWORK_POINTS,
            )
        }
        if (
            hasRegion(RegionSignalSource.PUBLIC_IP_COUNTRY, normalized) &&
            !vpnActive &&
            !proxyConnection.active
        ) {
            signals += JurisdictionScoreSignal(
                source = JurisdictionScoreSource.PUBLIC_IP_COUNTRY,
                points = REGION_PUBLIC_IP_POINTS,
            )
        }
        if (hasLocalRegionCorroboration(normalized)) {
            signals += JurisdictionScoreSignal(
                source = JurisdictionScoreSource.LOCAL_REGION_CORROBORATION,
                points = REGION_LOCAL_CORROBORATION_POINTS,
            )
        }
        val total = signals.sumOf { it.points }
            .coerceAtMost(JURISDICTION_ACTION_THRESHOLD)
        return JurisdictionConfidenceScore(
            region = normalized,
            total = total,
            signals = signals.toList(),
        )
    }

    fun isHighConfidenceJurisdiction(region: String): Boolean =
        jurisdictionConfidenceScore(region).total >= JURISDICTION_ACTION_THRESHOLD

    fun tunnelConfidenceScore(): TunnelConfidenceScore {
        val signals = mutableListOf<TunnelScoreSignal>()
        if (vpnConnection.androidVpnTransport) {
            signals += TunnelScoreSignal(
                source = TunnelScoreSource.ANDROID_VPN_TRANSPORT,
                points = TUNNEL_STRONG_POINTS,
            )
        }
        if (VpnTunnelTechnology.WIREGUARD in vpnConnection.technologyHints) {
            signals += TunnelScoreSignal(
                source = TunnelScoreSource.WIREGUARD_INTERFACE,
                points = TUNNEL_TECHNOLOGY_POINTS,
            )
        }
        if (VpnTunnelTechnology.OPENVPN in vpnConnection.technologyHints) {
            signals += TunnelScoreSignal(
                source = TunnelScoreSource.OPENVPN_INTERFACE,
                points = TUNNEL_TECHNOLOGY_POINTS,
            )
        }
        if (
            vpnConnection.genericTunnelInterfacePresent &&
            !vpnConnection.androidVpnTransport &&
            vpnConnection.technologyHints.isEmpty()
        ) {
            signals += TunnelScoreSignal(
                source = TunnelScoreSource.GENERIC_TUNNEL_INTERFACE,
                points = TUNNEL_GENERIC_POINTS,
            )
        }
        if (
            vpnConnection.lowMtuTunnelHint &&
            !vpnConnection.androidVpnTransport &&
            vpnConnection.technologyHints.isEmpty()
        ) {
            signals += TunnelScoreSignal(
                source = TunnelScoreSource.LOW_MTU_STANDARD_NETWORK,
                points = TUNNEL_LOW_MTU_POINTS,
            )
        }
        if (proxyConnection.httpProxyConfigured) {
            signals += TunnelScoreSignal(
                source = TunnelScoreSource.HTTP_PROXY,
                points = TUNNEL_PROXY_POINTS,
            )
        }
        if (proxyConnection.socksProxyConfigured) {
            signals += TunnelScoreSignal(
                source = TunnelScoreSource.SOCKS_PROXY,
                points = TUNNEL_PROXY_POINTS,
            )
        }
        if (signals.isEmpty() && vpnActive) {
            signals += TunnelScoreSignal(
                source = TunnelScoreSource.UNKNOWN_VPN_OR_TUNNEL,
                points = TUNNEL_GENERIC_POINTS,
            )
        }
        val total = signals.sumOf { it.points }
            .coerceAtMost(TUNNEL_MAX_SCORE)
        return TunnelConfidenceScore(total = total, signals = signals.toList())
    }

    fun unlockAssessment(blockedJurisdictions: Set<String>): JurisdictionUnlockAssessment {
        val blocked = blockedJurisdictions.mapNotNull { normalizeRegion(it) }.toSet()
        if (blocked.isEmpty()) return JurisdictionUnlockAssessment.Passed
        val matched = blocked
            .map { jurisdictionConfidenceScore(it) }
            .filter { it.total >= JURISDICTION_ACTION_THRESHOLD }
            .map { it.region }
            .toSet()
        if (matched.isNotEmpty()) return JurisdictionUnlockAssessment.Blocked(matched)
        if (mockLocationDetected) return JurisdictionUnlockAssessment.MockLocationDetected
        if (hasHighConfidenceNonBlockedJurisdiction(blocked)) {
            return JurisdictionUnlockAssessment.Passed
        }
        if (tunnelConfidenceScore().total >= TUNNEL_RETRY_THRESHOLD) {
            return JurisdictionUnlockAssessment.NeedsVpnDisabled
        }
        return JurisdictionUnlockAssessment.Inconclusive
    }

    private fun hasHighConfidenceNonBlockedJurisdiction(blocked: Set<String>): Boolean {
        val candidates = candidateRegions().filter { it !in blocked }
        return candidates.any {
            jurisdictionConfidenceScore(it).total >= JURISDICTION_ACTION_THRESHOLD
        }
    }

    private fun regionsFrom(source: RegionSignalSource): Set<String> =
        observations.filter { it.source == source }.map { it.region }.toSet()

    private fun hasRegion(source: RegionSignalSource, region: String): Boolean =
        observations.any { it.source == source && it.region == region }

    private fun hasLocalRegionCorroboration(region: String): Boolean =
        hasRegion(RegionSignalSource.TIME_ZONE_REGION, region) ||
            hasRegion(RegionSignalSource.SYSTEM_LOCALE_REGION, region) ||
            hasRegion(RegionSignalSource.DEFAULT_LOCALE_REGION, region) ||
            languageTags.any { tag ->
                val locale = Locale.forLanguageTag(tag)
                locale.country.equals(region, ignoreCase = true)
            }

    private fun candidateRegions(): Set<String> =
        (regions + languageTags.mapNotNull { tag ->
            normalizeRegion(Locale.forLanguageTag(tag).country)
        }).toSet()

    companion object {
        const val JURISDICTION_ACTION_THRESHOLD = 100
        const val TUNNEL_RETRY_THRESHOLD = 30
        private const val REGION_NETWORK_POINTS = 70
        private const val REGION_PUBLIC_IP_POINTS = 70
        private const val REGION_LOCAL_CORROBORATION_POINTS = 30
        private const val TUNNEL_MAX_SCORE = 100
        private const val TUNNEL_STRONG_POINTS = 100
        private const val TUNNEL_TECHNOLOGY_POINTS = 90
        private const val TUNNEL_PROXY_POINTS = 80
        private const val TUNNEL_GENERIC_POINTS = 60
        private const val TUNNEL_LOW_MTU_POINTS = 30
        private const val VPN_MTU_THRESHOLD = 1500
        private val REGION_RE = Regex("^[A-Z]{2}$")

        fun fromDevice(ctx: Context): JurisdictionAttestation {
            val out = mutableListOf<RegionObservation>()
            val languages = mutableSetOf<String>()

            fun add(source: RegionSignalSource, rawRegion: String?) {
                val region = normalizeRegion(rawRegion) ?: return
                if (out.none { it.source == source && it.region == region }) {
                    out += RegionObservation(region, source)
                }
            }

            fun addLocale(source: RegionSignalSource, locale: Locale?) {
                if (locale == null) return
                add(source, locale.country)
                locale.toLanguageTag()
                    .takeIf { it.isNotBlank() }
                    ?.let(languages::add)
            }

            runCatching {
                val locales = ctx.getSystemService(LocaleManager::class.java)
                    ?.systemLocales
                if (locales != null) {
                    for (i in 0 until locales.size()) {
                        addLocale(RegionSignalSource.SYSTEM_LOCALE_REGION, locales.get(i))
                    }
                }
            }

            addLocale(RegionSignalSource.DEFAULT_LOCALE_REGION, Locale.getDefault())
            add(
                RegionSignalSource.TIME_ZONE_REGION,
                regionFromTimeZone(java.util.TimeZone.getDefault().id),
            )

            runCatching {
                val telephony = ctx.getSystemService(TelephonyManager::class.java)
                add(RegionSignalSource.SIM_COUNTRY, telephony?.simCountryIso)
                add(RegionSignalSource.NETWORK_COUNTRY, telephony?.networkCountryIso)
            }

            val vpnConnection = vpnConnectionAttestation(ctx)
            val vpnActive = vpnConnection.active
            val proxyConnection = proxyConnectionAttestation(ctx)

            val mockLocationDetected = runCatching {
                val hasLocationPermission =
                    ctx.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) ==
                        PackageManager.PERMISSION_GRANTED ||
                        ctx.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) ==
                        PackageManager.PERMISSION_GRANTED
                if (!hasLocationPermission) return@runCatching false
                val locationManager = ctx.getSystemService(LocationManager::class.java)
                    ?: return@runCatching false
                locationManager.allProviders.any { provider ->
                    locationManager.getLastKnownLocation(provider)?.isMock == true
                }
            }.getOrDefault(false)

            return JurisdictionAttestation(
                observations = out.toList(),
                languageTags = languages.toSet(),
                vpnActive = vpnActive,
                vpnConnection = vpnConnection,
                proxyConnection = proxyConnection,
                mockLocationDetected = mockLocationDetected,
            )
        }

        internal fun vpnTechnologyHintsFromInterfaceNames(
            names: Iterable<String>,
        ): Set<VpnTunnelTechnology> {
            val out = mutableSetOf<VpnTunnelTechnology>()
            for (raw in names) {
                val name = raw.trim().lowercase(Locale.US)
                if (name.isEmpty()) continue
                if (WIREGUARD_INTERFACE_RE.matches(name) || "wireguard" in name) {
                    out += VpnTunnelTechnology.WIREGUARD
                }
                if (
                    OPENVPN_INTERFACE_RE.matches(name) ||
                    "openvpn" in name ||
                    "ovpn" in name
                ) {
                    out += VpnTunnelTechnology.OPENVPN
                }
            }
            return out.toSet()
        }

        internal fun hasGenericTunnelInterface(names: Iterable<String>): Boolean =
            names.any { raw ->
                val name = raw.trim().lowercase(Locale.US)
                OPENVPN_INTERFACE_RE.matches(name)
            }

        internal fun isLowMtuTunnelHint(
            mtu: Int?,
            likelyStandardMtuNetwork: Boolean = true,
        ): Boolean =
            likelyStandardMtuNetwork && mtu != null && mtu in 1 until VPN_MTU_THRESHOLD

        internal fun proxyConnectionFromSystemProperties(
            properties: Map<String, String?>,
        ): ProxyConnectionAttestation =
            ProxyConnectionAttestation(
                httpProxyConfigured =
                    !properties["http.proxyHost"].isNullOrBlank() ||
                        !properties["https.proxyHost"].isNullOrBlank(),
                socksProxyConfigured = !properties["socksProxyHost"].isNullOrBlank(),
            )

        private fun vpnConnectionAttestation(ctx: Context): VpnConnectionAttestation {
            return runCatching {
                val cm = ctx.getSystemService(ConnectivityManager::class.java)
                val network = cm?.activeNetwork
                    ?: return@runCatching VpnConnectionAttestation()
                val caps = cm.getNetworkCapabilities(network)
                val androidVpnTransport =
                    caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
                val likelyStandardMtuNetwork =
                    caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true ||
                        caps?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true
                val linkProperties = cm.getLinkProperties(network)
                val mtu = linkProperties
                    ?.mtu
                    ?.takeIf { it > 0 }

                val interfaceNames = mutableSetOf<String>()
                linkProperties
                    ?.interfaceName
                    ?.let(interfaceNames::add)
                interfaceNames += localNetworkInterfaceNames()
                val technologyHints = vpnTechnologyHintsFromInterfaceNames(interfaceNames)
                val genericTunnelInterfacePresent = hasGenericTunnelInterface(interfaceNames)
                val lowMtuTunnelHint =
                    !androidVpnTransport &&
                        technologyHints.isEmpty() &&
                        isLowMtuTunnelHint(mtu, likelyStandardMtuNetwork)
                val active = androidVpnTransport ||
                    technologyHints.isNotEmpty() ||
                    lowMtuTunnelHint

                VpnConnectionAttestation(
                    active = active,
                    androidVpnTransport = androidVpnTransport,
                    technologyHints = technologyHints,
                    genericTunnelInterfacePresent = genericTunnelInterfacePresent,
                    mtu = mtu,
                    lowMtuTunnelHint = lowMtuTunnelHint,
                )
            }.getOrDefault(VpnConnectionAttestation())
        }

        private fun proxyConnectionAttestation(ctx: Context): ProxyConnectionAttestation {
            val fromProperties = proxyConnectionFromSystemProperties(
                mapOf(
                    "http.proxyHost" to System.getProperty("http.proxyHost"),
                    "https.proxyHost" to System.getProperty("https.proxyHost"),
                    "socksProxyHost" to System.getProperty("socksProxyHost"),
                ),
            )
            val fromPlatform = runCatching {
                val cm = ctx.getSystemService(ConnectivityManager::class.java)
                val proxy = cm?.defaultProxy ?: return@runCatching ProxyConnectionAttestation()
                ProxyConnectionAttestation(
                    httpProxyConfigured =
                        !proxy.host.isNullOrBlank() ||
                            proxy.pacFileUrl.toString().isNotBlank(),
                )
            }.getOrDefault(ProxyConnectionAttestation())
            val fromSelector = runCatching {
                val proxies = ProxySelector.getDefault()
                    ?.select(URI("https://example.invalid/"))
                    .orEmpty()
                ProxyConnectionAttestation(
                    httpProxyConfigured = proxies.any { it.type() == Proxy.Type.HTTP },
                    socksProxyConfigured = proxies.any { it.type() == Proxy.Type.SOCKS },
                )
            }.getOrDefault(ProxyConnectionAttestation())
            return ProxyConnectionAttestation(
                httpProxyConfigured =
                    fromProperties.httpProxyConfigured ||
                        fromPlatform.httpProxyConfigured ||
                        fromSelector.httpProxyConfigured,
                socksProxyConfigured =
                    fromProperties.socksProxyConfigured ||
                        fromSelector.socksProxyConfigured,
            )
        }

        private fun localNetworkInterfaceNames(): Set<String> =
            runCatching {
                val interfaces = NetworkInterface.getNetworkInterfaces()
                    ?: return@runCatching emptySet()
                val out = mutableSetOf<String>()
                while (interfaces.hasMoreElements()) {
                    interfaces.nextElement().name?.let(out::add)
                }
                out.toSet()
            }.getOrDefault(emptySet())

        fun normalizeRegion(raw: String?): String? {
            val region = raw?.trim()
                ?.uppercase(Locale.US)
                ?.takeIf { it.isNotEmpty() }
                ?: return null
            return region.takeIf { REGION_RE.matches(it) }
        }

        fun regionFromTimeZone(zoneId: String?): String? {
            if (zoneId.isNullOrBlank()) return null
            return runCatching {
                normalizeRegion(android.icu.util.TimeZone.getRegion(zoneId))
            }.getOrNull()
        }

        private val WIREGUARD_INTERFACE_RE =
            Regex("^(wg|wireguard)[0-9a-z_.:-]*$")
        private val OPENVPN_INTERFACE_RE =
            Regex("^(tun|tap)[0-9][0-9a-z_.:-]*$")
    }
}

data class RegionObservation(
    val region: String,
    val source: RegionSignalSource,
)

enum class RegionSignalSource {
    SYSTEM_LOCALE_REGION,
    DEFAULT_LOCALE_REGION,
    TIME_ZONE_REGION,
    SIM_COUNTRY,
    NETWORK_COUNTRY,
    PUBLIC_IP_COUNTRY,
}

data class JurisdictionConfidenceScore(
    val region: String,
    val total: Int,
    val signals: List<JurisdictionScoreSignal>,
)

data class JurisdictionScoreSignal(
    val source: JurisdictionScoreSource,
    val points: Int,
)

enum class JurisdictionScoreSource {
    SIM_COUNTRY,
    MOBILE_NETWORK_COUNTRY,
    PUBLIC_IP_COUNTRY,
    LOCAL_REGION_CORROBORATION,
}

data class TunnelConfidenceScore(
    val total: Int,
    val signals: List<TunnelScoreSignal>,
)

data class TunnelScoreSignal(
    val source: TunnelScoreSource,
    val points: Int,
)

enum class TunnelScoreSource {
    ANDROID_VPN_TRANSPORT,
    WIREGUARD_INTERFACE,
    OPENVPN_INTERFACE,
    GENERIC_TUNNEL_INTERFACE,
    LOW_MTU_STANDARD_NETWORK,
    HTTP_PROXY,
    SOCKS_PROXY,
    UNKNOWN_VPN_OR_TUNNEL,
}

/** Local-only VPN connection metadata.
 *
 *  Android exposes VPN activity but not a stable public API for the
 *  underlying tunnel protocol. The technology set is therefore a
 *  best-effort hint from local interface names such as `wg0`, `tun0`,
 *  or OpenVPN-named adapters. On Wi-Fi/Ethernet, an MTU below 1500 is
 *  a last-resort tunnel hint when those stronger checks are absent.
 *  It is never sent to the operator and is not a jurisdiction signal;
 *  failing to identify the tunnel type leaves the jurisdiction gate
 *  open.
 */
data class VpnConnectionAttestation(
    val active: Boolean = false,
    val androidVpnTransport: Boolean = false,
    val technologyHints: Set<VpnTunnelTechnology> = emptySet(),
    val genericTunnelInterfacePresent: Boolean = false,
    val mtu: Int? = null,
    val lowMtuTunnelHint: Boolean = false,
)

enum class VpnTunnelTechnology {
    WIREGUARD,
    OPENVPN,
}

data class ProxyConnectionAttestation(
    val httpProxyConfigured: Boolean = false,
    val socksProxyConfigured: Boolean = false,
) {
    val active: Boolean
        get() = httpProxyConfigured || socksProxyConfigured
}

sealed class JurisdictionUnlockAssessment {
    data object Passed : JurisdictionUnlockAssessment()
    data class Blocked(val matchedRegions: Set<String>) : JurisdictionUnlockAssessment()
    data object NeedsVpnDisabled : JurisdictionUnlockAssessment()
    data object MockLocationDetected : JurisdictionUnlockAssessment()
    data object Inconclusive : JurisdictionUnlockAssessment()
}

sealed class JurisdictionDecision {
    data object Allowed : JurisdictionDecision()

    data class Denied(
        val reason: JurisdictionDenialReason,
        val observedRegions: Set<String>,
        val matchedRegions: Set<String> = emptySet(),
    ) : JurisdictionDecision()
}

enum class JurisdictionDenialReason {
    BLOCKED_REGION,
    VERIFICATION_REQUIRED,
    VPN_RETRY_REQUIRED,
    MOCK_LOCATION_DETECTED,
}
