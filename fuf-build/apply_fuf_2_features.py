#!/usr/bin/env python3
"""Apply FUF 2.0 reliability improvements after apply_fuf_patch.py."""
from pathlib import Path
import re
import sys

def exact(text: str, old: str, new: str, label: str) -> str:
    count = text.count(old)
    if count != 1:
        raise SystemExit(f"{label}: expected exactly one match, found {count}")
    return text.replace(old, new, 1)

def main(root: Path) -> None:
    root = root.resolve()
    java = root / "app/src/main/java/com/fuf/launcher"
    if not java.is_dir():
        raise SystemExit("FUF source package not found; run apply_fuf_patch.py first")

    store = java / "Store.java"
    s = store.read_text(encoding="utf-8")
    s = exact(s, 'new StringBuilder("FUF 1\\n")',
              'new StringBuilder("FUF 2\\n")', "layout writer version")
    old_read = """    static List<Item> read(String text) {
        List<Item> out = new ArrayList<>();
        for (String line : text.split("\\n")) {
            Item i = Item.read(line);
            if (i != null && out.size() < 600) out.add(i);
        }
        return out;
    }
"""
    new_read = """    static List<Item> read(String text) {
        List<Item> out = new ArrayList<>();
        if (text == null || text.length() > 2 * 1024 * 1024) return out;
        String normalized = text.replace("\\r", "");
        int end = normalized.indexOf('\\n');
        if (end < 0) return out;
        String header = normalized.substring(0, end).trim();
        // FUF 2 is current. FUF 1 and LauncherYou 1 remain readable for migrations.
        if (!header.equals("FUF 2") && !header.equals("FUF 1") && !header.equals("LauncherYou 1")) {
            Log.w("FUF", "Unsupported layout version; leaving it untouched: " + header);
            return out;
        }
        for (String line : normalized.substring(end + 1).split("\\n")) {
            Item i = Item.read(line);
            if (i != null && out.size() < 600) out.add(i);
        }
        return out;
    }
"""
    s = exact(s, old_read, new_read, "versioned layout reader")
    # Back up unsupported or oversized layout files before the launcher can seed a fresh layout.
    old_constructor = """        try {
            items.addAll(read(new String(layout.readFully(), "UTF-8")));
        } catch (java.io.IOException e) {
            // the first start: the layout is made when the apps are known
        }
"""
    new_constructor = """        try {
            byte[] raw = layout.readFully();
            String saved = new String(raw, "UTF-8");
            int end = saved.indexOf('\\n');
            String header = end < 0 ? "" : saved.substring(0, end).trim();
            boolean supported = saved.length() <= 2 * 1024 * 1024 &&
                    (header.equals("FUF 2") || header.equals("FUF 1") || header.equals("LauncherYou 1"));
            if (supported) {
                items.addAll(read(saved));
            } else {
                preserveUnknownLayout(raw);
                Log.w("FUF", "Unsupported layout preserved for recovery: " + header);
            }
        } catch (java.io.IOException e) {
            Log.i("FUF", "No saved layout or recovery copy could not be read", e);
        }
"""
    s = exact(s, old_constructor, new_constructor, "preserve unsupported saved layout")

    method_anchor = """    private Store(Context c) {
"""
    recovery_method = """    /** Preserve an unsupported layout before any default layout can overwrite it. */
    private void preserveUnknownLayout(byte[] raw) throws java.io.IOException {
        File target = new File(c.getFilesDir(), "layout-recovery-" + System.currentTimeMillis() + ".txt");
        AtomicFile backup = new AtomicFile(target);
        FileOutputStream out = null;
        try {
            out = backup.startWrite();
            out.write(raw);
            backup.finishWrite(out);
        } catch (java.io.IOException e) {
            if (out != null) backup.failWrite(out);
            throw e;
        }
    }

    private Store(Context c) {
"""
    s = exact(s, method_anchor, recovery_method, "recovery backup method insertion")

    store.write_text(s, encoding="utf-8")

    preset = java / "Preset.java"
    s = preset.read_text(encoding="utf-8")
    s = exact(s, "import android.util.Log;\n",
              "import android.util.Log;\nimport android.util.AtomicFile;\n",
              "atomic preset import")
    old_keep = """    void keep(Context c, Bitmap picture) throws IOException {
        dir(c).mkdirs();
        File f = new File(dir(c), System.currentTimeMillis() + ".txt");
        try (FileOutputStream out = new FileOutputStream(f)) {
            out.write(write().getBytes("UTF-8"));
        }
        if (picture == null) return;
        try (FileOutputStream out = new FileOutputStream(picture(f))) {
            picture.compress(Bitmap.CompressFormat.JPEG, 88, out);
        }
    }
"""
    new_keep = """    void keep(Context c, Bitmap picture) throws IOException {
        File folder = dir(c);
        if (!folder.exists() && !folder.mkdirs()) throw new IOException("Cannot create presets directory");
        File f = new File(folder, System.currentTimeMillis() + ".txt");
        writeAtomically(f, write().getBytes("UTF-8"));
        if (picture == null) return;
        ByteArrayOutputStream image = new ByteArrayOutputStream();
        if (!picture.compress(Bitmap.CompressFormat.JPEG, 88, image)) {
            throw new IOException("Cannot encode preset preview");
        }
        writeAtomically(picture(f), image.toByteArray());
    }

    /** A crash or a full disk must not leave a half-written preset. */
    private static void writeAtomically(File target, byte[] data) throws IOException {
        AtomicFile atomic = new AtomicFile(target);
        FileOutputStream out = null;
        try {
            out = atomic.startWrite();
            out.write(data);
            atomic.finishWrite(out);
        } catch (IOException e) {
            if (out != null) atomic.failWrite(out);
            throw e;
        } catch (RuntimeException e) {
            if (out != null) atomic.failWrite(out);
            throw e;
        }
    }
"""
    s = exact(s, old_keep, new_keep, "atomic preset writer")
    preset.write_text(s, encoding="utf-8")

    gradle = root / "app/build.gradle"
    s = gradle.read_text(encoding="utf-8")
    s = exact(s, "versionCode 16", "versionCode 20", "FUF 2 version code")
    s = exact(s, "versionName '1.2.0'", "versionName '2.0.0'", "FUF 2 version name")
    gradle.write_text(s, encoding="utf-8")

    readme = root / "README.md"
    s = readme.read_text(encoding="utf-8")
    s = s.replace("FUF Launcher 1.2.0", "FUF Launcher 2.0.0")
    s += (
        "\n## FUF 2.0 reliability changes\n\n"
        "- Layout files now carry a versioned FUF 2 header. FUF 1 and legacy "
        "LauncherYou 1 layouts remain readable.\n"
        "- Imported and saved preset files and their previews are written atomically "
        "so an interrupted write does not replace a good file with a partial one.\n"
        "- Oversized or unrecognised layout data is rejected instead of being "
        "silently interpreted as an empty home screen.\n"
    )
    readme.write_text(s, encoding="utf-8")

    # Replace the upstream 1.1 release notes shown in the About screen.
    notes = {
        "values": "FUF 2.0: versioned layouts with legacy import; crash-safe preset and preview writes; neutral widget selection; separate FUF identity; no ads or internet permission.",
        "values-ru": "FUF 2.0: версионированная раскладка с импортом старых файлов; защищённое сохранение пресетов и превью; нейтральный список виджетов; отдельное имя FUF; без рекламы и доступа к интернету.",
        "values-uk": "FUF 2.0: версійована розкладка з імпортом старих файлів; захищене збереження пресетів і прев’ю; нейтральний список віджетів; окрема назва FUF; без реклами й доступу до інтернету."
    }
    for folder, value in notes.items():
        strings = root / "app/src/main/res" / folder / "strings.xml"
        content = strings.read_text(encoding="utf-8")
        pattern = re.compile(r'(<string\b(?=[^>]*\bname="news_11")[^>]*>).*?(</string>)', re.S)
        content, count = pattern.subn(lambda m: m.group(1) + value.replace("&", "&amp;").replace("<", "&lt;") + m.group(2), content, count=1)
        if count != 1:
            raise SystemExit("Could not replace FUF 2.0 release notes in " + str(strings))
        strings.write_text(content, encoding="utf-8")

    print("FUF 2.0 reliability patch: PASS")

if __name__ == "__main__":
    if len(sys.argv) != 2:
        raise SystemExit("usage: apply_fuf_2_features.py /path/to/FUF-source")
    main(Path(sys.argv[1]))
