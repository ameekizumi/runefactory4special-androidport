package com.amee.rf4s;

import android.app.ActivityOptions;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.graphics.Typeface;
import android.hardware.display.DisplayManager;
import android.hardware.input.InputManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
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
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.libsdl.app.SDLActivity;

public final class GameActivity extends SDLActivity implements InputManager.InputDeviceListener, TouchPad.Listener {
    static native void nativeSetLayout(boolean nintendo);
    static native void nativeTouch(int buttons, int lx, int ly, int rx, int ry, int lt, int rt);
    static native void nativePauseGame(boolean paused);
    static native float nativeFps();
    static native String nativeState(boolean on);
    static native int nativeStateSeq();  // goes up when the second screen data changed
    static native void nativeEscape();
    static native int[] nativePicture(String name, boolean trim, int times);
    static GameActivity current;

    private Settings set;
    private TouchPad pad;
    private View menu;
    private Runnable menuBack;  // set while a page of the menu is open
    private TextView fps;
    private SecondScreen second;
    private boolean started;
    private boolean editingLayout;  // the player is moving the on-screen buttons around
    private View editorReturn;      // the menu button that had the focus before the layout editor
    private final int[] touch = new int[7];  // what the on-screen buttons hold down
    private int tabs;  // what the second screen holds down
    private final Handler ui = new Handler(Looper.getMainLooper());

    @Override protected String[] getLibraries() { return new String[]{"SDL2", "main"}; }
    @Override protected String[] getArguments() {
        File ext = getExternalFilesDir(null);
        List<String> a = new ArrayList<>(Arrays.asList("game=" + set.game(), "save=" + new File(ext, "save"), "log=" + new File(ext, "log.txt"), "layout=" + set.layout(), "cheats=" + Cheats.chosen(set)));
        if (new File(ext, "trace").exists()) a.add("trace=1");
        return a.toArray(new String[0]);
    }

