# Gboard Offline — custom Morphe patch source

**Target APK:** `com.google.android.inputmethod.latin`  
**Version:** `18.8.3.1022711984-release-arm64-v8a`  
**Version code:** `176125038`  
**ABI:** `arm64-v8a`

## Add this source to Morphe

Open this link on the Android device with Morphe installed:

[Add Gboard Offline source to Morphe](https://morphe.software/add-source?github=plufuf/gboard-offline-morphe)

Or in Morphe Manager: **Sources → + → Remote**, then paste:

`https://github.com/plufuf/gboard-offline-morphe`

Morphe's repository source keeps itself updated from `patches-bundle.json`. The direct bundle URL is:
`https://raw.githubusercontent.com/plufuf/gboard-offline-morphe/main/Gboard-Offline.mpp`

## Included patches

1. **Install Gboard Offline beside original** — changes the package to `com.google.android.inputmethod.latin.offline`, updates associated authorities/permissions/processes/metadata/deep links and launcher label. It uses targeted prerequisite patches for the package clone.
2. **Disable GIFs and Stickers (keep Emoji)** — overrides the Gboard 18.8.3 `disable_gifs_stickers` feature flag. Emoji assets and ordinary emoji remain.
3. **Block identified telemetry and diagnostic upload paths** — suppresses specific Clearcut/Primes, WorkManager ping, native crash sidecar, App Doctor/Lifeboat and reporting-widget routes.

## Build verification

- Official Morphe Gradle plugin: `software.morphe.patches` 2.3.1.
- Morphe Patcher API: 2.9.2.
- The Kotlin source compiled; Morphe's Android build task completed.
- The final `Gboard-Offline.mpp` ZIP passed integrity checks and contains `classes.dex` (42,312 bytes).
- The manifest identifies the bundle as `Gboard Offline`, version `0.1.7`, Patcher-Version `2.9.2`.
- All three public patch entries were found in `patches-list.json`.
- Successful CI: [Build Gboard Offline Morphe bundle](https://github.com/plufuf/gboard-offline-morphe/actions/runs/52726475136).
- MPP SHA-256: `e3143b22002b82e4dc8524b6c826b1e016a5636d8c603ee2816288da33f87a6b`.

## Important limitations

- This is a Morphe **patch bundle**, not an APK. It still needs to be applied to the exact original Gboard APK in Morphe and the resulting APK installed and tested on the phone.
- The earlier uploaded original APK is not available in the current build session, so no final APK has been produced or device-tested yet.
- Local RU↔EN AI translation through Local Model Host is not integrated yet.
- Telemetry suppression is targeted, not a global network firewall.
- Internet permission is retained for the planned local-model integration.

## Build locally

Requires JDK 21 and network access to Maven Central/JitPack/Gradle Plugin Portal.

```bash
./gradlew :patches:generatePatchesList :patches:buildAndroid --no-daemon
```

The main patch bundle is created under `patches/build/libs/`.
