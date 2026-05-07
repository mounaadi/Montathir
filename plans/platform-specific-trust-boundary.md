# Platform-Specific Trust Boundary

## Purpose
Platform-specific security features are allowed, but they must stay behind the shared trust protocol. Android, iOS, Linux, macOS, and later Windows may use different operating-system primitives, but they must not create different policy semantics or incompatible verdict behavior.

## Shared Protocol Rules
- The QR/text payload structure is shared.
- Failure-code behavior is shared.
- Policy comparison is shared.
- Server verdict semantics are shared.
- Desktop clients share one Go verifier core.
- Platform-specific proof material is carried in typed, versioned evidence fields.
- Country-level jurisdiction attestation is the default across platforms.
- Subdivision-level attestation runs only when shared policy data explicitly sets a flag such as `province_level_required`, `state_level_required`, `territory_level_required`, `oblast_level_required`, or `metro_level_required`.
- When a subdivision flag is present, every platform follows the same order: evaluate country first, then evaluate the required local subdivision dataset if country-level evaluation permits continued access.

## Platform-Specific Evidence
- Android may use Android Keystore or StrongBox for proof material.
- iOS may use Secure Enclave and Keychain for equivalent proof material.
- Linux uses the shared Go verifier and rootless Podman worker isolation.
- macOS uses the shared Go verifier and LaunchAgent integration; Python workers run only through a documented Podman runtime path or remain disabled.
- Windows is a later target and must use a Podman runtime path compatible with the same worker contract.

## HRLR Gate
HRLR treats platform drift as high risk and low reward.

Reject or defer any design that:
- requires Android-only QR payloads or failure codes,
- requires an iOS schema migration caused by Android-first shortcuts,
- duplicates policy comparison in a platform wrapper,
- duplicates verdict parsing outside the shared verifier,
- implements subdivision policy semantics in a platform wrapper instead of the shared verifier/policy layer,
- treats BSSID, ASN, RTT, IP, or transport changes as identity,
- uses QR/text as an authority token instead of a short-lived challenge,
- enables a worker runtime that cannot prove isolation and least privilege.

## Acceptance Criteria
- Android and iOS can use different secure hardware without changing the protocol envelope.
- Linux, macOS, and Windows consume the same Go verifier behavior.
- Platform wrappers handle launch, notifications, filesystem paths, and container discovery only.
- Country, province/state/oblast/territory, and metro-level decisions share one policy interpretation across platforms.
- If a platform cannot support the shared worker contract, that worker path is disabled instead of weakened.
