package com.amee.rf4s;

import android.content.Context;
import java.io.*;
import java.util.Locale;
import java.util.Properties;

/** Settings in a plain file, because the launcher and the game run in separate processes. */
final class Settings {
    /** The usual green theme, as "rrggbb". */
    static final String DEFAULT_THEME = "2f7d5d";
    private final File file;
    private final Properties p = new Properties();

    Settings(Context c) { file = new File(c.getFilesDir(), "settings.txt"); load(); }

    void load() {
        p.clear();
        try (InputStream i = new FileInputStream(file)) { p.load(i); } catch (IOException ignored) { }
    }
    String get(String k, String d) { return p.getProperty(k, d); }
    void set(String k, String v) {
        load();
        p.setProperty(k, v);
        save();
    }
    /** Drops a setting altogether (used when a mod is removed). */
    void remove(String k) {
        load();
        p.remove(k);
        save();
    }
    private void save() {
        File t = new File(file.getPath() + ".tmp");
        try (OutputStream o = new FileOutputStream(t)) { p.store(o, null); } catch (IOException e) { return; }
        t.renameTo(file);
    }
    /** "xbox" or "nintendo" */
    String layout() { return get("layout", "xbox"); }
    /** "auto", "on" or "off" */
    String touch() { return get("touch", "auto"); }
    /** second screen in the style of the 3DS version */
    boolean second() { return get("second", "off").equals("on"); }
    /** touch button opacity in percent */
    int opacity() { try { return Math.max(10, Math.min(100, Integer.parseInt(get("opacity", "100")))); } catch (NumberFormatException e) { return 100; } }
    String game() { return get("game", ""); }

    /** Language of the app: "en" or "id"; the device language picks the first one. */
    String lang() {
        String v = get("lang", "").trim();
        if (v.equals("id") || v.equals("en")) return v;
        return Locale.getDefault().getLanguage().equals("in") ? "id" : "en";
    }
    /** The Indonesian game translation mod: on or off. */

    /** Screen mode: "landscape" (the usual one, second screen on a second display) or "portrait" (game on top, second screen below) */
    String orient() { return get("orient", "landscape").equals("portrait") ? "portrait" : "landscape"; }
    boolean portrait() { return orient().equals("portrait"); }
    /** Render resolution in percent (40..100, steps of 5). Below 100 the game draws into an offscreen buffer of that
     *  size that is stretched over the window at swap time: less GPU work, less heat, steadier frames when warm. */
    int renderScale() {
        try { return Math.max(40, Math.min(100, (Integer.parseInt(get("render.scale", "100").trim()) + 2) / 5 * 5)); }
        catch (NumberFormatException e) { return 100; }
    }
    /** FPS limit: "auto" (default), "60", "45", "30" or "15". Returns 0 for Auto. */
    int fpsLimit() {
        String v = get("fps.limit", "auto").trim();
        if (v.equals("15") || v.equals("30") || v.equals("45")) return Integer.parseInt(v);
        if (v.equals("60")) return 60;
        return 0;
    }
    private static String orientKey(String orient) { return "portrait".equals(orient) ? "portrait" : "landscape"; }
    private static String screenKey(String orient) { return "portrait".equals(orient) ? "portrait2" : "landscape"; }

