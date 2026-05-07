# Montathir Compliance and Trust Implementation Plan

## 1. Purpose
This plan folds the working decisions from `CLAUDE.md`, `plans/compliance-first-architecture.md`, and the current product discussion into one implementation roadmap.

The goal is an ordinary product with strict capability availability controls:

- The legal baseline remains `AGPL-3.0-or-later OR PolyForm-Small-Business-1.0.0`.
- `CLAUDE.md` remains the policy source of truth.
- `plans/compliance-first-architecture.md` remains the architecture companion.
- Go is the orchestrator and policy authority.
- Python runs as isolated desktop workers when available.
- Android and iOS handle local attestation, secure keys, and QR/text handoff.
- Restricted capability access is controlled by neutral policy data, not by country-specific branches.

## 2. Capability Policy
Implement capability decisions through neutral policy functions that answer one question:

```text
Is this capability available in the current compliance context?
```

Rules:

- Jurisdiction checks apply only to `crypto` and `prediction_market` categories.
- UnifiedPush and ordinary push transport must not run jurisdiction checks.
- Crypto may be used only as a bank-replacement surface for alerting and monitoring, not for speculation, casino-like flows, or trying to make money.
- Stablecoin depeg alerts remain restricted crypto-market data.
- Prediction-market data, odds, prices, rankings, and sentiment remain restricted.
- Designs whose primary focus is speculation, wagers, trades, odds-checking, or price-chasing do not ship as ordinary user-facing capabilities.
- Any request accepted or rejected because of a regulatory check must be recorded server-side as a minimal audit event with no PII or restricted content.
- Public source release, public binaries, local-only alerting, and user-owned/self-hosted server operation do not require KYC.
- The default server in this plan is the user's own server. It enforces local policy, attestation, feature gates, and PII-free audit records for that user's deployment; it is not a Montathir-operated restricted-feed or account-access service.
- If Montathir later operates infrastructure that grants restricted capability access, that must be treated as a separate deployment class and reviewed before implementation.

## 3. Trust and Attestation Protocol
Use asymmetric trust verification between client and server for any request that depends on a jurisdiction or regulatory check.

The protocol has four signed message types:

1. `BootstrapChallengeRequest`
2. `BootstrapChallengeResponse`
3. `ClientProof`
4. `ServerVerdict`

The protocol carries:

- `session_family_id`
- `transport_context_id`
- `request_id`
- `nonce`
- `nonce_expiry_ms`
- `policy_hash`
- `policy_floor`
- `device_key_id`
- `server_key_fingerprint`
- `client_signature`
- `server_signature`
- optional platform attestation evidence

QR code and text fallback carry the same short-lived bootstrap challenge. QR is the preferred path; text fallback is required for accessibility and cross-device recovery.

## 4. Mutual Verification
Both sides verify the other side before accepting a restricted request.

Server checks:

- client signature
- nonce freshness
- replay status
- policy hash and policy floor
- device key identity
- platform attestation evidence when available

Client checks:

- server signature
- expected server key fingerprint
- expected session family id
- expected policy hash
- verdict expiry
- specific failure code if rejected

Failure classes:

- same policy as the original request
- same or higher policy than the original request
- jurisdictional attestation broken or unavailable
- hardware backing does not exist

The first two classes may proceed only when all checks pass. The last two fail closed and do not imply malice.

## 5. Session and Network Model
Do not bind identity to the network. Bind identity to device proof and a root session.

Session layers:

- `session_family_id`: the logical user session shared across devices.
- `transport_context_id`: a network context such as home Wi-Fi, mobile data, or school Wi-Fi.
- `device_key_id`: the local device proof.

Wi-Fi, mobile data, NAT changes, ASN changes, and IP changes are transport events, not hijacks by themselves. Treat hijack as likely only when device identity, signature state, policy state, or server verdict state changes unexpectedly without a valid rebind.

Each client may have exactly four isolated user profiles. Each profile has its own server set, credential lists, and one network credential per network context.

## 6. Tamper Handling and User Tinkering
Users may tinker with non-security state. They must not be able to weaken trust state.

Allowed user-tunable state:

- UI layout
- local preferences
- non-security filters
- notification presentation
- display order

Protected trust state:

- policy hash and policy floor
- server verdicts
- session family bindings
- transport bindings
- device keys
- attestation state
- replay cache
- compromise markers

Protected functions:

