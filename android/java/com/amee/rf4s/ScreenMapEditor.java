package com.amee.rf4s;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.view.MotionEvent;
import android.view.View;

/**
 * The screen mapping editor: the game picture (16:9, kept so nothing stretches) and, in portrait mode, the second
 * screen under it. Both can be dragged around; the game from its corner, the second screen from its corner and from the
 * bottom bar (height).
 */
final class ScreenMapEditor extends View {
    /** the game's own screen shape (SDL window 1280x720) */
    static final float ASPECT = 1280f / 720f;

    private final boolean portrait;
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private float gx, gy, gw;          // game box: x, y, width; height follows from 16:9
    private float dx, dy, dw, dh;      // second screen box: x, y, width, height
    private int target;                // 0 none, 1 game, 2 second screen
    private int mode;                  // 1 move, 2 corner resize, 3 height resize (second screen bottom bar)
    private float downX, downY;
    private float startA, startB, startC, startD;  // normalized start of the dragged box
    private float startPx, startPy, startPw, startPh;

    ScreenMapEditor(Context c, boolean portrait, float gx, float gy, float gw, float dx, float dy, float dw, float dh) {
        super(c);
        this.portrait = portrait;
        this.gx = gx; this.gy = gy; this.gw = gw;
        this.dx = dx; this.dy = dy; this.dw = dw; this.dh = dh;
        line.setStyle(Paint.Style.STROKE);
        text.setTextAlign(Paint.Align.CENTER);
        text.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        setFocusable(true);
    }
    void resetGame(float x, float y, float w) { gx = x; gy = y; gw = w; invalidate(); }
    void resetDeck(float x, float y, float w, float h) { dx = x; dy = y; dw = w; dh = h; invalidate(); }
    float gameX() { return gx; }
    float gameY() { return gy; }
    float gameW() { return gw; }
    float deckX() { return dx; }
    float deckY() { return dy; }
    float deckW() { return dw; }
    float deckH() { return dh; }

    static float clamp(float v, float a, float b) { return v < a ? a : v > b ? b : v; }

    /** Default game box: the whole 16:9 picture fitted in the screen, centred in landscape and at the top in portrait. */
    static float[] defaultGameRect(boolean portrait, int W, int H) {
        float a = ASPECT;
        if (portrait) {
            float pw = W, ph = pw / a;
            float maxH = H * 0.78f;
            if (ph > maxH) { ph = maxH; pw = ph * a; }
            return new float[]{(W - pw) / 2f / W, 0f, pw / W};
        }
        float ph = H, pw = H * a;
        if (pw > W) { pw = W; ph = W / a; }
        return new float[]{(W - pw) / 2f / W, (H - ph) / 2f / H, pw / W};
    }
    /** Default second screen box in portrait mode: the middle band between the game and the button area. */
    static float[] defaultDeckRect(int W, int H) {
        float gameH = (W / ASPECT) / Math.max(1, H);
        float top = Math.min(0.5f, Math.max(0.05f, gameH + 0.012f));
        float bottom = 0.572f;
        float h = clamp(bottom - top, 0.10f, 0.55f);
        if (top + h > 0.95f) h = 0.95f - top;
        return new float[]{0f, top, 1f, h};
    }
    /** Pixel rectangle of the game box. */
    static float[] gamePixels(float rx, float ry, float rw, int W, int H) {
        float pw = Math.max(80f, rw * W), ph = pw / ASPECT;
        if (ph > H) { ph = H; pw = ph * ASPECT; }
        pw = Math.min(pw, W);
        float px = clamp(rx * W, 0, Math.max(0, W - pw));
        float py = clamp(ry * H, 0, Math.max(0, H - ph));
        return new float[]{px, py, pw, ph};
    }
    /** Pixel rectangle of the second screen box (height is independent, it can be stretched). */
    static float[] deckPixels(float rx, float ry, float rw, float rh, int W, int H) {
        float pw = Math.min(W, Math.max(60f, rw * W)), ph = Math.min(H, Math.max(48f, rh * H));
        float px = clamp(rx * W, 0, Math.max(0, W - pw));
        float py = clamp(ry * H, 0, Math.max(0, H - ph));
        return new float[]{px, py, pw, ph};
    }

    private float[] gpx() { return gamePixels(gx, gy, gw, Math.max(1, getWidth()), Math.max(1, getHeight())); }
    private float[] dpx() { return deckPixels(dx, dy, dw, dh, Math.max(1, getWidth()), Math.max(1, getHeight())); }

