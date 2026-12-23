package com.amee.rf4s;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.MotionEvent;
import android.view.View;

/**
 * On-screen buttons. The whole state is worked out again from all fingers on every touch event.
 * Kept cheap for slow phones: the picture is only drawn again when something on it changes, the cross is built once,
 * and opacity is applied while drawing instead of through a full screen picture in between.
 *
 * A finger that lands on a button, the stick or the cross belongs to these controls. A finger that lands anywhere else
 * is handed to the game as its own touch screen, so the game touch works in every mode and not only with the pad hidden.
 * While editing, the player moves every control and changes the size of each one from the Back menu; nothing is saved
 * until the player chooses Save.
 */
final class TouchPad extends View {
    interface Listener {
        void padState(int buttons, int lx, int ly, int rx, int ry, int lt, int rt);
        void padMenu();
        /** A touch that did not land on any on-screen control: the game's own touch screen. */
        void padTouch(MotionEvent e);
        /** A touch that landed on the second screen area shown under the game in portrait mode. */
        void padDeck(MotionEvent e);
        /** The control the player picked while moving them, or -1 when none is picked. */
        void padSelect(int element);
        /** The player let go of a control after moving it. */
        void padMoved(int element);
    }

    // SDL controller buttons
    static final int A = 0, B = 1, X = 2, Y = 3, SELECT = 4, START = 6, L1 = 9, R1 = 10, UP = 11, DOWN = 12, LEFT = 13, RIGHT = 14, L2 = 100, R2 = 101, MENU = 102;

    // names under which the places and sizes of the controls are saved; 0..10 are the keys, then the stick and the cross
    private static final String[] NAMES = {"a", "b", "x", "y", "lb", "lt", "rb", "rt", "select", "start", "menu", "stick", "dpad"};
    private static final int STICK_E = 11, DPAD_E = 12, ELEMENTS = 13;
    private static final String[] ARROWS = {"▲", "▼", "◀", "▶"};
    private static final float[][] ARROW_POS = {{0, -1}, {0, 1}, {-1, 0}, {1, 0}};
    private static final int EDGE = 0xd01e1e1e, CAP = 0xc0464646, LETTER = 0xffd2d2d2;

    private static final class Key { int id; String label; float x, y, r; boolean down; }