- `bootstrapSession(...)`
- `acceptQrBootstrap(...)`
- `acceptTextBootstrap(...)`
- `verifyClientProof(...)`
- `verifyServerVerdict(...)`
- `rebindTransportSession(...)`
- `updatePolicy(...)`
- `comparePolicyFloor(...)`
- `rotateDeviceKey(...)`
- `markSessionCompromised(...)`

All devices may change their local policy only to the same policy or a stricter policy. Weaker policy is rejected.

## 7. Runtime Architecture
Keep the system split by responsibility.

Go owns:

- policy enforcement
- session handling
- proof and verdict verification
- audit receipts
- runtime supervision
- worker lifecycle

Python owns:

- connector-specific API calls
- REST processing
- normalized data transformation
- no policy authority

Desktop runtime:

- Go runs natively on macOS, Windows, and Linux.
- Python workers run in isolated Linux containers when available.
- On Linux, use rootless Podman for the primary worker isolation path.
- Day-one desktop support targets Linux and macOS.
- Linux packaging uses systemd user services.
- macOS packaging uses LaunchAgent.
- Windows support is deferred unless it uses a Podman runtime path compatible with the same worker contract.

Mobile runtime:

- Android uses Android Keystore or StrongBox when available.
- iOS uses Secure Enclave and Keychain where appropriate.
- Mobile does not download or execute Python integrator code.
- Mobile performs local checks and produces signed receipts.

## 8. Onboarding and First Launch
The first-launch path is part of the security model.

Flow:

1. User picks language.
2. The second screen is the consent box.
3. Client-only attestation runs on first launch.
4. If policy or attestation is modified, show one specific warning only.
5. The app stops working at that warning.
6. User cannot continue past language selection unless attestation succeeds and the client policy matches or exceeds the required floor.

Do not combine failure cases in one popup. Each warning names exactly one problem, such as `policy modified`, `attestation modified`, `attestation failed`, or `hardware backing missing`.

## 9. Wording and Legal Posture
Use neutral, factual, non-attributive language.

Do:

- describe the operational outcome
- describe what the app is doing
- describe what the user can do next
- keep internal policy files specific enough for enforcement

Do not:

- name jurisdictions in user-facing restriction copy
- blame governments, authorities, platforms, or users
- mention censorship or anti-censorship framing
- use reviewer-bait terms like `risk`, `compliance`, `T&S`, `policy`, or sanction-related terms when plain wording is enough
- make absolute claims like certified, absolute privacy, or guaranteed deletion unless the implementation and tests support them

Preferred wording:

```text
This activity is unavailable in your current context.
```

## 10. Implementation Order
Build this in stages. Stage 1 targets Android plus Linux and macOS desktop. Windows comes after the day-one Linux/macOS path is proven.

Before Stage 1 implementation starts, lock the protocol as iOS-ready and desktop-ready:

- Platform-specific features are allowed behind the shared protocol. Android Keystore or StrongBox may provide Android proof material, and iOS Secure Enclave/Keychain may provide iOS proof material later.
- The shared wire protocol must not require Android-only field names, QR payload structure, or failure-code behavior.
- Platform-specific proof material must be carried in typed, versioned evidence fields so Android and iOS can use different key stores without changing verdict semantics.
- No Linux-only server verdict format.
- No desktop-client policy fork; Linux, macOS, and later Windows consume the same Go verifier behavior.
- Any Stage 1 shortcut that would require an iOS schema migration later is rejected by HRLR.

### Stage 1: Android, Linux, and macOS
1. Confirm `montathir-protocol` owns QR/text payload schemas and test vectors.
2. Add protocol fixtures for bootstrap challenge, client proof, and server verdict.
3. Implement neutral capability policy data and policy-floor comparison.
4. Keep Android jurisdiction checks limited to `crypto` and `prediction_market`.
5. Confirm UnifiedPush and ordinary push transport do not run jurisdiction checks.
6. Add Android-side trust-verification primitives using Android Keystore or StrongBox when available.
7. Add Go verifier/server skeleton for Linux and macOS.
8. Add server-side regulatory decision audit events with PII-free metadata only.
9. Add QR/text out-of-band bootstrap between Android and the desktop Go runtime on Linux/macOS.
10. Add session family, transport context, and Android device key state.
11. Add desktop-side server verdict signing and Android-side verdict verification.
12. Add first-launch Android client attestation gate after language selection.
13. Add Linux rootless Podman worker isolation for Python workers.
14. Add macOS Python worker isolation only through a documented Podman runtime path; if that is not ready, ship macOS with Go verification only and keep Python workers disabled there.
15. Add Linux systemd user service wrapper for the Go runtime.
16. Add macOS LaunchAgent wrapper for the Go runtime.
17. Add Stage 1 CI checks for protocol fixtures, policy drift, and forbidden product wording.

