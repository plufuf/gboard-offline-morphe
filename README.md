# Gboard Offline — custom Morphe patches

**Target APK:** `com.google.android.inputmethod.latin`  
**Version:** `18.8.3.1022711984-release-arm64-v8a`  
**Version code:** `176125038`  
**ABI:** `arm64-v8a`

## Use the complete offline suite

Open this source on the Android device with Morphe installed:

[Add Gboard Offline source to Morphe](https://morphe.software/add-source?github=plufuf/gboard-offline-morphe)

Or in Morphe Manager: **Sources → + → Remote**, then paste:

`https://github.com/plufuf/gboard-offline-morphe`

Select **Gboard Offline — complete offline suite (select this)**. This is the one-click entry point; it automatically depends on the separate-package clone, GIF/sticker suppression and identified telemetry suppression, then removes `android.permission.INTERNET` from the cloned app manifest.

Do not select only **Install Gboard Offline beside original**: that patch only clones/renames the app and was the reason the previous build still allowed network features.

The stock Gboard package is kept unchanged. The clone package is `com.google.android.inputmethod.latin.offline`.

## What the complete suite does

1. **Separate app identity:** package, authorities, app-defined permissions, processes, metadata and label are rewritten for the clone.
2. **GIFs and stickers:** forces the GIF/sticker feature gates off, filters `gif_search` and `sticker` from the Access Point order catalog, and removes `gif_search_result` / `sticker_search_result` from the expression footer list. Ordinary Emoji are preserved. This is a source-level patch; the final APK still needs target-APK and device verification.
3. **Identified telemetry:** suppresses the documented Clearcut/Primes, WorkManager ping, native crash sidecar, App Doctor/Lifeboat and reporting-widget paths. This is targeted suppression, not a proof that every diagnostic path is gone.
4. **No keyboard Internet permission:** removes `android.permission.INTERNET` from the cloned APK manifest. Gboard itself cannot open ordinary network sockets after this patch. This also disables online downloads and cloud features owned by the keyboard.

## Local suggestions status

The clone has a first-run initializer for Gboard 18.8.3's `show_suggestion_strip`, `show_suggestions`, and `next_word_prediction` preferences. It seeds them to `true` only once, so the user can subsequently change them in Gboard settings. This enables the controls; it does **not** bundle or copy the language-specific dictionary / prediction model files. Those model packs and learned user data still need separate provisioning and runtime verification.

## Local Model Host status

The current Morphe bundle does **not** yet contain the Local Model Host Binder client, an AI Translate toolbar action, or a result-preview/apply UI. It therefore does not yet provide local AI translation.

The official Local Model Host client SDK uses Android Binder. A client that talks to an already installed Host does not need `INTERNET` merely for local inference. Install the Host and download a compatible model separately before relying on this network-locked keyboard. The Host's own setup/download process is independent of Gboard. See the [Local Model Host developer setup](https://nl-morphe-patches-ed90fa.gitlab.io/en/developers/local-ai/install/) and [Gboard Local AI guide](https://nl-morphe-patches-ed90fa.gitlab.io/en/guides/local-ai/).

## Build verification and limits

- Official Morphe Gradle plugin: `software.morphe.patches` 2.3.1.
- Morphe Patcher API: 2.9.2.
- CI builds the Morphe patch bundle (`.mpp`) with DEX and checks its contents.
- A successful bundle build does **not** prove that the patch applies to the target APK or that the keyboard works on-device.
- The original uploaded APK is not available in the current build session; no patched APK or device runtime test has been produced.
- The Local Model Host integration remains pending, as described above.

## Build locally

Requires JDK 21 and network access to Maven Central/Gradle Plugin Portal.

```bash
./gradlew :patches:generatePatchesList :patches:buildAndroid --no-daemon
```

The Morphe bundle is created under `patches/build/libs/`.
