#!/usr/bin/env python3
from pathlib import Path
import sys
import xml.etree.ElementTree as ET

def require(condition, message):
    if not condition:
        raise SystemExit("FUF static check failed: " + message)

def main(root):
    root = Path(root)
    manifest = (root / "app/src/main/AndroidManifest.xml").read_text(encoding="utf-8")
    gradle = (root / "app/build.gradle").read_text(encoding="utf-8")
    store = (root / "app/src/main/java/com/fuf/launcher/Store.java").read_text(encoding="utf-8")
    preset = (root / "app/src/main/java/com/fuf/launcher/Preset.java").read_text(encoding="utf-8")
    widgets = (root / "app/src/main/java/com/fuf/launcher/WidgetsActivity.java").read_text(encoding="utf-8")
    settings = (root / "app/src/main/java/com/fuf/launcher/SettingsActivity.java").read_text(encoding="utf-8")

    require("applicationId 'com.fuf.launcher'" in gradle, "wrong applicationId")
    require("versionName '2.0.0'" in gradle, "wrong versionName")
    require("android.permission.INTERNET" not in manifest, "INTERNET permission found")
    require('new StringBuilder("FUF 2\\n")' in store, "versioned layout writer is missing")
    require('"LauncherYou 1"' in store, "legacy layout migration is missing")
    require("preserveUnknownLayout" in store and "layout-recovery-" in store, "unsupported layout recovery backup is missing")
    require("AtomicFile" in preset and "writeAtomically" in preset, "atomic preset writer is missing")
    require("LauncherYou preset 1" in preset, "legacy preset importer is missing")
    require("com.zatsm1ka.widgetsyou" not in widgets and "t.me/" not in widgets, "creator widget promotion remains")
    require("t.me/zatsm1kachannel" not in settings and "github.com/zatsm1ka" not in settings, "creator links remain")
    require(", by zatsm1ka" not in settings, "creator byline remains")
    xml_text = "\\n".join(p.read_text(encoding="utf-8") for p in (root / "app/src/main/res").rglob("*.xml"))
    require('canRetrieveWindowContent="false"' in xml_text, "Accessibility content retrieval must stay disabled")

    forbidden = ("com.zatsm1ka.launcheryou", "com.zatsm1ka.widgetsyou",
                 "t.me/zatsm1kachannel", "github.com/zatsm1ka")
    for path in (root / "app/src/main").rglob("*"):
        if path.is_file() and path.suffix in (".java", ".xml", ".gradle"):
            try:
                data = path.read_text(encoding="utf-8")
            except UnicodeDecodeError:
                continue
            for marker in forbidden:
                require(marker not in data, f"upstream promo/package marker in {path.relative_to(root)}: {marker}")

    for path in (root / "app/src/main/res").rglob("*.xml"):
        ET.parse(path)

    print("FUF static privacy/migration/resource checks: PASS")

if __name__ == "__main__":
    if len(sys.argv) != 2:
        raise SystemExit("usage: check_fuf_source.py /path/to/FUF-source")
    main(sys.argv[1])
