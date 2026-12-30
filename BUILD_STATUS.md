# Build status

## Done

- [x] Identified exact target package, version, version code and ABI.
- [x] Created a separate-package Gboard Offline patch targeting `com.google.android.inputmethod.latin.offline`.
- [x] Added GIF/sticker feature-flag override without removing emoji resources.
- [x] Added targeted suppression for identified telemetry and diagnostic paths.
- [x] Cross-checked target DEX descriptors against a matching public 18.8.3 arm64 smali tree.
- [x] Compiled the Kotlin patch source with the official Morphe Gradle plugin.
- [x] Built the Android Morphe bundle with DEX.
- [x] Verified the main `.mpp` ZIP and its `classes.dex` entry.
- [x] Published `Gboard-Offline.mpp`, `patches-bundle.json` and `patches-list.json` to the repository.
- [x] Configured a GitHub Actions workflow to rebuild and publish the source bundle on source changes.

## Latest verified bundle

- Version: `0.1.7`
- Morphe Patcher: `2.9.2`
- CI: [successful build](https://github.com/plufuf/gboard-offline-morphe/actions/runs/52726475136)
- MPP: [Gboard-Offline.mpp](https://github.com/plufuf/gboard-offline-morphe/blob/main/Gboard-Offline.mpp)
- SHA-256: `e3143b22002b82e4dc8524b6c826b1e016a5636d8c603ee2816288da33f87a6b`

## Still pending

- [ ] Apply the bundle to the exact original Gboard APK in Morphe.
- [ ] Verify the generated app installs alongside stock Gboard.
- [ ] Runtime-test keyboard UI, typing, autocorrection, swipe, dictionaries, emoji and disabled GIF/sticker surfaces.
- [ ] Verify the targeted telemetry/reporting changes on-device.
- [ ] Implement local RU↔EN AI translation through Local Model Host.

The MPP is not an APK. No patched APK has been generated or device-tested. The earlier uploaded APK is not mounted in the current build session and must be supplied again for the final patch-and-test stage.
