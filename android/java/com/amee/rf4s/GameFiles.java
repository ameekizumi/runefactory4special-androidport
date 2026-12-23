package com.amee.rf4s;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.DocumentsContract;
import java.io.File;
import java.util.Locale;

/** Finding the game folder and checking that it is complete. */
final class GameFiles {
    private GameFiles() { }

    static boolean hasFiles() { return Build.VERSION.SDK_INT < 30 || Environment.isExternalStorageManager(); }

    /** null when the folder is usable, otherwise what is wrong with it. */
    static String problem(String dir) {
        if (dir == null || dir.isEmpty())
            return L.t("Choose the folder with RF4S.exe from your Steam copy of the game.", "Pilih folder yang berisi RF4S.exe dari salinan game Steam kamu.");
        if (!hasFiles())
            return L.t("Allow access to files so the game can read its folder.", "Izinkan akses file supaya game bisa membaca foldernya.");
        for (String n : new String[]{"RF4S.exe", "emotedriver.dll", "Bundle/bundleMain.mbundle", "Bundle/bundleMuteki.mbundle"})
            if (!new File(dir, n).isFile())
                return L.t(n + " is missing in ", n + " tidak ada di ") + dir + ".";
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
        new AlertDialog.Builder(a)
            .setTitle(L.t("Access to files", "Akses ke file"))
            .setMessage(L.t("The game reads its files straight from the folder you choose, so Android has to allow file access for this app.",
                "Game membaca file langsung dari folder yang kamu pilih, jadi Android perlu memberi izin akses file ke aplikasi ini."))
            .setPositiveButton(L.t("Open settings", "Buka pengaturan"), (d, w) ->
                a.startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:" + a.getPackageName()))))
            .setNegativeButton(L.t("Cancel", "Batal"), null)
            .show();
        return true;
    }

    static void say(Activity a, String s) {
        new AlertDialog.Builder(a).setMessage(s).setPositiveButton(L.t("OK", "Oke"), null).show();
    }

    static String realPath(Uri tree) {
        if (!"com.android.externalstorage.documents".equals(tree.getAuthority())) return null;
        String[] id = DocumentsContract.getTreeDocumentId(tree).split(":", 2);
        String home = Environment.getExternalStorageDirectory().getPath();
        String base = id[0].equals("primary") ? home : id[0].equals("home") ? home + "/Documents" : "/storage/" + id[0];
        return id.length > 1 && !id[1].isEmpty() ? base + "/" + id[1] : base;
    }
}
