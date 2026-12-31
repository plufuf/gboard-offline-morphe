# FUF Launcher — roadmap and 2.0 status

## Project rules

- No ads, analytics, tracking, mandatory internet, or cloud account.
- Preserve layouts, folders, widgets, icon packs and accessibility behavior.
- Keep the original app untouched: FUF uses com.fuf.launcher.
- Retain accurate upstream provenance and third-party notices.
- Do not call an APK released until build, signing and emulator checks are complete.

## Completed in FUF 1.2 baseline

- FUF app name, package namespace and application ID.
- FUF adaptive foreground and monochrome icon.
- Removed creator byline, GitHub/Telegram links and Telegram bug-report redirect.
- Removed the special WidgetsYou priority and promotional card; widgets are ordered neutrally.
- Preserved offline manifest without INTERNET permission.
- Independent signing alias fuf.
- Legacy LauncherYou preset-file import retained.

## Implemented for FUF 2.0.0

- Layout writer moved to an explicit FUF 2 schema header.
- Layout reader accepts FUF 2, FUF 1 and legacy LauncherYou 1 files.
- Layout reader rejects oversized (>2 MiB) and unknown-version data rather than parsing arbitrary content as a valid home screen.
- Preset text and preview images are written through Android AtomicFile, preventing interrupted writes from replacing a good file with a partial one.
- A static CI audit checks package identity, no INTERNET permission, retained legacy migrations, atomic writes, absence of creator promotions, Accessibility content-retrieval setting, and XML well-formedness.
- Existing grid/search tests remain part of the build.
- Release CI builds a signed APK and runs the upstream UI automation scenario on Android 15 emulator.

## Validation still required on the target device

These are not claimed as passed by an emulator build:

1. POCO/Xiaomi HyperOS: real edge gestures, keyboard interaction, navigation buttons, app switching and restart persistence.
2. Widget recovery after provider update/removal, process death and reboot.
3. Memory/CPU profiling after long idle, repeated drawer openings and icon-pack switching.
4. Accessibility/TalkBack and large-font visual checks.
5. Install beside original LauncherYou, set FUF as Home, and confirm both can be switched back.
6. Confirm the same FUF signing key is backed up and configured for future CI updates.

## Next development cycle after 2.0

### 2.1 — recovery and diagnostics
- Add an explicit layout backup before migrating an unknown/corrupt header.
- Automated persistence tests for folders, hidden apps and layout after process death.
- Test widget ID cleanup and restore on provider replacement.
- A local diagnostic export, initiated only by the user.

### 2.2 — measured performance
- Capture cold-start, first-frame, drawer-open and search timing.
- Measure PSS, idle CPU, bitmap cache size and janky frames on a low-memory device.
- Add safe icon-cache trimming and remove redundant work only when profiling identifies it.

### 2.3 — HyperOS hardening
- Independent calibration for left/right/bottom gesture strips.
- Detect service loss after reboot and provide accurate recovery instructions.
- Verify gesture zones never interfere with the keyboard, system dialogs or immersive apps.

### 3.0 — architecture
- Split HomeView into rendering, drag controller, gesture controller and page controller.
- Split SettingsActivity into smaller pages.
- Separate Store into app repository, icon cache and layout persistence.
- Typed preferences and explicit migrations.
- Reproducible release manifest with APK SHA-256, signing-certificate fingerprint, source revision and test report.

## Meaning of 2.0

FUF 2.0 is the first reliability-focused FUF release: separate identity, offline checks, explicit layout migration and atomic preset persistence. It is not a claim that HyperOS physical-device testing or long-duration performance profiling has already passed.

FUF 2.0 additional recovery safeguard: unsupported or oversized stored layouts are copied atomically to `layout-recovery-*.txt` before default seeding can occur.
