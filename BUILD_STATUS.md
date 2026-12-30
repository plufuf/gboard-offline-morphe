# Build status

## Implemented in source

- [x] Exact Gboard 18.8.3.1022711984 arm64 target identified.
- [x] Separate package identity for `com.google.android.inputmethod.latin.offline`.
- [x] A one-click **complete offline suite** patch that depends on the clone, GIF/sticker override and targeted telemetry patches.
- [x] Manifest patch to remove `android.permission.INTERNET` from the cloned app.
- [x] GIF/sticker flag overrides plus source-level filtering of bottom tabs and toolbar Access Point tokens; ordinary Emoji path is retained.
- [x] First-run defaults for `show_suggestion_strip`, `show_suggestions`, and `next_word_prediction` are seeded once in the clone's own preferences.

## Pending verification / features

- [x] CI build 0.1.21 passed; a DEX-level guard confirms `GboardOfflineTranslateRuntime`, `ModelHostClient`, `HostSession`, and `TaskRequests` survive R8 in the Morphe extension.
- [ ] Apply the MPP to the exact original APK and confirm manifest permissions in the generated APK.
- [ ] Runtime-test install beside stock Gboard, typing, autocorrection, swipe, dictionaries, emoji and absence of GIF/sticker entry points.
- [ ] Provision and verify the actual local dictionary / prediction model files in the new package; the three preference defaults do not copy model assets or learned words.
- [ ] Check that the keyboard cannot perform network requests on-device.
- [x] Add the Local Model Host Binder SDK client, AI Translate Access Point, language choice, preview, editor-staleness checks and Apply/Cancel UI to the Morphe extension.
- [ ] Apply the Local Model Host runtime to the exact target APK and test translation against an installed, enabled Host with a Ready text model on-device.

## Important

The current deliverable is a Morphe patch bundle, not an APK. A successful DEX bundle build proves only that patch code compiles; it does not prove successful patch application or runtime behavior.

The complete offline suite removes the keyboard app's Internet permission. This prevents the keyboard from downloading anything itself, including Host/model installers or dictionary updates. Install Local Model Host and download its model separately. The Local Model Host client SDK can perform Binder inference without the keyboard requesting Internet permission.

Targeted telemetry hooks are not a global audit of every possible diagnostic path. The Local Model Host client is bundled in the Morphe extension, but it has not yet been applied to the original APK or tested on-device. The current action translates selected text; a full Gboard-style source-composer workflow is still a later enhancement.
