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
    boolean modId() { return get("mod_id", "off").equals("on"); }

    /** Theme accent color as "rrggbb". */
    String theme() {
        String v = get("theme", DEFAULT_THEME).trim().toLowerCase(Locale.ROOT);
        return v.matches("[0-9a-f]{6}") ? v : DEFAULT_THEME;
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
    /** Size of one on-screen control in percent of its usual size, 40 to 160. */
    int controlSize(String name) {
        try { return Math.max(40, Math.min(160, Integer.parseInt(get("ctl.size." + name, "100")))); } catch (NumberFormatException e) { return 100; }
    }
    /** Saves the places and sizes of every on-screen control in one go. */
    void saveControls(String[] names, float[] fx, float[] fy, int[] pct) {
        load();
        for (int i = 0; i < names.length; i++) {
            p.setProperty("ctl.pos." + names[i], String.format(Locale.ROOT, "%.4f,%.4f", fx[i], fy[i]));
            p.setProperty("ctl.size." + names[i], "" + pct[i]);
        }
        save();
    }
    /** Saved place of one on-screen control as fractions of the screen width and height, or null for its usual place. */
    float[] controlPos(String name) {
        String v = get("ctl.pos." + name, "");
        int c = v.indexOf(',');
        if (c <= 0) return null;
        try {
            float x = Float.parseFloat(v.substring(0, c)), y = Float.parseFloat(v.substring(c + 1));
            if (!(x >= 0 && x <= 1 && y >= 0 && y <= 1)) return null;
            return new float[]{x, y};
        } catch (NumberFormatException e) { return null; }
    }
    /** Puts the on-screen controls back in their usual places and at their usual size. */
    void resetControls() {
        load();
        p.keySet().removeIf(k -> k.toString().startsWith("ctl."));
        save();
    }

    static File saveDir(Context c) {
        File d = new File(c.getExternalFilesDir(null), "save/Rune Factory 4 Special");
        d.mkdirs();
        return d;
    }
}
