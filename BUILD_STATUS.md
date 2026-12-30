# Build status

## Implemented in source

- [x] Exact Gboard 18.8.3.1022711984 arm64 target identified.
- [x] Separate package identity for `com.google.android.inputmethod.latin.offline`.
- [x] A one-click **complete offline suite** patch that depends on the clone, GIF/sticker override and targeted telemetry patches.
- [x] Manifest patch to remove `android.permission.INTERNET` from the cloned app.
- [x] GIF/sticker flag overrides plus source-level filtering of bottom tabs and toolbar Access Point tokens; ordinary Emoji path is retained.
- [x] First-run defaults for `show_suggestion_strip`, `show_suggestions`, and `next_word_prediction` are seeded once in the clone's own preferences.

## Pending verification / features

- [x] CI build for complete offline suite 0.1.16 succeeded; generated DEX bundle and MPP ZIP integrity checks passed.
- [ ] Apply the MPP to the exact original APK and confirm manifest permissions in the generated APK.
- [ ] Runtime-test install beside stock Gboard, typing, autocorrection, swipe, dictionaries, emoji and absence of GIF/sticker entry points.
- [ ] Provision and verify the actual local dictionary / prediction model files in the new package; the three preference defaults do not copy model assets or learned words.
- [ ] Check that the keyboard cannot perform network requests on-device.
- [ ] Implement the Local Model Host Binder SDK client and the AI Translate toolbar action with language choice, preview, stale-editor protection and apply/cancel.
- [ ] Test local translation against an installed, Ready Host model on the actual device.

## Important

The current deliverable is a Morphe patch bundle, not an APK. A successful DEX bundle build proves only that patch code compiles; it does not prove successful patch application or runtime behavior.

The complete offline suite removes the keyboard app's Internet permission. This prevents the keyboard from downloading anything itself, including Host/model installers or dictionary updates. Install Local Model Host and download its model separately. The Local Model Host client SDK can perform Binder inference without the keyboard requesting Internet permission.

Targeted telemetry hooks are not a global audit of every possible diagnostic path. Local AI translation is not yet implemented.