    /** SDL picks an orientation from the window size, which can turn out to be portrait; this game is always landscape. */
    @Override public void setOrientationBis(int w, int h, boolean resizable, String hint) { setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE); }

    @Override protected void onCreate(Bundle b) {
        set = new Settings(this);
        Ui.apply(set);
        super.onCreate(b);
        if (mLayout == null) return;  // SDL could not load its libraries and shows its own message
        current = this;
        pad = new TouchPad(this, this, set);
        pad.setNintendo(set.layout().equals("nintendo"));
        pad.setAlpha(set.opacity() / 100f);
        addContentView(pad, new FrameLayout.LayoutParams(-1, -1));
        fps = Ui.text(this, "", 14, 0xffffffff);
        fps.setShadowLayer(4, 0, 0, 0xff000000); fps.setTypeface(Typeface.MONOSPACE);
        fps.setPadding(Ui.dp(this, 8), Ui.dp(this, 4), 0, 0);
        addContentView(fps, new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.START));
        ((InputManager) getSystemService(INPUT_SERVICE)).registerInputDeviceListener(this, ui);
        ((DisplayManager) getSystemService(DISPLAY_SERVICE)).registerDisplayListener(displays, ui);
        showPad();
        ui.postDelayed(tick, 1000);
        ui.postDelayed(keyboard, 1000);
    }
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            fps.setVisibility(set.get("fps", "off").equals("on") ? View.VISIBLE : View.GONE);
            fps.setText(String.format("%.0f fps", nativeFps()));
            ui.postDelayed(this, 1000);
        }
    };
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
    @Override protected void onStart() { super.onStart(); started = true; showSecond(); }
    @Override protected void onStop() { started = false; showSecond(); super.onStop(); }

    @Override protected void onDestroy() {
        ((DisplayManager) getSystemService(DISPLAY_SERVICE)).unregisterDisplayListener(displays);
        ui.removeCallbacksAndMessages(null);
        ((InputManager) getSystemService(INPUT_SERVICE)).unregisterInputDeviceListener(this);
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
        // a touch that missed every on-screen control: the game's own touch screen, handled exactly as if the pad were hidden
        if (mSurface != null) mSurface.dispatchTouchEvent(e);
    }
    @Override public void padSelect(int element) {
        selectedElement = element;
        if (editingLayout) editorShowSelection(element);
    }
    @Override public void padMoved(int element) {
        if (editingLayout) positionEditorPanel();
    }
    @Override public void padMenu() { openMenu(); }

    // ---- Android Back opens the menu
    @Override public boolean dispatchKeyEvent(KeyEvent e) {
        boolean back = e.getKeyCode() == KeyEvent.KEYCODE_BACK && (e.getFlags() & KeyEvent.FLAG_FALLBACK) == 0;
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
        return menu != null ? getWindow().superDispatchGenericMotionEvent(e) : super.dispatchGenericMotionEvent(e);
    }
    @Override public void onBackPressed() {
        if (editingLayout) saveLayoutAndClose();
        else if (menu != null) menuUp();
        else openMenu();
    }

    private void openMenu() {
        if (menu != null || pad == null) return;
        nativePauseGame(true);
        FrameLayout dim = new FrameLayout(this);
        dim.setBackgroundColor(0xb0000000); dim.setClickable(true);
        ScrollView sc = new ScrollView(this);
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        int p = Ui.dp(this, 24);
        l.setPadding(p, p, p, p);
        l.addView(Ui.text(this, "Game paused", 22, Ui.TEXT));
        View first = Ui.button(this, "Resume", true, v -> closeMenu());
        l.addView(first);
        choice(l, "Button layout", "layout", new String[]{"xbox", "nintendo"}, new String[]{"Xbox", "Nintendo"});
        choice(l, "Touch buttons", "touch", new String[]{"auto", "on", "off"}, new String[]{"Only without a gamepad", "Always", "Never"});
        opacity(l, dim);
        choice(l, "Second screen", "second", new String[]{"off", "on"}, new String[]{"Off", "On"});
        choice(l, "Show frame rate", "fps", new String[]{"off", "on"}, new String[]{"Off", "On"});
        l.addView(Ui.button(this, "Controller layout…", false, v -> openLayoutPage(sc)));
        l.addView(Ui.button(this, "Theme color: " + Theme.label(set), false, v ->
            Theme.pick(this, set, () -> { Ui.apply(set); ui.post(this::reopenMenu); })));
        l.addView(Ui.button(this, "Cheats", false, v -> openCheats(sc)));
        l.addView(Ui.button(this, "Quit game (save first)", false, v -> finish()));
        sc.addView(l); sc.setBackgroundColor(Ui.BG);
        dim.addView(sc, new FrameLayout.LayoutParams(Ui.dp(this, 420), -1, Gravity.END));
        addContentView(dim, new FrameLayout.LayoutParams(-1, -1));
        menu = dim;
        pad.release();
        showPad();
        first.requestFocus();
    }
    /** Rebuilds the open menu, so a new theme color shows at once. The game stays paused. */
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
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        int p = Ui.dp(this, 24);
        l.setPadding(p, p, p, p);
        l.addView(Ui.text(this, "Controller layout", 22, Ui.TEXT));
        TextView note = Ui.text(this, "Move a control to a comfortable place and pick it to change its size. Changes are kept when you choose Save in the moving screen.", 14, Ui.DIM);
        note.setPadding(0, Ui.dp(this, 6), 0, Ui.dp(this, 6));
        l.addView(note);
        menuBack = () -> {
            menuBack = null;
            if (menu != null) menu.setBackgroundColor(0xb0000000);
            sc.removeAllViews(); sc.addView(mainPage); sc.scrollTo(0, mainPage.getHeight());
            if (from != null) from.requestFocus();
        };
        if (menu != null) menu.setBackgroundColor(0x60000000);  // let the buttons be seen behind the menu
        View back = Ui.button(this, "Back to the menu", true, v -> menuBack.run());
        l.addView(back);
        l.addView(Ui.button(this, "Move the buttons around", false, v -> openLayoutEditor()));
        l.addView(Ui.button(this, "Reset to the default layout", false, v -> {
            set.resetControls();
            pad.reloadLayout();
            pad.setAlpha(set.opacity() / 100f);
            ui.post(() -> showLayoutPage(sc, mainPage, from));
        }));
        sc.removeAllViews(); sc.addView(l); sc.scrollTo(0, 0);
        back.requestFocus();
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
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable();
        g.setCornerRadius(Ui.dp(this, 14));
        g.setColor(0xf0000000 | (Ui.BG & 0x00ffffff));
        g.setStroke(Ui.dp(this, 1), 0x55ffffff);
        panel.setBackground(g);
        int q = Ui.dp(this, 14);
        panel.setPadding(q, q, q, q);
        editorTitle = Ui.text(this, "Drag a control to move it", 15, Ui.TEXT);
        editorTitle.setGravity(Gravity.CENTER);
        panel.addView(editorTitle);
        editorSize = new SeekBar(this);
        editorSize.setMax(24);  // 40% to 160% in steps of 5
        editorSize.setVisibility(View.GONE);
        editorSize.setPadding(Ui.dp(this, 8), 0, Ui.dp(this, 8), 0);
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
        Button save = Ui.button(this, "Save", true, v -> saveLayoutAndClose());
        Button cancel = Ui.button(this, "Cancel", false, v -> cancelLayoutEditor());
        for (Button b : new Button[]{save, cancel}) {
            b.setGravity(Gravity.CENTER); b.setTextSize(15); b.setPadding(0, 0, 0, 0);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, Ui.dp(this, 46), 1);
            lp.setMargins(Ui.dp(this, 3), Ui.dp(this, 8), Ui.dp(this, 3), 0);
            row.addView(b, lp);
        }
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
            editorTitle.setText("Drag a control to move it");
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
    /** Shows the cheats in place of the menu; Back returns to the menu. */
    private void openCheats(ScrollView sc) {
        View main = sc.getChildAt(0);
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        int p = Ui.dp(this, 24);
        l.setPadding(p, p, p, p);
        l.addView(Ui.text(this, "Cheats", 22, Ui.TEXT));
        View from = getCurrentFocus();
        menuBack = () -> { menuBack = null; sc.removeAllViews(); sc.addView(main); sc.scrollTo(0, main.getHeight()); if (from != null) from.requestFocus(); };
        View back = Ui.button(this, "Back to the menu", true, v -> menuBack.run());
        l.addView(back);
        Cheats.fill(this, l, null);
        sc.removeAllViews(); sc.addView(l); sc.scrollTo(0, 0);
        back.requestFocus();
    }
    private void choice(LinearLayout l, String name, String key, String[] vals, String[] names) {
        Button b = Ui.button(this, "", false, null);
        b.setText(name + ": " + names[Math.max(0, Arrays.asList(vals).indexOf(set.get(key, vals[0])))]);
        b.setOnClickListener(v -> {
            int i = (Arrays.asList(vals).indexOf(set.get(key, vals[0])) + 1) % vals.length;
            set.set(key, vals[i]);
            b.setText(name + ": " + names[i]);
            boolean n = set.layout().equals("nintendo");
            nativeSetLayout(n);
            pad.setNintendo(n);
            showPad();
            showSecond();
        });
        l.addView(b);
    }
    private void opacity(LinearLayout l, View dim) {
        TextView t = Ui.text(this, "Touch button opacity: " + set.opacity() + "%", 16, Ui.TEXT);
        t.setPadding(Ui.dp(this, 18), Ui.dp(this, 14), 0, 0);
        SeekBar s = new SeekBar(this);
        s.setMax(18); s.setProgress(set.opacity() / 5 - 2); s.setKeyProgressIncrement(1);  // 10% to 100% in steps of 5
        s.setPadding(Ui.dp(this, 24), Ui.dp(this, 12), Ui.dp(this, 24), Ui.dp(this, 12));
        s.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar b, int v, boolean user) {
                int o = 10 + v * 5;
                t.setText("Touch button opacity: " + o + "%");
                pad.setAlpha(o / 100f);
                dim.setBackgroundColor(0x30000000);  // show the buttons as they will look
                if (user) set.set("opacity", "" + o);
            }
            @Override public void onStartTrackingTouch(SeekBar b) { }
            @Override public void onStopTrackingTouch(SeekBar b) { }
        });
        l.addView(t); l.addView(s);
    }
    private void menuUp() { if (menuBack != null) menuBack.run(); else closeMenu(); }
    private void closeMenu() {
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
        showPad();
        mSurface.requestFocus();
        nativePauseGame(false);
    }
}
