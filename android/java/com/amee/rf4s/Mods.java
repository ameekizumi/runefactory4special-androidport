package com.amee.rf4s;

import android.content.Context;
import android.system.Os;
import android.util.Log;
import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Mods the player installs from a .zip file (for example from Nexus Mods, or a translation such as the Indonesian
 * one). The PC game reads loose files under Bundle/** before its packed bundles, so the files of every enabled mod
 * are linked into Bundle/00_mods and laid over the game: a shadow folder that links the game folder (plain folder
 * game) or an overlay folder (game read from a .sqsh image). The game files themselves are never changed.
 * Installed mods live in files/mods/&lt;id&gt;/ (their files plus a hidden ".name" with the title shown in the app).
 */
final class Mods {
    private static final String TAG = "rf4s";
    private static final String[] TEXT_LOCALES = {"eng", "deu", "fra", "jpn", "kor", "twn", "chn"};
    private static final String[] TEX_LOCALES = {"_eng", "_deu", "_fra", "_kor", "_twn", "_chn"};
    private static final long MAX_TOTAL = 400L * 1024 * 1024;  // refuse zips that unpack to more than this

    static final class Mod {
        String id, name;
        boolean enabled;
        int files;
    }

    private Mods() { }

    private static File modsDir(Context c) { File d = new File(c.getFilesDir(), "mods"); d.mkdirs(); return d; }

    /** All installed mods, sorted by name. Moves the Indonesian mod bundled in older versions in on first use. */
    static List<Mod> list(Context c) {
        migrateLegacy(c);
        Settings set = new Settings(c);
        List<Mod> out = new ArrayList<>();
        File[] dirs = modsDir(c).listFiles();
        if (dirs != null) for (File d : dirs) {
            if (!d.isDirectory() || d.getName().startsWith(".")) continue;
            Mod m = new Mod();
            m.id = d.getName();
            String n = readText(new File(d, ".name")).trim();
            m.name = n.isEmpty() ? m.id : n;
            m.enabled = !set.get("mod." + m.id, "on").equals("off");
            File[] fs = d.listFiles();
            if (fs != null) for (File f : fs) if (f.isFile() && !f.getName().startsWith(".")) m.files++;
            out.add(m);
        }
        Collections.sort(out, new Comparator<Mod>() { @Override public int compare(Mod x, Mod y) { return x.name.compareToIgnoreCase(y.name); } });
        return out;
    }

    static void setEnabled(Context c, String id, boolean on) { new Settings(c).set("mod." + id, on ? "on" : "off"); }

    /** One line for the log: the names of the enabled mods. */
    static String summary(Context c) {
        StringBuilder s = new StringBuilder();
        for (Mod m : list(c)) if (m.enabled) { if (s.length() > 0) s.append(", "); s.append(m.name); }
        return s.length() == 0 ? "-" : s.toString();
    }

    /** Name in Bundle/00_mods -> real file path, from every enabled mod. Later mods replace the files of earlier ones. */
    private static Map<String, String> links(Context c) {
        Map<String, String> out = new LinkedHashMap<>();
        File md = modsDir(c);
        for (Mod m : list(c)) {
            if (!m.enabled) continue;
            File[] fs = new File(md, m.id).listFiles();
            if (fs == null) continue;
            for (File f : fs) {
                String n = f.getName();
                if (!f.isFile() || n.startsWith(".")) continue;
                String real = f.getAbsolutePath();
                out.put(n, real);
                if (n.toLowerCase(Locale.ROOT).endsWith(".jpn")) {  // a text archive answers every language name
                    String stem = n.substring(0, n.length() - 4);
                    for (String l : TEXT_LOCALES) out.put(stem + "." + l, real);
                } else {
                    int dot = n.lastIndexOf('.');
                    if (dot > 0) {
                        String stem = n.substring(0, dot), ext = n.substring(dot).toLowerCase(Locale.ROOT);
                        if (ext.equals(".bntx") || ext.equals(".bfres"))  // a picture answers every localised name
                            for (String l : TEX_LOCALES) out.put(stem + l + ext, real);
                    }
                }
            }
        }
        return out;
    }

