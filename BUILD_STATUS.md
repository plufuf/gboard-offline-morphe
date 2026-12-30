# Build status

- [x] Identified the exact Gboard package/version/versionCode target.
- [x] Added a separate-package Gboard Offline patch, GIF/sticker flag patch, and seven identified telemetry/diagnostic hooks.
- [x] Cross-checked DEX descriptors against the corresponding public 18.8.3 release smali files; see `TARGET_AUDIT.md`.
- [x] Compiled Kotlin source against the real Morphe Patcher API in GitHub Actions.
- [x] Added the matching Morphe Smali revision to the compile classpath.
- [x] Produced `Gboard-Offline-0.1.0.mpp` and verified that the CI artifact contains the compiled patch class.
- [ ] Validate/apply the MPP against the exact original Gboard APK in Morphe.
- [ ] Install and runtime-test the clone beside stock Gboard.
- [ ] Port and test the local RU↔EN Local Model Host translation integration.

## Latest successful build

- Workflow: [Build Gboard Offline Morphe bundle](https://github.com/plufuf/gboard-offline-morphe/actions/runs/52724068625)
- Commit: `857b8e539167ad72a03cfe198ca430c5a1f664e4`
- Artifact: `Gboard-Offline-MPP`
- Artifact SHA-256: `5fd9512b227d2d102c9f7ae91534b8dc6f9630a94872aba1f4c5c58589eb432b`
- Embedded MPP SHA-256: `212787920ebbde4dd6881acd740340897f6feedad5d3f95f3b2d8f9a554b9392`
- Artifact expires: 2027-01-13.

The MPP is a Morphe patch bundle, not an APK. The previous original APK upload is not mounted in the current build session, so exact-APK patch validation and device testing remain pending.