### Stage 2: iOS
1. Add iOS client support for the same QR/text bootstrap payloads without changing the wire protocol.
2. Add iOS secure key storage with Secure Enclave and Keychain where appropriate.
3. Add iOS client proof generation and server verdict verification using the same fixtures as Android.
4. Add iOS onboarding attestation gate matching the Android first-launch order.
5. Reuse the Stage 1 Go verifier without changing schemas, failure codes, policy comparison, or verdict semantics.
6. Any iOS implementation gap found in Stage 2 is treated as Stage 1 protocol debt and fixed at the shared protocol layer, not patched with an iOS-only exception.

### Stage 3: Windows Desktop
1. Add Windows native service wrapper using Task Scheduler.
2. Confirm Go verifier behavior is byte-for-byte compatible with Linux and macOS.
3. Use Podman runtime for Windows worker isolation when Windows support is added.
4. Add Windows packaging tests without changing policy semantics.

Desktop-client debt rule:

- Linux, macOS, and Windows must share one Go verifier core.
- Platform-specific code may handle service launch, notification integration, filesystem paths, and container runtime discovery only.
- Platform-specific code must not implement its own policy comparison, trust verdict parsing, jurisdiction decision logic, or worker authorization.
- If a platform cannot support the shared worker contract, that worker path is disabled on that platform instead of adding a weaker local workaround.

### Stage 4: Cross-Platform Hardening
1. Add multi-platform conformance tests for all protocol fixtures.
2. Add session-hijack tests across Wi-Fi, mobile, and desktop network changes.
3. Add stricter policy migration tests across multiple devices.
4. Add operational tests for worker quarantine, rebind, and verdict expiry.
5. Add documentation checks that `CLAUDE.md`, `PLAN.md`, and `plans/compliance-first-architecture.md` remain aligned.

## 11. Test Plan
Stage 1 tests: Android, Linux, and macOS

- QR bootstrap works between Android and Linux.
- QR bootstrap works between Android and macOS.
- Text fallback works when QR scanning is unavailable.
- Replayed nonce is rejected.
- Android rejects forged Linux server verdicts.
- Android rejects forged macOS server verdicts.
- Linux rejects forged Android client proofs.
- macOS rejects forged Android client proofs.
- Same or stricter policy is accepted.
- Weaker policy is rejected.
- Wi-Fi to mobile does not trigger hijack by itself.
- Mobile to Wi-Fi does not trigger hijack by itself.
- Device key change without rebind is rejected.
- Transport context replay is rejected.
- Crypto category runs jurisdiction checks.
- Prediction-market category runs jurisdiction checks.
- UnifiedPush does not run jurisdiction checks.
- Non-regulated categories do not run jurisdiction checks.
- Regulatory accept/reject decisions produce PII-free server audit events.
- Python workers cannot bypass Go policy checks.
- Worker container has only the minimum mounts and permissions needed.
- Linux systemd user service starts the Go runtime consistently.
- macOS LaunchAgent starts the Go runtime consistently.
- Language picker is first.
- Consent box is second.
- Failed Android client attestation stops the app.
- Each warning names only one failure case.

Later-stage tests:

- iOS passes the same protocol fixtures as Android.
- iOS requires no protocol migration from the Stage 1 Android/Linux/macOS implementation.
- Windows Go verifier behavior matches Linux and macOS.
- Platform service wrappers start Go consistently on Windows.
- Linux Python worker isolation behaves consistently under rootless Podman.
- macOS Python worker isolation uses a documented Podman runtime path without depending on Linux systemd services, or Python workers remain disabled on macOS.
- Later Windows worker isolation uses Podman runtime without depending on Linux systemd services.
- Desktop clients share one verifier core; platform wrappers do not duplicate policy or verdict logic.

## 12. Assumptions
- No relicensing is being requested.
- PolyForm Shield is not being introduced.
- Network context is a corroboration signal, not an identity anchor.
- Platform attestation is additive when available, not the sole trust root.
- Client-origin PII remains banned upstream.
- The implementation must reuse established platform and crypto libraries rather than hand-rolling cryptography or parsers.

