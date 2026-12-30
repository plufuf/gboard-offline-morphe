# Build status

## Implemented in source

- [x] Exact Gboard 18.8.3.1022711984 arm64 target identified.
- [x] Separate package identity for `com.google.android.inputmethod.latin.offline`.
- [x] A one-click **complete offline suite** patch that depends on the clone, GIF/sticker override and targeted telemetry patches.
- [x] Manifest patch to remove `android.permission.INTERNET` from the cloned app.
- [x] GIF/sticker flag overrides plus source-level filtering of bottom tabs and toolbar Access Point tokens; ordinary Emoji path is retained.
- [x] First-run defaults for `show_suggestion_strip`, `show_suggestions`, and `next_word_prediction` are seeded once in the clone's own preferences.
- [x] Local Model Host runtime is merged as a namespaced DEX extension. Release minification is disabled because R8-generated global synthetic names collided with obfuscated classes in the target Gboard APK.
- [x] CI rejects default-package class descriptors in the extension DEX to guard against this class of collision.

## Pending verification / features

- [x] CI builds the Morphe bundle and verifies that the runtime and Local Model Host API entry points are present in the extension DEX.
- [ ] Apply the MPP to the exact original APK and confirm the cloned package manifest and permissions in the generated APK.
- [ ] Runtime-test installation beside stock Gboard, keyboard startup, typing, autocorrection, swipe, dictionaries, Emoji and absence of GIF/sticker entry points.
- [ ] Provision and verify the actual local dictionary / prediction model files in the new package; preference defaults do not copy model assets or learned words.
- [ ] Check that the keyboard cannot perform network requests on-device.
- [x] Add the Local Model Host Binder client, canonical translation request factory, AI Translate tool, language choice, preview, editor-staleness checks and Apply/Cancel UI.
- [x] Add push-to-talk voice input using Android AudioRecord and Local Model Host SpeechSession; add RECORD_AUDIO to the clone manifest.
- [ ] Test translation against an installed, enabled Local Model Host with a Ready text model on-device.

## Important

The current deliverable is a Morphe patch bundle, not an APK. A successful DEX bundle build proves only that patch code compiles and passes the extension namespace checks; it does not prove successful patch application or runtime behavior.

The complete offline suite removes the keyboard app's Internet permission. This prevents the keyboard from downloading anything itself, including Host/model installers or dictionary updates. Install Local Model Host and download its model separately. The Local Model Host client SDK can perform Binder inference without the keyboard requesting Internet permission.

Targeted telemetry hooks are not a global audit of every possible diagnostic path. The Local Model Host client translates selected text only; a full source-composer workflow remains a later enhancement.


## Current device feedback (2026-12-30)

- [x] The complete 0.1.35 patch applies and the cloned keyboard starts on the user's Xiaomi device.
- [x] Translation now uses the Local Model Host SDK's `TaskRequests.translate(text, language)` factory rather than manually constructing a generic text request.
- [ ] Confirm a Ready text model in Local Model Host and test translation on-device.
- [ ] Test Russian/Kazakh dictionary loading and predictive suggestions on the user's device.
- [ ] Test local speech with an installed speech model in Local Model Host and microphone permission granted.


- [x] Speech chunk flow waits for the SDK request's Binder acknowledgement (RequestHandle.serverRequestId) rather than waiting for an interim transcript callback.
