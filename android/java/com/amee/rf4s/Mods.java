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
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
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
    /** A code mod changes the game's own machine code: a text file of patches in the zip (see README, "Code mods"). */
    static final String CODE_IN_ZIP = "rf4s-patches.txt";
    static final String CODE_FILE = ".patches";  // hidden, so it never goes into Bundle/00_mods
    /** A runtime mod switches on a behaviour of the app runtime: a text file of rules in the zip (rf4s-runtime.txt). */
    static final String RT_IN_ZIP = "rf4s-runtime.txt";
    static final String RT_FILE = ".runtime";  // hidden, so it never goes into Bundle/00_mods
    /** A native plugin: rf4s-plugin.json (manifest) + plugin.so (arm64 library) in the zip (see runtime/rt_plugin_api.h). */
    static final String PLUGIN_MANIFEST_IN_ZIP = "rf4s-plugin.json";
    static final String PLUGIN_SO_IN_ZIP = "plugin.so";
    static final String PLUGIN_MANIFEST = ".plugin";     // hidden copy of the manifest
    static final String PLUGIN_SO = ".plugin.so";        // hidden copy of the library
    /** mod.json: display name, version, author, description, requires and settings of a mod (see README). */
    static final String META_IN_ZIP = "mod.json";
    static final String META_FILE = ".mod.json";
    /** Per-ID text patch: lines "count = N" and "id = new text" for the game TEXT archive with N entries (rf4s-text.txt). */
    static final String TEXT_IN_ZIP = "rf4s-text.txt";
    static final String TEXT_FILE = ".text";
    static final int PLUGIN_API = 2;                     // must match RF4S_PLUGIN_API in runtime/rt_plugin_api.h (v2 adds toast/buttons/setting/call and talk/input hooks)
    private static final long MAX_TOTAL = 400L * 1024 * 1024;  // refuse zips that unpack to more than this

    static final class Mod {
        String id, name;
        boolean enabled;
        int files;
        boolean code;  // carries game code patches (CODE_FILE)
        int patches;   // how many patch lines the code file has
        boolean runtime;  // carries runtime-mod rules (RT_FILE)
        boolean text;     // carries per-ID text patches (TEXT_FILE)
        // native plugin (PLUGIN_MANIFEST + PLUGIN_SO): the manifest fields and the SHA-256 the player trusted
        boolean plugin, pluginTrusted;
        String pluginId = "", pluginVersion = "", pluginDigest = "", pluginHooks = "", pluginPerms = "";
        int pluginApi;
        org.json.JSONArray pluginRvas;   // manifest "rvas": [{rva, expect, id}] code hooks
        // mod.json manifest
        boolean meta;
        String version = "", author = "", description = "";
        List<String> requires = new ArrayList<>();
        String requiresMissing = "";      // required mods that are missing or off
        org.json.JSONArray settings;      // [{key,label,type:bool|number,def,min,max,step,...}]
    }

    private Mods() { }

    private static File modsDir(Context c) { File d = new File(c.getFilesDir(), "mods"); d.mkdirs(); return d; }

    /** Ids in priority order: first = wins over the mods below it when both carry the same file. */
    static List<String> order(Context c) {
        migrateLegacy(c);
        List<String> have = new ArrayList<>();
        File[] dirs = modsDir(c).listFiles();
        if (dirs != null) for (File d : dirs) if (d.isDirectory() && !d.getName().startsWith(".")) have.add(d.getName());
        Collections.sort(have);
        List<String> out = new ArrayList<>();
        String v = new Settings(c).get("modorder", "");
        for (String s : v.split(",")) {
            String id = s.trim();
            if (!id.isEmpty() && have.contains(id) && !out.contains(id)) out.add(id);
        }
        for (String id : have) if (!out.contains(id)) out.add(id);  // installed before there was an order
        return out;
    }

    static void setOrder(Context c, List<String> ids) {
        StringBuilder b = new StringBuilder();
        for (String id : ids) { if (b.length() > 0) b.append(','); b.append(id); }
        new Settings(c).set("modorder", b.toString());
    }

    /** Moves a mod to the top: it now wins over every other mod when they carry the same file. */
    static void moveToTop(Context c, String id) {
        List<String> o = order(c);
        o.remove(id);
        o.add(0, id);
        setOrder(c, o);
    }

    /** Moves a mod one step up (delta -1) or down (delta +1) in the priority list. */
    static void move(Context c, String id, int delta) {
        List<String> o = order(c);
        int i = o.indexOf(id), j = i + delta;
        if (i < 0 || j < 0 || j >= o.size()) return;
        o.remove(i);
        o.add(j, id);
        setOrder(c, o);
    }

    /** All installed mods in priority order (first = top), with the name bundled in older versions moved in on first use. */
    static List<Mod> list(Context c) {
        Settings set = new Settings(c);
        List<Mod> out = new ArrayList<>();
        for (String id : order(c)) {
            File d = new File(modsDir(c), id);
            if (!d.isDirectory()) continue;
            Mod m = new Mod();
            m.id = id;
            String n = readText(new File(d, ".name")).trim();
            m.name = n.isEmpty() ? id : n;
            m.enabled = !set.get("mod." + id, "on").equals("off");
            File[] fs = d.listFiles();
            if (fs != null) for (File f : fs) if (f.isFile() && !f.getName().startsWith(".")) m.files++;
            m.code = new File(d, CODE_FILE).isFile();
            if (m.code) m.patches = patchCount(new File(d, CODE_FILE));
            m.runtime = new File(d, RT_FILE).isFile();
            m.text = new File(d, TEXT_FILE).isFile();
            File pm = new File(d, PLUGIN_MANIFEST), pso = new File(d, PLUGIN_SO);
            if (pm.isFile() && pso.isFile()) {
                try {
                    org.json.JSONObject j = new org.json.JSONObject(readAll(pm));
                    m.pluginId = j.optString("id", id).replaceAll("\\s", "");
                    m.pluginVersion = j.optString("version", "");
                    m.pluginApi = j.optInt("api", 0);
                    m.pluginHooks = joinJson(j.optJSONArray("hooks"));
                    m.pluginPerms = joinJson(j.optJSONArray("permissions"));
                    m.pluginRvas = j.optJSONArray("rvas");
                    m.pluginDigest = digestHex(pm, pso);
                    m.plugin = !m.pluginId.isEmpty() && m.pluginApi > 0;
                    m.pluginTrusted = m.plugin && m.pluginDigest.equals(set.get("plugintrust." + id, ""));
                } catch (Exception e) { Log.w(TAG, "plugin manifest of " + id + " is not valid: " + e); m.plugin = false; }
            }
            out.add(m);
        }
        return out;
    }

    static void setEnabled(Context c, String id, boolean on) { new Settings(c).set("mod." + id, on ? "on" : "off"); }

    /** Reads mod.json (META_FILE) of one mod: name, version, author, description, requires, settings. */
    private static void readMeta(Context c, File d, Mod m) {
        File f = new File(d, META_FILE);
        if (!f.isFile()) return;
        try {
            org.json.JSONObject j = new org.json.JSONObject(readAll(f));
            m.meta = true;
            String mn = j.optString("name", "").trim();
            if (!mn.isEmpty()) m.name = mn;
            m.version = j.optString("version", "");
            m.author = j.optString("author", "");
            m.description = j.optString("description", "");
            org.json.JSONArray rq = j.optJSONArray("requires");
            if (rq != null) for (int i = 0; i < rq.length(); i++) { String s = rq.optString(i, "").trim(); if (!s.isEmpty()) m.requires.add(s); }
            m.settings = j.optJSONArray("settings");
        } catch (Exception e) { Log.w(TAG, "mod.json of " + m.id + " is not valid: " + e); }
    }

    /** Names of the required mods (from "requires") that are not installed, not enabled or missing. */
    static String checkRequires(List<Mod> all, Mod m) {
        if (m.requires.isEmpty()) return "";
        StringBuilder b = new StringBuilder();
        for (String rq : m.requires) {
            boolean ok = false;
            for (Mod o : all) if (rq.equalsIgnoreCase(o.id) || rq.equalsIgnoreCase(o.name)) { ok = o.enabled; break; }
            if (!ok) { if (b.length() > 0) b.append(", "); b.append(rq); }
        }
        return b.toString();
    }

    /** Value of one mod setting as text: the player's choice (modset.<mod>.<key>) or the manifest default. */
    static String settingValue(Settings st, Mod m, org.json.JSONObject s) {
        String key = s.optString("key", "");
        String def = s.optString("def", s.optString("type", "bool").equals("bool") ? "0" : "0");
        String v = st.get("modset." + m.id + "." + key, def);
        if (s.optString("type", "bool").equals("bool")) return (v.equals("1") || v.equals("on") || v.equals("true")) ? "1" : "0";
        return v;
    }

    /**
     * All settings of the enabled mods as the runtime's setting list (files/mod_settings.txt): one line
     * "<key> <value>" per setting. A script reads them with setting("key").
     */
    static String settingsFile(Context c) {
        File out = new File(c.getFilesDir(), "mod_settings.txt");
        StringBuilder b = new StringBuilder();
        Settings st = new Settings(c);
        for (Mod m : list(c)) {
            if (!m.enabled || m.settings == null) continue;
            for (int i = 0; i < m.settings.length(); i++) {
                org.json.JSONObject s = m.settings.optJSONObject(i);
                if (s == null) continue;
                String key = s.optString("key", "").replaceAll("\\s", "");
                if (key.isEmpty()) continue;
                b.append("# ").append(m.name).append('\n').append(key).append(' ').append(settingValue(st, m, s)).append('\n');
            }
        }
        if (b.length() == 0) { out.delete(); return ""; }
        writeText(out, b.toString());
        return out.getAbsolutePath();
    }

    /** The player allows this plugin: remembers the manifest+library SHA-256; a changed plugin needs approval again. */
    static void trustPlugin(Context c, String id, String digest) { new Settings(c).set("plugintrust." + id, digest); }

    private static String joinJson(org.json.JSONArray a) {
        if (a == null) return "";
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < a.length(); i++) { String v = a.optString(i, "").replaceAll("\\s", ""); if (!v.isEmpty()) { if (b.length() > 0) b.append(','); b.append(v); } }
        return b.toString();
    }

    /** SHA-256 over the manifest and the library (the identity of a plugin, like ProCraft's digest trust). */
    private static String digestHex(File a, File b) {
        try {
            java.security.MessageDigest d = java.security.MessageDigest.getInstance("SHA-256");
            for (File f : new File[]{a, b}) {
                try (InputStream i = new FileInputStream(f)) {
                    byte[] buf = new byte[65536];
                    for (int k; (k = i.read(buf)) > 0; ) d.update(buf, 0, k);
                }
            }
            StringBuilder h = new StringBuilder();
            for (byte x : d.digest()) h.append(String.format("%02x", x));
            return h.toString();
        } catch (Exception e) { return ""; }
    }

    /**
     * The trusted, enabled native plugins as the runtime's plugin list file (files/plugins_index.txt), one line
     * "<id> <api> <hooks csv|-> <permissions csv|-> <absolute .so path>". Restricted mode: a plugin is loaded only
     * after the player approved that exact manifest+library digest (and the mod is on, and its api fits this app).
     */
    static String pluginsFile(Context c) {
        File out = new File(c.getFilesDir(), "plugins_index.txt");
        StringBuilder b = new StringBuilder();
        File md = modsDir(c);
        int pidx = 0;
        for (Mod m : list(c)) {
            if (!m.enabled || !m.plugin || !m.pluginTrusted || m.pluginApi > PLUGIN_API) continue;
            File so = new File(new File(md, m.id), PLUGIN_SO);
            if (!so.isFile()) continue;
            b.append("P ").append(m.pluginId).append(' ').append(m.pluginApi).append(' ')
             .append(m.pluginHooks.isEmpty() ? "-" : m.pluginHooks).append(' ')
             .append(m.pluginPerms.isEmpty() ? "-" : m.pluginPerms).append(' ')
             .append(so.getAbsolutePath()).append('\n');
            if (m.pluginRvas != null) for (int i = 0; i < m.pluginRvas.length(); i++) {
                org.json.JSONObject rv = m.pluginRvas.optJSONObject(i);
                if (rv == null) continue;
                String rva = rv.optString("rva", "").trim().toLowerCase(Locale.ROOT);
                if (rva.startsWith("0x")) rva = rva.substring(2);
                String ex = rv.optString("expect", "-").trim().toLowerCase(Locale.ROOT).replace(" ", "");
                if (ex.startsWith("0x")) ex = ex.substring(2);
                if (!rva.matches("[0-9a-f]{1,7}") || !(ex.equals("-") || (ex.matches("[0-9a-f]+") && ex.length() % 2 == 0))) continue;
                b.append("H ").append(pidx).append(' ').append(rv.optInt("id", 0)).append(' ').append(rva).append(' ').append(ex.isEmpty() ? "-" : ex).append('\n');
            }
            pidx++;
        }
        if (b.length() == 0) { out.delete(); return ""; }
        writeText(out, b.toString());
        return out.getAbsolutePath();
    }

    /** One line for the log: the names of the enabled mods. */
    static String summary(Context c) {
        StringBuilder s = new StringBuilder();
        for (Mod m : list(c)) if (m.enabled) { if (s.length() > 0) s.append(", "); s.append(m.name); }
        return s.length() == 0 ? "-" : s.toString();
    }

    /** Patch lines (anything but comments and empty lines) in a code mod's patch file. */
    private static int patchCount(File f) {
        int n = 0;
        for (String line : readAll(f).split("\n")) {
            String s = line.trim();
            if (!s.isEmpty() && !s.startsWith("#")) n++;
        }
        return n;
    }

    /** The per-ID text patches of the enabled mods (rf4s-text.txt), merged in list order into files/text_patches.txt. */
    static String textPatchFile(Context c) {
        File out = new File(c.getFilesDir(), "text_patches.txt");
        StringBuilder b = new StringBuilder();
        File md = modsDir(c);
        for (Mod m : list(c)) {
            if (!m.enabled) continue;
            File f = new File(new File(md, m.id), TEXT_FILE);
            if (!f.isFile()) continue;
            String t = readAll(f);
            if (t.trim().isEmpty()) continue;
            b.append(t);
            if (t.charAt(t.length() - 1) != '\n') b.append('\n');
        }
        if (b.length() == 0) { out.delete(); return ""; }
        writeText(out, b.toString());
        return out.getAbsolutePath();
    }

    /**
     * The runtime-mod rules of every enabled mod (rf4s-runtime.txt, stored as .runtime), merged in list order into
     * files/runtime_mods.txt for the app runtime. Returns its path, or "" when no enabled mod carries runtime rules
     * (the app then runs with no runtime behaviour at all).
     */
    static String runtimeFile(Context c) {
        File out = new File(c.getFilesDir(), "runtime_mods.txt");
        StringBuilder b = new StringBuilder();
        File md = modsDir(c);
        for (Mod m : list(c)) {
            if (!m.enabled) continue;
            File f = new File(new File(md, m.id), RT_FILE);
            if (!f.isFile()) continue;
            String t = readAll(f);
            if (t.trim().isEmpty()) continue;
            b.append("# ").append(m.name).append('\n').append("#!mod ").append(m.id).append('\n').append(t);
            if (t.charAt(t.length() - 1) != '\n') b.append('\n');
        }
        if (b.length() == 0) { out.delete(); return ""; }
        writeText(out, b.toString());
        return out.getAbsolutePath();
    }

    /**
     * The code patches of every enabled mod, highest priority first, merged into one file for the game runtime:
     * files/code_patches.txt. Returns its path, or "" when no enabled mod carries code patches.
     */
    static String patchesFile(Context c) {
        File out = new File(c.getFilesDir(), "code_patches.txt");
        StringBuilder b = new StringBuilder();
        File md = modsDir(c);
        for (Mod m : list(c)) {
            if (!m.enabled) continue;
            File f = new File(new File(md, m.id), CODE_FILE);
            if (!f.isFile()) continue;
            String t = readAll(f);
            if (t.trim().isEmpty()) continue;
            b.append("# ").append(m.name).append('\n').append(t);
            if (t.charAt(t.length() - 1) != '\n') b.append('\n');
        }
        if (b.length() == 0) { out.delete(); return ""; }
        writeText(out, b.toString());
        return out.getAbsolutePath();
    }

    /** Name in Bundle/00_mods -> real file path, from every enabled mod. The mod highest in the list wins a file. */
    private static Map<String, String> links(Context c) {
        Map<String, String> out = new LinkedHashMap<>();
        File md = modsDir(c);
        List<Mod> ms = list(c);
        for (int i = ms.size() - 1; i >= 0; i--) {  // lowest priority first, so the mods above it overwrite its files
            Mod m = ms.get(i);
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

    /**
     * Files a mod replaces at the root of Bundle (not inside 00_mods): the loose folder is mounted after the packed
     * patch bundles, so only replacing the patch bundle itself (plus its Manifest entry) can change rf3.mc.
     */
    private static boolean bundleRoot(String name) {
        String l = name.toLowerCase(Locale.ROOT);
        return l.equals("manifest.plist") || l.equals("bundlepatch1.mbundle") || l.equals("bundlepatch2.mbundle");
    }

    /** Loose folder laid over a .sqsh game image (files/mod_overlay), or "" when no mod is on. */
    static String overlayDir(Context c) {
        File ov = new File(c.getFilesDir(), "mod_overlay");
        deleteTree(ov);
        Map<String, String> l = links(c);
        if (l.isEmpty()) return "";
        File root = new File(ov, "Bundle");
        File mods = new File(root, "00_mods");
        if (!mods.mkdirs()) return "";  // also makes Bundle
        for (Map.Entry<String, String> e : l.entrySet())
            link(new File(e.getValue()), new File(bundleRoot(e.getKey()) ? root : mods, e.getKey()));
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
                        boolean replaced = false;  // a mod replaces this root bundle file (Manifest.plist / bundlePatch*.mbundle)
                        for (String k : modLinks.keySet()) if (bundleRoot(k) && k.equalsIgnoreCase(b.getName())) { replaced = true; break; }
                        if (replaced) continue;
                        link(b, new File(dst, b.getName()));
                    }
                    File mods = new File(dst, "00_mods");
                    if (!mods.mkdirs()) return gameDir;
                    if (origMods != null && origMods.isDirectory()) {
                        File[] om = origMods.listFiles();
                        if (om != null) for (File m : om) if (!modLinks.containsKey(m.getName())) link(m, new File(mods, m.getName()));
                    }
                    for (Map.Entry<String, String> e : modLinks.entrySet())
                        link(new File(e.getValue()), new File(bundleRoot(e.getKey()) ? dst : mods, e.getKey()));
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
                File out = new File(tmp, low.equals(CODE_IN_ZIP) ? CODE_FILE : low.equals(RT_IN_ZIP) ? RT_FILE
                        : low.equals(PLUGIN_MANIFEST_IN_ZIP) ? PLUGIN_MANIFEST : low.equals(PLUGIN_SO_IN_ZIP) ? PLUGIN_SO
                        : low.equals(META_IN_ZIP) ? META_FILE : low.equals(TEXT_IN_ZIP) ? TEXT_FILE : n);  // patches / rules / plugin stay out of Bundle/00_mods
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
        List<String> o = order(c);
        o.remove(dir.getName());
        o.add(dir.getName());  // lowest priority at first, so it cannot silently cover a mod the player already had
        setOrder(c, o);
        File code = new File(dir, CODE_FILE);
        return new String[]{dir.getName(), title, String.valueOf(count), code.isFile() ? String.valueOf(patchCount(code)) : ""};
    }

    static void remove(Context c, String id) { remove(c, id, false); }

    /**
     * Removes a mod. With keepForUndo (while the game is running) its folder is moved aside instead of deleted, so
     * "cancel changes" can bring it back until the game is restarted.
     */
    static void remove(Context c, String id, boolean keepForUndo) {
        File d = new File(modsDir(c), id);
        if (keepForUndo && d.isDirectory()) {
            File t = new File(trashDir(c), id);
            deleteTree(t);
            if (!d.renameTo(t)) deleteTree(d);
        } else {
            deleteTree(d);
        }
        Settings s = new Settings(c);
        s.remove("mod." + id);
        List<String> o = order(c);
        if (o.remove(id)) setOrder(c, o);
    }

    private static File trashDir(Context c) { File d = new File(c.getFilesDir(), "mods_trash"); d.mkdirs(); return d; }

    private static Set<String> installedIds(Context c) {
        Set<String> out = new HashSet<>();
        File[] dirs = modsDir(c).listFiles();
        if (dirs != null) for (File d : dirs) if (d.isDirectory() && !d.getName().startsWith(".")) out.add(d.getName());
        return out;
    }

    // ---- changes made while the game runs wait for the next start; they can also be cancelled (see SettingsUi)
    private static List<String> snapOrder;
    private static Set<String> snapInstalled;
    private static Map<String, String> snapEnabled;

    /** Called when the game starts: remembers the mod state the running game uses and drops trashed mods of a past run. */
    static synchronized void beginGame(Context c) {
        snapOrder = order(c);
        snapInstalled = installedIds(c);
        snapEnabled = new HashMap<>();
        Settings s = new Settings(c);
        for (String id : snapInstalled) snapEnabled.put(id, s.get("mod." + id, "on"));
        deleteTree(new File(c.getFilesDir(), "mods_trash"));
    }

    /** True when the installed mods, their on/off state or their order differ from what the running game started with. */
    static synchronized boolean pending(Context c) {
        if (snapOrder == null) return false;
        if (!order(c).equals(snapOrder)) return true;
        if (!installedIds(c).equals(snapInstalled)) return true;
        Settings s = new Settings(c);
        for (String id : snapInstalled) if (!s.get("mod." + id, "on").equals(snapEnabled.get(id))) return true;
        return false;
    }

    /** Puts the mods back the way they were when the game started: new mods removed, removed mods restored, order and switches reset. */
    static synchronized void cancelPending(Context c) {
        if (snapOrder == null) return;
        for (String id : installedIds(c)) if (!snapInstalled.contains(id)) deleteTree(new File(modsDir(c), id));
        File tr = new File(c.getFilesDir(), "mods_trash");
        for (String id : snapInstalled) {
            File d = new File(modsDir(c), id), t = new File(tr, id);
            if (!d.exists() && t.isDirectory()) { d.getParentFile().mkdirs(); t.renameTo(d); }
        }
        deleteTree(tr);
        Settings s = new Settings(c);
        for (Map.Entry<String, String> e : snapEnabled.entrySet()) s.set("mod." + e.getKey(), e.getValue());
        List<String> o = new ArrayList<>();
        for (String id : snapOrder) if (new File(modsDir(c), id).isDirectory()) o.add(id);
        for (String id : installedIds(c)) if (!o.contains(id)) o.add(id);
        setOrder(c, o);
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

    private static String readAll(File f) {
        try (InputStream i = new FileInputStream(f)) {
            java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
            byte[] b = new byte[8192];
            for (int k; (k = i.read(b)) > 0; ) o.write(b, 0, k);
            return new String(o.toByteArray(), "UTF-8");
        } catch (IOException e) { return ""; }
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
