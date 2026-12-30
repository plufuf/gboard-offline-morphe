# Upstream code and license notices

## LeanType Voice Plugin
- Repository: https://github.com/LeanBitLab/LeanType-Voice-Plugin
- Pinned source revision: `b4435dfd4ca19df4143883c2dc1485eb8fb227c8`
- License: GNU General Public License v3.0 (GPL-3.0)
- Upstream implementation reused by CI: Whisper.cpp JNI engine, native build configuration, AIDL service contract, model validation/import and service-side decoding.
- Local changes applied by `tools/patch_leantype_voice_plugin.py`: authorization for the separately packaged Gboard clone and a standalone model-import activity.
- The CI build checks out the pinned upstream source with its git submodules, applies the committed adaptation script, and builds the companion APK. The upstream GPL license file is retained in that build.

## LeanType Translation Plugin
- Repository: https://github.com/LeanBitLab/Leantype-Translation-Plugin
- License: GNU General Public License v3.0 (GPL-3.0)
- This project is currently an architectural reference only. Its translation implementation has not yet been copied into this repository or claimed to be integrated.

## Gboard target reference
- Repository: https://github.com/assc0d3r/GLYPHCHEMY
- Pinned reference revision: `a5da461ba1299bf5d2cdc6a576e4704125cde75e`
- Used to inspect the exact Gboard 18.8.3 target resources and smali contracts. No GLYPHCHEMY application runtime is copied into the Gboard Offline build.

## HeliBoard
- Repository: https://github.com/HeliBorg/HeliBoard
- Used as a behavioral reference for local dictionaries and suggestion behavior. No HeliBoard IME implementation is copied into the Gboard Offline runtime.

All distributed adaptations derived from GPL-3.0 sources must be distributed under GPL-3.0 with the required notices and corresponding source availability.
