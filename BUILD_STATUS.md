# Gboard Offline — current verification status

Target: Gboard 18.8.3.1022711984-release-arm64-v8a (arm64-v8a).

## Confirmed working on the user's device

- The cloned keyboard has no INTERNET permission.
- GIF and sticker features are removed. Ordinary Emoji are retained.

These working changes are out of scope for the current repairs and must remain unchanged.

## Known broken on the user's device

- Word suggestions, autocorrection and next-word prediction.
- Local AI translation.
- Local voice typing.

None of these three features may be described as working until the user confirms them on the device.

## Current implementation work (source/build status, not runtime proof)

- Russian and Kazakh native Gboard d3 dictionaries are downloaded from Google's dictionary-pack CDN. CI verifies compressed size and both compressed/decompressed MD5 values.
- The patch adds the dictionaries to Gboard's native metadata and three parallel language/raw-resource/version catalogs. Actual loading by Gboard's suggestion engine remains unverified.
- Suggestion preferences are seeded individually in Gboard's device-protected `<package>_preferences` store, without overwriting keys already set by the user.
- AI Translate is connected to the Local Model Host Binder API. It uses a local text model, previews the result and requires Apply; no Google translation fallback is intended. Toolbar registration and actual translation remain unverified on-device.
- Voice typing is being rebuilt around the pinned GPL-3.0 LeanType Voice Plugin. Its Whisper.cpp companion APK is built separately; the Gboard adapter uses the native recognizer callback/protobuf contract and streams 16 kHz PCM to the companion AIDL service. It does not intentionally fall back to Google/S3 speech.
- The Whisper companion build has succeeded in CI, including the ARM64 JNI library. The latest full Morphe workflow still needs to complete all validation/build/publication steps.

## Requirements for the unfinished features

- Translation: Local Model Host must be installed, and a local text model must be enabled and READY.
- Voice: install the separately built `Gboard-Whisper-Engine.apk`, import a multilingual Whisper model in that companion app, and grant microphone permission to the clone.
- Suggestions: Russian/Kazakh d3 dictionaries are packaged in the patch; the clone must load them through Gboard's own dictionary manager.

## Acceptance checklist — still pending device confirmation

- [ ] Russian and Kazakh word suggestions appear while typing.
- [ ] Next-word predictions appear after committing a word; autocorrection works.
- [ ] AI Translate appears in Gboard's Access Point toolbar, calls the local model, previews a result and safely applies it.
- [ ] Microphone starts a Whisper session, returns a transcript and inserts it into the originating editor.
- [ ] Original Gboard remains unchanged; clone retains stock typing, swipe, autocorrection and Emoji.
- [ ] Clone continues to have no INTERNET permission and GIF/sticker features remain absent.

## Build verification limits

A successful CI build proves only that the companion APK and Morphe patch bundle compile and package. It does not prove that the Morphe patch applies to the exact APK or that the three unfinished features work at runtime. The delivered Morphe artifact is a patch bundle, not a pre-patched APK.