    private final Key[] keys = new Key[11];
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), line = new Paint(Paint.ANTI_ALIAS_FLAG), text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Listener out;
    private final Settings set;
    private final RectF box = new RectF();
    private final Path crossPath = new Path(), scratchPath = new Path();
    private final MotionEvent.PointerProperties[] props = new MotionEvent.PointerProperties[10];
    private final MotionEvent.PointerCoords[] coords = new MotionEvent.PointerCoords[10];
    private final float[] scale = new float[ELEMENTS], baseR = new float[ELEMENTS];
    private final RectF gameRect = new RectF(), deckRect = new RectF();
    private boolean nintendo, portrait;
    private float u, stickX, stickY, stickR, knobX, knobY, padX, padY, padR;
    private int stickFinger = -1, dpad, sent = -1, sentLx, sentLy, sentLt, sentRt;
    private int width, height;
    private long owned;  // bit n: pointer n belongs to the pad, not to the game touch screen
    private long gameBits, deckBits;  // free fingers handed to the game touch screen / to the second screen view
    private boolean editing;
    private int dragElement = -1, dragFinger = -1, selected = -1;
    private float grabDx, grabDy;

    TouchPad(Context c, Listener l, Settings s) {
        super(c);
        out = l;
        set = s;
        line.setStyle(Paint.Style.STROKE);
        text.setTextAlign(Paint.Align.CENTER); text.setTypeface(Typeface.DEFAULT_BOLD);
        for (int i = 0; i < keys.length; i++) keys[i] = new Key();
        for (int i = 0; i < props.length; i++) { props[i] = new MotionEvent.PointerProperties(); coords[i] = new MotionEvent.PointerCoords(); }
        for (int i = 0; i < ELEMENTS; i++) scale[i] = 1f;
    }
    void setNintendo(boolean n) { nintendo = n; place(width, height); invalidate(); }
    /** Portrait mode uses its own usual button places and its own saved layout. */
    void setPortrait(boolean p) {
        if (portrait == p) return;
        portrait = p; place(width, height); invalidate();
    }
    /** Rectangle of the game picture on the screen; touches outside it do not go to the game. */
    void setGameRect(float x, float y, float w, float h) { gameRect.set(x, y, x + Math.max(1, w), y + Math.max(1, h)); }
    /** Rectangle of the second screen under the game in portrait mode, empty when there is none. */
    void setDeckRect(float x, float y, float w, float h) {
        if (w > 0 && h > 0) deckRect.set(x, y, x + w, y + h); else deckRect.setEmpty();
    }
    private String orient() { return portrait ? "portrait" : "landscape"; }
    /** Reads the saved places and sizes again, for example after Cancel or a reset. */
    void reloadLayout() { place(width, height); invalidate(); }
    /** While editing, fingers drag the controls instead of playing the game. */
    void setEditing(boolean e) {
        if (editing == e) return;
        editing = e; dragElement = -1; dragFinger = -1; selected = -1;
        if (e) release();
        owned = 0; gameBits = 0; deckBits = 0;
        invalidate();
    }
    boolean editing() { return editing; }
    int selected() { return selected; }

    private void key(int i, int id, String label, float x, float y, float r) {
        Key k = keys[i]; k.id = id; k.label = label; k.x = x; k.y = y; k.r = r;
    }
    private void applyRadius(int i) {
        float r = baseR[i] * scale[i];
        if (i == STICK_E) stickR = r;
        else if (i == DPAD_E) { padR = r; cross(); }
        else keys[i].r = r;
    }
    private void place(int w, int h) {
        width = w; height = h;
        if (w == 0) return;
        if (gameRect.isEmpty()) gameRect.set(0, 0, w, h);
        String o = orient();
        // portrait: 1 unit = 1% of the width; landscape: 1% of the height on a 16:9 screen
        u = portrait ? w / 170f : Math.min(h / 100f, w / 170f);
        float fx, fy, d, sx, sy, dx, dy;
        if (portrait) {
            // portrait design: the game and the second screen sit on top, every control lives in the lower button area
            for (int i = 0; i < 4; i++) baseR[i] = 0.042f * w;
            for (int i = 4; i < 8; i++) baseR[i] = 0.045f * w;
            baseR[8] = baseR[9] = 0.037f * w;
            baseR[10] = 0.042f * w;
            baseR[STICK_E] = 0.115f * w;
            baseR[DPAD_E] = 0.09f * w;
            fx = 0.77f * w; fy = 0.837f * h; d = 0.095f * w;
            key(0, nintendo ? B : A, nintendo ? "B" : "A", fx, fy + d, baseR[0]);
            key(1, nintendo ? A : B, nintendo ? "A" : "B", fx + d, fy, baseR[1]);
            key(2, nintendo ? Y : X, nintendo ? "Y" : "X", fx - d, fy, baseR[2]);
            key(3, nintendo ? X : Y, nintendo ? "X" : "Y", fx, fy - d, baseR[3]);
            key(4, L1, nintendo ? "L" : "LB", 0.103f * w, 0.663f * h, baseR[4]);
            key(5, L2, nintendo ? "ZL" : "LT", 0.103f * w, 0.619f * h, baseR[5]);
            key(6, R1, nintendo ? "R" : "RB", 0.89f * w, 0.663f * h, baseR[6]);
            key(7, R2, nintendo ? "ZR" : "RT", 0.89f * w, 0.619f * h, baseR[7]);
            key(8, SELECT, "−", 0.448f * w, 0.952f * h, baseR[8]);
            key(9, START, "+", 0.552f * w, 0.952f * h, baseR[9]);
            key(10, MENU, "≡", 0.513f * w, 0.619f * h, baseR[10]);
            sx = 0.186f * w; sy = 0.837f * h; dx = 0.22f * w; dy = 0.725f * h;
        } else {
            fx = w - 21 * u; fy = h - 24 * u; d = 11.5f * u;
            for (int i = 0; i < 4; i++) baseR[i] = 7 * u;
            for (int i = 4; i < 8; i++) baseR[i] = 6 * u;
            for (int i = 8; i < 11; i++) baseR[i] = 4.5f * u;
            baseR[STICK_E] = 14 * u;
            baseR[DPAD_E] = 11 * u;
            key(0, nintendo ? B : A, nintendo ? "B" : "A", fx, fy + d, baseR[0]);
            key(1, nintendo ? A : B, nintendo ? "A" : "B", fx + d, fy, baseR[1]);
            key(2, nintendo ? Y : X, nintendo ? "Y" : "X", fx - d, fy, baseR[2]);
            key(3, nintendo ? X : Y, nintendo ? "X" : "Y", fx, fy - d, baseR[3]);
            key(4, L1, nintendo ? "L" : "LB", 13 * u, 25 * u, baseR[4]);
            key(5, L2, nintendo ? "ZL" : "LT", 13 * u, 10 * u, baseR[5]);
            key(6, R1, nintendo ? "R" : "RB", w - 13 * u, 25 * u, baseR[6]);
            key(7, R2, nintendo ? "ZR" : "RT", w - 13 * u, 10 * u, baseR[7]);
            key(8, SELECT, "−", w / 2f - 12 * u, h - 7 * u, baseR[8]);
            key(9, START, "+", w / 2f + 12 * u, h - 7 * u, baseR[9]);
            key(10, MENU, "≡", w / 2f, 6 * u, baseR[10]);
            sx = 22 * u; sy = h - 24 * u; dx = 50 * u; dy = h - 15 * u;
        }
        for (int i = 0; i < ELEMENTS; i++) {  // the player's own places win over the usual ones
            float[] p = set.controlPos(o, NAMES[i]);
            if (p == null) continue;
            float x = p[0] * w, y = p[1] * h;
            if (i == STICK_E) { sx = x; sy = y; }
            else if (i == DPAD_E) { dx = x; dy = y; }
            else { keys[i].x = x; keys[i].y = y; }
        }
        stickX = sx; stickY = sy; knobX = sx; knobY = sy;
        padX = dx; padY = dy;
        for (int i = 0; i < ELEMENTS; i++) {
            scale[i] = set.controlSize(o, NAMES[i]) / 100f;
            applyRadius(i);
        }
    }
    private void cross() {
        float a = padR * 0.95f, b = padR * 0.36f, e = 0.8f * u * scale[DPAD_E];
        scratchPath.reset();
        crossPath.reset();
        crossPath.addRoundRect(padX - a, padY - b, padX + a, padY + b, e, e, Path.Direction.CW);
        scratchPath.addRoundRect(padX - b, padY - a, padX + b, padY + a, e, e, Path.Direction.CW);
        crossPath.op(scratchPath, Path.Op.UNION);
    }
    /** Without this, Android draws the whole screen into a picture of its own first whenever the opacity is below 100% */
    @Override public boolean hasOverlappingRendering() { return false; }
    @Override protected void onSizeChanged(int w, int h, int ow, int oh) { place(w, h); }

    // ---- places and sizes of the controls, also used while the player moves them
    private float ex(int i) { return i == STICK_E ? stickX : i == DPAD_E ? padX : keys[i].x; }
    private float ey(int i) { return i == STICK_E ? stickY : i == DPAD_E ? padY : keys[i].y; }
    private float er(int i) { return baseR[i] * scale[i]; }
    private void setPos(int i, float x, float y) {
        if (i == STICK_E) { stickX = x; stickY = y; knobX = x; knobY = y; }
        else if (i == DPAD_E) { padX = x; padY = y; cross(); }
        else { keys[i].x = x; keys[i].y = y; }
    }
    int elementSize(int i) { return Math.round(scale[i] * 100); }
    /** Changes the size of one control right away; Save writes it down. */
    void setElementSize(int i, int percent) {
        if (i < 0 || i >= ELEMENTS) return;
        scale[i] = Math.max(40, Math.min(160, percent)) / 100f;
        applyRadius(i);
        invalidate();
    }
    String elementLabel(int i) {
        if (i == STICK_E) return "Stick";
        if (i == DPAD_E) return "D-pad";
        if (i == 8) return "Select";
        if (i == 9) return "Start";
        if (i == 10) return "Menu";
        return keys[i].label;
    }
    /** Writes the places and sizes of the controls as they are now. */
    void saveLayout() {
        if (width <= 0 || height <= 0) return;
        float[] fx = new float[ELEMENTS], fy = new float[ELEMENTS];
        int[] pct = new int[ELEMENTS];
        for (int i = 0; i < ELEMENTS; i++) { fx[i] = ex(i) / width; fy[i] = ey(i) / height; pct[i] = elementSize(i); }
        set.saveControls(orient(), NAMES, fx, fy, pct);
    }
    /** Top of a panel of this size that covers no control, as near to the middle of the screen as it can be. */
    float freePanelY(float panelW, float panelH) {
        if (width == 0 || height == 0) return 0;
        float margin = 4 * u;
        float cx0 = width / 2f - panelW / 2 - margin, cx1 = width / 2f + panelW / 2 + margin;
        float[] cand = {0.5f, 0.3f, 0.7f, 0.16f, 0.84f, 0f, 1f};
        float best = 0, maxTop = Math.max(0, height - panelH);
        int bestN = Integer.MAX_VALUE;
        for (float f : cand) {
            float top = maxTop * f, cy0 = top - margin, cy1 = top + panelH + margin;
            int n = 0;
            for (int i = 0; i < ELEMENTS; i++) {
                float x = ex(i), y = ey(i), r = er(i) * (i >= STICK_E ? 1.25f : 1.35f);
                if (x + r > cx0 && x - r < cx1 && y + r > cy0 && y - r < cy1) n++;
            }
            if (n == 0) return top;
            if (n < bestN) { bestN = n; best = top; }
        }
        return best;
    }
    /** The control a finger at x,y would press, or -1 when it belongs to the game. */
    private int pick(float x, float y) {
        float sd = (float) Math.hypot(x - stickX, y - stickY);
        if (sd < stickR * 1.4f) return STICK_E;
        float dd = (float) Math.hypot(x - padX, y - padY);
        if (dd < padR * 1.25f) return DPAD_E;
        int best = -1;
        float bd = 1.35f;
        for (int i = 0; i < keys.length; i++) {
            float q = (float) Math.hypot(x - keys[i].x, y - keys[i].y) / keys[i].r;
            if (q < bd) { bd = q; best = i; }
        }
        return best;
    }
    /** Nearest control to a finger while the player moves them; a little more forgiving than a real press. */
    private int pickEdit(float x, float y) {
        int best = -1;
        float bd = 1.6f;
        for (int i = 0; i < ELEMENTS; i++) {
            float q = (float) Math.hypot(x - ex(i), y - ey(i)) / er(i);
            if (q < bd) { bd = q; best = i; }
        }
        return best;
    }
    private int findPointer(MotionEvent e, int id) {
        for (int i = 0; i < e.getPointerCount(); i++) if (e.getPointerId(i) == id) return i;
        return -1;
    }

    @Override protected void onDraw(Canvas c) {
        line.setStrokeWidth(0.5f * u); line.setColor(0x80ffffff);
        fill.setColor(0x30000000);
        c.drawCircle(stickX, stickY, stickR, fill); c.drawCircle(stickX, stickY, stickR, line);
        if (nintendo) crossDraw(c); else { c.drawCircle(padX, padY, padR, fill); c.drawCircle(padX, padY, padR, line); }
        fill.setColor(0x90ffffff);
        c.drawCircle(knobX, knobY, Math.max(5.5f * u, baseR[STICK_E] * 0.30f) * scale[STICK_E], fill);
        float ds = scale[DPAD_E];
        float ar = Math.max(6.5f * u, baseR[DPAD_E] * 0.42f) * ds;
        float ts = Math.max(6f * u, baseR[DPAD_E] * 0.34f) * ds;
        text.setTextSize(ts);
        for (int i = 0; i < 4; i++) {
            text.setColor(((dpad >> (UP + i)) & 1) != 0 ? 0xffffffff : 0x90ffffff);
            c.drawText(ARROWS[i], padX + ARROW_POS[i][0] * ar, padY + ARROW_POS[i][1] * ar + ts * 0.36f, text);
        }
        for (int i = 0; i < keys.length; i++) {
            Key k = keys[i];
            if (nintendo && k.id != MENU) { switchKey(c, k, i); continue; }
            fill.setColor(k.down ? 0xa0ffffff : 0x40000000);
            c.drawCircle(k.x, k.y, k.r, fill); c.drawCircle(k.x, k.y, k.r, line);
            text.setTextSize(k.label.length() > 1 ? k.r * 0.8f : k.r); text.setColor(k.down ? 0xff203029 : 0xd0ffffff);
            c.drawText(k.label, k.x, k.y + k.r * 0.34f, text);
        }
        if (editing) drawEdit(c);
    }
    /** Faint rings around everything that can be moved and a bright one around the picked control. */
    private void drawEdit(Canvas c) {
        line.setStrokeWidth(0.35f * u); line.setColor(0x55ffffff);
        for (int i = 0; i < ELEMENTS; i++) c.drawCircle(ex(i), ey(i), er(i) * 1.15f, line);
        if (selected >= 0) {
            line.setStrokeWidth(0.8f * u); line.setColor(0xffe9d9a6);
            c.drawCircle(ex(selected), ey(selected), er(selected) * 1.2f, line);
        }
    }

    private void bar(Canvas c, float x, float y, float w, float h, float round, int color) {
        fill.setColor(color); box.set(x - w, y - h, x + w, y + h); c.drawRoundRect(box, round, round, fill);
    }
    private void crossDraw(Canvas c) {
        float e = 0.8f * u * scale[DPAD_E];
        Path p = crossPath;
        fill.setColor(CAP); c.drawPath(p, fill);
        line.setColor(EDGE); line.setStrokeWidth(e); c.drawPath(p, line);
        line.setColor(0x80ffffff); line.setStrokeWidth(0.5f * u);
    }
    private void switchKey(Canvas c, Key k, int i) {
        int cap = k.down ? 0xe0ffffff : CAP, ink = k.down ? 0xff303030 : LETTER;
        float r = k.r, e = 0.8f * u * scale[i];
        if (k.id == SELECT || k.id == START) {
            fill.setColor(EDGE); c.drawCircle(k.x, k.y, r, fill);
            fill.setColor(cap); c.drawCircle(k.x, k.y, r - e, fill);
            bar(c, k.x, k.y, r * 0.5f, r * 0.13f, 0, ink);
            if (k.id == START) bar(c, k.x, k.y, r * 0.13f, r * 0.5f, 0, ink);
            return;
        }
        if (k.label.length() > 1 || k.id == L1 || k.id == R1) {  // shoulder buttons are wide
            bar(c, k.x, k.y, r * 1.35f, r * 0.85f, r * 0.45f, EDGE);
            bar(c, k.x, k.y, r * 1.35f - e, r * 0.85f - e, r * 0.4f, cap);
        } else {
            fill.setColor(EDGE); c.drawCircle(k.x, k.y, r, fill);
            fill.setColor(cap); c.drawCircle(k.x, k.y, r - e, fill);
        }
        text.setTextSize(r * 0.95f); text.setColor(ink);
        c.drawText(k.label, k.x, k.y + r * 0.34f, text);
    }

    @Override public boolean performClick() { return super.performClick(); }

    @Override public boolean onTouchEvent(MotionEvent e) {
        if (editing) return editTouch(e);
        int act = e.getActionMasked(), ix = e.getActionIndex();
        int gone = act == MotionEvent.ACTION_POINTER_UP || act == MotionEvent.ACTION_UP ? ix : -1;
        boolean cancel = act == MotionEvent.ACTION_CANCEL;
        if (!cancel && (act == MotionEvent.ACTION_DOWN || act == MotionEvent.ACTION_POINTER_DOWN)) {
            int id = e.getPointerId(ix);
            float dx = e.getX(ix), dy = e.getY(ix);
            int hit = pick(dx, dy);
            if (hit == STICK_E) { if (stickFinger < 0) stickFinger = id; }
            if (hit >= 0 && id >= 0 && id < 64) owned |= 1L << id;
            else if (id >= 0 && id < 64) {
                boolean inGame = gameRect.isEmpty() || gameRect.contains(dx, dy);
                if (!deckRect.isEmpty() && deckRect.contains(dx, dy) && !inGame) deckBits |= 1L << id;
                else if (inGame) gameBits |= 1L << id;
            }
        }
        forward(e, act, ix, gameBits, false);
        forward(e, act, ix, deckBits, true);
        if (cancel) { owned = 0; gameBits = 0; deckBits = 0; }

        boolean menuWas = keys[10].down;
        int was = 0; for (int i = 0; i < keys.length; i++) if (keys[i].down) was |= 1 << i;
        int dpadWas = dpad; float knobWasX = knobX, knobWasY = knobY;
        for (Key k : keys) k.down = false;
        float lx = 0, ly = 0;
        boolean stick = false;
        dpad = 0;
        for (int i = 0; i < e.getPointerCount() && !cancel; i++) {
            if (i == gone) continue;
            int id = e.getPointerId(i);
            if (id < 0 || id >= 64 || (owned & (1L << id)) == 0) continue;  // this finger belongs to the game
            float x = e.getX(i), y = e.getY(i);
            if (id == stickFinger) {
                float dx = (x - stickX) / stickR, dy = (y - stickY) / stickR, m = (float) Math.hypot(dx, dy);
                if (m > 1) { dx /= m; dy /= m; }
                lx = dx; ly = dy; stick = true;
                continue;
            }
            float px = x - padX, py = y - padY, pm = (float) Math.hypot(px, py);
            if (pm < padR * 1.25f && pm > padR * 0.2f) {
                if (px > pm * 0.4f) dpad |= 1 << RIGHT;
                if (px < -pm * 0.4f) dpad |= 1 << LEFT;
                if (py > pm * 0.4f) dpad |= 1 << DOWN;
                if (py < -pm * 0.4f) dpad |= 1 << UP;
                continue;
            }
            Key best = null;
            float bd = 1.35f;
            for (Key k : keys) { float q = (float) Math.hypot(x - k.x, y - k.y) / k.r; if (q < bd) { bd = q; best = k; } }
            if (best != null) best.down = true;
        }
        if (gone >= 0) {
            int id = e.getPointerId(gone);
            if (id == stickFinger) stickFinger = -1;
            if (id >= 0 && id < 64) { owned &= ~(1L << id); gameBits &= ~(1L << id); deckBits &= ~(1L << id); }
        }
        if (!stick) stickFinger = -1;
        knobX = stickX + lx * stickR; knobY = stickY + ly * stickR;
        int b = dpad;
        for (Key k : keys) if (k.down && k.id < 32) b |= 1 << k.id;
        int ilx = (int) (lx * 32767), ily = (int) (ly * 32767), lt = keys[5].down ? 32767 : 0, rt = keys[7].down ? 32767 : 0;
        if (b != sent || ilx != sentLx || ily != sentLy || lt != sentLt || rt != sentRt) {  // a moving finger that changes nothing sends nothing
            sent = b; sentLx = ilx; sentLy = ily; sentLt = lt; sentRt = rt;
            out.padState(b, ilx, ily, 0, 0, lt, rt);
        }
        int now = 0; for (int i = 0; i < keys.length; i++) if (keys[i].down) now |= 1 << i;
        if (now != was || dpad != dpadWas || Math.abs(knobX - knobWasX) + Math.abs(knobY - knobWasY) > 0.6f * u) invalidate();
        else { knobX = knobWasX; knobY = knobWasY; }
        if (menuWas && !keys[10].down && gone >= 0) { performClick(); out.padMenu(); }
        return true;
    }

    /**
     * Hands the fingers of one destination (game touch screen or the second screen view) over, keeping their pointer
     * ids so the receiver sees a normal touch stream. Fingers of the pad itself never show up there.
     */
    private void forward(MotionEvent e, int act, int ix, long bits, boolean toDeck) {
        if (bits == 0) return;
        if (act == MotionEvent.ACTION_DOWN || act == MotionEvent.ACTION_POINTER_DOWN
            || act == MotionEvent.ACTION_POINTER_UP || act == MotionEvent.ACTION_UP) {
            int id = e.getPointerId(ix);
            if (id < 0 || id >= 64 || (bits & (1L << id)) == 0) return;  // the changing finger is not this receiver's
        }
        if (act != MotionEvent.ACTION_DOWN && act != MotionEvent.ACTION_POINTER_DOWN && act != MotionEvent.ACTION_MOVE
            && act != MotionEvent.ACTION_POINTER_UP && act != MotionEvent.ACTION_UP && act != MotionEvent.ACTION_CANCEL) return;
        int n = 0, actionIndex = -1;
        for (int i = 0; i < e.getPointerCount() && n < props.length; i++) {
            int id = e.getPointerId(i);
            if (id < 0 || id >= 64 || (bits & (1L << id)) == 0) continue;
            props[n].id = id; props[n].toolType = e.getToolType(i);
            coords[n].x = e.getX(i); coords[n].y = e.getY(i);
            coords[n].pressure = e.getPressure(i); coords[n].size = e.getSize(i);
            if (i == ix) actionIndex = n;
            n++;
        }
        if (n == 0) return;
        int outAction;
        switch (act) {
            case MotionEvent.ACTION_DOWN: outAction = MotionEvent.ACTION_DOWN; break;
            case MotionEvent.ACTION_POINTER_DOWN:
                outAction = n == 1 ? MotionEvent.ACTION_DOWN : MotionEvent.ACTION_POINTER_DOWN | (actionIndex << MotionEvent.ACTION_POINTER_INDEX_SHIFT);
                break;
            case MotionEvent.ACTION_MOVE: outAction = MotionEvent.ACTION_MOVE; break;
            case MotionEvent.ACTION_POINTER_UP:
                outAction = n == 1 ? MotionEvent.ACTION_UP : MotionEvent.ACTION_POINTER_UP | (actionIndex << MotionEvent.ACTION_POINTER_INDEX_SHIFT);
                break;
            case MotionEvent.ACTION_UP: outAction = MotionEvent.ACTION_UP; break;
            default: outAction = MotionEvent.ACTION_CANCEL; break;
        }
        MotionEvent copy = MotionEvent.obtain(e.getDownTime(), e.getEventTime(), outAction, n, props, coords,
            e.getMetaState(), e.getButtonState(), e.getXPrecision(), e.getYPrecision(), e.getDeviceId(), 0, e.getSource(), e.getFlags());
        if (toDeck) out.padDeck(copy); else out.padTouch(copy);
        copy.recycle();
    }

    /** Moving the controls around while the game is paused. Nothing is written until Save. */
    private boolean editTouch(MotionEvent e) {
        int act = e.getActionMasked(), ix = e.getActionIndex();
        switch (act) {
            case MotionEvent.ACTION_DOWN: {
                int id = e.getPointerId(ix);
                int best = pickEdit(e.getX(ix), e.getY(ix));
                if (best >= 0) {
                    if (selected != best) { selected = best; out.padSelect(best); }
                    dragElement = best; dragFinger = id;
                    grabDx = ex(best) - e.getX(ix); grabDy = ey(best) - e.getY(ix);
                } else if (selected >= 0) {
                    selected = -1; out.padSelect(-1);
                }
                invalidate();
                break;
            }
            case MotionEvent.ACTION_MOVE: {
                if (dragElement < 0) break;
                int i = findPointer(e, dragFinger);
                if (i < 0) break;
                float r = er(dragElement);
                float x = Math.max(r * 0.5f, Math.min(width - r * 0.5f, e.getX(i) + grabDx));
                float y = Math.max(r * 0.5f, Math.min(height - r * 0.5f, e.getY(i) + grabDy));
                setPos(dragElement, x, y);
                invalidate();
                break;
            }
            case MotionEvent.ACTION_POINTER_UP:
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL: {
                if (dragElement < 0) break;
                if (act == MotionEvent.ACTION_CANCEL || e.getPointerId(ix) == dragFinger) {
                    dragElement = -1; dragFinger = -1;
                    invalidate();
                    out.padMoved(selected);
                }
                break;
            }
            default: break;
        }
        return true;
    }

    void release() {
        for (Key k : keys) k.down = false;
        dpad = 0; stickFinger = -1; knobX = stickX; knobY = stickY;
        sent = 0; sentLx = sentLy = sentLt = sentRt = 0;
        gameBits = 0; deckBits = 0;
        out.padState(0, 0, 0, 0, 0, 0, 0);
        invalidate();
    }
}
