package com.amee.rf4s;

import android.app.Presentation;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.hardware.display.DisplayManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import android.util.LruCache;
import android.view.Display;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import java.util.HashSet;

/** The bottom screen of the 3DS version on a second display: map, clock, money, health, bag and the two tabs. */
final class SecondScreen extends Presentation {
    /** The display next to the one the game is on, or null when the device has only one. */
    static Display find(Context c, Display game) {
        DisplayManager m = (DisplayManager) c.getSystemService(Context.DISPLAY_SERVICE);
        int own = game == null ? Display.DEFAULT_DISPLAY : game.getDisplayId();
        for (Display d : m.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)) if (d.getDisplayId() != own) return d;
        for (Display d : m.getDisplays()) if (d.getDisplayId() != own && (d.getFlags() & Display.FLAG_PRIVATE) == 0) return d;
        return null;
    }

    private final Panel panel;
    SecondScreen(Context c, Display d) { super(c, d); panel = new Panel(getContext()); }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        setup(getWindow(), panel);
        setContentView(panel);
        setCancelable(false);
    }
    static void setup(android.view.Window w, Panel panel) {
        // The gamepad must keep talking to the game, so this window never takes the input focus; touches still arrive
        w.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON | WindowManager.LayoutParams.FLAG_FULLSCREEN);
        w.getAttributes().layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        panel.setSystemUiVisibility(View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
    }
    @Override protected void onStart() { super.onStart(); panel.start(); }
    @Override protected void onStop() { panel.stop(); super.onStop(); }

    /** Shows {@link Deck} on an Android canvas and feeds it with what the game reports. */
    static final class Panel extends View implements Deck.Gfx {
        private static final class Art extends Deck.Pic { Bitmap bitmap; }
        private final Handler ui = new Handler(Looper.getMainLooper());
        private final LruCache<String, Art> pics = new LruCache<String, Art>(64 << 20) {
            @Override protected int sizeOf(String k, Art v) { return v.bitmap.getByteCount(); }
        };
        private final HashSet<String> asked = new HashSet<>();
        // FILTER_BITMAP_FLAG is off on purpose: pictures on the second screen stay pixel-sharp when stretched (nearest neighbour)
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
        private final Paint t = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
        private final Typeface[] faces = {Typeface.create("sans-serif", Typeface.NORMAL), Typeface.create("sans-serif-medium", Typeface.BOLD), Typeface.create("sans-serif", Typeface.ITALIC)};
        private final RectF r = new RectF();
        private final Deck deck = new Deck();
        private HandlerThread thread;
        private Handler work;
        private Canvas c;
        private String state = "";
        private int stateSeq = -1;
        private boolean running, moved, dirty;
        private float downY;

        Panel(Context c) { super(c); setBackgroundColor(0xff050807); }

        void start() {
            if (running) return;
            running = true;
            stateSeq = -1;
            thread = new HandlerThread("second screen"); thread.start();
            work = new Handler(thread.getLooper());
            ui.post(tick);
        }
        void stop() {
            if (!running) return;
            running = false;
            ui.removeCallbacksAndMessages(null);
            release();
            thread.quitSafely();
            asked.clear();
            GameActivity.nativeState(false);
        }
        private final Runnable tick = new Runnable() {
            @Override public void run() {
                if (!running) return;
                // the game keeps its data ready; only ask for the text when it really changed, so an idle screen costs almost nothing
                int seq = GameActivity.nativeStateSeq();
                if (seq != stateSeq) {
                    stateSeq = seq;
                    String now = GameActivity.nativeState(true);
                    if (!now.equals(state)) { state = now; deck.s = Deck.State.read(now); dirty = true; }
                }
                if (dirty || deck.moving()) { dirty = false; invalidate(); }
                ui.postDelayed(this, 33);
            }
        };
        @Override protected void onSizeChanged(int w, int h, int ow, int oh) { dirty = true; }
        @Override protected void onDraw(Canvas canvas) {
            c = canvas;
            deck.draw(this, getWidth(), getHeight(), SystemClock.uptimeMillis());
        }

        // ---- Deck.Gfx
        @Override public void box(float x, float y, float w, float h, float round, int top, int bottom) {
            if (top == bottom) p.setColor(top);
            else { p.setColor(0xff000000); p.setShader(new LinearGradient(0, y, 0, y + h, top, bottom, Shader.TileMode.CLAMP)); }
            p.setStyle(Paint.Style.FILL);
            r.set(x, y, x + w, y + h);
            if (round > 0) c.drawRoundRect(r, round, round, p); else c.drawRect(r, p);
            p.setShader(null);
        }
        @Override public void frame(float x, float y, float w, float h, float round, float thick, int color) {
            p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(thick); p.setColor(color);
            r.set(x, y, x + w, y + h); c.drawRoundRect(r, round, round, p);
        }
        @Override public void dot(float x, float y, float radius, int color) { p.setStyle(Paint.Style.FILL); p.setColor(color); c.drawCircle(x, y, radius, p); }
        @Override public void line(float x1, float y1, float x2, float y2, float thick, int color, float dash) {
            p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(thick); p.setColor(color);
            if (dash <= 0) { c.drawLine(x1, y1, x2, y2, p); return; }
            float len = (float) Math.hypot(x2 - x1, y2 - y1), dx = (x2 - x1) / len, dy = (y2 - y1) / len;
            for (float i = 0; i < len; i += 2 * dash) { float e = Math.min(len, i + dash); c.drawLine(x1 + dx * i, y1 + dy * i, x1 + dx * e, y1 + dy * e, p); }
        }
        @Override public void text(String s, float x, float y, float size, int style, int align, int color) {
            t.setTypeface(faces[style]); t.setTextSize(size); t.setColor(color);
            t.setTextAlign(align == 0 ? Paint.Align.LEFT : align == 1 ? Paint.Align.CENTER : Paint.Align.RIGHT);
            c.drawText(s, x, y, t);
        }
        @Override public float width(String s, float size, int style) { t.setTypeface(faces[style]); t.setTextSize(size); return t.measureText(s); }
        @Override public void image(Deck.Pic q, float x, float y, float w, float h, float alpha) {
            p.setStyle(Paint.Style.FILL); p.setColor(0xff000000); p.setAlpha(Math.round(255 * alpha));
            r.set(x, y, x + w, y + h); c.drawBitmap(((Art) q).bitmap, null, r, p);
            p.setAlpha(255);
        }
        @Override public void clip(float x, float y, float w, float h) { c.save(); c.clipRect(x, y, x + w, y + h); }
        @Override public void unclip() { c.restore(); }
        @Override public Deck.Pic pic(String name, boolean trim, int times) {
            Art a = pics.get(name);
            if (a == null && running && !name.isEmpty() && asked.add(name)) work.post(() -> {
                int[] d = GameActivity.nativePicture(name, trim, times);
                if (d == null) { ui.postDelayed(() -> asked.remove(name), 2000); return; }  // the game may still be starting
                Art n = new Art();
                n.w = d[0]; n.h = d[1]; n.l = d[2]; n.t = d[3]; n.r = d[4]; n.b = d[5];
                n.bitmap = Bitmap.createBitmap(d, 6, d[0], d[0], d[1], Bitmap.Config.ARGB_8888);
                n.bitmap.setHasMipMap(true);  // stays smooth when drawn smaller
                ui.post(() -> { pics.put(name, n); asked.remove(name); dirty = true; });
            });
            return a;
        }

        // ---- touch: the bag and notebook tabs open the same menus as on the 3DS, a tap on the map switches between map and bag
        private static final int[] BUTTON = {TouchPad.START, TouchPad.SELECT};
        private static void press(int tab, boolean down) {
            if (tab == 2) { if (down) GameActivity.nativeEscape(); return; }
            GameActivity g = GameActivity.current; if (g != null) g.tab(BUTTON[tab], down);
        }
        private void release() { if (deck.held >= 0) { press(deck.held, false); deck.held = -1; dirty = true; } }
        private static boolean in(float[] b, float x, float y) { return x >= b[0] && x < b[0] + b[2] && y >= b[1] && y < b[1] + b[3]; }
        @Override public boolean onTouchEvent(MotionEvent e) {
            float x = e.getX(), y = e.getY();
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downY = y; moved = false;
                    if (deck.usable()) for (int i = 0; i < 3; i++) if (in(deck.tab[i], x, y)) { deck.held = i; press(i, true); dirty = true; }
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (deck.held < 0 && deck.bag && (moved || Math.abs(y - downY) > getHeight() / 50f)) { deck.scroll -= y - downY; downY = y; moved = true; dirty = true; }
                    return true;
                case MotionEvent.ACTION_UP:
                    if (deck.held < 0 && !moved && deck.usable() && in(deck.body, x, y)) { deck.bag = !deck.bag; deck.scroll = 0; dirty = true; performClick(); }
                    release(); return true;
                case MotionEvent.ACTION_CANCEL:
                    release(); return true;
                default: return true;
            }
        }
        @Override public boolean performClick() { return super.performClick(); }
    }
}