    /** Theme accent color as "rrggbb". */
    String theme() {
        String v = get("theme", DEFAULT_THEME).trim().toLowerCase(Locale.ROOT);
        return v.matches("[0-9a-f]{6}") ? v : DEFAULT_THEME;
    }
    private static boolean hex6(String v) { return v != null && v.matches("[0-9a-fA-F]{6}"); }
    /** Accent color of the theme ("theme.accent", falling back to the older "theme"). */
    String themeAccent() {
        String v = get("theme.accent", "").trim();
        if (!hex6(v)) v = theme();
        return v.toLowerCase(Locale.ROOT);
    }
    /** Background color 1 as rrggbb, or null when it should be derived from the accent. */
    String themeBg1() { String v = get("theme.bg1", "").trim(); return hex6(v) ? v.toLowerCase(Locale.ROOT) : null; }
    /** Background gradient's second color as rrggbb, or null when the background is a single color. */
    String themeBg2() { String v = get("theme.bg2", "").trim(); return hex6(v) ? v.toLowerCase(Locale.ROOT) : null; }
    /** Card / panel color as rrggbb, or null when it should be derived from the accent. */
    String themeCard() { String v = get("theme.card", "").trim(); return hex6(v) ? v.toLowerCase(Locale.ROOT) : null; }
    /** Gradient direction: "v" (top to bottom), "h" (left to right) or "d" (diagonal). */
    String themeDir() { String v = get("theme.dir", "v"); return v.equals("h") || v.equals("d") ? v : "v"; }
    /** Saves a whole theme at once. Empty bg2 means a single background color. */
    void setTheme(String accent, String bg1, String bg2, String card, String dir) {
        load();
        p.setProperty("theme", accent);
        p.setProperty("theme.accent", accent);
        if (hex6(bg1)) p.setProperty("theme.bg1", bg1); else p.remove("theme.bg1");
        if (hex6(bg2)) p.setProperty("theme.bg2", bg2); else p.remove("theme.bg2");
        if (hex6(card)) p.setProperty("theme.card", card); else p.remove("theme.card");
        p.setProperty("theme.dir", dir.equals("h") || dir.equals("d") ? dir : "v");
        save();
    }
    /** Puts the theme back to the usual green look derived from one accent color. */
    void resetTheme() {
        load();
        for (String k : new String[]{"theme", "theme.accent", "theme.bg1", "theme.bg2", "theme.card", "theme.dir"}) p.remove(k);
        save();
    }
    /** The startup cheats as they were saved, for putting them back when a restart is cancelled. */
    void restoreCheats(String csv) {
        load();
        for (int i = 0; i < 20; i++) p.remove("cheat." + i);
        if (csv != null && !csv.isEmpty()) {
            for (String part : csv.split(",")) {
                int c = part.indexOf(':');
                if (c > 0) p.setProperty("cheat." + part.substring(0, c), part.substring(c + 1));
            }
        }
        save();
    }
    private static String ctlPrefix(String orient) { return "portrait".equals(orient) ? "ctl.p2." : "ctl."; }
    /** Size of one on-screen control in percent of its usual size, 40 to 160 (separate per screen orientation). */
    int controlSize(String orient, String name) {
        try { return Math.max(40, Math.min(160, Integer.parseInt(get(ctlPrefix(orient) + "size." + name, "100")))); } catch (NumberFormatException e) { return 100; }
    }
    int controlSize(String name) { return controlSize("landscape", name); }
    /** Saves the places and sizes of every on-screen control in one go. */
    void saveControls(String orient, String[] names, float[] fx, float[] fy, int[] pct) {
        load();
        String pre = ctlPrefix(orient);
        for (int i = 0; i < names.length; i++) {
            p.setProperty(pre + "pos." + names[i], String.format(Locale.ROOT, "%.4f,%.4f", fx[i], fy[i]));
            p.setProperty(pre + "size." + names[i], "" + pct[i]);
        }
        save();
    }
    void saveControls(String[] names, float[] fx, float[] fy, int[] pct) { saveControls("landscape", names, fx, fy, pct); }
    /** Saved place of one on-screen control as fractions of the screen width and height, or null for its usual place. */
    float[] controlPos(String orient, String name) {
        String v = get(ctlPrefix(orient) + "pos." + name, "");
        int c = v.indexOf(',');
        if (c <= 0) return null;
        try {
            float x = Float.parseFloat(v.substring(0, c)), y = Float.parseFloat(v.substring(c + 1));
            if (!(x >= 0 && x <= 1 && y >= 0 && y <= 1)) return null;
            return new float[]{x, y};
        } catch (NumberFormatException e) { return null; }
    }
    float[] controlPos(String name) { return controlPos("landscape", name); }
    /** Puts the on-screen controls of one screen orientation back in their usual places and at their usual size. */
    void resetControls(String orient) {
        load();
        String pre = ctlPrefix(orient);
        p.keySet().removeIf(k -> { String s = k.toString(); return s.startsWith(pre + "pos.") || s.startsWith(pre + "size.") || ("landscape".equals(orient) && s.equals("ctl.size")); });
        save();
    }
    void resetControls() { resetControls("landscape"); }

    /** Game screen box for one screen orientation: x, y and width as fractions of the screen, or null for the default. The height follows from the 16:9 game shape. */
    float[] screenRect(String orient) {
        String v = get("screen.rect." + screenKey(orient), "");
        String[] a = v.split(",");
        if (a.length < 3) return null;
        try {
            float x = Float.parseFloat(a[0]), y = Float.parseFloat(a[1]), w = Float.parseFloat(a[2]);
            if (x >= 0 && y >= 0 && w >= 0.12f && w <= 1.0001f && x + w <= 1.0001f) return new float[]{x, y, w};
        } catch (NumberFormatException ignored) { }
        return null;
    }
    void setScreenRect(String orient, float x, float y, float w) {
        set("screen.rect." + screenKey(orient), String.format(Locale.ROOT, "%.4f,%.4f,%.4f", x, y, w));
    }
    void resetScreenRect(String orient) {
        load();
        p.remove("screen.rect." + screenKey(orient));
        save();
    }
    /** Second screen box in portrait mode: x, y, width and height as fractions of the screen, or null for the default. */
    float[] deckRect(String orient) {
        String v = get("deck.rect." + orientKey(orient), "");
        String[] a = v.split(",");
        if (a.length != 4) return null;
        try {
            float x = Float.parseFloat(a[0]), y = Float.parseFloat(a[1]), w = Float.parseFloat(a[2]), h = Float.parseFloat(a[3]);
            if (x >= 0 && y >= 0 && w >= 0.1f && h >= 0.06f && x + w <= 1.0001f && y + h <= 1.0001f) return new float[]{x, y, w, h};
        } catch (NumberFormatException ignored) { }
        return null;
    }
    void setDeckRect(String orient, float x, float y, float w, float h) {
        set("deck.rect." + orientKey(orient), String.format(Locale.ROOT, "%.4f,%.4f,%.4f,%.4f", x, y, w, h));
    }
    void resetDeckRect(String orient) {
        load();
        p.remove("deck.rect." + orientKey(orient));
        save();
    }

    static File saveDir(Context c) {
        File d = new File(c.getExternalFilesDir(null), "save/Rune Factory 4 Special");
        d.mkdirs();
        return d;
    }

    /** Total play time in seconds: only the time the game was really running, not the emulator menus. */
    long playSeconds() {
        try { return Math.max(0, Long.parseLong(get("playtime", "0").trim())); } catch (NumberFormatException e) { return 0; }
    }
    void setPlaySeconds(long s) { set("playtime", Long.toString(Math.max(0, s))); }

    /** Keep the game alive in the background with a foreground notification (on by default). */
    boolean keepAlive() { return !get("keepalive", "on").equals("off"); }
}