    /** Loose folder laid over a .sqsh game image (files/mod_overlay), or "" when no mod is on. */
    static String overlayDir(Context c) {
        File ov = new File(c.getFilesDir(), "mod_overlay");
        deleteTree(ov);
        Map<String, String> l = links(c);
        if (l.isEmpty()) return "";
        File mods = new File(ov, "Bundle/00_mods");
        if (!mods.mkdirs()) return "";
        for (Map.Entry<String, String> e : l.entrySet()) link(new File(e.getValue()), new File(mods, e.getKey()));
        return ov.getAbsolutePath();
    }

    /**
     * A shadow game folder (files/shadow) that links every file of the chosen game folder and adds the enabled mods
     * under Bundle/00_mods. Returns the game folder itself when no mod is on or the folder cannot be made.
     */
    static String shadowGameDir(Context c, String gameDir) {
        File shadow = new File(c.getFilesDir(), "shadow");
        deleteTree(shadow);
        Map<String, String> modLinks = links(c);
        if (modLinks.isEmpty() || gameDir == null || gameDir.isEmpty()) return gameDir;
        File src = new File(gameDir);
        if (!src.isDirectory()) return gameDir;
        try {
            if (!shadow.mkdirs()) return gameDir;
            File[] top = src.listFiles();
            if (top != null) for (File f : top) {
                String name = f.getName();
                if (name.equalsIgnoreCase("Bundle")) {
                    File dst = new File(shadow, "Bundle");
                    if (!dst.mkdirs()) return gameDir;
                    File origMods = null;
                    File[] in = f.listFiles();
                    if (in != null) for (File b : in) {
                        if (b.getName().equalsIgnoreCase("00_mods")) { origMods = b; continue; }
                        link(b, new File(dst, b.getName()));
                    }
                    File mods = new File(dst, "00_mods");
                    if (!mods.mkdirs()) return gameDir;
                    if (origMods != null && origMods.isDirectory()) {
                        File[] om = origMods.listFiles();
                        if (om != null) for (File m : om) if (!modLinks.containsKey(m.getName())) link(m, new File(mods, m.getName()));
                    }
                    for (Map.Entry<String, String> e : modLinks.entrySet()) link(new File(e.getValue()), new File(mods, e.getKey()));
                } else {
                    link(f, new File(shadow, name));
                }
            }
            return shadow.getAbsolutePath();
        } catch (Exception e) {
            Log.w(TAG, "mod game folder failed", e);
            return gameDir;
        }
    }

    /**
     * Extracts a mod .zip into its own folder under files/mods and switches it on. Files are placed under Bundle/00_mods
     * by their plain name, whatever folder they had inside the zip. Returns { id, title, fileCount }.
     */
    static String[] install(Context c, InputStream in, String zipName) throws IOException {
        File tmp = new File(c.getFilesDir(), "mods_tmp");
        deleteTree(tmp);
        if (!tmp.mkdirs()) throw new IOException("cannot make a temp folder");
        int count = 0; long total = 0;
        try (ZipInputStream z = new ZipInputStream(new BufferedInputStream(in))) {
            for (ZipEntry e; (e = z.getNextEntry()) != null; ) {
                if (e.isDirectory()) continue;
                String n = e.getName().replace('\\', '/');
                int sl = n.lastIndexOf('/');
                if (sl >= 0) n = n.substring(sl + 1);
                String low = n.toLowerCase(Locale.ROOT);
                if (n.isEmpty() || n.equals(".") || n.equals("..") || n.startsWith(".") || low.equals("thumbs.db") || low.equals("desktop.ini")) continue;
                if (n.length() > 200 || n.indexOf('\0') >= 0) continue;
                File out = new File(tmp, n);
                try (OutputStream o = new FileOutputStream(out)) {
                    byte[] b = new byte[65536];
                    for (int k; (k = z.read(b)) > 0; ) { total += k; if (total > MAX_TOTAL) throw new IOException("the mod is too large"); o.write(b, 0, k); }
                }
                count++;
            }
        } catch (IllegalArgumentException bad) {
            throw new IOException("bad file name in the zip");
        }
        if (count == 0) throw new IOException("the zip contains no files");
        String title = zipName == null ? "" : zipName.replaceAll("(?i)\\.zip$", "").trim();
        if (title.isEmpty()) title = "Mod";
        String base = slug(title);
        File dir = new File(modsDir(c), base);
        for (int i = 2; dir.exists(); i++) dir = new File(modsDir(c), base + "-" + i);
        if (!tmp.renameTo(dir)) {  // copy over when the rename does not work
            dir.mkdirs();
            File[] fs = tmp.listFiles();
            if (fs != null) for (File f : fs) {
                try (InputStream i2 = new FileInputStream(f); OutputStream o = new FileOutputStream(new File(dir, f.getName()))) {
                    byte[] b2 = new byte[65536];
                    for (int k; (k = i2.read(b2)) > 0; ) o.write(b2, 0, k);
                }
            }
            deleteTree(tmp);
        }
        writeText(new File(dir, ".name"), title);
        new Settings(c).set("mod." + dir.getName(), "on");  // a freshly installed mod is on at once
        return new String[]{dir.getName(), title, String.valueOf(count)};
    }

