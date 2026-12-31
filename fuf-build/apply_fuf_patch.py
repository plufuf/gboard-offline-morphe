#!/usr/bin/env python3
from pathlib import Path
import re, shutil, sys
OLD = "com.zatsm1ka.launcheryou"
NEW = "com.fuf.launcher"

def need(path):
    p = Path(path)
    if not p.is_file():
        raise SystemExit("Required upstream file is missing: " + str(p))
    return p

def exact(text, old, new, label, count=1):
    n = text.count(old)
    if n != count:
        raise SystemExit("%s: expected %d match(es), got %d" % (label, count, n))
    return text.replace(old, new)

def set_string(path, name, value):
    p = need(path)
    s = p.read_text(encoding="utf-8")
    pattern = re.compile(r'(<string\b(?=[^>]*\bname="' + re.escape(name) + r'")[^>]*>).*?(</string>)', re.S)
    s, n = pattern.subn(lambda m: m.group(1) + value.replace("&", "&amp;").replace("<", "&lt;") + m.group(2), s, count=1)
    if n != 1:
        if name == "app_name":
            return  # Locales may intentionally inherit the default application label.
        raise SystemExit("Could not update " + name + " in " + str(p))
    p.write_text(s, encoding="utf-8")

def main(root):
    root = Path(root).resolve()
    for p in ["app/build.gradle", "app/src/main/AndroidManifest.xml",
              "app/src/main/res/values/strings.xml",
              "app/src/main/res/values-ru/strings.xml",
              "app/src/main/res/values-uk/strings.xml",
              ".github/workflows/build.yml"]:
        need(root / p)

    old_dir = root / "app/src/main/java/com/zatsm1ka/launcheryou"
    new_dir = root / "app/src/main/java/com/fuf/launcher"
    if new_dir.exists() or not old_dir.is_dir():
        raise SystemExit("Unexpected Java source layout; refusing partial modification")
    new_dir.parent.mkdir(parents=True, exist_ok=True)
    shutil.move(str(old_dir), str(new_dir))
    try:
        (root / "app/src/main/java/com/zatsm1ka").rmdir()
    except OSError:
        pass

    for p in list(new_dir.rglob("*.java")):
        s = p.read_text(encoding="utf-8").replace(OLD, NEW).replace("LauncherYou", "FUF")
        p.write_text(s, encoding="utf-8")

    p = need(new_dir / "SettingsActivity.java")
    s = p.read_text(encoding="utf-8")
    s = exact(s,
        '        TextView t = ui.hint(body, Str.s(R.string.version_) + version() + ", by zatsm1ka");',
        '        TextView t = ui.hint(body, Str.s(R.string.version_) + version() + " • FUF Edition");',
        "FUF byline")
    s = exact(s, '            web("https://t.me/zatsm1kachannel");\n', "", "Telegram bug-report redirect")
    s = exact(s, '        ui.link(card, Str.s(R.string.channel), "t.me/zatsm1kachannel", () -> web("https://t.me/zatsm1kachannel"));\n', "", "Telegram channel link")
    s = exact(s, '        ui.link(card, "GitHub", "github.com/zatsm1ka", () -> web("https://github.com/zatsm1ka"));\n', "", "creator GitHub link")
    s = exact(s, '    private void web(String s) { open(new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(s))); }\n\n', "", "unused web helper")
    p.write_text(s, encoding="utf-8")

    p = need(new_dir / "WidgetsActivity.java")
    s = p.read_text(encoding="utf-8")
    s = exact(s, "/** Choosing a widget. Those of WidgetsYou come first. */\n",
              "/** Choosing from all installed Android widget providers. */\n", "widget picker description")
    s = exact(s, '    private static final String OURS = "com.zatsm1ka.widgetsyou";\n\n', "", "companion package constant")
    s = exact(s, "        boolean ours = false;\n", "", "companion flag")
    s = exact(s, "                ours |= i.provider.getPackageName().equals(OURS);\n", "", "companion detection")
    old_sort = """        Collections.sort(rows, (x, y) -> {
            boolean a = x.info.provider.getPackageName().equals(OURS), c = y.info.provider.getPackageName().equals(OURS);
            if (a != c) return a ? -1 : 1;
            if (x.shy != y.shy) return x.shy ? 1 : -1;
            int n = order.compare(x.app, y.app);
            return n != 0 || a ? n : order.compare(x.name, y.name);
        });
"""
    new_sort = """        Collections.sort(rows, (x, y) -> {
            if (x.shy != y.shy) return x.shy ? 1 : -1;
            int n = order.compare(x.app, y.app);
            return n != 0 ? n : order.compare(x.name, y.name);
        });
"""
    s = exact(s, old_sort, new_sort, "neutral widget ordering")
    old_ad = """        if (!ours) {
            LinearLayout more = ui.card(body);
            ui.link(more, Str.s(R.string.more_widgets), Str.s(R.string.more_widgets2), () -> {
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://t.me/zatsm1kachannel")));
                } catch (android.content.ActivityNotFoundException e) {
                    android.util.Log.i("FUF", "no browser", e);
                }
            });
            body.addView(new View(this), new LinearLayout.LayoutParams(1, ui.px(12)));
        }
"""
    s = exact(s, old_ad, "", "widget promo card")
    p.write_text(s, encoding="utf-8")

    p = need(new_dir / "Preset.java")
    s = p.read_text(encoding="utf-8")
    s = exact(s, '    private static final String HEAD = "FUF preset 1";\n',
              '    private static final String HEAD = "FUF preset 1";\n    private static final String LEGACY_HEAD = "LauncherYou preset 1";\n',
              "legacy preset header")
    s = exact(s,
        '        if (p.length != 3 && p.length != 5 || !p[0].startsWith(HEAD + "\\n")) return null;\n',
        '        if (p.length != 3 && p.length != 5) return null;\n'
        '        String header = p[0].startsWith(HEAD + "\\n") ? HEAD :\n'
        '                p[0].startsWith(LEGACY_HEAD + "\\n") ? LEGACY_HEAD : null;\n'
        '        if (header == null) return null;\n',
        "legacy preset validation")
    s = exact(s,
        '        String name = p[0].substring(HEAD.length() + 1).replace("\\n", " ").trim();\n',
        '        String name = p[0].substring(header.length() + 1).replace("\\n", " ").trim();\n',
        "legacy preset name offset")
    p.write_text(s, encoding="utf-8")

    p = need(root / "app/build.gradle")
    s = p.read_text(encoding="utf-8")
    for old, new, label in [
        ("namespace '" + OLD + "'", "namespace '" + NEW + "'", "namespace"),
        ("applicationId '" + OLD + "'", "applicationId '" + NEW + "'", "application ID"),
        ("versionCode 15", "versionCode 16", "version code"),
        ("versionName '1.1.1'", "versionName '1.2.0'", "version name"),
        ("keyAlias 'telegyoulite'", "keyAlias 'fuf'", "signing alias")]:
        s = exact(s, old, new, label)
    p.write_text(s, encoding="utf-8")

    p = need(root / "app/src/main/AndroidManifest.xml")
    p.write_text(p.read_text(encoding="utf-8").replace(OLD, NEW).replace("LauncherYou", "FUF"), encoding="utf-8")

    locales = {
      "values": {
        "app_name": "FUF",
        "about2": "Project information and licences",
        "about_text": "FUF Edition: an independent rebrand based on LauncherYou 1.1.1. No ads and no internet permission.",
        "report2": "Copies device and Android details to the clipboard only. Nothing is sent.",
        "channel": "FUF project",
        "more_widgets2": "Choose from widgets installed on this device."
      },
      "values-ru": {
        "app_name": "FUF",
        "about2": "О проекте и лицензиях",
        "about_text": "FUF Edition — независимая редакция на основе LauncherYou 1.1.1. Без рекламы и разрешения на интернет.",
        "report2": "Копирует модель устройства и версию Android в буфер обмена. Ничего не отправляет.",
        "channel": "Проект FUF",
        "more_widgets2": "Выбери виджет из установленных приложений."
      },
      "values-uk": {
        "app_name": "FUF",
        "about2": "Про проєкт і ліцензії",
        "about_text": "FUF Edition — незалежна редакція на основі LauncherYou 1.1.1. Без реклами й дозволу на інтернет.",
        "report2": "Копіює модель пристрою та версію Android у буфер обміну. Нічого не надсилає.",
        "channel": "Проєкт FUF",
        "more_widgets2": "Обери віджет зі встановлених застосунків."
      }
    }
    for folder, items in locales.items():
        p = need(root / "app/src/main/res" / folder / "strings.xml")
        s = p.read_text(encoding="utf-8").replace("LauncherYou", "FUF")
        p.write_text(s, encoding="utf-8")
        for key, value in items.items():
            set_string(p, key, value)

    fg = need(root / "app/src/main/res/drawable/icon_fg.xml")
    mono = need(root / "app/src/main/res/drawable/icon_mono.xml")
    foreground = """<?xml version="1.0" encoding="utf-8"?>
<vector xmlns:android="http://schemas.android.com/apk/res/android" android:width="108dp" android:height="108dp" android:viewportWidth="108" android:viewportHeight="108">
<path android:fillColor="#F4EDFF" android:pathData="M39,23 h30 a12,12 0 0 1 12,12 v38 a12,12 0 0 1 -12,12 h-30 a12,12 0 0 1 -12,-12 v-38 a12,12 0 0 1 12,-12Z"/>
<path android:fillColor="#4A3080" android:pathData="M32,36 h14 v6 h-8 v6 h7 v6 h-7 v18 h-6Z M49,36 h6 v21 c0,5 8,5 8,0 v-21 h6 v21 c0,13 -20,13 -20,0Z M72,36 h13 v6 h-7 v6 h6 v6 h-6 v18 h-6Z"/>
<path android:fillColor="#9A7BD6" android:pathData="M43,76 h22 a2.5,2.5 0 0 1 2.5,2.5 v0 a2.5,2.5 0 0 1 -2.5,2.5 h-22 a2.5,2.5 0 0 1 -2.5,-2.5 v0 a2.5,2.5 0 0 1 2.5,-2.5Z"/>
</vector>
"""
    monochrome = """<?xml version="1.0" encoding="utf-8"?>
<vector xmlns:android="http://schemas.android.com/apk/res/android" android:width="108dp" android:height="108dp" android:viewportWidth="108" android:viewportHeight="108">
<path android:fillColor="#000000" android:pathData="M32,36 h14 v6 h-8 v6 h7 v6 h-7 v18 h-6Z M49,36 h6 v21 c0,5 8,5 8,0 v-21 h6 v21 c0,13 -20,13 -20,0Z M72,36 h13 v6 h-7 v6 h6 v6 h-6 v18 h-6Z"/>
</vector>
"""
    fg.write_text(foreground, encoding="utf-8")
    mono.write_text(monochrome, encoding="utf-8")

    wf = root / ".github/workflows/build.yml"
    if wf.exists():
        wf.unlink()

    for pattern in ("*.sh", "*.py", "*.java"):
        for p in (root / "tools").rglob(pattern):
            try:
                s = p.read_text(encoding="utf-8")
            except UnicodeDecodeError:
                continue
            p.write_text(s.replace(OLD, NEW).replace("LauncherYou", "FUF").replace("telegyoulite", "fuf"), encoding="utf-8")

    (root / "settings.gradle").write_text(
        need(root / "settings.gradle").read_text(encoding="utf-8").replace("rootProject.name = 'LauncherYou'", "rootProject.name = 'FUFLauncher'"),
        encoding="utf-8")
    (root / "README.md").write_text(
        "# FUF Launcher 1.2.0\n\n"
        "FUF is an independent rebrand of LauncherYou 1.1.1. It keeps the offline design, "
        "native Android widgets, icon packs, local presets and gesture services.\n\n"
        "- Package: com.fuf.launcher (installs beside the upstream app).\n"
        "- Android 8.0+; no INTERNET permission.\n"
        "- No ads, analytics SDKs or creator promotional links.\n"
        "- Legacy LauncherYou preset files remain importable.\n\n"
        "The upstream revision has no root LICENSE file. This personal build is not a "
        "public redistribution grant. Preserve NOTICE and tools/signs/LICENSE.\n",
        encoding="utf-8")
    (root / "FUF_UPSTREAM.md").write_text(
        "# FUF provenance and notices\n\n"
        "FUF 1.2.0 is a personal rebrand derived from LauncherYou 1.1.1, upstream revision "
        "560d04f59b9f88c92278d3ac0fdd6d6888b42802.\n\n"
        "The inspected upstream repository did not contain a root LICENSE file. Public "
        "visibility does not by itself grant redistribution rights. This build is prepared "
        "for the requesting user's personal testing; do not publish the derived source or "
        "APK unless the upstream rights holder grants permission. Preserve NOTICE and "
        "tools/signs/LICENSE, including third-party Apache-2.0 notices.\n",
        encoding="utf-8")

    for bad in [OLD, "com.zatsm1ka.widgetsyou", "t.me/zatsm1kachannel", "github.com/zatsm1ka"]:
        for p in (root / "app/src/main").rglob("*"):
            if p.is_file() and p.suffix in (".java", ".xml", ".gradle"):
                try:
                    if bad in p.read_text(encoding="utf-8"):
                        raise SystemExit("Residual creator binding in %s: %s" % (p, bad))
                except UnicodeDecodeError:
                    pass
    manifest = (root / "app/src/main/AndroidManifest.xml").read_text(encoding="utf-8")
    if "android.permission.INTERNET" in manifest:
        raise SystemExit("Unexpected INTERNET permission was added")
    print("FUF 1.2.0 source patch: PASS")

if __name__ == "__main__":
    if len(sys.argv) != 2:
        raise SystemExit("usage: apply_fuf_patch.py /path/to/LauncherYou")
    main(sys.argv[1])
