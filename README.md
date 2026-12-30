# Gboard Offline — custom Morphe patch bundle

**Target:** `com.google.android.inputmethod.latin`  
**Version:** `18.8.3.1022711984-release-arm64-v8a`  
**Version code:** `176125038`  
**ABI:** `arm64-v8a` only

This project builds a separate Gboard app called **Gboard Offline** at `com.google.android.inputmethod.latin.offline`. The stock Gboard package is not renamed or removed.

## Included patches

1. **Install Gboard Offline beside original** — updates the manifest package, provider authorities, app-scoped permission declarations and component permission references, relative component names, process names, Phenotype registration metadata app-id suffixes, deep-link hosts, authority references under `res/xml`, and launcher label. Its launcher trampoline is redirected to the clone's own SettingsActivity. Depends on a signature-check bypass, an AAPT XML workaround, a targeted Phenotype reset-assertion fix, and a launcher entry redirect.
2. **Disable GIFs and Stickers (keep Emoji)** — hooks the 18.8.3 flag getter `Lomn;->g()Ljava/lang/Object;` and forces only the `disable_gifs_stickers` Boolean flag to `true`. It does not delete emoji resources.
3. **Block identified telemetry and diagnostic upload paths** — suppresses `Lqiq;->b()Z` logger creation, returns an already-completed no-op future from `ClearcutMetricSnapshotTransmitter.a`, returns a successful WorkManager result from `DailyPingWorker.c`, disables the Primes `LifeboatReceiver`, `AppDoctorReceiver`, and native crash sidecar entry point, and blocks the reporting widget route.

The descriptors were cross-checked against a public 18.8.3 release smali tree. Fingerprints are intended to fail rather than silently apply to a changed target.

## Build status

- Kotlin source **compiled successfully against the real Morphe Patcher API** in GitHub Actions.
- The resulting `Gboard-Offline-0.1.0.mpp` was extracted from the CI artifact and checked as a ZIP/JAR containing the compiled patch class.
- It is a patch bundle, **not an APK**. It has not yet been applied to the exact Gboard APK or tested on a phone.

## Download and use

Open the successful [GitHub Actions build](https://github.com/plufuf/gboard-offline-morphe/actions/runs/52724068625), download the `Gboard-Offline-MPP` artifact, extract `Gboard-Offline-0.1.0.mpp`, then in Morphe open **Sources → + → Local** and select that file.

The Actions artifact currently expires on **January 13, 2027**. The repository is the source of truth; a new successful run publishes a fresh artifact.

## Known limitations

- Remote auto-updating source metadata for adding the GitHub repository directly in Morphe has not been configured yet. Use the local `.mpp` import above.
- Telemetry suppression is targeted; it is **not a global firewall** and does not prove that all network traffic is disabled.
- The Android `INTERNET` permission is retained for a future local model companion. Local RU↔EN AI translation through Local Model Host is **not included yet**.
- The clone defaults to package suffix `.offline` and label `Gboard Offline`.

## Build environment

The workflow uses JDK 21, Gradle 9.9.4, Kotlin 2.4.21, Morphe Patcher 2.9.1-dev.13, and the matching Morphe Smali revision `a68ae1212f`.

```bash
./gradlew clean jar
```

Expected output: `build/libs/Gboard-Offline-0.1.0.mpp`.
