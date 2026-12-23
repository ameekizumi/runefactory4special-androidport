package com.amee.rf4s;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.MotionEvent;
import android.view.View;

/**
 * The game screen mapping editor: a box around the game picture that can be dragged around and resized from its
 * corner. The game picture keeps its 16:9 shape, which is what keeps the game and the opening video from stretching.
 */
final class ScreenMapEditor extends View {
    /** the game's own screen shape (SDL window 1280x720) */
    static final float ASPECT = 1280f / 720f;

    private final boolean portrait;
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private float rx, ry, rw;  // normalized x, y and width; height follows from 16:9
    private int drag;  // 0 none, 1 move, 2 resize
    private float downX, downY, startX, startY, startW;

    ScreenMapEditor(Context c, boolean portrait, float x, float y, float w) {
        super(c);
        this.portrait = portrait;
        rx = x; ry = y; rw = w;
        line.setStyle(Paint.Style.STROKE);
        text.setTextAlign(Paint.Align.CENTER);
        text.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL));
        setFocusable(true);
    }
    void reset(float x, float y, float w) { rx = x; ry = y; rw = w; invalidate(); }
    float rx() { return rx; }
    float ry() { return ry; }
    float rw() { return rw; }

    static float clamp(float v, float a, float b) { return v < a ? a : v > b ? b : v; }

    /** Default box: the whole 16:9 picture fitted in the screen, centred in landscape and at the top in portrait. */
    static float[] defaultRect(boolean portrait, int W, int H) {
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
    /** The pixel rectangle of a normalized box; in portrait the second screen keeps the bottom 20% at least. */
    static float[] toPixels(float rx, float ry, float rw, int W, int H, boolean portrait) {
        float a = ASPECT;
        float maxH = portrait ? H * 0.8f : H;
        float pw = Math.max(80f, rw * W), ph = pw / a;
        float maxPw = Math.min(W, maxH * a);
        if (pw > maxPw) { pw = maxPw; ph = pw / a; }
        float px = clamp(rx * W, 0, Math.max(0, W - pw));
        float py = clamp(ry * H, 0, Math.max(0, maxH - ph));
        return new float[]{px, py, pw, ph};
    }

    private float[] rect() { return toPixels(rx, ry, rw, Math.max(1, getWidth()), Math.max(1, getHeight()), portrait); }

    @Override protected void onDraw(Canvas c) {
        int W = getWidth(), H = getHeight();
        int dp = Ui.dp(getContext(), 1);
        c.drawColor(0x66000000);
        float[] p = rect();
        fill.setColor((Ui.GREEN & 0x00ffffff) | 0x33000000);
        c.drawRect(p[0], p[1], p[0] + p[2], p[1] + p[3], fill);
        line.setStrokeWidth(3 * dp);
        line.setColor(Ui.GREEN);
        c.drawRect(p[0], p[1], p[0] + p[2], p[1] + p[3], line);
        // drag handle at the lower right corner
        fill.setColor(Ui.GREEN);
        c.drawCircle(p[0] + p[2], p[1] + p[3], 15 * dp, fill);
        line.setStrokeWidth(2 * dp);
        line.setColor(0xccffffff);
        c.drawCircle(p[0] + p[2], p[1] + p[3], 15 * dp, line);
        // size and hint
        text.setTextSize(13 * dp);
        text.setColor(Ui.TEXT);
        c.drawText((int) p[2] + " × " + (int) p[3], p[0] + p[2] / 2, p[1] + p[3] / 2 + 5 * dp, text);
        text.setTextSize(13 * dp);
        text.setColor(Ui.DIM);
        c.drawText(L.t("Drag the box to move the game, drag its corner to resize (16:9 kept)",
            "Geser kotak untuk memindahkan game, tarik sudutnya untuk mengubah ukuran (16:9 dipertahankan)"), W / 2f, H - 18 * dp, text);
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        int W = Math.max(1, getWidth()), H = Math.max(1, getHeight());
        float dp = getContext().getResources().getDisplayMetrics().density;
        float x = e.getX(), y = e.getY();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                float[] p = rect();
                float hx = p[0] + p[2], hy = p[1] + p[3];
                if (Math.hypot(x - hx, y - hy) < 30 * dp) drag = 2;
                else if (x >= p[0] && x <= hx && y >= p[1] && y <= hy) drag = 1;
                else drag = 0;
                downX = x; downY = y; startX = rx; startY = ry; startW = rw;
                return drag != 0;
            }
            case MotionEvent.ACTION_MOVE: {
                if (drag == 0) return false;
                float[] p0 = toPixels(startX, startY, startW, W, H, portrait);
                if (drag == 1) {
                    float nx = clamp(startX + (x - downX) / W, 0, Math.max(0, 1 - p0[2] / W));
                    float maxY = portrait ? H * 0.8f : H;
                    float ny = clamp(startY + (y - downY) / H, 0, Math.max(0, (maxY - p0[3]) / H));
                    rx = nx; ry = ny;
                } else {
                    float maxBottom = portrait ? H * 0.8f : H;
                    float startPxW = p0[2];
                    float dx = x - downX, dy = y - downY;
                    float newPxW = startPxW + (dx + dy * ASPECT) / 2f;
                    float maxPxW = Math.min(W - p0[0], (maxBottom - p0[1]) * ASPECT);
                    newPxW = clamp(newPxW, 120 * dp, Math.max(120 * dp, maxPxW));
                    rw = newPxW / W;
                }
                invalidate();
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                drag = 0;
                return true;
            default:
                return false;
        }
    }
}
