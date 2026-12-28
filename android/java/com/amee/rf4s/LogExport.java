package com.amee.rf4s;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Environment;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Saves the game log (log.txt with the performance, .sqsh image and lifecycle lines, plus the previous run's
 * log.txt.old) where the player can find it: straight into the Download folder. If that folder cannot be written,
 * the Android "save as" picker is used instead.
 */
final class LogExport {
    static final int REQ_EXPORT = 4;
    private LogExport() { }

    /** Saves into Download/rf4s-log-<date>.txt and shows the full path; falls back to the picker when that fails. */
    static void exportNow(Activity a) {
        String name = "rf4s-log-" + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new Date()) + ".txt";
        File out = new File(new File(Environment.getExternalStorageDirectory(), "Download"), name);
        try (OutputStream o = new FileOutputStream(out)) {
            writeTo(a, o);
        } catch (Exception e) {
            pick(a);
            return;
        }
        GameFiles.say(a, L.t("Log saved to\n", "Log tersimpan di\n") + out.getAbsolutePath());
    }

    /** The Android "save as" picker, used when the Download folder is not writable. */
    static void pick(Activity a) {
        String name = "rf4s-log-" + new SimpleDateFormat("yyyyMMdd-HHmm", Locale.ROOT).format(new Date()) + ".txt";
        a.startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType("text/plain").putExtra(Intent.EXTRA_TITLE, name), REQ_EXPORT);
    }

    /** true when this result belonged to the log export picker (also when the player cancelled). */
    static boolean handleResult(Activity a, int req, int res, Intent d) {
        if (req != REQ_EXPORT) return false;
        if (res != Activity.RESULT_OK || d == null || d.getData() == null) return true;
        Uri u = d.getData();
        try (OutputStream o = a.getContentResolver().openOutputStream(u)) {
            if (o == null) throw new IOException("cannot open the chosen file");
            writeTo(a, o);
        } catch (Exception e) {
            GameFiles.say(a, L.t("Export failed: ", "Ekspor gagal: ") + e.getMessage());
            return true;
        }
        GameFiles.say(a, L.t("Log saved.", "Log tersimpan."));
        return true;
    }

    /** Writes log.txt and, after a separator, the previous run (log.txt.old), then the separate code-trace.txt in its own marked section. */
    private static void writeTo(Activity a, OutputStream o) throws IOException {
        File dir = a.getExternalFilesDir(null);
        File log = new File(dir, "log.txt"), old = new File(dir, "log.txt.old");
        int n = 0;
        byte[] b = new byte[65536];
        if (log.isFile()) {
            try (InputStream i = new FileInputStream(log)) { for (int k; (k = i.read(b)) > 0; ) o.write(b, 0, k); }
            n++;
        }
        if (old.isFile()) {
            o.write("\n\n===== previous run (log.txt.old) =====\n".getBytes("UTF-8"));
            try (InputStream i = new FileInputStream(old)) { for (int k; (k = i.read(b)) > 0; ) o.write(b, 0, k); }
            n++;
        }
        File trace = new File(dir, "code-trace.txt");
        if (trace.isFile()) {
            o.write("\n\n===== CODE TRACE (separate file code-trace.txt; lines starting with ## are header, <rva> <hits> <pct> <func>+<off> is executed game code) =====\n".getBytes("UTF-8"));
            try (InputStream i = new FileInputStream(trace)) { for (int k; (k = i.read(b)) > 0; ) o.write(b, 0, k); }
            n++;
        }
        if (n == 0) o.write("(no log file yet)\n".getBytes("UTF-8"));
        o.flush();
    }
}
