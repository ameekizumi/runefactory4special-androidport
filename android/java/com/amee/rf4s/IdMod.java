package com.amee.rf4s;

import android.content.Context;
import android.content.res.AssetManager;
import android.system.Os;
import android.util.Log;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The Indonesian translation mod that ships inside the app (romfs files from the "Rune Factory 4 Special - Bahasa Indonesia"
 * 1.3.2 mod by Selphia L10N Project). The PC game reads loose files from Bundle/** before its packed bundles, so the mod is
 * copied out of the app once and linked into a small shadow game folder under Bundle/00_mods, together with copies under
 * the file names of every language the PC game may ask for (.eng, .deu, .fra, ... and the matching _eng/_deu/_fra textures).
 */
final class IdMod {
    private static final String TAG = "rf4s";
    static final String VERSION = "1.3.2-pc1";
    static final String ASSET_DIR = "mod_id";
    private static final String[] TEXT_LOCALES = {"eng", "deu", "fra", "jpn", "kor", "twn", "chn"};
    private static final String[] TEX_LOCALES = {"_eng", "_deu", "_fra", "_kor", "_twn", "_chn"};

    private static String modDir;      // per process cache
    private static String[] assets;    // the files packed in the app

    private IdMod() { }

    private static String[] assets(Context c) {
        if (assets != null) return assets;
        List<String> out = new ArrayList<>();
        try {
            String[] list = c.getAssets().list(ASSET_DIR);
            if (list != null) for (String n : list) {
                if (n.endsWith(".jpn") || n.endsWith(".bntx") || n.endsWith(".bfres")) out.add(n);
            }
        } catch (IOException e) {
            Log.w(TAG, "mod asset list failed", e);
        }
        Collections.sort(out);
        assets = out.toArray(new String[0]);
        return assets;
    }

    /** The mod files inside app storage, copied out of the app the first time. */
    static synchronized String filesDir(Context c) {
        if (modDir != null) return modDir;
        File dir = new File(c.getFilesDir(), ASSET_DIR);
        String[] names = assets(c);
        File marker = new File(dir, ".ready");
        boolean ok = marker.isFile() && (VERSION + ":" + names.length).equals(readText(marker));
        if (!ok || names.length == 0) {
            deleteTree(dir);
            dir.mkdirs();
            AssetManager am = c.getAssets();
            try {
                for (String n : names) {
                    try (InputStream i = am.open(ASSET_DIR + "/" + n); OutputStream o = new FileOutputStream(new File(dir, n))) {
                        byte[] b = new byte[65536];
                        for (int k; (k = i.read(b)) > 0; ) o.write(b, 0, k);
                    }
                }
                try (Writer w = new OutputStreamWriter(new FileOutputStream(marker), "UTF-8")) { w.write(VERSION + ":" + names.length); }
            } catch (IOException e) {
                Log.e(TAG, "mod copy failed", e);
            }
        }
        modDir = dir.getAbsolutePath();
        return modDir;
    }

    /**
     * Loose files laid over a .sqsh game image: a folder holding only Bundle/00_mods, with the mod files linked into it.
     * The image itself is never changed. Returns "" when the mod is off or the folder cannot be made.
     */
    static String imageOverlay(Context c, boolean modOn) {
        File ov = new File(c.getFilesDir(), "mod_overlay");
        deleteTree(ov);
        if (!modOn) return "";
        try {
            File mods = new File(ov, "Bundle/00_mods");
            if (!mods.mkdirs()) return "";
            for (Map.Entry<String, String> e : modLinks(c).entrySet()) link(new File(e.getValue()), new File(mods, e.getKey()));
            return ov.getAbsolutePath();
        } catch (Exception e) {
            Log.w(TAG, "mod overlay failed", e);
            return "";
        }
    }

    /**
     * A folder in app storage that links the chosen game folder and adds the mod files under Bundle/00_mods, the loose
     * folder that beats every packed bundle. Returns the original folder when the mod is off or cannot be laid out.
     */
    static String gameDir(Context c, String gameDir, boolean modOn) {
        File shadow = new File(c.getFilesDir(), "shadow");
        deleteTree(shadow);
        if (!modOn || gameDir == null || gameDir.isEmpty()) return gameDir;
        File src = new File(gameDir);
        if (!src.isDirectory()) return gameDir;
        try {
            if (!shadow.mkdirs()) return gameDir;
            Map<String, String> links = modLinks(c);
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
                        if (om != null) for (File m : om) if (!links.containsKey(m.getName())) link(m, new File(mods, m.getName()));
                    }
                    for (Map.Entry<String, String> e : links.entrySet()) link(new File(e.getValue()), new File(mods, e.getKey()));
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

    /** File name in Bundle/00_mods -> real mod file; one source file feeds every language name the game may ask for. */
    private static Map<String, String> modLinks(Context c) {
        String dir = filesDir(c);
        Map<String, String> links = new LinkedHashMap<>();
        for (String n : assets(c)) {
            String real = dir + "/" + n;
            if (n.endsWith(".jpn")) {
                String stem = n.substring(0, n.length() - 4);
                for (String l : TEXT_LOCALES) links.put(stem + "." + l, real);
            } else {
                int dot = n.lastIndexOf('.');
                String stem = n.substring(0, dot), ext = n.substring(dot);
                links.put(n, real);
                for (String l : TEX_LOCALES) links.put(stem + l + ext, real);
            }
        }
        return links;
    }

    private static void link(File target, File at) {
        try {
            Os.symlink(target.getAbsolutePath(), at.getAbsolutePath());
            return;
        } catch (Exception e) {
            Log.w(TAG, "symlink " + at + " failed: " + e);
        }
        if (target.isFile()) {  // a plain copy is better than nothing when the storage cannot hold links
            try (InputStream i = new java.io.FileInputStream(target); OutputStream o = new FileOutputStream(at)) {
                byte[] b = new byte[65536];
                for (int k; (k = i.read(b)) > 0; ) o.write(b, 0, k);
            } catch (IOException e) {
                Log.w(TAG, "mod copy " + at + " failed", e);
            }
        }
    }

    private static String readText(File f) {
        try (InputStream i = new java.io.FileInputStream(f)) {
            byte[] b = new byte[256];
            int n = i.read(b);
            return n > 0 ? new String(b, 0, n, "UTF-8") : "";
        } catch (IOException e) {
            return "";
        }
    }

    /** Deletes a folder in app storage without following links out of it. */
    static void deleteTree(File f) {
        if (f == null) return;
        try {
            if (!f.exists() && !Files.isSymbolicLink(f.toPath())) return;
            if (Files.isSymbolicLink(f.toPath()) || !f.isDirectory()) { f.delete(); return; }
        } catch (Exception e) {
            if (!f.exists()) return;
        }
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteTree(k);
        f.delete();
    }
}
