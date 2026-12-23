package com.amee.rf4s;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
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

/** Importing and exporting the save files through a zip the player picks. */
final class Saves {
    static final int REQ_IMPORT = 2, REQ_EXPORT = 3;
    private static final String SAVE_NAME = "(?i)rf4_(s\\d\\d|sys)\\.sav";

    private Saves() { }

    static void pickImport(Activity a) {
        a.startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), REQ_IMPORT);
    }
    static void pickExport(Activity a) {
        a.startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType("application/zip").putExtra(Intent.EXTRA_TITLE, "rf4s-saves.zip"), REQ_EXPORT);
    }
    static boolean handleResult(Activity a, int req, int res, Intent d, Runnable changed) {
        if (res != Activity.RESULT_OK || d == null || d.getData() == null) return false;
        if (req == REQ_IMPORT) { importSaves(a, d.getData(), changed); return true; }
        if (req == REQ_EXPORT) { exportSaves(a, d.getData()); return true; }
        return false;
    }

    private static void importSaves(Activity a, Uri u, Runnable changed) {
        List<String> names = new ArrayList<>();
        File tmp = new File(a.getCacheDir(), "import");
        tmp.mkdirs();
        try (ZipInputStream z = new ZipInputStream(new BufferedInputStream(a.getContentResolver().openInputStream(u)))) {
            for (ZipEntry e; (e = z.getNextEntry()) != null; ) {
                String n = e.getName().replace('\\', '/');
                n = n.substring(n.lastIndexOf('/') + 1).toLowerCase(Locale.ROOT);
                if (e.isDirectory() || !n.matches(SAVE_NAME)) continue;
                long total = 0;
                try (OutputStream o = new FileOutputStream(new File(tmp, n))) {
                    byte[] b = new byte[65536];
                    for (int k; (k = z.read(b)) > 0; ) {
                        total += k;
                        if (total > 64 << 20) throw new IOException(n + " is too large to be a save");
                        o.write(b, 0, k);
                    }
                }
                if (!names.contains(n)) names.add(n);
            }
        } catch (Exception e) {
            GameFiles.say(a, L.t("The zip could not be read: ", "Zip tidak bisa dibaca: ") + e.getMessage());
            return;
        }
        if (names.isEmpty()) {
            GameFiles.say(a, L.t("No Rune Factory 4 Special saves were found in this zip. They are named like rf4_s00.sav and rf4_sys.sav.",
                "Tidak ada save Rune Factory 4 Special di zip ini. Namanya seperti rf4_s00.sav dan rf4_sys.sav."));
            return;
        }
        new AlertDialog.Builder(a)
            .setTitle(L.t("Import saves", "Impor save"))
            .setMessage(L.t("Import ", "Impor ") + String.join(", ", names) + L.t("? Saves with the same name are replaced, and the old ones are kept as .bak files.",
                "? Save dengan nama sama akan diganti, dan yang lama disimpan sebagai file .bak."))
            .setPositiveButton(L.t("Import", "Impor"), (d, w) -> {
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
                    GameFiles.say(a, L.t("Imported ", "Berhasil impor ") + names.size() + L.t(names.size() == 1 ? " file." : " files.", " file."));
                } catch (IOException e) {
                    GameFiles.say(a, L.t("Import failed: ", "Impor gagal: ") + e.getMessage());
                }
            })
            .setNegativeButton(L.t("Cancel", "Batal"), null)
            .show();
    }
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
            : L.t("Exported ", "Berhasil ekspor ") + n + L.t(n == 1 ? " file." : " files.", " file."));
    }
    private static void copy(InputStream i, OutputStream o) throws IOException {
        byte[] b = new byte[65536];
        for (int k; (k = i.read(b)) > 0; ) o.write(b, 0, k);
    }
}
