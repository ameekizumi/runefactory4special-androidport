package com.amee.rf4s;

import android.app.Activity;
import android.content.Intent;
import android.os.Environment;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Reader;
import java.io.Writer;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.Properties;

/**
 * Exporting and importing the app settings (button layout, control positions, screen boxes, theme, second screen,
 * language, ...) as a small text file in Download, so they can be restored after a reinstall or copied to another
 * device. The game source (the folder or .sqsh path) is left out because it differs per device.
 */
final class SettingsBackup {
    static final int REQ_PICK = 8;
    private SettingsBackup() { }

    private static File settingsFile(Activity a) { return new File(a.getFilesDir(), "settings.txt"); }

    static void exportNow(Activity a) {
        Properties p = new Properties();
        try (InputStream i = new FileInputStream(settingsFile(a))) { p.load(i); } catch (IOException e) {
            GameFiles.say(a, L.t("There are no app settings to export yet.", "Belum ada setelan aplikasi untuk diekspor."));
            return;
        }
        p.remove("game");  // the game folder / image path belongs to this device
        String name = "rf4s-settings-" + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new Date()) + ".txt";
        File out = new File(new File(Environment.getExternalStorageDirectory(), "Download"), name);
        try (Writer w = new OutputStreamWriter(new FileOutputStream(out), "UTF-8")) { p.store(w, "Rune Factory 4S app settings"); } catch (IOException e) {
            GameFiles.say(a, L.t("Export failed: ", "Ekspor gagal: ") + e.getMessage());
            return;
        }
        GameFiles.say(a, L.t("App settings saved to\n", "Setelan aplikasi tersimpan di\n") + out.getAbsolutePath());
    }

    static void pickImport(Activity a) {
        a.startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), REQ_PICK);
    }

    /** true when this result belonged to the settings picker (cancelled included). changed runs after a good import. */
    static boolean handleResult(Activity a, int req, int res, Intent d, Runnable changed) {
        if (req != REQ_PICK) return false;
        if (res != Activity.RESULT_OK || d == null || d.getData() == null) return true;
        Properties in = new Properties();
        try (InputStream i = a.getContentResolver().openInputStream(d.getData())) {
            if (i == null) throw new IOException("cannot read the file");
            in.load(new InputStreamReader(i, "UTF-8"));
        } catch (Exception e) {
            GameFiles.say(a, L.t("Import failed: ", "Impor gagal: ") + e.getMessage());
            return true;
        }
        Properties cur = new Properties();
        try (InputStream i = new FileInputStream(settingsFile(a))) { cur.load(i); } catch (IOException ignored) { }
        int n = 0;
        for (String k : in.stringPropertyNames()) {
            if (k.isEmpty() || k.equals("game")) continue;
            cur.setProperty(k, in.getProperty(k));
            n++;
        }
        if (n == 0) {
            GameFiles.say(a, L.t("That file does not contain app settings.", "File itu tidak berisi setelan aplikasi."));
            return true;
        }
        File tmp = new File(a.getFilesDir(), "settings.txt.tmp");
        try (Writer w = new OutputStreamWriter(new FileOutputStream(tmp), "UTF-8")) { cur.store(w, null); } catch (IOException e) {
            GameFiles.say(a, L.t("Import failed: ", "Impor gagal: ") + e.getMessage());
            return true;
        }
        if (!tmp.renameTo(settingsFile(a))) {
            GameFiles.say(a, L.t("Import failed: ", "Impor gagal: ") + "cannot replace settings.txt");
            return true;
        }
        if (changed != null) changed.run();
        return true;
    }
}
