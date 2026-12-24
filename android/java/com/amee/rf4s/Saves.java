package com.amee.rf4s;

import android.app.Activity;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * Importing and exporting the save files. The game keeps one file per save slot (rf4_s00.sav, rf4_s01.sav, ...) and
 * one system file (rf4_sys.sav), so several slots can be imported together: a zip holding those files, or several
 * .sav files picked at once in the file picker. Export writes every slot file and the system file into one zip.
 */
final class Saves {
    static final int REQ_IMPORT = 2, REQ_EXPORT = 3;
    private static final String SAVE_NAME = "(?i)rf4_(s\\d\\d|sys)\\.sav";
    private static final long MAX_ONE = 64L << 20;

    private Saves() { }

    static void pickImport(Activity a) {
        a.startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
            .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true), REQ_IMPORT);
    }
    static void pickExport(Activity a) {
        a.startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType("application/zip").putExtra(Intent.EXTRA_TITLE, "rf4s-saves.zip"), REQ_EXPORT);
    }

    static boolean handleResult(Activity a, int req, int res, Intent d, Runnable changed) {
        return handleResult(a, req, res, d, changed, null);
    }

    /**
     * true when this result belonged to the saves pickers (cancelled included). changed runs after the files were
     * imported; when restart is given the "imported" message asks to restart the game (in-game import).
     */
    static boolean handleResult(Activity a, int req, int res, Intent d, Runnable changed, Runnable restart) {
        if (req != REQ_IMPORT && req != REQ_EXPORT) return false;
        if (res != Activity.RESULT_OK || d == null) return true;
        if (req == REQ_EXPORT) {
            if (d.getData() != null) exportSaves(a, d.getData());
            return true;
        }
        List<Uri> uris = new ArrayList<>();
        if (d.getClipData() != null) for (int i = 0; i < d.getClipData().getItemCount(); i++) uris.add(d.getClipData().getItemAt(i).getUri());
        else if (d.getData() != null) uris.add(d.getData());
        if (!uris.isEmpty()) importSaves(a, uris, changed, restart);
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
        if (p == null) return "";
        int sl = p.lastIndexOf('/');
        return sl >= 0 ? p.substring(sl + 1) : p;
    }

    /** Reads the chosen zips (every rf4_*.sav inside) and chosen .sav files into a temp folder, then asks to import them. */
    private static void importSaves(Activity a, List<Uri> uris, Runnable changed, Runnable restart) {
        List<String> names = new ArrayList<>();
        File tmp = new File(a.getCacheDir(), "import");
        Mods.deleteTree(tmp);
        tmp.mkdirs();
        try {
            for (Uri u : uris) {
                String label = displayName(a, u).toLowerCase(Locale.ROOT);
                if (label.endsWith(".zip")) {
                    try (ZipInputStream z = new ZipInputStream(new BufferedInputStream(a.getContentResolver().openInputStream(u)))) {
                        for (ZipEntry e; (e = z.getNextEntry()) != null; ) {
                            String n = e.getName().replace('\\', '/');
                            n = n.substring(n.lastIndexOf('/') + 1).toLowerCase(Locale.ROOT);
                            if (e.isDirectory() || !n.matches(SAVE_NAME)) continue;
                            saveTo(z, new File(tmp, n));
                            if (!names.contains(n)) names.add(n);
                        }
                    }
                } else if (label.matches(SAVE_NAME)) {
                    try (InputStream i = a.getContentResolver().openInputStream(u)) {
                        if (i == null) throw new IOException("cannot read " + label);
                        saveTo(i, new File(tmp, label));
                    }
                    if (!names.contains(label)) names.add(label);
                }
            }
        } catch (Exception e) {
            GameFiles.say(a, L.t("The save files could not be read: ", "File save tidak bisa dibaca: ") + e.getMessage());
            return;
        }
        if (names.isEmpty()) {
            GameFiles.say(a, L.t("No Rune Factory 4 Special saves were found. Pick a zip that holds them or .sav files named like rf4_s00.sav and rf4_sys.sav (one file per save slot).",
                "Tidak ada save Rune Factory 4 Special yang ditemukan. Pilih zip yang berisi save atau file .sav bernama seperti rf4_s00.sav dan rf4_sys.sav (satu file per slot save)."));
            return;
        }
        Ui.dialog(a, L.t("Import saves", "Impor save"),
            L.t("Import ", "Impor ") + String.join(", ", names) + L.t("? Saves with the same name are replaced, and the old ones are kept as .bak files. Other slots are left alone.",
                "? Save dengan nama sama akan diganti, dan yang lama disimpan sebagai file .bak. Slot lain tidak diubah."),
            L.t("Import", "Impor"), () -> {
                File dir = Settings.saveDir(a);
                try {
                    for (String n : names) {
                        File to = new File(dir, n);
                        if (to.exists()) {
                            File bak = new File(dir, n + ".bak");
                            bak.delete();
                            if (!to.renameTo(bak)) throw new IOException("could not back up " + n);
                        }
                        try (InputStream i = new FileInputStream(new File(tmp, n)); OutputStream o = new FileOutputStream(to)) { copy(i, o); }
                    }
                    if (changed != null) changed.run();
                    String msg = L.t("Imported ", "Berhasil impor ") + names.size() + L.t(names.size() == 1 ? " file." : " files.", " file.");
                    if (restart != null) {
                        Ui.dialog(a, L.t("Restart the game?", "Mulai ulang game?"),
                            msg + "\n\n" + L.t("The game reads its saves at start. Restart now to see the imported saves?", "Game membaca save saat mulai. Mulai ulang sekarang untuk melihat save hasil impor?"),
                            L.t("Restart now", "Mulai ulang"), restart,
                            L.t("Later", "Nanti"), null);
                    } else {
                        GameFiles.say(a, msg);
                    }
                } catch (IOException e) {
                    GameFiles.say(a, L.t("Import failed: ", "Impor gagal: ") + e.getMessage());
                }
            }, L.t("Cancel", "Batal"), null);
    }

    private static void saveTo(InputStream i, File to) throws IOException {
        long total = 0;
        try (OutputStream o = new FileOutputStream(to)) {
            byte[] b = new byte[65536];
            for (int k; (k = i.read(b)) > 0; ) {
                total += k;
                if (total > MAX_ONE) throw new IOException(to.getName() + " is too large to be a save");
                o.write(b, 0, k);
            }
        }
    }

    /** Every slot file and the system file into one zip. */
    private static void exportSaves(Activity a, Uri u) {
        int n = 0;
        File[] fs = Settings.saveDir(a).listFiles();
        try (ZipOutputStream z = new ZipOutputStream(new BufferedOutputStream(a.getContentResolver().openOutputStream(u)))) {
            if (fs != null) for (File f : fs) if (f.getName().matches(SAVE_NAME)) {
                z.putNextEntry(new ZipEntry(f.getName()));
                try (InputStream i = new FileInputStream(f)) { copy(i, z); }
                z.closeEntry();
                n++;
            }
        } catch (Exception e) {
            GameFiles.say(a, L.t("Export failed: ", "Ekspor gagal: ") + e.getMessage());
            return;
        }
        GameFiles.say(a, n == 0 ? L.t("There are no saves yet, so the zip is empty.", "Belum ada save, jadi zip-nya kosong.")
            : L.t("Exported ", "Berhasil ekspor ") + n + L.t(n == 1 ? " file (every save slot and the system file)." : " files (every save slot and the system file).", " file (semua slot save dan file sistem)."));
    }
    private static void copy(InputStream i, OutputStream o) throws IOException {
        byte[] b = new byte[65536];
        for (int k; (k = i.read(b)) > 0; ) o.write(b, 0, k);
    }
}
