# Gboard Offline — implementation plan

Target: Gboard 18.8.3.1022711984-release-arm64-v8a (176125038), clone only.

## Known-good behavior — preserve unchanged
- INTERNET permission is removed from the clone.
- GIF and sticker features are disabled/removed.
These are not part of the repair scope. Do not alter their patches while rebuilding the other features.

## Broken behavior — rebuild from proven implementations
1. Suggestions, autocorrection and next-word prediction.
2. Local translation.
3. Offline voice typing.

## Source map and reuse boundaries

### Gboard internals and suggestions
Primary target-specific reference: https://github.com/assc0d3r/GLYPHCHEMY
Pinned reference commit: a5da461ba1299bf5d2cdc6a576e4704125cde75e
Useful material:
- rea-1883-release-smali/ — exact unpacked Gboard 18.8.3 classes/resources.
- tools/suggested-settings-keys.tsv — validates string-resource IDs used as SharedPreferences keys.
- extension/extensions/extension/src/main/java/dev/jason/gboardpatches/extension/prefs/SuggestedSettings.java — safe per-key default seeding on device-protected preferences.
- res/values/arrays.xml and res/raw/metadata.json — native d3 dictionary registration format.

Behavioral reference: https://github.com/HeliBorg/HeliBoard
Use its mature suggestion-strip, dictionary selection and prediction behavior as a reference for expected UX and tests, not as a replacement IME. Gboard already owns its own suggestion engine; replacing the entire IME would violate the goal of retaining Gboard UI and typing behavior.

Build tasks:
- Validate every dictionary resource ID/key and all three parallel locale/raw/version catalogs against the exact target.
- Trace the Gboard 18.8.3 d3 loader from metadata/catalog to active language subtype and confirm the bundled Russian/Kazakh dictionaries are actually selected.
- Confirm the three preference keys are read from the same device-protected preferences file written by the patch.
- Add patch-time assertions and diagnostic logging for the active locale, catalog match and loaded dictionary path where the target exposes a safe hook.
- Do not report dictionary presence in the APK as proof that suggestions work.

### Offline voice typing
Primary implementation reference: https://github.com/LeanBitLab/LeanType-Voice-Plugin
Keyboard integration reference: https://github.com/LeanBitLab/LeanType
Useful implementation pieces:
- whisper.cpp + JNI/NDK engine, ARM64 build configuration and model handling.
- AIDL IVoiceEngine/IVoiceCallback contract and service lifecycle.
- VoicePluginManager binding, binder-death handling, handshake timeouts, retryable unbind, and on-demand service lifetime.
- VoiceInputManager audio capture, PCM pipe, partial/final result handling, editor identity protection and cancellation.

Build tasks:
- Replace the hand-written speech segmentation/decoding path in GboardOfflineRecognizer with the upstream engine/session architecture, while retaining Gboard's exact RecognizerCallback/protobuf adapter.
- Ship a companion voice-engine APK and model import/download support as a separate CI artifact if it cannot safely be embedded in the Morphe patch bundle.
- Keep audio local; no Android cloud SpeechRecognizer or Google/S3 fallback.
- Preserve editor identity checks and only insert text into the field that initiated dictation.

License note: LeanType Voice Plugin and LeanType are GPL-3.0. Any code copied or adapted must retain copyright/license notices and the resulting distributed derivative must comply with GPL-3.0. Prefer a clearly separated companion component.

### Offline translation
Primary implementation reference: https://github.com/LeanBitLab/Leantype-Translation-Plugin
Keyboard integration reference: https://github.com/LeanBitLab/LeanType
Useful implementation pieces:
- Translation plugin interface v2, synchronous/asynchronous bridge, plugin lifecycle and language-model availability checks.
- Offline ML Kit translator implementation and on-device model management.
- Selected-text/current-editor snapshot and safe result application patterns from the keyboard integration.

Build tasks:
- Inspect the complete plugin API and license before copying implementation.
- Choose one actual offline backend, not a UI-only wrapper: either adapt the existing Local Model Host translation Binder API after validating it end-to-end, or package the offline ML Kit engine and its language models as a companion translation engine.
- Wire the Gboard toolbar action to that engine and verify selection and whole-draft translation, preview, cancellation and safe insertion.
- No network translation fallback. Language model acquisition must be explicit and documented.

License note: LeanType Translation Plugin and LeanType are GPL-3.0. Any copied/adapted code must retain notices and comply with GPL-3.0.

## Integration architecture
- Keep Gboard 18.8.3 as the IME and preserve its stock layouts, typing, swipe, emoji and settings UI.
- Keep the Morphe patch responsible for clone identity, native Gboard hooks, removal of network permission and GIF/sticker suppression.
- Put substantial offline engines in companion services where upstream projects already use stable IPC; connect through explicit AIDL/Binder contracts rather than transplanting unrelated IME internals.
- Produce CI artifacts for the Morphe .mpp and any companion APK(s), plus checksums and a manifest of required installs/models.

## Acceptance criteria
- Suggestions: Russian and Kazakh word suggestions appear while typing; next-word suggestions appear after committing a word; autocorrection works; no online access.
- Translation: selected text and current draft translate locally, preview is shown, apply inserts into the same editor; no online fallback.
- Voice: microphone starts a local Whisper session, partial/final transcription appears, stop/cancel works, and text is inserted into the initiating editor; no Google/S3/cloud request.
- Regression: GIF/sticker suppression and no-INTERNET manifest behavior remain unchanged.
- CI success is only a packaging check. Runtime acceptance requires a device test report; do not label a feature working before that.


## Access Point allow-list registration

For Gboard 18.8.3, `gboardOfflineLocalTranslateAccessPointCatalog` patches `Lmxq;-><init>(Context, Lnki;)V`: it appends `gboard_offline_ai_translate` to the `String[]` returned by `Resources.getStringArray` immediately before `Lxaf;->o(Object[])Lxaf;` creates the allow-list set. This avoids depending on Apktool's generated XML name for resource `0x7f0300d9`.
