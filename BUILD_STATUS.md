# Build status

- [x] Identified the exact Gboard package/version/versionCode target.
- [x] Added a Morphe source project with a dedicated clone patch, GIF/sticker flag patch, and seven identified telemetry/diagnostic hooks.
- [x] Cross-checked DEX descriptors against the corresponding public 18.8.3 release smali files; see `TARGET_AUDIT.md`.
- [x] Kotlin syntax and public patch getter shape checked with temporary API stubs. The stubs were only a local static-check aid and are not part of the deliverable.
- [ ] Compile against the real `io.github.morpheapp:morphe-patcher:2.9.2` artifact.
- [ ] Run Morphe validation against the exact original `gboard.apk`.
- [ ] Install and runtime-test the clone beside stock Gboard.
- [ ] Port and test the local RU↔EN Local Model Host translation integration.

## Why no .mpp is included yet

The development container has no installed Gradle and outbound network access is unavailable. The previously uploaded APK is not mounted in this work session. The source has therefore not been compiled against the real Morphe API, validated by Morphe, or used to produce an installable APK. No dummy .mpp or APK is included.

On a build machine with JDK 17+ and network access, run `./gradlew clean jar`. The project is pinned to Gradle 9.9.4 and Kotlin 2.4.21 and is configured to emit `build/libs/Gboard-Offline-0.1.0.mpp`.
