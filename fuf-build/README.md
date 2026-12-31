# FUF Launcher private build branch

This branch contains only a source-patching script and a personal-build workflow.
It does not publish the upstream source or a plaintext APK.

The workflow checks out the pinned LauncherYou source revision, applies the FUF
rebrand, runs the grid/search unit tests, builds a signed APK, runs an Android
emulator smoke test, and uploads only an encrypted delivery package.

The delivery package is encrypted to the public key in this folder. Its private
key is held outside this repository. No plaintext APK or signing keystore is
published as a GitHub artifact.

The upstream repository revision did not contain a root LICENSE file. This is
a personal build workflow, not permission to redistribute the resulting app.
Keep the upstream NOTICE and third-party license files.

Build pipeline commit: `fuf-launcher-build`. Artifacts are encrypted before upload.

Build script locale inheritance fix applied.
