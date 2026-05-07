# Compliance-First Architecture Plan

Montathir should be an ordinary product with strict capability availability controls, not a system that appears to work around restrictions. Compliance is not a dialog and not only a mobile attestation step. It is a policy-controlled capability system spanning mobile clients, desktop clients, the user-owned Go node/server, Python integrators, source access, packaging, naming, logs, commits, distribution, and the repo's license boundaries.

## 1. Split The System

Use separate repos/modules with clear ownership:

- `montathir-protocol`: neutral wire protocol, QR/copy handoff payloads, schemas, and test vectors.
- Android client: mobile UI, local attestation, Android Keystore.
- iOS client: mobile UI, local attestation, Secure Enclave/Keychain.
- Desktop clients: Linux and macOS native shells with platform-specific launch and service integration on day one; Windows is a later target if it uses a Podman runtime path.
- Go node/server: user-owned policy checks, package access, account/session logic, runtime supervision, and orchestration of isolated workers.
- Python integrators: first-party interpreted scripts executed by the Go node/server inside containerized isolation where available.
- Gitea official upstream: primary source location. GitHub is only a mirror for safe public material.

No platform may define its own policy semantics. Android may be the first mobile implementation and may use Android Keystore or StrongBox for proof material. iOS may later use Secure Enclave and Keychain for equivalent proof material. The shared protocol must be valid for iOS from the start by carrying platform-specific evidence in typed, versioned fields without changing QR payload structure, failure-code behavior, policy comparison, or verdict semantics. Linux and macOS may be the first desktop targets, but every desktop client must share the same Go verifier core; platform code may handle launch, notifications, filesystem paths, and container discovery only.

The default server in this architecture is the user's own server. It may enforce policy, attestation, feature gates, and PII-free audit records for the user's deployment, but that does not make Montathir the operator of the user's restricted feeds, account access, crypto-specific monitoring, or prediction-market content. Public source release, public binaries, local-only alerting, and user-owned/self-hosted operation do not require KYC. A future Montathir-operated service that grants restricted capability access would be a separate deployment class requiring review before implementation.

## 2. Neutral Capability Model

Do not design around one country, one regulator, one platform, or one current incident. Represent restrictions as neutral policy data and evaluate them through generic policy functions.

Example shape:

```json
{
  "capability_id": "market_data_connector",
  "availability": "requires_mobile_attestation",
  "restricted_jurisdictions": [],
  "required_checks": ["regional_service_compatibility"],
  "province_level_required": false,
  "metro_level_required": false
}
```

Do not create country-specific branches or names such as `is_Canadian()`, `is_Algerian()`, `blockCanada`, or `canUseInCanada`. Code should ask a neutral question:

```text
Is this capability available in this compliance context?
```

Country-level attestation is the default. Subdivision-level checks run only when policy data explicitly sets a local-detail flag such as `province_level_required`, `state_level_required`, `territory_level_required`, `oblast_level_required`, or `metro_level_required`. When a local-detail flag is present, evaluate the country result first; if the country result permits continued evaluation, load the official, regulator-published, or counsel-approved subdivision dataset and evaluate the local rule before granting the controlled release, restricted integrator, or restricted capability. Missing, stale, ambiguous, or unverifiable subdivision data fails closed for the controlled add-on or routes to manual review.

## 3. Capability States

Use neutral operational states:

- `bundled`: ships with the app or install.
- `requires_attestation`: available only after mobile proof.
- `unavailable`: not offered in the current compliance context.
- `server_only`: runs only on the desktop/server/node side, never on mobile.

Avoid labels that classify code, integrators, or jurisdictions as dangerous, illegal, censored, controversial, or legally exceptional in exposed code, commits, UI, docs, or repo-visible text.

## 4. Mobile Attestation Handoff

Mobile is the only component allowed to perform the local jurisdiction/device check.

Flow:

1. Desktop/server requests a capability.
2. If policy requires mobile attestation, desktop/server shows a QR/copy payload.
3. Mobile scans or imports the request.
4. Mobile performs local transient checks.
5. Mobile returns a signed attestation receipt.
6. Server verifies the receipt before enabling the capability.

The mobile response should contain proof material, nonces, policy hashes, expiry, and signatures. It must not contain raw PII or raw jurisdiction evidence.

Attestation should be triggered by context changes, not by every feature use:

| Trigger Event | Action Required | Technical Reasoning |
| --- | --- | --- |
| Foregrounding | Full re-attestation | The user may have traveled or enabled a VPN while the app was in the background. |
| Network swap | Silent MCC/IP check | Moving from Wi-Fi to 5G, or vice versa, is the primary moment a user enters a new jurisdiction. |
| Feature access | Session token validation | Before the Go server sends the Python market adaptor, it checks whether the last attestation is less than 5 minutes old. |
| Airplane mode toggle | Nuclear purge | This is the universal signal for international travel. Wipe decrypted code immediately. |

## 4a. Security Mesh

Treat the device and network checks as layered signals, not as a single oracle:

- Laptop-side passive fingerprinting may use gateway MAC, IP-derived locality, and mDNS only as local corroboration.
- Phone-side proof may use hardware-backed key material and local secure-storage evidence.
- RTT and latency-floor checks may be used to corroborate proximity when the transport path is stable.
- If the checks disagree, fail closed for the gated capability instead of trying to infer identity from a single signal.

