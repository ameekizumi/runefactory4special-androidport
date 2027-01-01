package com.amee.rf4s;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Environment;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Save data of the mods themselves, kept separately from the game's save slots: one small text file per mod in
 * files/mod_saves/<mod id>.sav ("<key> <number>" lines). The runtime loads a mod's data only while that mod is enabled
 * (and writes it back there), so switching a mod off keeps its data but does not apply it. Export packs every mod's
 * data into Download/rf4s-mod-saves-<date>.txt; import puts the sections back (a mod that is not installed keeps its
 * section on disk until it is installed and enabled).
 */
final class ModSaves {
    private static final int REQ_PICK = 9;
    private static final String HEADER = "RF4S-MODSAVE 1";
    private ModSaves() { }

    static File dir(android.content.Context c) {
        File d = new File(c.getFilesDir(), "mod_saves");
        d.mkdirs();
        return d;
    }

    /** Safe file name for a mod id (ids are slugs already; anything odd is replaced). */
    static String safeId(String id) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < id.length(); i++) {
            char ch = id.charAt(i);
            b.append((ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z') || (ch >= '0' && ch <= '9') || ch == '-' || ch == '_' || ch == '.' ? ch : '_');
        }
        return b.length() == 0 ? "mod" : b.toString();
    }

    static File file(android.content.Context c, String id) { return new File(dir(c), safeId(id) + ".sav"); }

    static List<File> files(android.content.Context c) {
        List<File> out = new ArrayList<>();
        File[] fs = dir(c).listFiles();
        if (fs != null) for (File f : fs) if (f.isFile() && f.getName().endsWith(".sav") && f.length() > 0) out.add(f);
        return out;
    }

    static void exportNow(Activity a) {
        List<File> fs = files(a);
        if (fs.isEmpty()) {
            GameFiles.say(a, L.t("There is no mod save data to export yet.", "Belum ada save data mod untuk diekspor."));
            return;
        }
        String ts = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new Date());
        File out = new File(new File(Environment.getExternalStorageDirectory(), "Download"), "rf4s-mod-saves-" + ts + ".txt");
        try (Writer w = new OutputStreamWriter(new FileOutputStream(out), "UTF-8")) {
            w.write(HEADER + "\n");
            for (File f : fs) {
                String id = f.getName().substring(0, f.getName().length() - 4);
                w.write("\n@mod " + id + "\n");
                try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"))) {
                    for (String l; (l = r.readLine()) != null; ) { String s = l.trim(); if (!s.isEmpty() && !s.startsWith("#")) w.write(s + "\n"); }
                }
            }
        } catch (Exception e) {
            GameFiles.say(a, L.t("Export failed: ", "Ekspor gagal: ") + e.getMessage());
            return;
        }
        GameFiles.say(a, L.t("Exported the save data of " + fs.size() + (fs.size() == 1 ? " mod" : " mods") + " into Download:\n",
            "Berhasil ekspor save data " + fs.size() + " mod ke Download:\n") + out.getAbsolutePath());
    }

    static void pickImport(Activity a) {
        if (GameFiles.askFiles(a)) return;
        a.startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), REQ_PICK);
    }

    /** true when this result belonged to the mod save import picker (cancelled included). */
    static boolean handleResult(Activity a, int req, int res, Intent d, Runnable changed) {
        if (req != REQ_PICK) return false;
        if (res != Activity.RESULT_OK || d == null || d.getData() == null) return true;
        importFile(a, d.getData(), changed);
        return true;
    }

    private static void importFile(Activity a, Uri u, Runnable changed) {
        String curId = null;
        StringBuilder cur = new StringBuilder();
        int mods = 0, keys = 0;
        boolean header = false;
        try (BufferedReader r = new BufferedReader(new InputStreamReader(a.getContentResolver().openInputStream(u), "UTF-8"))) {
            List<String[]> sections = new ArrayList<>();
            for (String l; (l = r.readLine()) != null; ) {
                String s = l.trim();
                if (s.isEmpty()) continue;
                if (s.startsWith("RF4S-MODSAVE")) { header = true; continue; }
                if (s.startsWith("#")) continue;
                if (s.startsWith("@mod ")) {
                    if (curId != null) sections.add(new String[]{curId, cur.toString()});
                    curId = safeId(s.substring(5).trim());
                    cur.setLength(0);
                    continue;
                }
                if (curId == null) continue;
                String[] p = s.split("\\s+");
                if (p.length >= 2 && !p[0].isEmpty()) {
                    try { Long.parseLong(p[1]); } catch (Exception e) { continue; }
                    cur.append(p[0]).append(' ').append(p[1]).append('\n');
                    keys++;
                }
            }
            if (curId != null) sections.add(new String[]{curId, cur.toString()});
            if (!header || sections.isEmpty()) {
                GameFiles.say(a, L.t("That file does not contain mod save data.", "File itu tidak berisi save data mod."));
                return;
            }
            File dir = dir(a);
            for (String[] sec : sections) {
                File tmp = new File(dir, sec[0] + ".sav.tmp");
                try (Writer w = new OutputStreamWriter(new FileOutputStream(tmp), "UTF-8")) { w.write("#!mod " + sec[0] + "\n"); w.write(sec[1]); }
                File to = new File(dir, sec[0] + ".sav");
                if (!tmp.renameTo(to)) { tmp.delete(); throw new IOException("cannot write " + to.getName()); }
                mods++;
            }
        } catch (Exception e) {
            GameFiles.say(a, L.t("Import failed: ", "Impor gagal: ") + e.getMessage());
            return;
        }
        GameFiles.say(a, L.t("Imported mod save data: " + mods + (mods == 1 ? " mod, " : " mods, ") + keys + (keys == 1 ? " value." : " values."),
            "Save data mod diimpor: " + mods + " mod, " + keys + " nilai."));
        if (changed != null) changed.run();
    }
}
