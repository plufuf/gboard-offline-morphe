# FUF private build scripts

This directory contains only FUF build tooling, not the upstream Android source.

## Reproducible steps

1. Clone the pinned LauncherYou source revision 560d04f59b9f88c92278d3ac0fdd6d6888b42802.
2. Run apply_fuf_patch.py to create the independent FUF app identity, remove creator promotion and switch the app package.
3. Run apply_fuf_2_features.py to add the FUF 2 layout schema, backward-compatible layout migration and atomic preset writes.
4. Run check_fuf_source.py to verify package identity, offline permission set, no creator promotional links, Accessibility privacy configuration, migration logic and resource XML.
5. Run the grid/search unit tests and build the signed Release APK.
6. Run the Android 15 emulator smoke-test script.
7. Encrypt the APK and its signing-key backup before uploading the artifact.

## Signing and delivery

The workflow creates a dedicated FUF signing key if the FUF_SIGN_KEYSTORE and FUF_SIGN_PASSWORD secrets are absent. For future upgrades, use the saved key backup to populate those GitHub Actions secrets. Without the same key, Android will reject an in-place update.

FUF_DELIVERY_PUBLIC_KEY.pem is only the public key used to encrypt the delivery AES key. Its private counterpart is kept outside this repository. Plaintext APKs and keystores must never be committed or uploaded as public artifacts.

## Upstream provenance

The inspected upstream revision had no root LICENSE file. The workflow is for personal testing. Do not redistribute the derivative APK or source until the upstream rights holder's permission is confirmed; preserve third-party licence notices.
