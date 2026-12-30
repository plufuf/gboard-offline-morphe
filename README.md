# Gboard Offline — custom Morphe bundle source

**Target:** `com.google.android.inputmethod.latin`  
**Version:** `18.8.3.1022711984-release-arm64-v8a`  
**Version code:** `176125038`  
**ABI:** `arm64-v8a` only

This is a custom Morphe patch source project. It is designed to create a separate app called **Gboard Offline** at `com.google.android.inputmethod.latin.offline`; the stock Gboard package is not renamed or removed.

## Included patches

1. **Install Gboard Offline beside original** — updates the manifest package, provider authorities, app-scoped permission declarations and component permission references, relative component names, process names, Phenotype registration metadata app-id suffixes, deep-link hosts, authority references under `res/xml`, and launcher label. Its launcher trampoline is redirected to the clone's own SettingsActivity. Depends on a signature-check bypass, an AAPT XML workaround, a targeted Phenotype reset-assertion fix, and a launcher entry redirect.
2. **Disable GIFs and Stickers (keep Emoji)** — hooks the 18.8.3 flag getter `Lomn;->g()Ljava/lang/Object;` and forces only the `disable_gifs_stickers` Boolean flag to `true`. It does not delete emoji resources.
3. **Block identified telemetry and diagnostic upload paths** — suppresses `Lqiq;->b()Z` logger creation, returns an already-completed no-op future from `ClearcutMetricSnapshotTransmitter.a`, returns a successful WorkManager result from `DailyPingWorker.c`, disables the Primes `LifeboatReceiver`, `AppDoctorReceiver`, and native crash sidecar entry point, and blocks the reporting widget route.

The descriptors were cross-checked against a public 18.8.3 release smali tree. Fingerprints are intended to fail rather than silently apply to a changed target.

## Known limitations

- This source has **not yet been compiled into an `.mpp`** and has not been tested on-device.
- Telemetry suppression is targeted; it is **not a global firewall** and does not prove that all network traffic is disabled.
- The Android `INTERNET` permission is retained for a future local model companion. Local RU↔EN AI translation is **not included yet**.
- The clone defaults to package suffix `.offline` and label `Gboard Offline`.

## Build

Requires JDK 17+ plus Maven Central and JitPack access. GitHub Actions builds the bundle automatically on source changes. The project is pinned to Gradle 9.9.4 and Kotlin 2.4.21 and targets Morphe Patcher 2.9.1-dev.13.

```bash
./gradlew clean jar
```

Expected output: `build/libs/Gboard-Offline-0.1.0.mpp`. This output still needs Morphe validation against the exact APK and phone testing.


## Build artifact

Open the repository's **Actions** tab and download the `Gboard-Offline-MPP` artifact from a successful `Build Gboard Offline Morphe bundle` run. The artifact is a patch bundle, not an APK; load it in Morphe and validate it against the exact target APK before installing anything.
