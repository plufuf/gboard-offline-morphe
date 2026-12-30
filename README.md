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

The patch seeds Gboard 18.8.3's `show_suggestion_strip`, `show_suggestions`, and `next_word_prediction` preferences to `true` only when each key is absent, without overwriting the user's saved values.

It also registers native Gboard d3 dictionary packs in the three parallel Delight resource catalogs:
- Russian: `ru-ru`, `@raw/ru_ru_d3`, pack version `2026090309`.
- Kazakh: `kk`, `@raw/kk_d3`, pack version `2026062501`.

The files are downloaded from Google's Gboard dictionary-pack CDN and checked against the compressed/decompressed MD5 values in the target Gboard 18.8.3 metadata. They are not AOSP BinaryDictionary v2 files. The clone's actual suggestion loading and next-word prediction still require device verification; dictionaries being present in the package does not prove runtime compatibility.

## Gboard Access Point registration

The local AI Translate token is appended to the live `String[]` in Gboard 18.8.3's `Lmxq` constructor immediately before the native `Lxaf.o(Object[])` allow-list conversion. This intentionally avoids relying on Apktool's generated name for resource `0x7f0300d9`.

## Local Model Host translation and speech

The extension contains a Binder client for Local Model Host (`app.johninnl.modelhost`). AI Translate sends selected text through `TaskRequests.translate(text, language)`, displays a preview, and only inserts the result after **Apply**. There is no online translation fallback. A text model must be installed, enabled, and ready in Local Model Host.

Voice typing now uses the pinned upstream [LeanType Voice Plugin](https://github.com/LeanBitLab/LeanType-Voice-Plugin) (GPL-3.0), built from commit `b4435dfd4ca19df4143883c2dc1485eb8fb227c8`. The companion APK embeds the upstream Whisper.cpp JNI engine and AIDL service. The Gboard extension streams local 16 kHz PCM audio to that service; it does not use Android SpeechRecognizer, Google speech, S3 or a cloud fallback.

Install `Gboard-Whisper-Engine.apk` from the same GitHub Actions artifact as the Morphe bundle. Open **Gboard Offline Whisper Engine**, download a multilingual model in the device browser, tap **Import Whisper model**, and select the downloaded file. For this 8 GB device, the upstream multilingual Base Q5_1 model (~57 MB file, ~220 MB RAM measured by upstream) is a reasonable starting point; Tiny is faster, while Small uses more memory. [Multilingual Base model download](https://github.com/LeanBitLab/leantype-whisper-models/releases/download/v1.0.0/leantype-whisper-base-q5_1.bin) · [Upstream model catalogue](https://github.com/LeanBitLab/LeanType-Voice-Plugin/blob/master/docs/MODELS.md).

The Gboard clone still needs microphone permission. If the companion APK or a ready Whisper model is missing, local voice input reports an error and does not fall back online.

AI Translate remains backed by Local Model Host and still requires a ready local text model. Its end-to-end operation has not yet been verified on the device.

See [UPSTREAM_LICENSES.md](UPSTREAM_LICENSES.md) for source provenance and license obligations.

## Build verification and limits

- Official Morphe Gradle plugin: `software.morphe.patches` 2.3.1.
- Morphe Patcher API: 2.9.2.
- CI builds the Morphe patch bundle and the pinned GPL-3.0 Whisper companion APK. The companion is checked for its ARM64 `libwhisper_jni.so`; the extension is checked for the AIDL client contract.
- A successful bundle build does **not** prove that the patch applies to the target APK or that the keyboard works on-device.
- The original uploaded APK is not available in the current build session; no patched APK or device runtime test has been produced.
- The original Gboard APK is not mounted in this session; applying and runtime-testing the finished patch still requires the exact original APK.

## Build locally

Requires JDK 21 and network access to Maven Central/Gradle Plugin Portal.

```bash
./gradlew :patches:generatePatchesList :patches:buildAndroid --no-daemon
```

The Morphe bundle is created under `patches/build/libs/`.
