package com.amee.rf4s;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.KeyEvent;
import java.io.File;

/**
 * The start screen. When the game folder is already known the app goes straight to the game instead; this screen only
 * shows for the first setup (and for a folder that is not complete any more).
 */
public final class LauncherActivity extends Activity implements SettingsUi.Host {
    private static final int PICK_GAME = 1;
    private static final int PICK_IMAGE = 5;
    /** Set when the running game asked for a restart: the fresh game is started from here, in its own new process. */
    static final String EXTRA_RESTART = "restart";
    private Settings set;
    private SettingsUi ui;
    private boolean restarting;

    @Override protected void onCreate(Bundle b) {
        CrashLog.install(this);
        super.onCreate(b);
        if (getIntent() != null && getIntent().getBooleanExtra(EXTRA_RESTART, false)) { restartIntoGame(); return; }
        set = new Settings(this);
        Ui.apply(set);
        L.apply(set);
        Ui.window(this);
        applyOrientation();
        if (GameFiles.problem(set.game()) == null) {  // the game is ready: no start screen, straight into the game
            startGame();
            return;
        }
        ui = new SettingsUi(this, set, this);
        setContentView(ui.root());
    }
    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (intent != null && intent.getBooleanExtra(EXTRA_RESTART, false)) restartIntoGame();
    }
    /** A short black screen, then the game starts again with the new settings (new process, so nothing of the old game is left). */
    private void restartIntoGame() {
        if (restarting) return;
        restarting = true;
        ui = null;
        try {
            getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0xff000000));
        } catch (Throwable t) { Perf.log(this, "perf: restart screen: " + t); }
        // Wait until the old game process (:game) is really gone, so the new game starts in a fresh process.
        // Starting it while the old one is still being torn down left two SDL games in one process (crash).
        final android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
        final long deadline = SystemClock.uptimeMillis() + 2500;
        h.postDelayed(new Runnable() {
            @Override public void run() {
                if (isFinishing()) return;
                if (gameProcessAlive() && SystemClock.uptimeMillis() < deadline) { h.postDelayed(this, 60); return; }
                try {
                    startActivity(new Intent(LauncherActivity.this, GameActivity.class));
                } catch (Throwable t) {
                    Perf.log(LauncherActivity.this, "perf: restart startActivity: " + t);
                }
                finish();
            }
        }, 250);
    }
    /** true while a process named <package>:game of this app is still running. */
    private boolean gameProcessAlive() {
        try {
            android.app.ActivityManager am = (android.app.ActivityManager) getSystemService(ACTIVITY_SERVICE);
            if (am == null) return false;
            String name = getPackageName() + ":game";
            for (android.app.ActivityManager.RunningAppProcessInfo p : am.getRunningAppProcesses()) {
                if (name.equals(p.processName)) return true;
            }
        } catch (Throwable ignored) { }
        return false;
    }
    private void applyOrientation() {
        setRequestedOrientation(set != null && set.portrait() ? ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT : ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
    }
    private void startGame() {
        startActivity(new Intent(this, GameActivity.class));
        finish();
    }
    private void pickGame() {
        if (!GameFiles.askFiles(this)) startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), PICK_GAME);
    }
    private void pickGameImage() {
        if (!GameFiles.askFiles(this)) startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), PICK_IMAGE);
    }

    @Override protected void onActivityResult(int req, int res, Intent d) {
        super.onActivityResult(req, res, d);
        if (Saves.handleResult(this, req, res, d, () -> { if (ui != null) ui.refresh(); })) return;
        if (ModSaves.handleResult(this, req, res, d, () -> { if (ui != null) ui.refresh(); })) return;
        if (SettingsBackup.handleResult(this, req, res, d, () -> {
            set.load();
            rebuildUi();
            GameFiles.say(this, L.t("App settings imported.", "Setelan aplikasi diimpor."));
        })) return;
        if (LogExport.handleResult(this, req, res, d)) return;
        if (ModInstall.handleResult(this, req, res, d, (ok, msg) -> {
            GameFiles.say(this, msg + (ok ? "\n\n" + L.t("Restart the game to use the mod.", "Mulai ulang game untuk memakai mod ini.") : ""));
            if (ui != null) ui.refresh();
        })) return;
        if (req == PICK_IMAGE && res == RESULT_OK && d != null && d.getData() != null) {
            String path = GameFiles.realFile(d.getData());
            if (path == null) {
                GameFiles.say(this, L.t("This file is not on the device or its memory card.", "File ini tidak ada di perangkat atau kartu memori."));
                return;
            }
            String e = GameFiles.problem(path);
            if (e != null) { GameFiles.say(this, e); return; }
            set.set("game", path);
            if (ui != null) ui.refresh();
            return;
        }
        if (req != PICK_GAME || res != RESULT_OK || d == null || d.getData() == null) return;
        String path = GameFiles.realPath(d.getData());
        if (path == null) {
            GameFiles.say(this, L.t("This folder is not on the device or its memory card.", "Folder ini tidak ada di perangkat atau kartu memori."));
            return;
        }
        if (!new File(path, "RF4S.exe").isFile()) {  // choosing the folder above the game is an easy mistake
            File[] sub = new File(path).listFiles();
            if (sub != null) for (File f : sub) if (new File(f, "RF4S.exe").isFile()) { path = f.getPath(); break; }
        }
        String e = GameFiles.problem(path);
        if (e != null) { GameFiles.say(this, e); return; }
        set.set("game", path);
        if (ui != null) ui.refresh();
    }
    @Override protected void onResume() {
        super.onResume();
        if (ui != null) { set.load(); ui.refresh(); }
    }

    @Override public boolean dispatchKeyEvent(KeyEvent e) {
        if (e.getKeyCode() == KeyEvent.KEYCODE_BUTTON_B && ui != null && ui.onBack()) return true;
        if (e.getKeyCode() == KeyEvent.KEYCODE_BUTTON_A) e = new KeyEvent(e.getAction(), KeyEvent.KEYCODE_DPAD_CENTER);
        return super.dispatchKeyEvent(e);
    }
    @Override public void onBackPressed() {
        if (ui != null && ui.onBack()) return;
        super.onBackPressed();
    }

    // ---- SettingsUi.Host
    @Override public boolean inGame() { return false; }
    @Override public void onBack() { finish(); }
    @Override public void onRebuild() {
        rebuildUi();
    }
    private void rebuildUi() {
        Ui.apply(set);
        L.apply(set);
        Ui.window(this);
        applyOrientation();
        ui = new SettingsUi(this, set, this);  // build the setup screen again in place; never jump into the game from here
        setContentView(ui.root());
    }
    @Override public void onSetting(String key) {
        if ("orient".equals(key)) {
            applyOrientation();
            new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> {
                if (!isFinishing() && ui != null) rebuildUi();
            }, 300);
        }
    }
    @Override public void onConfigurationChanged(Configuration cfg) {
        super.onConfigurationChanged(cfg);
        if (ui != null) rebuildUi();
    }
    @Override public void onRestartGame() { }
    @Override public void onStartGame() { startGame(); }
    @Override public void onChooseGame() { pickGame(); }
    @Override public void onImportSaves() { Saves.pickImport(this); }
    @Override public void onExportSaves() { Saves.exportNow(this); }
    @Override public void onMessage(String s) { GameFiles.say(this, s); }
    @Override public void onExportGameTexts() { TextDump.export(this, set.game(), null); }
    @Override public void onScreenMapEdit() { }
    @Override public void onChooseGameImage() { pickGameImage(); }
    @Override public void onExportLog() { LogExport.exportNow(this); }
    @Override public void onPickModZip() { ModInstall.pick(this); }
    @Override public void onExportSettings() { SettingsBackup.exportNow(this); }
    @Override public void onImportSettings() { SettingsBackup.pickImport(this); }
    @Override public void onExportModSaves() { ModSaves.exportNow(this); }
    @Override public void onImportModSaves() { ModSaves.pickImport(this); }
}
