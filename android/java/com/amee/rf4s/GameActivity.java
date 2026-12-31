package com.amee.rf4s;

import android.app.ActivityOptions;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.hardware.display.DisplayManager;
import android.hardware.input.InputManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.Display;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.view.inputmethod.InputMethodManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.RelativeLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.libsdl.app.SDLActivity;

public final class GameActivity extends SDLActivity implements InputManager.InputDeviceListener, TouchPad.Listener, SettingsUi.Host {
    static native void nativeSetLayout(boolean nintendo);
    static native void nativeTouch(int buttons, int lx, int ly, int rx, int ry, int lt, int rt);
    static native void nativePauseGame(boolean paused);
    static native void nativeSetRenderScale(int percent);  // render resolution: the game draws into an offscreen buffer of percent% and it is stretched at swap time
    static native void nativeSetFpsLimit(int fps);  // 0 = Auto (auto frameskip), or 15/30/45/60 fps fixed: frameskip keeps the game speed normal
    static native int nativeEffectiveScale();  // render scale in percent (the player's setting)
    static native void nativeAppState(int state);  // bit 0 started, bit 1 surface ready, bit 2 window focus
    static native void nativeOnBackground();  // trims the file image caches while the app is away
    static native float nativeFps();
    static native String nativeState(boolean on);
    static native int nativeStateSeq();  // goes up when the second screen data changed
    static native void nativeEscape();
    static native int[] nativePicture(String name, boolean trim, int times);
    static GameActivity current;
    private static final int PICK_GAME = 1, PICK_IMAGE = 5, REQ_NOTIF = 6;
    private static boolean notifAsked;

    private Settings set;
    private TouchPad pad;
    private View menu;
    private Runnable menuBack;  // set while a page of the menu is open
    private TextView fps;
    private TextView connToast;
    private boolean connToastShown;
    private final Runnable hideConnToast = () -> {
        if (connToast == null) return;
        connToast.animate().alpha(0f).setDuration(400).withEndAction(() -> { if (connToast != null) connToast.setVisibility(View.GONE); }).start();
    };
    private SecondScreen second;
    private boolean started;
    private boolean editingLayout;  // the player is moving the on-screen buttons around
    private View editorReturn;      // the menu button that had the focus before the layout editor
    private View settingsOverlay;   // the full settings screen over the paused game
    private SettingsUi settingsUi;
    private boolean menuStale;      // the pause menu must be built again (language or theme changed)
    private final int[] touch = new int[7];  // what the on-screen buttons hold down
    private int tabs;  // what the second screen holds down
    private final Handler ui = new Handler(Looper.getMainLooper());
    // ---- total play time: runs only while the game really plays; the emulator's own menus pause it as well
    private long playBase;      // seconds already saved when this screen was opened
    private long playSaved;     // seconds counted since then and written to the settings
    private long playPendingMs; // counted milliseconds not yet made into a whole second
    private boolean playCounting;
    private long playSince;     // SystemClock.elapsedRealtime() when the current counting stretch began
    private final Runnable playTick = new Runnable() {
        @Override public void run() {
            tickPlay();
            ui.postDelayed(this, 1000);
        }
    };
    // ---- portrait mode and the mapped game picture
    private SecondScreen.Panel deckPanel;  // the second screen shown under the game in portrait mode
    private boolean deckRunning;
    private int gamePx, gamePy, gamePw, gamePh;  // game picture rectangle on the screen, in pixels
    private int deckPx, deckPy, deckPw, deckPh;
    private String lastLayoutLog = "";
    private boolean editingScreen;  // the game screen mapping editor is open
    private ScreenMapEditor screenEditor;
    private View screenEditorUi;
    private View screenEditorReturn;

    /** A short message from a runtime mod script: toast("..."). Called from native host_toast. */
    public static void showModToast(final String s) {
        final GameActivity a = current;
        if (a == null || s == null || s.isEmpty()) return;
        a.runOnUiThread(() -> { try { android.widget.Toast.makeText(a, s, android.widget.Toast.LENGTH_SHORT).show(); } catch (Exception ignored) { } });
    }

    @Override protected String[] getLibraries() { return new String[]{"SDL2", "main"}; }
    @Override protected String[] getArguments() {
        File ext = getExternalFilesDir(null);
        // enabled mods are laid over the game through a folder of links that adds them under Bundle/00_mods
        Mods.beginGame(this);  // remembers the mod state this game starts with (changes in game wait for a restart)
        long t0 = System.currentTimeMillis();
        boolean image = GameFiles.isImage(set.game());
        String gameDir = image ? set.game() : Mods.shadowGameDir(this, set.game());
        String overlay = image ? Mods.overlayDir(this) : "";
        long modMs = System.currentTimeMillis() - t0;
        if (modMs > 30) Perf.log(this, "perf: mod folder " + gameDir + " in " + modMs + " ms");
        Perf.log(this, "perf: start orient=" + set.orient() + " mods=" + Mods.summary(this) + " device=" + android.os.Build.MODEL);
        Perf.log(this, "perf: game source " + (image ? "sqsh image " : "folder ") + gameDir + (overlay.isEmpty() ? "" : " overlay=" + overlay));
        List<String> a = new ArrayList<>(Arrays.asList("game=" + gameDir, "save=" + new File(ext, "save"), "log=" + new File(ext, "log.txt"), "layout=" + set.layout(), "cheats=" + Cheats.chosen(set)));
        if (!overlay.isEmpty()) a.add("overlay=" + overlay);
        String patches = Mods.patchesFile(this);  // code mods: patches to the game's machine code, applied at start
        if (!patches.isEmpty()) a.add("patches=" + patches);
        if ("on".equals(set.get("diag.codetrace", "off"))) a.add("codetrace=" + new File(ext, "code-trace.txt"));  // diagnostic (see rt_trace.cpp)
        String rt = Mods.runtimeFile(this);  // runtime mods: rules from enabled mods (rf4s-runtime.txt); "" = none
        if (!rt.isEmpty()) a.add("rtmods=" + rt);
        ModSaves.dir(this);  // per-mod save data folder; the runtime reads/writes only enabled mods' files in it
        a.add("modsaves=" + ModSaves.dir(this).getAbsolutePath());
        String plugins = Mods.pluginsFile(this);  // trusted native plugins (.so) enabled in the mods list; "" = none
        if (!plugins.isEmpty()) a.add("plugins=" + plugins);
        String modset = Mods.settingsFile(this);  // mod settings (mod.json "settings"), read by scripts with setting("key")
        if (!modset.isEmpty()) a.add("modsettings=" + modset);
        String textpatch = Mods.textPatchFile(this);  // per-ID text patch (rf4s-text.txt), applied when the TEXT archive is in memory
        if (!textpatch.isEmpty()) a.add("textpatch=" + textpatch);
        if (!"on".equals(set.get("debugmenu", "off"))) a.add("nodevmenu=1");  // default: hide the game's developer '＊' test menus
        if (new File(ext, "trace").exists()) a.add("trace=1");
        return a.toArray(new String[0]);
    }

