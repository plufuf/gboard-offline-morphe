# FUF Launcher 2.0.0

FUF is an independent, offline-focused edition derived from LauncherYou 1.1.1.

## Identity and operation

- Android package: com.fuf.launcher
- Version: 2.0.0 (versionCode 20)
- Minimum Android: 8.0 / API 26
- No INTERNET permission, advertising SDKs, or analytics
- Native Android AppWidget integration, icon packs, local layouts and gesture services
- FUF branding; upstream creator's Telegram/GitHub promotions and companion-widget promotion removed
- Legacy LauncherYou preset files remain importable
- New layout files use a versioned FUF 2 header; FUF 1 and LauncherYou 1 layouts are accepted
- Preset data and previews are written atomically

## Repository

- .github/workflows/fuf-personal-build.yml — personal encrypted build pipeline
- fuf-build/apply_fuf_patch.py — reproducible identity/rebrand patch over the pinned upstream revision
- fuf-build/apply_fuf_2_features.py — FUF 2.0 reliability and migration changes
- fuf-build/check_fuf_source.py — static privacy, migration and resource checks
- FUF_ROADMAP.md — completed work and remaining validation through/after 2.0
- FUF_UPSTREAM.md — provenance and redistribution note

## Build and verification

The workflow fetches the exact pinned upstream commit, applies the two FUF patches, runs the existing grid/search unit tests and additional static checks, compiles a signed Release APK, and executes the upstream UI smoke-test script on an Android 15 emulator. Only an encrypted delivery package is uploaded.

An emulator pass does not replace testing on a physical POCO/Xiaomi device running HyperOS. That device-specific check remains a release validation item.

## Signing

The first personal release generates a dedicated FUF signing key and includes an encrypted backup in the delivery package. Keep that backup safe. A later upgrade must use the same signing key. For repeatable CI releases, configure the GitHub Actions secrets FUF_SIGN_KEYSTORE and FUF_SIGN_PASSWORD using the saved keystore and password; never commit a plaintext keystore or password.

## Provenance and distribution

The upstream revision used for this build did not contain a root LICENSE file. Public visibility alone does not grant permission to redistribute derived source or APKs. Preserve third-party notices and do not publish a derived build until the upstream rights holder's permission is confirmed.

Delivery smoke-test profile: `QUICK=true` exercises first launch, settings navigation and icon-shape previews on Android 15. The full upstream UI suite remains available separately for extended validation.

FUF 2.0 now also copies an unknown or oversized saved layout to a timestamped recovery file before creating a fresh layout.
