package com.amee.rf4s;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.DocumentsContract;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Locale;

/** Finding the game folder (or .sqsh image) and checking that it is complete. */
final class GameFiles {
    private GameFiles() { }

    static boolean hasFiles() { return Build.VERSION.SDK_INT < 30 || Environment.isExternalStorageManager(); }

    /** The chosen game source is a SquashFS image (.sqsh) instead of a folder. */
    static boolean isImage(String dir) {
        if (dir == null || dir.isEmpty()) return false;
        File f = new File(dir);
        if (f.isDirectory()) return false;
        return f.isFile() || dir.toLowerCase(Locale.ROOT).endsWith(".sqsh");
    }

    /** null when the folder or image is usable, otherwise what is wrong with it. */
    static String problem(String dir) {
        if (dir == null || dir.isEmpty())
            return L.t("Choose the folder with RF4S.exe (or a .sqsh game file) from your own copy of the game.", "Pilih folder yang berisi RF4S.exe (atau file game .sqsh) dari salinan game kamu sendiri.");
        if (!hasFiles())
            return L.t("Allow access to files so the game can read its folder.", "Izinkan akses file supaya game bisa membaca foldernya.");
        if (isImage(dir)) return imageProblem(dir);
        for (String n : new String[]{"RF4S.exe", "emotedriver.dll", "Bundle/bundleMain.mbundle", "Bundle/bundleMuteki.mbundle"})
            if (!new File(dir, n).isFile())
                return L.t(n + " is missing in ", n + " tidak ada di ") + dir + ".";
        return null;
    }

    /** Reads the SquashFS super block of a .sqsh image: magic, compression type and block size. Null when it is fine. */
    private static String imageProblem(String dir) {
        File f = new File(dir);
        if (!f.isFile())
            return L.t("The .sqsh game file was not found: ", "File game .sqsh tidak ditemukan: ") + dir;
        byte[] h = new byte[24];
        long size = f.length();
        try (InputStream i = new FileInputStream(f)) {
            int n = 0;
            while (n < h.length) { int r = i.read(h, n, h.length - n); if (r < 0) break; n += r; }
            if (n < 4 || h[0] != 'h' || h[1] != 's' || h[2] != 'q' || h[3] != 's')
                return L.t("This is not a SquashFS image (the file must start with hsqs): ", "Ini bukan image SquashFS (file harus diawali hsqs): ") + dir;
            if (n < 24) return L.t("The .sqsh file is too short to be a game image: ", "File .sqsh terlalu pendek untuk menjadi image game: ") + dir;
        } catch (IOException e) {
            return L.t("The .sqsh file cannot be read: ", "File .sqsh tidak bisa dibaca: ") + e.getMessage();
        }
        int comp = (h[20] & 0xff) | ((h[21] & 0xff) << 8);
        String cname = comp == 6 ? "zstd" : comp == 1 ? "gzip" : comp == 2 ? "lzma" : comp == 3 ? "lzo" : comp == 4 ? "xz" : comp == 5 ? "lz4" : "?";
        if (comp != 6 && comp != 1)
            return L.t("The image is compressed with " + cname + "; make it again with 'zstd' (or 'gzip') so the game can read it. ",
                "Image ini dikompresi dengan " + cname + "; buat ulang dengan 'zstd' (atau 'gzip') supaya game bisa membacanya. ") + dir;
        if (size < 4096)
            return L.t("The .sqsh file looks empty: ", "File .sqsh terlihat kosong: ") + dir;
        return null;
    }

    static int[] saveCount(Context c) {
        int n = 0;
        boolean sys = false;
        File[] fs = Settings.saveDir(c).listFiles();
        if (fs != null) for (File f : fs) if (f.length() > 0 && f.getName().matches("(?i)rf4_(s\\d\\d|sys)\\.sav")) {
            if (f.getName().toLowerCase(Locale.ROOT).contains("sys")) sys = true; else n++;
        }
        return new int[]{n, sys ? 1 : 0};
    }
    static String saveStatus(Context c) {
        int[] s = saveCount(c);
        if (s[0] > 0) return L.t("Saves loaded: " + s[0] + (s[0] == 1 ? " slot" : " slots"), "Save dimuat: " + s[0] + " slot");
        return s[1] == 1 ? L.t("No saved games yet (only game settings)", "Belum ada save (baru pengaturan game)")
            : L.t("No saves yet", "Belum ada save");
    }

    /** Opens the Android page for file access when it is still missing; true when it was missing. */
    static boolean askFiles(Activity a) {
        if (hasFiles()) return false;
        Ui.dialog(a, L.t("Access to files", "Akses ke file"),
            L.t("The game reads its files straight from the folder you choose, so Android has to allow file access for this app.",
                "Game membaca file langsung dari folder yang kamu pilih, jadi Android perlu memberi izin akses file ke aplikasi ini."),
            L.t("Open settings", "Buka pengaturan"),
            () -> a.startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:" + a.getPackageName()))),
            L.t("Cancel", "Batal"), null);
        return true;
    }

    static void say(Activity a, String s) {
        Ui.dialog(a, null, s, L.t("OK", "Oke"), null, null, null);
    }

    static String realPath(Uri tree) {
        if (!"com.android.externalstorage.documents".equals(tree.getAuthority())) return null;
        return docPath(DocumentsContract.getTreeDocumentId(tree));
    }

    /** Real path of a single file picked with ACTION_OPEN_DOCUMENT (the same storage provider as folders). */
    static String realFile(Uri doc) {
        if (!"com.android.externalstorage.documents".equals(doc.getAuthority())) return null;
        return docPath(DocumentsContract.getDocumentId(doc));
    }

    private static String docPath(String id) {
        String[] p = id.split(":", 2);
        String home = Environment.getExternalStorageDirectory().getPath();
        String base = p[0].equals("primary") ? home : p[0].equals("home") ? home + "/Documents" : "/storage/" + p[0];
        return p.length > 1 && !p[1].isEmpty() ? base + "/" + p[1] : base;
    }
}
