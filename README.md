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

Select **Gboard Offline — complete offline suite (select this)**. This is the one-click entry point; it automatically depends on the separate-package clone, GIF/sticker UI suppression, identified telemetry suppression and Local Model Host AI Translate, then removes `android.permission.INTERNET` from the cloned app manifest.

Do not select only **Install Gboard Offline beside original**: that patch only clones/renames the app and was the reason the previous build still allowed network features.

The stock Gboard package is kept unchanged. The clone package is `com.google.android.inputmethod.latin.offline`.

## What the complete suite does

1. **Separate app identity:** package, authorities, app-defined permissions, processes, metadata and label are rewritten for the clone.
2. **GIFs and stickers:** forces the GIF/sticker feature gates off, filters `gif_search` and `sticker` from the Access Point order catalog, and removes `gif_search_result` / `sticker_search_result` from the expression footer list. Ordinary Emoji are preserved. The DEX patch compiles; the final APK still needs target-APK and device verification.
3. **Identified telemetry:** suppresses the documented Clearcut/Primes, WorkManager ping, native crash sidecar, App Doctor/Lifeboat and reporting-widget paths. This is targeted suppression, not a proof that every diagnostic path is gone.
4. **No keyboard Internet permission:** removes `android.permission.INTERNET` from the cloned APK manifest. Gboard itself cannot open ordinary network sockets after this patch. This also disables online downloads and cloud features owned by the keyboard.

## Local suggestions status

The clone has a first-run initializer for Gboard 18.8.3's `show_suggestion_strip`, `show_suggestions`, and `next_word_prediction` preferences. It seeds them to `true` only once, so the user can subsequently change them in Gboard settings. This enables the controls; it does **not** bundle or copy the language-specific dictionary / prediction model files. Those model packs and learned user data still need separate provisioning and runtime verification.

## Local Model Host translation

Bundle **0.1.21** contains the Local Model Host Binder client and the custom **AI Translate** toolbar action. It uses the selected text, verifies the installed Host's signing certificate, checks that the Host is enabled and its text model is ready, then requests translation over Binder. The keyboard shows a preview with **Apply** and **Cancel**; it does not send the text to Google or use an online fallback. The action is guarded against editor/selection changes before applying a result.

Install Local Model Host (`app.johninnl.modelhost`) and download/enable a text model separately. The Host setup/download process is independent of Gboard. Once the Host and model are ready, the keyboard-side Binder inference does not need `INTERNET`. See the [Local Model Host developer setup](https://nl-morphe-patches-ed90fa.gitlab.io/en/developers/local-ai/install/) and [Gboard Local AI guide](https://nl-morphe-patches-ed90fa.gitlab.io/en/guides/local-ai/).

**Important limitation:** the runtime is present and verified in the Morphe extension DEX, but it has not yet been applied to the original APK or exercised on a phone. The current action translates selected text, not a full Gboard-style source-composer workflow.

## Build verification and limits

- Official Morphe Gradle plugin: `software.morphe.patches` 2.3.1.
- Morphe Patcher API: 2.9.2.
- CI build **0.1.21** passed. A dedicated DEX check confirms the Local Model Host runtime, `ModelHostClient`, `HostSession` and translation UI classes survived R8 in the packaged extension.
- A successful bundle build does **not** prove that the patch applies to the target APK or that the keyboard works on-device.
- The original uploaded APK is not available in the current build session; no patched APK or device runtime test has been produced.
- The original Gboard APK is not mounted in this session; applying and runtime-testing the finished patch still requires the exact original APK.

## Build locally

Requires JDK 21 and network access to Maven Central/Gradle Plugin Portal.

```bash
./gradlew :patches:generatePatchesList :patches:buildAndroid --no-daemon
```

The Morphe bundle is created under `patches/build/libs/`.