    @Override protected void onDraw(Canvas c) {
        int W = Math.max(1, getWidth()), H = Math.max(1, getHeight());
        float density = getContext().getResources().getDisplayMetrics().density;
        float px = density;
        c.drawColor(0x66000000);
        // game box
        float[] p = gpx();
        fill.setColor((Ui.GREEN & 0x00ffffff) | 0x33000000);
        c.drawRect(p[0], p[1], p[0] + p[2], p[1] + p[3], fill);
        line.setStrokeWidth(3 * px);
        line.setColor(Ui.GREEN);
        c.drawRect(p[0], p[1], p[0] + p[2], p[1] + p[3], line);
        fill.setColor(Ui.GREEN);
        c.drawCircle(p[0] + p[2], p[1] + p[3], 15 * px, fill);
        line.setStrokeWidth(2 * px);
        line.setColor(0xccffffff);
        c.drawCircle(p[0] + p[2], p[1] + p[3], 15 * px, line);
        text.setTextSize(12 * px);
        text.setColor(Ui.TEXT);
        c.drawText(L.t("Game 16:9", "Game 16:9"), p[0] + p[2] / 2, p[1] + 22 * px, text);
        // second screen box (portrait only)
        if (portrait) {
            float[] d = dpx();
            int blue = 0xff60a5fa;
            fill.setColor(0x332f6ac7);
            c.drawRect(d[0], d[1], d[0] + d[2], d[1] + d[3], fill);
            line.setStrokeWidth(3 * px);
            line.setColor(blue);
            c.drawRect(d[0], d[1], d[0] + d[2], d[1] + d[3], line);
            // corner handle
            fill.setColor(blue);
            c.drawCircle(d[0] + d[2], d[1] + d[3], 15 * px, fill);
            line.setStrokeWidth(2 * px);
            line.setColor(0xccffffff);
            c.drawCircle(d[0] + d[2], d[1] + d[3], 15 * px, line);
            // bottom bar handle for stretching the height
            float bw = 56 * px, bh = 14 * px, cx = d[0] + d[2] / 2, by = d[1] + d[3];
            fill.setColor(0xff0b1220);
            c.drawRoundRect(cx - bw / 2, by - bh / 2, cx + bw / 2, by + bh / 2, bh / 2, bh / 2, fill);
            fill.setColor(blue);
            c.drawRoundRect(cx - bw / 2 + 2 * px, by - bh / 2 + 2 * px, cx + bw / 2 - 2 * px, by + bh / 2 - 2 * px, bh / 2, bh / 2, fill);
            text.setColor(Ui.TEXT);
            c.drawText(L.t("Second screen — drag the bottom bar to stretch its height", "Layar kedua — tarik bar bawah untuk mengatur tingginya"),
                d[0] + d[2] / 2, d[1] + 22 * px, text);
        }
        text.setColor(Ui.TEXT);
        c.drawText(portrait
                ? L.t("Drag a box to move it, corner to resize; the second screen bar changes its height",
                     "Geser kotak untuk memindahkan, sudut untuk ukuran; bar layar kedua untuk tingginya")
                : L.t("Drag the box to move the game, drag its corner to resize (16:9 kept)",
                     "Geser kotak untuk memindahkan game, tarik sudutnya untuk mengubah ukuran (16:9 dipertahankan)"),
            W / 2f, H - 18 * px, text);
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        int W = Math.max(1, getWidth()), H = Math.max(1, getHeight());
        float dp = getContext().getResources().getDisplayMetrics().density;
        float x = e.getX(), y = e.getY();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                float[] gp = gpx(), d = dpx();
                target = 0; mode = 0;
                if (portrait) {
                    float cx = d[0] + d[2] / 2, by = d[1] + d[3];
                    if (Math.abs(x - cx) < 42 * dp && Math.abs(y - by) < 26 * dp) { target = 2; mode = 3; }
                    else if (Math.hypot(x - (d[0] + d[2]), y - (d[1] + d[3])) < 30 * dp) { target = 2; mode = 2; }
                }
                if (target == 0 && Math.hypot(x - (gp[0] + gp[2]), y - (gp[1] + gp[3])) < 30 * dp) { target = 1; mode = 2; }
                if (target == 0 && x >= gp[0] && x <= gp[0] + gp[2] && y >= gp[1] && y <= gp[1] + gp[3]) { target = 1; mode = 1; }
                if (target == 0 && portrait && x >= d[0] && x <= d[0] + d[2] && y >= d[1] && y <= d[1] + d[3]) { target = 2; mode = 1; }
                downX = x; downY = y;
                if (target == 1) { startA = gx; startB = gy; startC = gw; startPx = gp[0]; startPy = gp[1]; startPw = gp[2]; startPh = gp[3]; }
                else if (target == 2) { startA = dx; startB = dy; startC = dw; startD = dh; startPx = d[0]; startPy = d[1]; startPw = d[2]; startPh = d[3]; }
                return target != 0;
            }
            case MotionEvent.ACTION_MOVE: {
                if (target == 0) return false;
                float mdx = x - downX, mdy = y - downY;
                if (target == 1) {
                    if (mode == 1) {
                        gx = clamp(startA + mdx / W, 0, Math.max(0, 1 - startPw / W));
                        gy = clamp(startB + mdy / H, 0, Math.max(0, 1 - startPh / H));
                    } else {
                        float newPxW = startPw + (mdx + mdy * ASPECT) / 2f;
                        float maxPxW = Math.min(W - startPx, (H - startPy) * ASPECT);
                        newPxW = clamp(newPxW, 120 * dp, Math.max(120 * dp, maxPxW));
                        gw = newPxW / W;
                    }
                } else {
                    if (mode == 1) {
                        dx = clamp(startA + mdx / W, 0, Math.max(0, 1 - startPw / W));
                        dy = clamp(startB + mdy / H, 0, Math.max(0, 1 - startPh / H));
                    } else if (mode == 2) {
                        float newPxW = clamp(startPw + mdx, 80 * dp, Math.max(80 * dp, W - startPx));
                        float newPxH = clamp(startPh + mdy, 60 * dp, Math.max(60 * dp, H - startPy));
                        dw = newPxW / W; dh = newPxH / H;
                    } else {
                        float newPxH = clamp(startPh + mdy, 60 * dp, Math.max(60 * dp, H - startPy));
                        dh = newPxH / H;
                    }
                }
                invalidate();
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                target = 0; mode = 0;
                return true;
            default:
                return false;
        }
    }
}