Keep the terminology neutral. The implementation should revoke access, quarantine a worker, or require a fresh bootstrap; it should not promise deletion of code as a primary control.

## 5. PII Direction

Client-origin PII must never go upstream.

Allowed:

```text
server -> user/client
```

Not allowed:

```text
client -> server
```

Mobile attestation must use local processing, commitments, signatures, or zero-knowledge-style proofs. Do not upload location, SIM country, contacts, identifiers, logs, raw device evidence, notification contents, alarm subjects, local file names, or other PII-bearing data.

## 6. Go Server And Python Integrators

The Go node/server is the authority.

Go owns:

- policy enforcement
- account/session handling
- package grants
- HMAC/signature verification
- audit receipts
- lifecycle supervision
- background scheduling where OS allows

Python owns:

- API calls
- REST processing
- connector-specific transformation
- sending normalized results to core

Python integrators should be easy to add/remove through manifests, but Go decides whether they can run.

## 7. Desktop Runtime

Use rootless Podman as the primary Linux worker-isolation path. macOS may run Python workers on day one only through a documented Podman runtime path; otherwise macOS ships with Go verification only and Python workers disabled. Windows is a later target only through a Podman runtime path and must not assume Linux systemd user services.

Desktop node:

- Go supervisor runs natively.
- Python integrators run in isolated Linux containers where possible, using rootless Podman on Linux as the first supported path.
- Linux and macOS get day-one platform-specific launch/service integration; Windows comes later.
- Background operation uses OS-native facilities:
  - macOS: LaunchAgent and notification APIs.
  - Windows later: Task Scheduler and notification APIs.
  - Linux: systemd user services and desktop notifications.

## 8. Mobile Runtime

Mobile apps do not download or execute integrator code.

Android/iOS handle:

- local checks
- secure key storage
- attestation receipt creation
- notifications
- alarms
- handoff UX
- reading server-delivered results

Android uses Keystore/StrongBox when available. iOS uses Secure Enclave/Keychain where appropriate. Do not rely on exportable bearer tokens; prefer non-exportable keys and challenge signing.
Mobile attestation should support QR and text out-of-band handoff so the same challenge can be confirmed across iPhone and Android without relying on a single platform-specific transport.

## 9. Gitea Onboarding

Official package/source access should be through self-hosted Gitea.

Onboarding:

1. User creates or links a Gitea account.
2. Mobile completes local attestation if required.
3. Server receives the proof receipt.
4. Server grants short-lived access to allowed repos/packages.
5. Public GitHub mirror only contains material safe for public distribution.

Restricted capability packages must not depend on public GitHub availability.

## 10. Product Copy

All user-facing and repo-visible wording should be neutral.

Good:

```text
This capability is unavailable in your current region or compliance context.
```

Bad:

```text
This country bans this.
```

Bad:

```text
We comply with censorship.
```

Bad:

```text
This integrator is legally risky.
```

Good:

```text
This software is dual-licensed under AGPL-3.0-or-later or PolyForm-Small-Business-1.0.0.
```

Good:

```text
Go coordinates the runtime and policy checks; Python runs in isolated workers.
```

## 11. No Evasion

If a request is about bypassing an official restriction, hiding behavior, misrepresenting capability, or helping users access something the approved policy says is unavailable, refuse that path.

Private app-store/platform policy is handled as distribution strategy and product compatibility. If a store does not allow something, ship a different allowed build/channel or do not offer that capability there. Do not lie to reviewers, forge attestations, or hide behavior.

## 12. Migration Path

Migrate in this order:

1. Create/confirm `montathir-protocol`.
2. Move QR/copy handoff schema into protocol fixtures.
3. Confirm the protocol fixtures are iOS-ready and desktop-ready before Android/Linux/macOS implementation work begins.
4. Add neutral `capability_policy` model.
5. Replace country-specific code names.
6. Split integrator manifests from app code.
7. Add Go policy verifier/server skeleton.
8. Add mobile attestation receipt verification.
9. Add Linux containerized Python runtime support with rootless Podman first.
10. Add day-one platform-specific desktop service wrappers for Linux and macOS.
11. Move package access to Gitea-first flow.
12. Add CI checks for forbidden names/phrasing.
13. Migrate existing integrators into bundled vs attested capability packages.

## 13. Acceptance Criteria

- No mobile client downloads or executes integrator code.
- No client-origin PII is sent upstream.
- Capability access is governed by neutral policy data.
- Restricted availability is expressed through neutral capability states.
- Desktop/mobile handoff works across different networks through QR/copy payloads.
- Go verifies mobile attestation receipts before enabling gated capabilities.
- Python integrators are supervised by Go and are easy to add/remove by manifest.
- Python integrators run in isolated containers where available.
- iOS can implement the same protocol later without a schema migration or Android-specific exception.
- Desktop clients share one Go verifier core and do not duplicate policy or verdict logic.
- Gitea is the official source location for gated source/package access.
- Public mirrors contain only material safe for public distribution.
- User-facing and repo-visible text remains neutral, process-focused, and non-accusatory.