    static void remove(Context c, String id) {
        deleteTree(new File(modsDir(c), id));
        new Settings(c).remove("mod." + id);
    }

    private static String slug(String s) {
        String t = s.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("(^-+)|(-+$)", "");
        if (t.length() > 40) t = t.substring(0, 40);
        return t.isEmpty() ? "mod" : t;
    }

    /** Older versions had the Indonesian mod packed inside the app (files/mod_id); keep it as an installed mod. */
    private static void migrateLegacy(Context c) {
        File legacy = new File(c.getFilesDir(), "mod_id");
        if (!legacy.isDirectory()) return;
        File[] fs = legacy.listFiles();
        boolean has = false;
        if (fs != null) for (File f : fs) if (f.isFile() && !f.getName().startsWith(".")) { has = true; break; }
        if (has) {
            File dir = new File(modsDir(c), "mod-bahasa-indonesia");
            for (int i = 2; dir.exists(); i++) dir = new File(modsDir(c), "mod-bahasa-indonesia-" + i);
            if (!legacy.renameTo(dir)) {
                dir.mkdirs();
                if (fs != null) for (File f : fs) if (f.isFile()) {
                    try (InputStream i2 = new FileInputStream(f); OutputStream o = new FileOutputStream(new File(dir, f.getName()))) {
                        byte[] b2 = new byte[65536];
                        for (int k; (k = i2.read(b2)) > 0; ) o.write(b2, 0, k);
                    } catch (IOException ignored) { }
                }
            }
            writeText(new File(dir, ".name"), "Bahasa Indonesia 1.3.2");
            Log.i(TAG, "bundled Indonesian mod moved to the installed mods: " + dir.getAbsolutePath());
        }
        deleteTree(legacy);
    }

    // ---- linking and file helpers
    private static void link(File target, File at) {
        try { Os.symlink(target.getAbsolutePath(), at.getAbsolutePath()); return; } catch (Exception e) { Log.w(TAG, "symlink " + at + " failed: " + e); }
        if (target.isFile()) {  // a plain copy is better than nothing when the storage cannot hold links
            try (InputStream i = new FileInputStream(target); OutputStream o = new FileOutputStream(at)) {
                byte[] b = new byte[65536];
                for (int k; (k = i.read(b)) > 0; ) o.write(b, 0, k);
            } catch (IOException e) { Log.w(TAG, "mod copy " + at + " failed", e); }
        }
    }

    private static String readText(File f) {
        try (InputStream i = new FileInputStream(f)) { byte[] b = new byte[256]; int n = i.read(b); return n > 0 ? new String(b, 0, n, "UTF-8") : ""; } catch (IOException e) { return ""; }
    }

    private static void writeText(File f, String s) {
        try (OutputStream o = new FileOutputStream(f)) { o.write(s.getBytes("UTF-8")); } catch (IOException e) { Log.w(TAG, "cannot write " + f, e); }
    }

    /** Deletes a folder in app storage without following links out of it. */
    static void deleteTree(File f) {
        if (f == null) return;
        try {
            if (!f.exists() && !Files.isSymbolicLink(f.toPath())) return;
            if (Files.isSymbolicLink(f.toPath()) || !f.isDirectory()) { f.delete(); return; }
        } catch (Exception e) { if (!f.exists()) return; }
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteTree(k);
        f.delete();
    }
}
