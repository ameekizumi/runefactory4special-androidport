package com.amee.rf4s;

import android.app.Activity;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;
import java.io.IOException;
import java.io.InputStream;
import java.util.function.BiConsumer;

/** Picks a mod .zip file (Nexus Mods, a translation, ...) and installs it through {@link Mods}. */
final class ModInstall {
    static final int REQ_PICK = 7;
    private ModInstall() { }

    static void pick(Activity a) {
        a.startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), REQ_PICK);
    }

    /**
     * true when this result belonged to the mod picker (cancelled included). The zip is unpacked on a worker thread;
     * done.accept(ok, message) is called on the UI thread with the result text.
     */
    static boolean handleResult(Activity a, int req, int res, Intent d, BiConsumer<Boolean, String> done) {
        if (req != REQ_PICK) return false;
        if (res != Activity.RESULT_OK || d == null || d.getData() == null) return true;
        final Uri u = d.getData();
        final String name = displayName(a, u);
        new Thread(() -> {
            boolean ok = false;
            String msg;
            try (InputStream in = a.getContentResolver().openInputStream(u)) {
                if (in == null) throw new IOException("cannot read the file");
                String[] r = Mods.install(a, in, name);
                ok = true;
                msg = L.t("Mod installed: ", "Mod terpasang: ") + r[1] + " (" + (r.length > 3 && !r[3].isEmpty() ? L.t(r[3] + (r[3].equals("1") ? " code patch)" : " code patches)"), r[3] + " patch kode)") : r[2] + L.t(" files)", " file)"));
            } catch (Exception e) {
                msg = L.t("Install failed: ", "Pemasangan gagal: ") + e.getMessage();
            }
            final boolean fok = ok;
            final String fmsg = msg;
            a.runOnUiThread(() -> done.accept(fok, fmsg));
        }, "mod-install").start();
        return true;
    }

    private static String displayName(Activity a, Uri u) {
        try (Cursor c = a.getContentResolver().query(u, null, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (i >= 0) { String n = c.getString(i); if (n != null && !n.isEmpty()) return n; }
            }
        } catch (Exception ignored) { }
        String p = u.getLastPathSegment();
        if (p == null) return "Mod";
        int sl = p.lastIndexOf('/');
        return sl >= 0 ? p.substring(sl + 1) : p;
    }
}
