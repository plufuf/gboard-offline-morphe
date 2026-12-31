# FUF Launcher

Independent FUF edition of LauncherYou 1.1.1, built as a separate Android application.

## Build line

- Android package: `com.fuf.launcher`
- Personal release version: 1.2.0 baseline
- Minimum Android: 8.0 / API 26
- Offline-only launcher: no INTERNET permission is requested
- No advertising or analytics SDKs
- Native Android AppWidget integration, icon packs, local layouts and gesture services
- FUF-only presentation; the original creator's Telegram/GitHub promotions and companion-widget promotion are removed
- Legacy LauncherYou preset export files are accepted

## Repository contents

- `.github/workflows/fuf-personal-build.yml` — encrypted personal build pipeline
- `fuf-build/apply_fuf_patch.py` — reproducible patch over the pinned upstream revision
- `fuf-build/FUF_DELIVERY_PUBLIC_KEY.pem` — encrypts private build artifacts for their recipient
- `FUF_ROADMAP.md` — planned stages through 2.0

## Important status

This repository does not contain the upstream application source. The build workflow fetches a pinned upstream revision at build time and applies the FUF patch. A successful workflow is required before treating any APK as tested.

The upstream revision used for the baseline did not contain a root LICENSE file. Keep the origin and third-party licence notices, and do not redistribute a derived APK/source package until the upstream rights holder's permission is confirmed.

## Build artifacts

Personal build output is encrypted before upload. Do not publish signing keystores, signing passwords, or plaintext APKs to a public repository.
