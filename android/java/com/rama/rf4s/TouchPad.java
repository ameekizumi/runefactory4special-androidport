package com.rama.rf4s;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.view.MotionEvent;
import android.view.View;

/**
 * On-screen buttons. The whole state is worked out again from all fingers on every touch event.
 * Kept cheap for slow phones: the picture is only drawn again when something on it changes, the cross is built once,
 * and opacity is applied while drawing instead of through a full screen picture in between.
 */
final class TouchPad extends View {
    interface Listener {
        void padState(int buttons, int lx, int ly, int rx, int ry, int lt, int rt);
        void padMenu();
    }

    // SDL controller buttons
    static final int A = 0, B = 1, X = 2, Y = 3, SELECT = 4, START = 6, L1 = 9, R1 = 10, UP = 11, DOWN = 12, LEFT = 13, RIGHT = 14, L2 = 100, R2 = 101, MENU = 102;

    private static final class Key { int id; String label; float x, y, r; boolean down; }
    private final Key[] keys = new Key[11];
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), line = new Paint(Paint.ANTI_ALIAS_FLAG), text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Listener out;
    private boolean nintendo;
    private float u, stickX, stickY, stickR, knobX, knobY, padX, padY, padR;
    private int stickFinger = -1, dpad, sent = -1, sentLx, sentLy, sentLt, sentRt;
    private final android.graphics.Path crossPath = new android.graphics.Path();

    TouchPad(Context c, Listener l) {
        super(c);
        out = l;
        line.setStyle(Paint.Style.STROKE);
        text.setTextAlign(Paint.Align.CENTER); text.setTypeface(Typeface.DEFAULT_BOLD);
        for (int i = 0; i < keys.length; i++) keys[i] = new Key();
    }
    void setNintendo(boolean n) { nintendo = n; place(getWidth(), getHeight()); invalidate(); }

    private void key(int i, int id, String label, float x, float y, float r) {
        Key k = keys[i]; k.id = id; k.label = label; k.x = x; k.y = y; k.r = r;
    }
    private void place(int w, int h) {
        if (w == 0) return;
        u = Math.min(h / 100f, w / 170f);  // 1 unit = 1% of the height on a 16:9 screen
        float fx = w - 21 * u, fy = h - 24 * u, d = 11.5f * u, r = 7 * u;
        key(0, nintendo ? B : A, nintendo ? "B" : "A", fx, fy + d, r);
        key(1, nintendo ? A : B, nintendo ? "A" : "B", fx + d, fy, r);
        key(2, nintendo ? Y : X, nintendo ? "Y" : "X", fx - d, fy, r);
        key(3, nintendo ? X : Y, nintendo ? "X" : "Y", fx, fy - d, r);
        key(4, L1, nintendo ? "L" : "LB", 13 * u, 25 * u, 6 * u);
        key(5, L2, nintendo ? "ZL" : "LT", 13 * u, 10 * u, 6 * u);
        key(6, R1, nintendo ? "R" : "RB", w - 13 * u, 25 * u, 6 * u);
        key(7, R2, nintendo ? "ZR" : "RT", w - 13 * u, 10 * u, 6 * u);
        key(8, SELECT, "−", w / 2f - 12 * u, h - 7 * u, 4.5f * u);
        key(9, START, "+", w / 2f + 12 * u, h - 7 * u, 4.5f * u);
        key(10, MENU, "≡", w / 2f, 6 * u, 4.5f * u);
        stickX = knobX = 22 * u; stickY = knobY = h - 24 * u; stickR = 14 * u;
        padX = 50 * u; padY = h - 15 * u; padR = 11 * u;
        float a = padR * 0.95f, b = padR * 0.36f, e = 0.8f * u;
        android.graphics.Path q = new android.graphics.Path();
        crossPath.reset();
        crossPath.addRoundRect(padX - a, padY - b, padX + a, padY + b, e, e, android.graphics.Path.Direction.CW);
        q.addRoundRect(padX - b, padY - a, padX + b, padY + a, e, e, android.graphics.Path.Direction.CW);
        crossPath.op(q, android.graphics.Path.Op.UNION);
    }
    /** Without this, Android draws the whole screen into a picture of its own first whenever the opacity is below 100% */
    @Override public boolean hasOverlappingRendering() { return false; }
    @Override protected void onSizeChanged(int w, int h, int ow, int oh) { place(w, h); }

    @Override protected void onDraw(Canvas c) {
        line.setStrokeWidth(0.5f * u); line.setColor(0x80ffffff);
        fill.setColor(0x30000000);
        c.drawCircle(stickX, stickY, stickR, fill); c.drawCircle(stickX, stickY, stickR, line);
        if (nintendo) cross(c); else { c.drawCircle(padX, padY, padR, fill); c.drawCircle(padX, padY, padR, line); }
        fill.setColor(0x90ffffff); c.drawCircle(knobX, knobY, 5.5f * u, fill);
        text.setTextSize(6 * u);
        String[] a = {"▲", "▼", "◀", "▶"};
        float[][] o = {{0, -1}, {0, 1}, {-1, 0}, {1, 0}};
        for (int i = 0; i < 4; i++) {
            text.setColor((dpad >> (UP + i) & 1) != 0 ? 0xffffffff : 0x90ffffff);
            c.drawText(a[i], padX + o[i][0] * 6.5f * u, padY + o[i][1] * 6.5f * u + 2.2f * u, text);
        }
        for (Key k : keys) {
            if (nintendo && k.id != MENU) { switchKey(c, k); continue; }
            fill.setColor(k.down ? 0xa0ffffff : 0x40000000);
            c.drawCircle(k.x, k.y, k.r, fill); c.drawCircle(k.x, k.y, k.r, line);
            text.setTextSize(k.label.length() > 1 ? k.r * 0.8f : k.r); text.setColor(k.down ? 0xff203029 : 0xd0ffffff);
            c.drawText(k.label, k.x, k.y + k.r * 0.34f, text);
        }
    }

    private static final int EDGE = 0xd01e1e1e, CAP = 0xc0464646, LETTER = 0xffd2d2d2;
    private final android.graphics.RectF box = new android.graphics.RectF();

    private void bar(Canvas c, float x, float y, float w, float h, float round, int color) {
        fill.setColor(color); box.set(x - w, y - h, x + w, y + h); c.drawRoundRect(box, round, round, fill);
    }
    private void cross(Canvas c) {
        float e = 0.8f * u;
        android.graphics.Path p = crossPath;
        fill.setColor(CAP); c.drawPath(p, fill);
        line.setColor(EDGE); line.setStrokeWidth(e); c.drawPath(p, line);
        line.setColor(0x80ffffff); line.setStrokeWidth(0.5f * u);
    }
    private void switchKey(Canvas c, Key k) {
        int cap = k.down ? 0xe0ffffff : CAP, ink = k.down ? 0xff303030 : LETTER;
        float r = k.r, e = 0.8f * u;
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

    @Override public boolean onTouchEvent(MotionEvent e) {
        int act = e.getActionMasked(), ix = e.getActionIndex();
        int gone = act == MotionEvent.ACTION_POINTER_UP || act == MotionEvent.ACTION_UP ? ix : -1;
        boolean cancel = act == MotionEvent.ACTION_CANCEL;
        if ((act == MotionEvent.ACTION_DOWN || act == MotionEvent.ACTION_POINTER_DOWN) && stickFinger < 0
            && Math.hypot(e.getX(ix) - stickX, e.getY(ix) - stickY) < stickR * 1.4f) stickFinger = e.getPointerId(ix);
        boolean menuWas = keys[10].down;
        int was = 0; for (int i = 0; i < keys.length; i++) if (keys[i].down) was |= 1 << i;
        int dpadWas = dpad; float knobWasX = knobX, knobWasY = knobY;
        for (Key k : keys) k.down = false;
        float lx = 0, ly = 0;
        boolean stick = false;
        dpad = 0;
        for (int i = 0; i < e.getPointerCount() && !cancel; i++) {
            if (i == gone) continue;
            float x = e.getX(i), y = e.getY(i);
            if (e.getPointerId(i) == stickFinger) {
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
    @Override public boolean performClick() { return super.performClick(); }

    void release() {
        for (Key k : keys) k.down = false;
        dpad = 0; stickFinger = -1; knobX = stickX; knobY = stickY;
        sent = 0; sentLx = sentLy = sentLt = sentRt = 0;
        out.padState(0, 0, 0, 0, 0, 0, 0);
        invalidate();
    }
}
