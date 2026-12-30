# Target fingerprint audit — Gboard 18.8.3 release arm64

The patch descriptors below were checked in the `rea-1883-release-smali` tree in `assc0d3r/GLYPHCHEMY` at commit `a5da461ba1299bf5d2cdc6a576e4704125cde75e`.

That tree identifies its input as `gboard-1883-release.apk`; `apktool.yml` declares version name `18.8.3.1022711984-release-arm64-v8a` and version code `176125038` (blob SHA `ae1f520aea391bc9b228ee168a37bd2631dc9dd8`). Its decoded manifest declares package `com.google.android.inputmethod.latin` (blob SHA `eb2a92534500f82dcb4b813c43ddb72b8c2059b9`).

| Patch target | Descriptor verified in smali | Blob SHA-1 |
|---|---|---|
| Launcher first-run entry | `LauncherActivity;->onResume()V` exists and opens the stock first-run route in the unpatched app | `a9b56af0f430d164d06204ca226e746b59bd250f` |
| Internal signature verification gate | `Lslk;->a(Landroid/content/Context;Ljava/lang/String;)Z`; the class contains the `SignatureUtils.java` and `failed to get SHA-256 digest` anchors | `1c09bf5266f61be1c337919d6d0073109b7f39c7` |
| GIF/sticker feature flag getter | `Lomn;->g()Ljava/lang/Object;`, backing field `Lomn;->a:Ljava/lang/String;` | `49c46fc0807aab436838f96b02d12b549f7af43d` |
| Phenotype reset guard | `Lomn;->n(Ljava/lang/Object;Z)Z`; contains the `Objects.deepEquals`/conditional branch before the reset assertion | `49c46fc0807aab436838f96b02d12b549f7af43d` |
| Clearcut logger factory gate | `Lqiq;->b()Z`; method uses `shouldNotCreateLogger` and returns `true` when logger creation must be suppressed | `16f6aeb070858e6b320430086c2a6db98e62adcb` |
| Daily Ping worker | `DailyPingWorker;->c()Lycb;`; stock implementation wraps the success result `Lcvw` in an immediate future `Lybx` | `4c2dbea73696dc670ac76ddaf65348490c30513e` |
| Primes Clearcut transmitter | `ClearcutMetricSnapshotTransmitter;->a(Context, Lvbz;)Lycb;`; immediate no-op future field is `Lybx;->a:Lycb;` | `c41b1c3ce3c029c73ad0e7914e1101aedc3ef9bc` |
| Primes Lifeboat receiver | `LifeboatReceiver;->onReceive(Context, Intent;)V` | `4ed229aac3a5d5d009990823da5670c1f726ce4a` |
| AppDoctor receiver | `AppDoctorReceiver;->onReceive(Context, Intent;)V` | `e3bdfc13767e0d98471ad6bbd842690d32cfb744` |
| Native crash sidecar entry | `NativeCrashHandlerImpl;->a(Luxe;)V` starts the `Primes-nativecrash-sidecar` thread | `6ab0ae2b2c513c8288b74e27b6709448979d0d96` |
| Google ReportingWidget route | `Lnrp;->ax(Landroid/content/Context;Landroid/net/Uri;)V` constructs the `https://reportingwidget.google.com/widget/49?` intent URL | `a4bde82b12ab908b76a272995ec6e8730485872b` |
| Worker success result type | `Lcvw;` no-arg constructor delegates to the static success result value `Lcvl;->a` | `761e71ddb46c1833a9b867bdc279eb19f6237eec` |
| Immediate future type | `Lybx;` implements the future interface and exposes completed future singleton `Lybx;->a` | `1166744174ea7bad5eb57822716668171c24e7f9` |

Repository/tree reference:

- `https://github.com/assc0d3r/GLYPHCHEMY/tree/a5da461ba1299bf5d2cdc6a576e4704125cde75e/rea-1883-release-smali`
- `https://github.com/assc0d3r/GLYPHCHEMY/blob/a5da461ba1299bf5d2cdc6a576e4704125cde75e/src/main/kotlin/app/morphe/patches/gboard/GboardClonePatch.kt`
- `https://github.com/assc0d3r/GLYPHCHEMY/blob/a5da461ba1299bf5d2cdc6a576e4704125cde75e/rea-1883-release-smali/AndroidManifest.xml`

## Important boundaries

- This audits the public matching-version smali tree, not the user's current APK bytes. The earlier uploaded APK is not mounted in this work session, so a final APK-specific fingerprint pass is still pending.
- These are identified telemetry routes, not a proof of zero network traffic.
- The target feature flag is a feature-toggle gate. The patch does not remove emoji assets or standard emoji functionality.