    /** SDL picks an orientation from the window size; here the chosen screen mode decides it. */
    @Override public void setOrientationBis(int w, int h, boolean resizable, String hint) { applyOrientation(); }
    private void applyOrientation() {
        if (set == null) return;
        setRequestedOrientation(set.portrait() ? ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT : ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
    }
    /**
     * SDL drops a surface that does not fit the requested orientation (SDLSurface.surfaceChanged: a portrait activity
     * with a wider-than-tall surface is "skipped", leaving mIsSurfaceReady false). In portrait mode our game picture is a
     * wide 16:9 box inside a portrait activity, so SDL is told the surface is a landscape one; otherwise the GL surface is
     * never made again after the app returns from the background and the picture stays black.
     */
    @Override public int getRequestedOrientation() {
        if (set != null && set.portrait()) return ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE;
        return super.getRequestedOrientation();
    }

    @Override protected void onCreate(Bundle b) {
        CrashLog.install(this);
        set = new Settings(this);
        Ui.apply(set);
        L.apply(set);
        super.onCreate(b);
        if (mLayout == null) return;  // SDL could not load its libraries and shows its own message
        current = this;
        playBase = set.playSeconds();
        startKeepAlive();
        applyOrientation();
        pad = new TouchPad(this, this, set);
        pad.setNintendo(set.layout().equals("nintendo"));
        pad.setAlpha(set.opacity() / 100f);
        addContentView(pad, new FrameLayout.LayoutParams(-1, -1));
        fps = Ui.text(this, "", 14, 0xffffffff);
        fps.setShadowLayer(4, 0, 0, 0xff000000); fps.setTypeface(Typeface.MONOSPACE);
        fps.setPadding(0, 0, 0, 0);
        addContentView(fps, new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.START));  // placed by applyLayout, away from the rounded corners
        connToast = Ui.text(this, "", 11, 0xfff2f5f3);
        connToast.setBackground(Ui.round(this, 0xcc000000, 8, 0x33ffffff));
        connToast.setPadding(Ui.dp(this, 8), Ui.dp(this, 5), Ui.dp(this, 8), Ui.dp(this, 5));
        connToast.setVisibility(View.GONE);
        addContentView(connToast, new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.START));
        ((InputManager) getSystemService(INPUT_SERVICE)).registerInputDeviceListener(this, ui);
        ((DisplayManager) getSystemService(DISPLAY_SERVICE)).registerDisplayListener(displays, ui);
        mLayout.addOnLayoutChangeListener((v, l, t, r, bm, ol, ot, o2, ob) -> {
            if ((r - l) != (o2 - ol) || (bm - t) != (ob - ot)) ui.post(this::applyLayout);
        });
        showPad();
        ui.post(this::applyLayout);
        ui.postDelayed(tick, 1000);
        ui.postDelayed(keyboard, 1000);
    }
    @Override public void onConfigurationChanged(Configuration cfg) {
        super.onConfigurationChanged(cfg);
        ui.post(() -> {
            applyLayout();
            if (settingsOverlay != null) onRebuild();
            else if (menu != null && !editingLayout && !editingScreen) reopenMenu();
        });
    }

    // ---- screen layout: 16:9 game picture (letterboxed in landscape, on top with the second screen under it in portrait)
    /** Places the game surface and, in portrait mode, the second screen under it; touches follow the boxes. */
    private void applyLayout() {
        if (mLayout == null || pad == null || isFinishing() || isDestroyed()) return;
        int W = mLayout.getWidth(), H = mLayout.getHeight();
        if (W == 0 || H == 0) { ui.postDelayed(this::applyLayout, 50); return; }
        boolean portrait = set.portrait();
        float[] def = ScreenMapEditor.defaultGameRect(portrait, W, H);
        float[] r = set.screenRect(set.orient());
        float rx = r != null ? r[0] : def[0], ry = r != null ? r[1] : def[1], rw = r != null ? r[2] : def[2];
        float[] px = ScreenMapEditor.gamePixels(rx, ry, rw, W, H);
        gamePx = Math.round(px[0]); gamePy = Math.round(px[1]); gamePw = Math.max(1, Math.round(px[2])); gamePh = Math.max(1, Math.round(px[3]));
        // the window surface keeps the full picture size: the render resolution is done in GL (offscreen buffer scaled
        // over the window), so touches and the game's own coordinates stay exact at every scale
        if (mSurface != null) {
            ViewGroup.LayoutParams l = mSurface.getLayoutParams();
            if (l instanceof RelativeLayout.LayoutParams) {
                RelativeLayout.LayoutParams lp = (RelativeLayout.LayoutParams) l;
                lp.width = gamePw; lp.height = gamePh; lp.leftMargin = gamePx; lp.topMargin = gamePy;
                mSurface.setLayoutParams(lp);
            }
            mSurface.setPivotX(0); mSurface.setPivotY(0);
            mSurface.setScaleX(1f); mSurface.setScaleY(1f);
        }
        nativeSetRenderScale(set.renderScale());
        nativeSetFpsLimit(set.fpsLimit());
        pad.setPortrait(portrait);
        pad.setGameRect(gamePx, gamePy, gamePw, gamePh);
        int dx = 0, dy = 0, dw = 0, dh = 0;
        if (portrait) {
            float[] dr = set.deckRect(set.orient());
            if (dr == null) dr = ScreenMapEditor.defaultDeckRect(W, H);
            float[] dpx = ScreenMapEditor.deckPixels(dr[0], dr[1], dr[2], dr[3], W, H);
            dx = Math.round(dpx[0]); dy = Math.round(dpx[1]); dw = Math.max(1, Math.round(dpx[2])); dh = Math.max(1, Math.round(dpx[3]));
        }
        deckPx = dx; deckPy = dy; deckPw = dw; deckPh = dh;
        pad.setDeckRect(dx, dy, dw, dh);
        ensureDeckPanel();
        if (deckPanel != null) {
            ViewGroup.LayoutParams dl = deckPanel.getLayoutParams();
            if (dl instanceof RelativeLayout.LayoutParams) {
                RelativeLayout.LayoutParams lp = (RelativeLayout.LayoutParams) dl;
                lp.width = Math.max(1, dw); lp.height = Math.max(1, dh); lp.leftMargin = dx; lp.topMargin = dy;
                deckPanel.setLayoutParams(lp);
            }
        }
        updateDeckView();
        positionConnToast();
        positionFps();
        String sig = "layout orient=" + set.orient() + " screen=" + W + "x" + H + " game=" + gamePx + "," + gamePy + "," + gamePw + "," + gamePh + " render=" + set.renderScale() + "% deck=" + dw + "x" + dh;
        if (!sig.equals(lastLayoutLog)) { lastLayoutLog = sig; Perf.log(this, "perf: " + sig); }
    }
    private void ensureDeckPanel() {
        if (deckPanel != null || !(mLayout instanceof RelativeLayout)) return;
        deckPanel = new SecondScreen.Panel(this);
        deckPanel.setVisibility(View.GONE);
        RelativeLayout.LayoutParams lp = new RelativeLayout.LayoutParams(1, 1);
        ((RelativeLayout) mLayout).addView(deckPanel, lp);
        Perf.log(this, "perf: portrait second screen view ready");
    }
    private void updateDeckView() {
        boolean want = set.portrait() && started && deckPanel != null && deckPh > 0;
        if (deckPanel != null) {
            deckPanel.setVisibility(want ? View.VISIBLE : View.GONE);
            if (want && !deckRunning) { deckPanel.start(); deckRunning = true; Perf.log(this, "perf: deck start " + deckPw + "x" + deckPh); }
            else if (!want && deckRunning) { deckPanel.stop(); deckRunning = false; Perf.log(this, "perf: deck stop"); }
        }
    }
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            fps.setVisibility(set.get("fps", "off").equals("on") ? View.VISIBLE : View.GONE);
            float f = nativeFps();
            fps.setText(String.format("%.0f fps", f));
            if (!connToastShown && f > 1f) { connToastShown = true; showConnToast(virtualControllerName()); }
            updateNativeAppState();
            ui.postDelayed(this, 1000);
        }
    };
    /** Small connection notice in the lower right corner of the game picture (the game's own big one is muted). */
    private String virtualControllerName() {
        return "nintendo".equals(set.layout()) ? "Nintendo Switch Pro Controller" : "Xbox 360 Controller";
    }
    private void showConnToast(String name) {
        if (connToast == null) return;
        ui.removeCallbacks(hideConnToast);
        connToast.animate().cancel();
        connToast.setText(L.t("Connected: ", "Terhubung: ") + name);
        connToast.setAlpha(1f);
        connToast.setVisibility(View.VISIBLE);
        positionConnToast();
        ui.postDelayed(hideConnToast, 3500);
    }
    private void positionConnToast() {
        if (connToast == null) return;
        connToast.measure(View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        int w = connToast.getMeasuredWidth(), h = connToast.getMeasuredHeight(), margin = Ui.dp(this, 8);
        connToast.setX(Math.max(0, gamePx + gamePw - w - margin));
        connToast.setY(Math.max(0, gamePy + gamePh - h - margin));
    }
    /** Frame rate text: inside the game picture, clear of the phone's rounded screen corners and cut-outs. */
    private void positionFps() {
        if (fps == null) return;
        int corner = displayCornerPx();
        int mx = Math.max(Ui.dp(this, 20), corner + Ui.dp(this, 4));
        int my = Math.max(Ui.dp(this, 14), corner / 2 + Ui.dp(this, 4));
        fps.setX(gamePx + mx);
        fps.setY(gamePy + my);
    }
    /** Radius in pixels of the screen's rounded corners, or 0 when the device does not say (Android 12 and newer). */
    private int displayCornerPx() {
        if (android.os.Build.VERSION.SDK_INT < 31) return 0;
        try {
            android.view.WindowInsets wi = getWindowManager().getCurrentWindowMetrics().getWindowInsets();
            int r = 0;
            int[] pos = {android.view.RoundedCorner.POSITION_TOP_LEFT, android.view.RoundedCorner.POSITION_TOP_RIGHT,
                android.view.RoundedCorner.POSITION_BOTTOM_LEFT, android.view.RoundedCorner.POSITION_BOTTOM_RIGHT};
            for (int p : pos) {
                android.view.RoundedCorner rc = wi.getRoundedCorner(p);
                if (rc != null) r = Math.max(r, rc.getRadius());
            }
            return r;
        } catch (Throwable ignored) {
            return 0;
        }
    }
    // ---- total play time: only the time the game really runs; the pause menu, the settings and leaving the app stop it
    private boolean playRunning() {
        return started && menu == null && settingsOverlay == null && !editingLayout && !editingScreen;
    }
    /** Turns the counted milliseconds into whole seconds and stores them. flush also stores a remainder under 5 s. */
    private void countPlay(long now, boolean flush) {
        if (!playCounting) return;
        long add = now - playSince;
        playSince = now;
        if (add <= 0 || add > 600000) return;
        playPendingMs += add;
        long secs = playPendingMs / 1000;
        if (secs >= (flush ? 1 : 5)) {
            playPendingMs -= secs * 1000;
            playSaved += secs;
            set.setPlaySeconds(playBase + playSaved);
        }
    }
    private void tickPlay() {
        long now = SystemClock.elapsedRealtime();
        boolean run = playRunning();
        if (run && !playCounting) { playCounting = true; playSince = now; }
        else if (!run && playCounting) { countPlay(now, true); playCounting = false; }
        else if (run) countPlay(now, false);
    }
    private void flushPlay() {
        if (playCounting) { countPlay(SystemClock.elapsedRealtime(), true); playCounting = false; }
    }
    private long playSecondsNow() {
        countPlay(SystemClock.elapsedRealtime(), false);
        return playBase + playSaved + playPendingMs / 1000;
    }
    // ---- second screen
    /** Android may put its keyboard on the second display, below our picture, so that display is left free while a name is typed */
    private boolean typing;
    private final Runnable keyboard = new Runnable() {
        @Override public void run() {
            if (mScreenKeyboardShown != typing) {
                typing = mScreenKeyboardShown;
                boolean had = second != null || SecondActivity.open();
                showSecond();
                if (typing && had) ui.postDelayed(() -> {  // in case the keyboard went away together with the picture
                    if (mScreenKeyboardShown && mTextEdit != null) ((InputMethodManager) getSystemService(INPUT_METHOD_SERVICE)).showSoftInput(mTextEdit, 0);
                }, 300);
            }
            ui.postDelayed(this, 100);
        }
    };
    private final DisplayManager.DisplayListener displays = new DisplayManager.DisplayListener() {
        @Override public void onDisplayAdded(int id) { showSecond(); }
        @Override public void onDisplayRemoved(int id) {
            if (second != null && second.getDisplay().getDisplayId() == id) { second.dismiss(); second = null; }
            showSecond();
        }
        @Override public void onDisplayChanged(int id) { }
    };
    private void showSecond() {
        if (mLayout == null) return;
        if (set.portrait()) {  // in portrait mode the second screen always sits under the game on this screen
            if (second != null) { second.dismiss(); second = null; }
            SecondActivity.close();
            updateDeckView();
            return;
        }
        updateDeckView();  // hides the in-screen deck in landscape
        if (!started || !set.second() || typing) {
            if (second != null) { second.dismiss(); second = null; }
            SecondActivity.close();
            return;
        }
        if (second != null || SecondActivity.open()) return;
        Display d = SecondScreen.find(this, getWindowManager().getDefaultDisplay());
        if (d == null) return;
        try {
            SecondScreen s = new SecondScreen(this, d);
            s.show();
            second = s;
        } catch (RuntimeException e) {  // some devices only let whole activities onto their second display
            Log.w("rf4s", "presentation refused, using an activity", e);
            try {
                startActivity(new Intent(this, SecondActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION),
                    ActivityOptions.makeBasic().setLaunchDisplayId(d.getDisplayId()).toBundle());
            } catch (RuntimeException x) { Log.w("rf4s", "no second screen", x); }
        }
    }
    void tab(int button, boolean down) {
        tabs = down ? tabs | 1 << button : tabs & ~(1 << button);
        sendTouch();
    }
    private void sendTouch() { nativeTouch(touch[0] | tabs, touch[1], touch[2], touch[3], touch[4], touch[5], touch[6]); }
    @Override protected void onStart() {
        super.onStart();
        started = true;
        Perf.log(this, "perf: onStart" + (menu != null || settingsOverlay != null ? " (game paused by emu menu)" : "") + " " + sdlState());
        showSecond();
        ui.postDelayed(playTick, 1000);
        updateNativeAppState();
        checkSdlResumeSoon();
    }
    @Override protected void onResume() {
        super.onResume();
        Perf.log(this, "perf: onResume " + sdlState());
        updateNativeAppState();
        checkSdlResumeSoon();
    }
    @Override public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        Perf.log(this, "perf: focus " + hasFocus + " " + sdlState());
        updateNativeAppState();
        if (hasFocus) checkSdlResumeSoon();
    }
    @Override protected void onStop() {
        started = false;
        tickPlay();
        ui.removeCallbacks(playTick);
        ui.removeCallbacks(sdlCheck);
        Perf.log(this, "perf: onStop" + (menu != null || settingsOverlay != null ? " (game paused by emu menu)" : "") + " " + sdlState());
        updateNativeAppState();
        nativeOnBackground();  // let go of the image caches while the app is in the background
        showSecond();
        super.onStop();
        Perf.log(this, "perf: onStop done " + sdlState());
    }
    /** Tells the game thread (see pausePump in host_android.cpp) whether the app is visible and has a surface. */
    private void updateNativeAppState() {
        boolean ready = false;
        try { ready = mSurface != null && mSurface.mIsSurfaceReady; } catch (Throwable ignored) { }
        int s = (started ? 1 : 0) | (ready ? 2 : 0) | (SDLActivity.mHasFocus ? 4 : 0);
        nativeAppState(s);
    }
    /** Starts the foreground service that keeps the game process alive while other apps are used. */
    private void startKeepAlive() {
        if (!set.keepAlive()) { KeepAliveService.stop(this); return; }
        KeepAliveService.start(this);
        if (android.os.Build.VERSION.SDK_INT >= 33 && !notifAsked) {
            notifAsked = true;
            if (checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED)
                requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIF);
        }
    }
    // ---- SDL's own Android lifecycle can lose the resume after our pause menu was open while the screen went off
    // (the SDL thread then stays parked in SDL's pause and the picture stays black). These checks see to it that the
    // resume reaches SDL anyway, and write the SDL state into the log.
    private String sdlState() {
        boolean ready = false;
        try { ready = mSurface != null && mSurface.mIsSurfaceReady; } catch (Throwable ignored) { }
        return "sdl next=" + SDLActivity.mNextNativeState + " cur=" + SDLActivity.mCurrentNativeState + " surf=" + ready
            + " focus=" + SDLActivity.mHasFocus + " resumed=" + SDLActivity.mIsResumedCalled;
    }
    private int sdlChecks;
    private final Runnable sdlCheck = new Runnable() {
        @Override public void run() {
            if (!started || mSDLThread == null) return;
            if (SDLActivity.mCurrentNativeState == SDLActivity.NativeState.RESUMED) return;
            boolean ready = false;
            try { ready = mSurface != null && mSurface.mIsSurfaceReady; } catch (Throwable ignored) { }
            if (ready && SDLActivity.mHasFocus && SDLActivity.mIsResumedCalled) {  // SDL's own conditions: let it try once more
                SDLActivity.mNextNativeState = SDLActivity.NativeState.RESUMED;
                SDLActivity.handleNativeState();
                Perf.log(GameActivity.this, "perf: sdl state check -> handleNativeState: " + sdlState());
                if (SDLActivity.mCurrentNativeState == SDLActivity.NativeState.RESUMED) return;
            }
            if (sdlChecks++ < 8) { ui.postDelayed(this, 150); return; }
            Perf.log(GameActivity.this, "perf: sdl resume forced by the app (" + sdlState() + ")");
            SDLActivity.mNextNativeState = SDLActivity.NativeState.RESUMED;
            SDLActivity.mCurrentNativeState = SDLActivity.NativeState.RESUMED;
            SDLActivity.nativeResume();  // Android_ResumeSem: SDL restores the GL context and sends the foreground events
            if (mSurface != null) mSurface.handleResume();
        }
    };
    private void checkSdlResumeSoon() { sdlChecks = 0; ui.removeCallbacks(sdlCheck); ui.postDelayed(sdlCheck, 250); }
    @Override protected void onActivityResult(int req, int res, Intent d) {
        super.onActivityResult(req, res, d);
        if (Saves.handleResult(this, req, res, d, null, this::restartGame)) return;
        if (ModSaves.handleResult(this, req, res, d, () -> Ui.dialog(this, L.t("Restart the game?", "Mulai ulang game?"),
            L.t("Mod save data imported. Restart now to load it?", "Save data mod diimpor. Mulai ulang sekarang untuk memuatnya?"),
            L.t("Restart now", "Mulai ulang"), this::restartGame,
            L.t("Later", "Nanti"), null))) return;
        if (SettingsBackup.handleResult(this, req, res, d, () -> {
            Ui.dialog(this, L.t("Restart the game?", "Mulai ulang game?"),
                L.t("App settings imported. Restart now so all of them apply?", "Setelan aplikasi diimpor. Mulai ulang sekarang supaya semuanya berlaku?"),
                L.t("Restart now", "Mulai ulang"), this::restartGame,
                L.t("Later", "Nanti"), () -> { set.load(); onRebuild(); });
        })) return;
        if (LogExport.handleResult(this, req, res, d)) return;
        if (ModInstall.handleResult(this, req, res, d, (ok, msg) -> {
            GameFiles.say(this, msg);
            if (ok) hostModsChanged();
        })) return;
        if (req != PICK_GAME && req != PICK_IMAGE) return;
        if (res != RESULT_OK || d == null || d.getData() == null) return;
        String path = req == PICK_GAME ? GameFiles.realPath(d.getData()) : GameFiles.realFile(d.getData());
        if (path == null) {
            GameFiles.say(this, L.t("This is not on the device or its memory card.", "Ini tidak ada di perangkat atau kartu memori."));
            return;
        }
        if (req == PICK_GAME && !new File(path, "RF4S.exe").isFile()) {  // choosing the folder above the game is an easy mistake
            File[] sub = new File(path).listFiles();
            if (sub != null) for (File f : sub) if (new File(f, "RF4S.exe").isFile()) { path = f.getPath(); break; }
        }
        String e = GameFiles.problem(path);
        if (e != null) { GameFiles.say(this, e); return; }
        final String chosen = path;
        Ui.dialog(this, L.t("Restart the game?", "Mulai ulang game?"),
            L.t("The game source is now:\n", "Sumber game sekarang:\n") + chosen + "\n\n"
                + L.t("Restart now to use it?", "Mulai ulang sekarang untuk memakainya?"),
            L.t("Restart now", "Mulai ulang"), () -> { set.set("game", chosen); restartGame(); },
            L.t("Cancel", "Batal"), null);
    }
    private void pickGame() {
        if (!GameFiles.askFiles(this)) startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), PICK_GAME);
    }
    private void pickGameImage() {
        if (!GameFiles.askFiles(this)) startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), PICK_IMAGE);
    }

    @Override protected void onDestroy() {
        try {
            ((DisplayManager) getSystemService(DISPLAY_SERVICE)).unregisterDisplayListener(displays);
            ui.removeCallbacksAndMessages(null);
            flushPlay();
            KeepAliveService.stop(this);
            ((InputManager) getSystemService(INPUT_SERVICE)).unregisterInputDeviceListener(this);
            if (deckPanel != null && deckRunning) { deckPanel.stop(); deckRunning = false; }
        } catch (Throwable t) {
            Perf.log(this, "perf: onDestroy: " + t);
        }
        if (isFinishing()) android.os.Process.killProcess(android.os.Process.myPid());  // the next start needs a fresh process
        super.onDestroy();
    }

    // ---- touch buttons: shown only while no gamepad is connected, unless chosen otherwise
    static boolean gamepadConnected() {
        for (int id : InputDevice.getDeviceIds()) {
            InputDevice d = InputDevice.getDevice(id);
            if (d == null || d.isVirtual() || !d.supportsSource(InputDevice.SOURCE_GAMEPAD)) continue;
            boolean[] has = d.hasKeys(KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_B);
            if (has[0] && has[1]) return true;
        }
        return false;
    }
    private void showPad() {
        boolean on = set.touch().equals("on") || (set.touch().equals("auto") && !gamepadConnected());
        if (!on && pad.getVisibility() == View.VISIBLE) pad.release();
        if (settingsOverlay != null) on = false;  // hidden behind the full settings screen
        pad.setVisibility(on ? View.VISIBLE : View.GONE);  // stays visible behind the menu, to see the opacity
    }
    @Override public void onInputDeviceAdded(int id) { showPad(); }
    @Override public void onInputDeviceRemoved(int id) { showPad(); }
    @Override public void onInputDeviceChanged(int id) { showPad(); }
    @Override public void padState(int b, int lx, int ly, int rx, int ry, int lt, int rt) {
        int[] t = {b, lx, ly, rx, ry, lt, rt};
        System.arraycopy(t, 0, touch, 0, 7);
        sendTouch();
    }
    @Override public void padTouch(MotionEvent e) {
        // a touch that missed every on-screen control and is inside the game picture: the game's own touch screen
        if (mSurface == null || editingLayout || editingScreen || settingsOverlay != null) return;
        MotionEvent copy = MotionEvent.obtain(e);
        copy.offsetLocation(-mSurface.getLeft(), -mSurface.getTop());
        mSurface.dispatchTouchEvent(copy);
        copy.recycle();
    }
    @Override public void padDeck(MotionEvent e) {
        // a touch on the second screen area in portrait mode goes to the deck view
        if (deckPanel == null || editingLayout || editingScreen || settingsOverlay != null) return;
        if (deckPanel.getVisibility() != View.VISIBLE || deckPh <= 0) return;
        MotionEvent copy = MotionEvent.obtain(e);
        copy.offsetLocation(-deckPanel.getLeft(), -deckPanel.getTop());
        deckPanel.dispatchTouchEvent(copy);
        copy.recycle();
    }
    @Override public void padSelect(int element) {
        selectedElement = element;
        if (editingLayout) editorShowSelection(element);
    }
    @Override public void padMoved(int element) {
        if (editingLayout) positionEditorPanel();
    }
    @Override public void padMenu() { if (settingsOverlay == null && !editingScreen) openMenu(); }

    // ---- the full settings screen that covers the paused game (Host of SettingsUi)
    @Override public boolean inGame() { return true; }
    @Override public void onBack() { closeFullSettings(); }
    @Override public void onRebuild() {
        Ui.apply(set);
        L.apply(set);
        menuStale = true;
        if (settingsOverlay != null) {
            ViewGroup parent = (ViewGroup) settingsOverlay.getParent();
            parent.removeView(settingsOverlay);
            settingsOverlay = null;
            settingsUi = null;
            openFullSettings();
        }
    }
    @Override public void onSetting(String key) {
        if ("layout".equals(key)) {
            boolean n = set.layout().equals("nintendo");
            nativeSetLayout(n);
            pad.setNintendo(n);
        } else if ("touch".equals(key)) {
            showPad();
        } else if ("second".equals(key)) {
            showSecond();
        } else if ("orient".equals(key)) {
            applyOrientation();
            showSecond();
            menuStale = true;
            ui.post(this::applyLayout);
            ui.postDelayed(this::applyLayout, 300);
            ui.postDelayed(() -> { if (settingsOverlay != null) onRebuild(); }, 350);  // rows differ per orientation
        } else if ("keepalive".equals(key)) {
            startKeepAlive();
        } else if ("render.scale".equals(key)) {
            nativeSetRenderScale(set.renderScale());
        } else if ("fps.limit".equals(key)) {
            nativeSetFpsLimit(set.fpsLimit());
        }
    }
    @Override public void onRestartGame() { restartGame(); }
    @Override public void onStartGame() { }
    @Override public void onChooseGame() { pickGame(); }
    @Override public void onImportSaves() { Saves.pickImport(this); }
    @Override public void onExportSaves() { Saves.exportNow(this); }
    /** Redraws the settings screen that is open over the game (after a mod was installed). */
    private void hostModsChanged() {
        if (settingsUi != null) settingsUi.refresh();  // keeps the scroll position at the mod list
        else if (settingsOverlay != null) onRebuild();
    }
    @Override public void onMessage(String s) { }
    @Override public void onExportGameTexts() { TextDump.export(this, set.game(), null); }
    @Override public void onScreenMapEdit() {
        if (settingsOverlay != null) { closeFullSettings(); ui.post(this::openScreenMapEditor); }
        else if (menu != null) ui.post(this::openScreenMapEditor);
    }
    @Override public void onChooseGameImage() { pickGameImage(); }
    @Override public void onExportLog() { LogExport.exportNow(this); }
    @Override public void onPickModZip() { ModInstall.pick(this); }
    @Override public void onExportSettings() { SettingsBackup.exportNow(this); }
    @Override public void onImportSettings() { SettingsBackup.pickImport(this); }
    @Override public void onExportModSaves() { ModSaves.exportNow(this); }
    @Override public void onImportModSaves() { ModSaves.pickImport(this); }

    private void openFullSettings() {
        if (settingsOverlay != null || pad == null) return;
        nativePauseGame(true);
        if (menu != null) menu.setVisibility(View.INVISIBLE);
        pad.release();
        pad.setVisibility(View.GONE);
        settingsUi = new SettingsUi(this, set, this);
        FrameLayout wrap = new FrameLayout(this);
        wrap.setBackground(Ui.backgroundDrawable(this));
        wrap.addView(settingsUi.root(), new FrameLayout.LayoutParams(-1, -1));
        addContentView(wrap, new FrameLayout.LayoutParams(-1, -1));
        settingsOverlay = wrap;
    }
    private void closeFullSettings() {
        if (settingsOverlay == null) return;
        ((ViewGroup) settingsOverlay.getParent()).removeView(settingsOverlay);
        settingsOverlay = null;
        settingsUi = null;
        showPad();
        if (menu != null) {
            if (menuStale) { menuStale = false; reopenMenu(); return; }
            menu.setVisibility(View.VISIBLE);
        } else {
            nativePauseGame(false);
        }
    }
    /** Closes this game and starts a new one with the new settings. The start process launches it, so the app goes back into the game instead of the home screen. */
    private void restartGame() {
        try {
            Intent i = new Intent(this, LauncherActivity.class);
            i.putExtra(LauncherActivity.EXTRA_RESTART, true);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION);
            startActivity(i);
        } catch (Throwable t) {
            Perf.log(this, "perf: restart failed: " + t);
        }
        // The next game must run in a fresh :game process. End this one now, right after the launcher (main
        // process) was asked to restart: killing in onDestroy raced with the new GameActivity in landscape and
        // took the freshly started game down with it (force close).
        finish();
        try {
            ui.removeCallbacksAndMessages(null);
            KeepAliveService.stop(this);
        } catch (Throwable ignored) { }
        android.os.Process.killProcess(android.os.Process.myPid());
    }

    // ---- Android Back opens the menu
    @Override public boolean dispatchKeyEvent(KeyEvent e) {
        boolean back = e.getKeyCode() == KeyEvent.KEYCODE_BACK && (e.getFlags() & KeyEvent.FLAG_FALLBACK) == 0;
        if (settingsOverlay != null) {
            if (back || e.getKeyCode() == KeyEvent.KEYCODE_BUTTON_B) {
                if (e.getAction() == KeyEvent.ACTION_UP) { if (!settingsUi.onBack()) closeFullSettings(); }
                return true;
            }
            if (e.getKeyCode() == KeyEvent.KEYCODE_BUTTON_A) e = new KeyEvent(e.getAction(), KeyEvent.KEYCODE_DPAD_CENTER);
            return getWindow().superDispatchKeyEvent(e);
        }
        if (editingScreen) {  // Back saves the game screen box, gamepad B cancels
            if (back || e.getKeyCode() == KeyEvent.KEYCODE_BUTTON_B) {
                if (e.getAction() == KeyEvent.ACTION_UP) {
                    if (e.getKeyCode() == KeyEvent.KEYCODE_BUTTON_B) cancelScreenEditor(); else saveScreenEditor();
                }
                return true;
            }
            if (e.getKeyCode() == KeyEvent.KEYCODE_BUTTON_A) return true;
            return false;
        }
        if (editingLayout) {  // Back saves and finishes, gamepad B cancels
            if (back || e.getKeyCode() == KeyEvent.KEYCODE_BUTTON_B) {
                if (e.getAction() == KeyEvent.ACTION_UP) {
                    if (e.getKeyCode() == KeyEvent.KEYCODE_BUTTON_B) cancelLayoutEditor(); else saveLayoutAndClose();
                }
                return true;
            }
            if (e.getKeyCode() == KeyEvent.KEYCODE_BUTTON_A) return true;
            return false;
        }
        if (menu != null) {
            if (back || e.getKeyCode() == KeyEvent.KEYCODE_BUTTON_B) {
                if (e.getAction() == KeyEvent.ACTION_UP) menuUp();
                return true;
            }
            if (e.getKeyCode() == KeyEvent.KEYCODE_BUTTON_A) e = new KeyEvent(e.getAction(), KeyEvent.KEYCODE_DPAD_CENTER);
            return getWindow().superDispatchKeyEvent(e);
        }
        if (back) {
            if (e.getAction() == KeyEvent.ACTION_UP) openMenu();
            return true;
        }
        return super.dispatchKeyEvent(e);
    }
    @Override public boolean dispatchGenericMotionEvent(MotionEvent e) {
        return menu != null || settingsOverlay != null || editingScreen ? getWindow().superDispatchGenericMotionEvent(e) : super.dispatchGenericMotionEvent(e);
    }
    @Override public void onBackPressed() {
        if (settingsOverlay != null) { if (!settingsUi.onBack()) closeFullSettings(); }
        else if (editingScreen) saveScreenEditor();
        else if (editingLayout) saveLayoutAndClose();
        else if (menu != null) menuUp();
        else openMenu();
    }

    private void openMenu() {
        if (menu != null || pad == null || settingsOverlay != null) return;
        nativePauseGame(true);
        FrameLayout dim = new FrameLayout(this);
        dim.setBackgroundColor(0xb0000000); dim.setClickable(true);
        ScrollView sc = new ScrollView(this);
        sc.setFillViewport(true);
        sc.setBackground(Ui.backgroundDrawable(this));
        LinearLayout l = Ui.column(this);
        int p = Ui.dp(this, 18);
        l.setPadding(p, Ui.dp(this, 16), p, Ui.dp(this, 28));
        l.addView(Ui.heading(this, L.t("Game paused", "Game dijeda"), 22));
        TextView playInfo = Ui.text(this, PlayTime.label(playSecondsNow()), 15, Ui.DIM);
        playInfo.setPadding(Ui.dp(this, 4), 0, 0, Ui.dp(this, 12));
        l.addView(playInfo);
        View first = Ui.button(this, L.t("Resume", "Lanjutkan"), true, v -> closeMenu());
        l.addView(first);
        l.addView(Ui.sectionLabel(this, L.t("Controls", "Kontrol")));
        choice(l, L.t("Button layout", "Layout tombol"), "layout", new String[]{"xbox", "nintendo"}, new String[]{"Xbox", "Nintendo"});
        choice(l, L.t("Touch buttons", "Tombol sentuh"), "touch", new String[]{"auto", "on", "off"},
            new String[]{L.t("Only without a gamepad", "Hanya tanpa gamepad"), L.t("Always", "Selalu"), L.t("Never", "Tidak pernah")});
        opacity(l, dim);
        if (!set.portrait()) choice(l, L.t("Second screen", "Layar kedua"), "second", new String[]{"off", "on"}, new String[]{L.t("Off", "Mati"), L.t("On", "Nyala")});
        else l.addView(Ui.note(this, L.t("Portrait mode shows the second screen under the game at all times.", "Mode potret selalu menampilkan layar kedua di bawah game.")));
        choice(l, L.t("Show frame rate", "Tampilkan FPS"), "fps", new String[]{"off", "on"}, new String[]{L.t("Off", "Mati"), L.t("On", "Nyala")});
        choice(l, L.t("FPS limit", "Batas FPS"), "fps.limit", new String[]{"auto", "60", "45", "30", "15"}, new String[]{L.t("Auto", "Otomatis"), "60 fps", "45 fps", "30 fps", "15 fps"});
        l.addView(Ui.actionRow(this, L.t("Controller layout", "Layout kontrol"), L.t("Move the buttons, change their size", "Geser tombol, ubah ukurannya"), v -> openLayoutPage(sc)));
        l.addView(Ui.actionRow(this, L.t("Game & second screen layout", "Pemetaan layar game & layar kedua"), L.t("Move and resize the game picture and the second screen", "Geser dan ubah ukuran gambar game dan layar kedua"), v -> openScreenMapEditor()));
        l.addView(Ui.sectionLabel(this, L.t("Appearance and more", "Tampilan dan lainnya")));
        choice(l, L.t("Screen orientation", "Orientasi layar"), "orient", new String[]{"landscape", "portrait"}, new String[]{L.t("Landscape", "Lanskap"), L.t("Portrait", "Potret")});
        renderScaleSlider(l);
        l.addView(Ui.actionRow(this, L.t("Theme color", "Warna tema"), Theme.label(set), v ->
            Theme.pick(this, set, () -> { Ui.apply(set); ui.post(this::reopenMenu); })));
        l.addView(Ui.actionRow(this, L.t("Cheats for this session", "Cheat untuk sesi ini"), L.t("Money, items and more while playing", "Uang, item, dan lainnya saat bermain"), v -> openCheats(sc)));
        l.addView(Ui.actionRow(this, L.t("More settings", "Setelan lebih banyak"), L.t("Mod Indonesia, language, saves and startup cheats", "Mod Indonesia, bahasa, save, dan cheat awal"), v -> openFullSettings()));
        l.addView(Ui.sectionLabel(this, L.t("Game", "Game")));
        l.addView(Ui.actionRow(this, L.t("Quit game", "Keluar dari game"), L.t("Save in the game first", "Simpan di game dulu"), v -> finish()));
        sc.addView(l);
        int menuW = Math.min(Ui.dp(this, 430), Math.round(getResources().getDisplayMetrics().widthPixels * 0.92f));
        dim.addView(sc, new FrameLayout.LayoutParams(menuW, -1, Gravity.END));
        addContentView(dim, new FrameLayout.LayoutParams(-1, -1));
        menu = dim;
        pad.release();
        showPad();
        first.requestFocus();
    }
    /** Rebuilds the open menu, so a new theme color or language shows at once. The game stays paused. */
    private void reopenMenu() {
        if (menu == null) return;
        menuBack = null;
        ((ViewGroup) menu.getParent()).removeView(menu);
        menu = null;
        openMenu();
    }
    /** The Controller layout page of the menu: move the controls, change the size of each one, or reset. */
    private void openLayoutPage(ScrollView sc) {
        // keep the page that opened this one and the button that had the focus, so a reset can build this page again
        // and Back still returns to the real main menu
        showLayoutPage(sc, sc.getChildAt(0), getCurrentFocus());
    }
    private void showLayoutPage(ScrollView sc, View mainPage, View from) {
        LinearLayout l = Ui.column(this);
        int p = Ui.dp(this, 18);
        l.setPadding(p, Ui.dp(this, 16), p, Ui.dp(this, 24));
        menuBack = () -> {
            menuBack = null;
            if (menu != null) menu.setBackgroundColor(0xb0000000);
            sc.removeAllViews(); sc.addView(mainPage); sc.scrollTo(0, mainPage.getHeight());
            if (from != null) from.requestFocus();
        };
        if (menu != null) menu.setBackgroundColor(0x60000000);  // let the buttons be seen behind the menu
        l.addView(Ui.topBar(this, L.t("Controller layout", "Layout kontrol"), v -> menuBack.run()));
        l.addView(Ui.note(this, L.t("Move a control to a comfortable place and pick it to change its size. Changes are kept when you choose Save in the moving screen.",
            "Geser kontrol ke tempat yang nyaman lalu ketuk untuk mengubah ukurannya. Perubahan disimpan saat kamu memilih Save di layar penggeseran.")));
        l.addView(Ui.actionRow(this, L.t("Move the buttons around", "Geser tombol-tombol"), L.t("Drag a control; Save keeps the changes", "Geser kontrol; Save menyimpan perubahan"), v -> openLayoutEditor()));
        l.addView(Ui.actionRow(this, L.t("Reset to the default layout", "Kembalikan ke layout bawaan"), L.t("Places and sizes of every control", "Posisi dan ukuran semua kontrol"), v -> {
            set.resetControls(set.orient());
            pad.reloadLayout();
            pad.setAlpha(set.opacity() / 100f);
            ui.post(() -> showLayoutPage(sc, mainPage, from));
        }));
        sc.removeAllViews(); sc.addView(l); sc.scrollTo(0, 0);
    }

    // ---- the moving screen: drag the controls, change the size of the picked one, save or cancel
    private View editorUi;
    private TextView editorTitle;
    private SeekBar editorSize;
    private int selectedElement = -1;
    private boolean editorSync;  // stops the slider listener from answering its own update

    /** Hides the menu and lets the player drag the controls. Save or Back keep the changes, Cancel or gamepad B drop them. */
    private void openLayoutEditor() {
        if (pad == null) return;
        editingLayout = true;
        editorReturn = getCurrentFocus();
        selectedElement = -1;
        if (menu != null) menu.setVisibility(View.INVISIBLE);
        pad.reloadLayout();
        pad.setAlpha(1f);  // easy to see and grab while moving
        pad.setVisibility(View.VISIBLE);
        pad.setEditing(true);

        FrameLayout holder = new FrameLayout(this);  // not clickable: touches outside the panel still reach the controls
        LinearLayout panel = Ui.column(this);
        panel.setBackground(Ui.round(this, 0xf0000000 | (Ui.CARD & 0x00ffffff), 16, 0x55ffffff));
        int q = Ui.dp(this, 14);
        panel.setPadding(q, q, q, q);
        editorTitle = Ui.medium(this, L.t("Drag a control to move it", "Geser kontrol untuk memindahkannya"), 15, Ui.TEXT);
        editorTitle.setGravity(Gravity.CENTER);
        panel.addView(editorTitle);
        editorSize = Ui.seekBar(this, 24, 12);  // 40% to 160% in steps of 5
        editorSize.setVisibility(View.GONE);
        editorSize.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar b, int v, boolean user) {
                if (editorSync || selectedElement < 0) return;
                int pct = 40 + v * 5;
                pad.setElementSize(selectedElement, pct);
                editorTitle.setText(pad.elementLabel(selectedElement) + " · " + pct + "%");
            }
            @Override public void onStartTrackingTouch(SeekBar b) { }
            @Override public void onStopTrackingTouch(SeekBar b) { }
        });
        panel.addView(editorSize);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, Ui.dp(this, 4), 0, 0);
        row.addView(Ui.rowButton(this, L.t("Save", "Simpan"), true, v -> saveLayoutAndClose()));
        row.addView(Ui.rowButton(this, L.t("Cancel", "Batal"), false, v -> cancelLayoutEditor()));
        panel.addView(row);
        int width = Math.min(Ui.dp(this, 330), getResources().getDisplayMetrics().widthPixels * 2 / 3);
        holder.addView(panel, new FrameLayout.LayoutParams(width, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL));
        addContentView(holder, new FrameLayout.LayoutParams(-1, -1));
        editorUi = holder;
        editorUi.post(this::positionEditorPanel);
    }
    /** Puts the editor panel as near to the middle of the screen as it goes without covering a control. */
    private void positionEditorPanel() {
        if (editorUi == null || pad == null) return;
        View panel = ((ViewGroup) editorUi).getChildAt(0);
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) panel.getLayoutParams();
        int w = lp.width;
        panel.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        lp.topMargin = Math.round(pad.freePanelY(w, panel.getMeasuredHeight()));
        panel.setLayoutParams(lp);
    }
    private void editorShowSelection(int element) {
        if (editorTitle == null || editorSize == null) return;
        editorSync = true;
        if (element < 0) {
            editorTitle.setText(L.t("Drag a control to move it", "Geser kontrol untuk memindahkannya"));
            editorSize.setVisibility(View.GONE);
        } else {
            int pct = pad.elementSize(element);
            editorTitle.setText(pad.elementLabel(element) + " · " + pct + "%");
            editorSize.setVisibility(View.VISIBLE);
            int want = Math.max(0, Math.min(editorSize.getMax(), (pct - 40) / 5));
            if (editorSize.getProgress() != want) editorSize.setProgress(want);
        }
        editorSync = false;
        positionEditorPanel();
    }
    private void saveLayoutAndClose() {
        if (!editingLayout) return;
        pad.saveLayout();
        closeLayoutEditor();
    }
    private void cancelLayoutEditor() {
        if (!editingLayout) return;
        pad.reloadLayout();  // everything changed in this screen is dropped
        closeLayoutEditor();
    }
    private void removeEditorUi() {
        if (editorUi != null && editorUi.getParent() != null) ((ViewGroup) editorUi.getParent()).removeView(editorUi);
        editorUi = null; editorTitle = null; editorSize = null;
        selectedElement = -1;
    }
    private void closeLayoutEditor() {
        if (!editingLayout) return;
        editingLayout = false;
        removeEditorUi();
        pad.setEditing(false);
        pad.setAlpha(set.opacity() / 100f);
        if (menu != null) menu.setVisibility(View.VISIBLE);
        showPad();
        if (editorReturn != null && menu != null) editorReturn.requestFocus();
        editorReturn = null;
    }
    /** Shows the cheats for this session in place of the menu; Back returns to the menu. */
    private void openCheats(ScrollView sc) {
        View main = sc.getChildAt(0);
        LinearLayout l = Ui.column(this);
        int p = Ui.dp(this, 18);
        l.setPadding(p, Ui.dp(this, 16), p, Ui.dp(this, 24));
        View from = getCurrentFocus();
        menuBack = () -> { menuBack = null; sc.removeAllViews(); sc.addView(main); sc.scrollTo(0, main.getHeight()); if (from != null) from.requestFocus(); };
        l.addView(Ui.topBar(this, L.t("Cheats", "Cheat"), v -> menuBack.run()));
        Cheats.fill(this, l, null);
        sc.removeAllViews(); sc.addView(l); sc.scrollTo(0, 0);
    }
    private void choice(LinearLayout l, String name, String key, String[] vals, String[] names) {
        int start = Math.max(0, Arrays.asList(vals).indexOf(set.get(key, vals[0])));
        final int[] idx = {start};
        Ui.ChoiceRow row = Ui.choiceRow(this, name, null, names[start], null);
        row.view.setOnClickListener(v -> {
            idx[0] = (idx[0] + 1) % vals.length;
            set.set(key, vals[idx[0]]);
            row.value.setText(names[idx[0]]);
            boolean n = set.layout().equals("nintendo");
            nativeSetLayout(n);
            pad.setNintendo(n);
            showPad();
            showSecond();
            if ("layout".equals(key)) showConnToast(virtualControllerName());
            if ("fps.limit".equals(key)) nativeSetFpsLimit(set.fpsLimit());
            if ("orient".equals(key)) {
                applyOrientation();
                menuStale = true;
                ui.postDelayed(() -> { if (menu != null) reopenMenu(); }, 450);
            }
        });
        l.addView(row.view);
    }
    /** Render resolution as a percentage slider (40-100), right in the pause menu: lower means cooler and steadier. */
    private void renderScaleSlider(LinearLayout l) {
        LinearLayout card = Ui.card(this);
        TextView t = Ui.medium(this, scaleTitle(set.renderScale()), 15, Ui.TEXT);
        card.addView(t);
        SeekBar s = Ui.seekBar(this, 12, (set.renderScale() - 40) / 5);  // 40% to 100% in steps of 5
        s.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar b, int v, boolean user) {
                int pct = 40 + v * 5;
                t.setText(scaleTitle(pct));
                if (user) { set.set("render.scale", "" + pct); nativeSetRenderScale(pct); }
            }
            @Override public void onStartTrackingTouch(SeekBar b) { }
            @Override public void onStopTrackingTouch(SeekBar b) { }
        });
        card.addView(s, new LinearLayout.LayoutParams(-1, -2));
        l.addView(card);
    }
    private String scaleTitle(int settingPct) {
        return L.t("Render resolution: ", "Resolusi render: ") + settingPct + "%";
    }
    private void opacity(LinearLayout l, View dim) {
        LinearLayout card = Ui.card(this);
        TextView t = Ui.medium(this, L.t("Touch button opacity: ", "Kecerahan tombol sentuh: ") + set.opacity() + "%", 15, Ui.TEXT);
        card.addView(t);
        SeekBar s = Ui.seekBar(this, 18, set.opacity() / 5 - 2);  // 10% to 100% in steps of 5
        s.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar b, int v, boolean user) {
                int o = 10 + v * 5;
                t.setText(L.t("Touch button opacity: ", "Kecerahan tombol sentuh: ") + o + "%");
                pad.setAlpha(o / 100f);
                dim.setBackgroundColor(0x30000000);  // show the buttons as they will look
                if (user) set.set("opacity", "" + o);
            }
            @Override public void onStartTrackingTouch(SeekBar b) { }
            @Override public void onStopTrackingTouch(SeekBar b) { dim.setBackgroundColor(0xb0000000); }
        });
        card.addView(s, new LinearLayout.LayoutParams(-1, -2));
        l.addView(card);
    }
    private void menuUp() { if (menuBack != null) menuBack.run(); else closeMenu(); }
    private void closeMenu() {
        if (editingScreen) {  // leaving the game menu while the screen mapping editor is still open: drop the changes
            editingScreen = false;
            removeScreenEditor();
            showPad();
        }
        if (editingLayout) {  // leaving the game menu while the layout editor is still open: drop the changes
            editingLayout = false;
            removeEditorUi();
            pad.reloadLayout();
            pad.setEditing(false);
            pad.setAlpha(set.opacity() / 100f);
        }
        if (menu == null) return;
        menuBack = null;
        ((ViewGroup) menu.getParent()).removeView(menu);
        menu = null;
        menuStale = false;
        showPad();
        mSurface.requestFocus();
        nativePauseGame(false);
    }

    // ---- game screen mapping editor ("Pemetaan layar game"): drag and resize the 16:9 picture box
    private void openScreenMapEditor() {
        if (pad == null || editingScreen || !(mLayout instanceof RelativeLayout)) return;
        int W = mLayout.getWidth(), H = mLayout.getHeight();
        if (W == 0 || H == 0) { ui.postDelayed(this::openScreenMapEditor, 80); return; }
        editingScreen = true;
        screenEditorReturn = getCurrentFocus();
        nativePauseGame(true);
        if (menu != null) menu.setVisibility(View.INVISIBLE);
        pad.release();
        pad.setVisibility(View.GONE);
        boolean portrait = set.portrait();
        float[] defG = ScreenMapEditor.defaultGameRect(portrait, W, H);
        float[] r = set.screenRect(set.orient());
        float[] defD = ScreenMapEditor.defaultDeckRect(W, H);
        float[] d = set.deckRect(set.orient());
        if (d == null) d = defD;
        screenEditor = new ScreenMapEditor(this, portrait,
            r != null ? r[0] : defG[0], r != null ? r[1] : defG[1], r != null ? r[2] : defG[2],
            d[0], d[1], d[2], d[3]);
        addContentView(screenEditor, new FrameLayout.LayoutParams(-1, -1));
        FrameLayout holder = new FrameLayout(this);
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setBackground(Ui.round(this, 0xf0000000 | (Ui.CARD & 0x00ffffff), 16, 0x55ffffff));
        bar.setPadding(Ui.dp(this, 6), Ui.dp(this, 6), Ui.dp(this, 6), Ui.dp(this, 6));
        bar.addView(Ui.rowButton(this, L.t("Reset", "Reset"), false, v -> {
            float[] g2 = ScreenMapEditor.defaultGameRect(set.portrait(), Math.max(1, mLayout.getWidth()), Math.max(1, mLayout.getHeight()));
            float[] d2 = ScreenMapEditor.defaultDeckRect(Math.max(1, mLayout.getWidth()), Math.max(1, mLayout.getHeight()));
            if (screenEditor != null) { screenEditor.resetGame(g2[0], g2[1], g2[2]); screenEditor.resetDeck(d2[0], d2[1], d2[2], d2[3]); }
        }));
        bar.addView(Ui.rowButton(this, L.t("Cancel", "Batal"), false, v -> cancelScreenEditor()));
        bar.addView(Ui.rowButton(this, L.t("Save", "Simpan"), true, v -> saveScreenEditor()));
        int bw = Math.min(Ui.dp(this, 400), W * 4 / 5);
        FrameLayout.LayoutParams bp = new FrameLayout.LayoutParams(bw, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        bp.topMargin = Ui.dp(this, 12);
        holder.addView(bar, bp);
        addContentView(holder, new FrameLayout.LayoutParams(-1, -1));
        screenEditorUi = holder;
        Perf.log(this, "perf: screen editor open orient=" + set.orient() + " screen=" + W + "x" + H);
    }
    private void saveScreenEditor() {
        if (!editingScreen || screenEditor == null) return;
        set.setScreenRect(set.orient(), screenEditor.gameX(), screenEditor.gameY(), screenEditor.gameW());
        if (set.portrait()) set.setDeckRect(set.orient(), screenEditor.deckX(), screenEditor.deckY(), screenEditor.deckW(), screenEditor.deckH());
        closeScreenEditor();
        applyLayout();
    }
    private void cancelScreenEditor() { if (editingScreen) closeScreenEditor(); }
    private void removeScreenEditor() {
        if (screenEditor != null && screenEditor.getParent() != null) ((ViewGroup) screenEditor.getParent()).removeView(screenEditor);
        screenEditor = null;
        if (screenEditorUi != null && screenEditorUi.getParent() != null) ((ViewGroup) screenEditorUi.getParent()).removeView(screenEditorUi);
        screenEditorUi = null;
    }
    private void closeScreenEditor() {
        if (!editingScreen) return;
        editingScreen = false;
        removeScreenEditor();
        if (menu != null) menu.setVisibility(View.VISIBLE);
        showPad();
        if (screenEditorReturn != null && menu != null) screenEditorReturn.requestFocus();
        screenEditorReturn = null;
    }
}
