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

## Offline suggestions and dictionaries

The patch seeds Gboard 18.8.3's `show_suggestion_strip`, `show_suggestions`, and `next_word_prediction` preferences to `true` once, without overwriting later user changes.

It also registers native Gboard d3 dictionary packs in the three parallel Delight resource catalogs:
- Russian: `ru-ru`, `@raw/ru-ru_d3`, pack version `2026090309`.
- Kazakh: `kk`, `@raw/kk_d3`, pack version `2026062501`.

The files are downloaded from Google's Gboard dictionary-pack CDN and checked against the compressed/decompressed MD5 values in the target Gboard 18.8.3 metadata. They are not AOSP BinaryDictionary v2 files. The clone's actual suggestion loading and next-word prediction still require device verification; dictionaries being present in the package does not prove runtime compatibility.

## Local Model Host translation and speech

The extension contains a Binder client for Local Model Host (`app.johninnl.modelhost`). AI Translate sends selected text through `TaskRequests.translate(text, language)`, displays a preview, and only inserts the result after **Apply**. There is no online translation fallback. A text model must be installed, enabled, and ready in Local Model Host.

Voice typing uses Android `AudioRecord` and Local Model Host's `SpeechSession`. It requires microphone permission for the cloned keyboard and a compatible speech model selected and ready in Local Model Host. Speech model installation/download is done by the Host app, not by the keyboard.

The 0.1.44 device report showed that neither tool was available. Source inspection found an invalid Apktool dummy drawable ID that aborted registration of the shared AI Access Point; the runtime now uses a system drawable instead. This is a source-level correction, not proof that translation or speech works on-device.

See the [Local Model Host developer setup](https://nl-morphe-patches-ed90fa.gitlab.io/en/developers/local-ai/install/) and [Gboard Local AI guide](https://nl-morphe-patches-ed90fa.gitlab.io/en/guides/local-ai/).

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
