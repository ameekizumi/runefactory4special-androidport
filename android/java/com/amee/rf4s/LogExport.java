package com.amee.rf4s;

import android.app.Activity;
import android.content.Intent;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Saves the game log (log.txt, including the performance and .sqsh image lines, plus the previous run's log.txt.old). */
final class LogExport {
    static final int REQ_EXPORT = 4;
    private LogExport() { }

    static void pick(Activity a) {
        String name = "rf4s-log-" + new SimpleDateFormat("yyyyMMdd-HHmm", Locale.ROOT).format(new Date()) + ".txt";
        a.startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType("text/plain").putExtra(Intent.EXTRA_TITLE, name), REQ_EXPORT);
    }

    /** true when this result belonged to the log export (also when the player cancelled). */
    static boolean handleResult(Activity a, int req, int res, Intent d) {
        if (req != REQ_EXPORT) return false;
        if (res != Activity.RESULT_OK || d == null || d.getData() == null) return true;
        File dir = a.getExternalFilesDir(null);
        File log = new File(dir, "log.txt"), old = new File(dir, "log.txt.old");
        int n = 0;
        try (OutputStream o = a.getContentResolver().openOutputStream(d.getData())) {
            if (o == null) throw new IOException("cannot open the chosen file");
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
            if (n == 0) o.write("(no log file yet)\n".getBytes("UTF-8"));
            o.flush();
        } catch (Exception e) {
            GameFiles.say(a, L.t("Export failed: ", "Ekspor gagal: ") + e.getMessage());
            return true;
        }
        GameFiles.say(a, L.t("Log exported (" + n + (n == 1 ? " file)." : " files)."), "Log berhasil diekspor (" + n + " file)."));
        return true;
    }
}
