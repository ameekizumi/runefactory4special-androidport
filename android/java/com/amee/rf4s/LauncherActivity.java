package com.amee.rf4s;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.DocumentsContract;
import android.view.Gravity;
import android.view.KeyEvent;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.*;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

public final class LauncherActivity extends Activity {
    private static final int PICK_GAME = 1, IMPORT_SAVE = 2, EXPORT_SAVE = 3;
    private static final String SAVE_NAME = "(?i)rf4_(s\\d\\d|sys)\\.sav";
    private Settings set;
    private TextView status, gameCheck, saveCheck;
    private Button start, layout, touch, second, theme, cheats;
    private ScrollView main;
    private boolean onCheats;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        set = new Settings(this);
        Ui.apply(set);
        Ui.window(this);
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        int p = Ui.dp(this, 28);
        l.setPadding(p, p, p, p);
        l.addView(Ui.text(this, "Rune Factory 4 Special", 28, Ui.TEXT));
        l.addView(gameCheck = check());
        l.addView(status = Ui.text(this, "", 14, Ui.DIM));
        status.setPadding(Ui.dp(this, 30), 0, 0, 0);
        l.addView(saveCheck = check());
        l.addView(start = Ui.button(this, "Start game", true, v -> startGame()));
        l.addView(Ui.button(this, "Choose the PC game folder", false, v -> pickGame()));
        l.addView(layout = Ui.button(this, "", false, v -> {
            set.set("layout", set.layout().equals("xbox") ? "nintendo" : "xbox");
            refresh();
        }));
        l.addView(touch = Ui.button(this, "", false, v -> {
            set.set("touch", set.touch().equals("auto") ? "on" : set.touch().equals("on") ? "off" : "auto");
            refresh();
        }));
        l.addView(second = Ui.button(this, "", false, v -> {
            set.set("second", set.second() ? "off" : "on");
            refresh();
        }));
        l.addView(theme = Ui.button(this, "", false, v -> Theme.pick(this, set, this::recreate)));
        l.addView(cheats = Ui.button(this, "", false, v -> openCheats()));
        l.addView(Ui.button(this, "Import saves from a zip", false, v ->
            startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), IMPORT_SAVE)));
        l.addView(Ui.button(this, "Export saves to a zip", false, v ->
            startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/zip").putExtra(Intent.EXTRA_TITLE, "rf4s-saves.zip"), EXPORT_SAVE)));
        setContentView(main = page(l));
        start.requestFocus();
    }
    private ScrollView page(LinearLayout l) {
        ScrollView s = new ScrollView(this);
        FrameLayout f = new FrameLayout(this);
        f.addView(l, new FrameLayout.LayoutParams(Math.min(Ui.dp(this, 620), getResources().getDisplayMetrics().widthPixels), -2, Gravity.CENTER_HORIZONTAL));
        s.addView(f);
        return s;
    }
    private void openCheats() {
        onCheats = true;
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        int p = Ui.dp(this, 28);
        l.setPadding(p, p, p, p);
        l.addView(Ui.text(this, "Cheats", 28, Ui.TEXT));
        Button done = Ui.button(this, "Done", true, v -> closeCheats());
        l.addView(done);
        l.addView(Ui.button(this, "Turn all cheats off", false, v -> { Cheats.clear(set); openCheats(); }));
        Cheats.fill(this, l, set);
        setContentView(page(l));
        done.requestFocus();
    }
    private void closeCheats() {
        onCheats = false;
        setContentView(main);
        refresh();
        cheats.requestFocus();
    }
    @Override public void onBackPressed() { if (onCheats) closeCheats(); else super.onBackPressed(); }
    @Override protected void onResume() { super.onResume(); set.load(); refresh(); }

    private TextView check() {
        TextView t = Ui.text(this, "", 17, Ui.TEXT);
        t.setPadding(0, Ui.dp(this, 10), 0, Ui.dp(this, 2));
        return t;
    }
    private static void mark(TextView t, boolean ok, String s) {
        android.text.SpannableString x = new android.text.SpannableString((ok ? "\u2714" : "\u25CB") + "  " + s);
        x.setSpan(new android.text.style.ForegroundColorSpan(ok ? Ui.OK : Ui.DIM), 0, 1, 0);
        t.setText(x);
    }

    private static boolean hasFiles() { return Build.VERSION.SDK_INT < 30 || Environment.isExternalStorageManager(); }

    /** null when the folder is usable, otherwise what is wrong with it */
    private String problem(String dir) {
        if (dir.isEmpty()) return "Choose the folder with RF4S.exe from your Steam copy of the game.";
        if (!hasFiles()) return "Allow access to files so the game can read its folder.";
        for (String n : new String[]{"RF4S.exe", "emotedriver.dll", "Bundle/bundleMain.mbundle", "Bundle/bundleMuteki.mbundle"})
            if (!new File(dir, n).isFile()) return n + " is missing in " + dir + ".";
        return null;
    }
    private void refresh() {
        String e = problem(set.game());
        mark(gameCheck, e == null, e == null ? "Game folder loaded" : "Game folder not loaded");
        status.setText(e != null ? e : set.game());
        int n = 0;
        boolean sys = false;
        File[] fs = Settings.saveDir(this).listFiles();
        if (fs != null) for (File f : fs) if (f.length() > 0 && f.getName().matches(SAVE_NAME)) { if (f.getName().toLowerCase(Locale.ROOT).contains("sys")) sys = true; else n++; }
        mark(saveCheck, n > 0, n > 0 ? "Saves loaded: " + n + (n == 1 ? " slot" : " slots") : sys ? "No saved games yet (only game settings)" : "No saves yet");
        start.setAlpha(e == null ? 1 : 0.5f);
        layout.setText("Button layout: " + (set.layout().equals("xbox") ? "Xbox" : "Nintendo"));
        touch.setText("Touch buttons: " + (set.touch().equals("auto") ? "Only without a gamepad" : set.touch().equals("on") ? "Always" : "Never"));
        int on = Cheats.count(set);
        cheats.setText("Cheats: " + (on == 0 ? "Off" : on + " on"));
        second.setText("Second screen: " + (set.second() ? "On" : "Off") + (SecondScreen.find(this, getWindowManager().getDefaultDisplay()) == null ? " (no second display found)" : ""));
        theme.setText("Theme color: " + Theme.label(set));
    }
    private boolean askFiles() {
        if (hasFiles()) return false;
        new AlertDialog.Builder(this).setTitle("Access to files")
            .setMessage("The game reads its files straight from the folder you choose, so Android has to allow file access for this app.")
            .setPositiveButton("Open settings", (d, w) ->
                startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:" + getPackageName()))))
            .setNegativeButton("Cancel", null).show();
        return true;
    }
    private void pickGame() { if (!askFiles()) startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), PICK_GAME); }
    private void startGame() {
        if (problem(set.game()) == null) startActivity(new Intent(this, GameActivity.class));
        else pickGame();
    }

    @Override protected void onActivityResult(int req, int res, Intent d) {
        super.onActivityResult(req, res, d);
        if (res != RESULT_OK || d == null || d.getData() == null) return;
        Uri u = d.getData();
        if (req == IMPORT_SAVE) { importSaves(u); return; }
        if (req == EXPORT_SAVE) { exportSaves(u); return; }
        String path = realPath(u);
        if (path == null) { say("This folder is not on the device or its memory card."); return; }
        if (!new File(path, "RF4S.exe").isFile()) {  // choosing the folder above the game is an easy mistake
            File[] sub = new File(path).listFiles();
            if (sub != null) for (File f : sub) if (new File(f, "RF4S.exe").isFile()) { path = f.getPath(); break; }
        }
        String e = problem(path);
        if (e != null) { say(e); return; }
        set.set("game", path);
        refresh();
    }
    private static String realPath(Uri tree) {
        if (!"com.android.externalstorage.documents".equals(tree.getAuthority())) return null;
        String[] id = DocumentsContract.getTreeDocumentId(tree).split(":", 2);
        String home = Environment.getExternalStorageDirectory().getPath();
        String base = id[0].equals("primary") ? home : id[0].equals("home") ? home + "/Documents" : "/storage/" + id[0];
        return id.length > 1 && !id[1].isEmpty() ? base + "/" + id[1] : base;
    }
    private void say(String s) { new AlertDialog.Builder(this).setMessage(s).setPositiveButton("OK", null).show(); }

    private void importSaves(Uri u) {
        List<String> names = new ArrayList<>();
        File tmp = new File(getCacheDir(), "import");
        tmp.mkdirs();
        try (ZipInputStream z = new ZipInputStream(new BufferedInputStream(getContentResolver().openInputStream(u)))) {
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
        } catch (Exception e) { say("The zip could not be read: " + e.getMessage()); return; }
        if (names.isEmpty()) { say("No Rune Factory 4 Special saves were found in this zip. They are named like rf4_s00.sav and rf4_sys.sav."); return; }
        new AlertDialog.Builder(this).setTitle("Import saves")
            .setMessage("Import " + String.join(", ", names) + "? Saves with the same name are replaced, and the old ones are kept as .bak files.")
            .setPositiveButton("Import", (d, w) -> {
                File dir = Settings.saveDir(this);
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
                    refresh();
                    say("Imported " + names.size() + (names.size() == 1 ? " file." : " files."));
                } catch (IOException e) { say("Import failed: " + e.getMessage()); }
            }).setNegativeButton("Cancel", null).show();
    }
    private void exportSaves(Uri u) {
        int n = 0;
        File[] fs = Settings.saveDir(this).listFiles();
        try (ZipOutputStream z = new ZipOutputStream(new BufferedOutputStream(getContentResolver().openOutputStream(u)))) {
            if (fs != null) for (File f : fs) if (f.getName().matches(SAVE_NAME)) {
                z.putNextEntry(new ZipEntry(f.getName()));
                try (InputStream i = new FileInputStream(f)) { copy(i, z); }
                z.closeEntry();
                n++;
            }
        } catch (Exception e) { say("Export failed: " + e.getMessage()); return; }
        say(n == 0 ? "There are no saves yet, so the zip is empty." : "Exported " + n + (n == 1 ? " file." : " files."));
    }
    private static void copy(InputStream i, OutputStream o) throws IOException {
        byte[] b = new byte[65536];
        for (int k; (k = i.read(b)) > 0; ) o.write(b, 0, k);
    }

    @Override public boolean dispatchKeyEvent(KeyEvent e) {  // gamepad A presses the focused button, B leaves the cheats
        if (onCheats && e.getKeyCode() == KeyEvent.KEYCODE_BUTTON_B) {
            if (e.getAction() == KeyEvent.ACTION_UP) closeCheats();
            return true;
        }
        if (e.getKeyCode() == KeyEvent.KEYCODE_BUTTON_A) e = new KeyEvent(e.getAction(), KeyEvent.KEYCODE_DPAD_CENTER);
        return super.dispatchKeyEvent(e);
    }
}
