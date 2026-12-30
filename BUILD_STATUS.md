# Build status

## Implemented in patch source (not equivalent to device verification)

- [x] Exact Gboard 18.8.3.1022711984 arm64 target identified.
- [x] Separate package identity for `com.google.android.inputmethod.latin.offline`.
- [x] One-click complete offline suite depends on the clone, GIF/sticker suppression, targeted telemetry suppression and Local Model Host extension.
- [x] Cloned manifest removes `android.permission.INTERNET`; microphone permission is added for speech capture.
- [x] Source-level GIF/sticker suppression retains ordinary Emoji.
- [x] First-run suggestion preferences are seeded once: `show_suggestion_strip`, `show_suggestions`, and `next_word_prediction`.
- [x] Native Google Gboard d3 dictionary packs are downloaded and checked against both compressed and decompressed MD5 values:
  - Russian `ru-ru_d3`, version `2026090309`.
  - Kazakh `kk_d3`, version `2026062501`.
- [x] Locale, raw-resource and version catalogs are updated using Gboard's native IDs: `ru-ru` / `@raw/ru-ru_d3`, and `kk` / `@raw/kk_d3`.
- [x] Local Model Host Binder translation client, translation preview, Apply/Cancel, and selected-text staleness checks are present in the extension.
- [x] Local speech client using Android AudioRecord and Local Model Host SpeechSession is present in the extension.
- [x] AI Access Point icon now references an Android system drawable instead of a nonexistent Apktool dummy resource.
- [x] CI checks the extension DEX namespace and Local Model Host SDK entry points.

## Device verification — still pending / known failures

The user tested bundle 0.1.44 on the Xiaomi device and reported that all three advertised offline functions fail: suggestions do not appear, AI Translate does not work, and voice typing does not work. Do not describe any of these as working until the user confirms the result on-device.

- [ ] Verify the native d3 dictionaries are loaded by Gboard and that Russian/Kazakh word and next-word suggestions appear during typing.
- [ ] Verify the AI Access Point is visible after applying the updated patch to the exact original APK.
- [ ] Verify translation with Local Model Host enabled and a Ready text model.
- [ ] Verify voice typing with a compatible selected/Ready speech model and microphone permission granted to the cloned keyboard.
- [ ] Verify the cloned APK starts beside stock Gboard, retains typing/swipe/autocorrect/Emoji and has no GIF/sticker UI.
- [ ] Verify the final cloned APK manifest has no `INTERNET` permission and that the keyboard makes no network requests.

## Important limitations

- A successful Morphe bundle build proves that the patch code compiles and that the DEX/resources can be packaged. It does **not** prove successful application to the target APK or runtime behavior on the phone.
- The delivered artifact is a Morphe patch bundle, not a pre-patched APK.
- Local Model Host is a separate app. It must be installed separately; text and speech models must be downloaded/enabled there before their respective tasks can run.
- The keyboard has no `INTERNET` permission. It cannot download Local Model Host models or dictionary packs at runtime; the native dictionaries are bundled in the patch.
- Translation currently handles selected text with a preview/Apply flow. It is not a full Gboard-style in-composer translation workflow.
- Targeted telemetry hooks are not a proof that every possible diagnostic path has been removed.

## Local build

Requires JDK 21 and network access to Maven Central / Gradle Plugin Portal.

```bash
./gradlew :patches:generatePatchesList :patches:buildAndroid --no-daemon
```

The Morphe bundle is created under `patches/build/libs/`.
