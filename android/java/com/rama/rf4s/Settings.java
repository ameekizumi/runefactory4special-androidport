package com.rama.rf4s;

import android.content.Context;
import java.io.*;
import java.util.Properties;

/** Settings in a plain file, because the launcher and the game run in separate processes. */
final class Settings {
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

    static File saveDir(Context c) {
        File d = new File(c.getExternalFilesDir(null), "save/Rune Factory 4 Special");
        d.mkdirs();
        return d;
    }
}