## 13. HRLR Gate
HRLR means high-risk, low-reward review. It is a blocking gate, not a status label. Any feature, dependency, runtime path, signal, or wording choice that creates large security, privacy, legal, UX, or maintenance exposure for small product value is rejected or deferred before implementation.

Day-one HRLR gate target:

- Android provides local attestation, secure key use, QR/text bootstrap, and first-launch gating.
- Linux provides the Go verifier, rootless Podman worker isolation, and systemd user service integration.
- macOS provides the Go verifier and LaunchAgent integration. Python workers run on macOS only if a Podman runtime path satisfies the same worker contract; otherwise macOS ships with those workers disabled.
- Windows is allowed later only when it uses a Podman runtime path compatible with the same worker contract.

HRLR gate table:

| Area | HRLR Gate | Decision |
| --- | --- | --- |
| Runtime isolation | A worker runtime that cannot prove isolation and least privilege is too much exposure for too little value. | Linux uses rootless Podman. macOS and Windows use Podman runtime paths or keep Python workers disabled. Docker compatibility is deferred. |
| QR/text bootstrap | A manual code that carries secrets or authority is high-risk. | QR/text may carry only short-lived challenge material, never long-lived secrets or unrestricted capability grants. |
| Network signals | BSSID, ASN, RTT, IP, and transport changes are high-risk if treated as identity. | Use them only as local corroboration or ambiguity signals; never as the identity anchor. |
| Platform attestation | Adding platform-specific attestation that requires new third-party services or weakens the no-Google posture is not worth it for Stage 1. | Android Stage 1 uses Keystore/StrongBox-backed signing where available; external attestation services are deferred. |
| Profiles and credentials | Building broad profile and credential management before the trust path is stable is too much state surface. | Stage 1 implements only the state needed for one profile and the protocol contract; four-profile support is a later feature unless already required by existing code. |
| iOS debt | Android-first work that bakes Android-only assumptions into the shared protocol creates expensive rework later. | Platform-specific proof is allowed, but Stage 1 protocol fixtures, payload envelopes, failure codes, and verdict semantics must be iOS-ready before implementation. |
| Desktop debt | Per-platform desktop policy implementations create drift and review burden. | Desktop platforms share the Go verifier core; wrappers handle launch and OS integration only. |
| Server audit | Audit logs that can identify users or reveal restricted content are high-risk. | Record only minimal, PII-free accept/reject events with opaque references and coarse time buckets. |
| Wording | Legal or political explanation in product copy invites scrutiny without helping the user. | Use neutral operational copy only. Internal policy files may be specific; user-facing copy stays plain. |
| Policy scope | Shipping general market sentiment or speculative crypto/prediction-market features creates high exposure for little product value. | Keep only allowed bank-replacement alerting and transaction monitoring behind the policy gate. |

HRLR findings in this plan:

- **Defer Docker compatibility.** Docker adds a second container threat model and packaging path; rootless Podman is enough for Stage 1.
- **Constrain macOS worker support.** A vague "platform-appropriate" runtime is not implementable; require Podman runtime or disable Python workers on macOS until it is ready.
- **Keep QR/text non-authoritative.** QR/text starts a signed challenge; it must not itself grant access.
- **Keep network evidence non-identifying.** BSSID, ASN, RTT, and IP changes cannot become identity or user tracking.
- **Defer four-profile UI/state work.** Keep Stage 1 focused on the trust path unless existing app state already requires profile support.
- **Avoid external attestation services in Stage 1.** They add policy, privacy, and availability dependencies; hardware-backed local signing is the first target.
- **Prevent iOS protocol debt.** Android may be first and may use Android Keystore or StrongBox, but the shared protocol must already be valid for iOS-specific proof material.
- **Prevent desktop drift.** Desktop clients may differ in packaging, not in verifier, policy, or verdict behavior.

Build summary after HRLR:

- The user owns the data.
- The phone supplies local proof.
- The desktop Go runtime enforces policy and supervises workers.
- Python performs connector work only inside an accepted worker boundary.
- The license protects the project without changing the current legal baseline.
- If the environment or policy state no longer matches, the restricted capability stops, rebinds, or stays unavailable.
- Anything that is high risk and low reward is deferred, reduced, or removed before implementation.
