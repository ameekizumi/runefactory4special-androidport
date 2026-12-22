package com.amee.rf4s;

import android.app.Activity;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Colors and small view builders of the launcher and of the in-game menu; all colors follow the chosen theme. */
final class Ui {
    static int TEXT = 0xffeef4ef, DIM = 0xffa9bdb2, GREEN = 0xff2f7d5d, PANEL = 0xff203029, BG = 0xff16211d, OK = 0xff6fe0a8, ON_GREEN = TEXT, FOCUS = 0xffe9d9a6;

    private static final float[] HSV = new float[3];

    /** Rebuilds every color from the accent color, so one choice of the player colors the whole app. */
    static void setAccent(int rgb) {
        int a = 0xff000000 | (rgb & 0xffffff);
        Color.colorToHSV(a, HSV);
        float h = HSV[0], s = HSV[1];
        GREEN = a;
        BG = Color.HSVToColor(new float[]{h, s * 0.53f, 0.13f});
        PANEL = Color.HSVToColor(new float[]{h, s * 0.53f, 0.19f});
        DIM = Color.HSVToColor(new float[]{h, Math.min(0.6f, s * 0.17f + 0.04f), 0.74f});
        TEXT = Color.HSVToColor(new float[]{h, s * 0.04f, 0.955f});
        OK = Color.HSVToColor(new float[]{h, Math.min(0.9f, s * 0.8f), 0.88f});
        // a light accent needs dark letters on it, a dark one light letters
        float lum = (0.2126f * Color.red(a) + 0.7152f * Color.green(a) + 0.0722f * Color.blue(a)) / 255f;
        ON_GREEN = lum > 0.45f ? Color.HSVToColor(new float[]{h, s * 0.6f, 0.12f}) : TEXT;
    }
    static void apply(Settings s) { setAccent(Integer.parseInt(s.theme(), 16)); }

    /** Paints the window background and the system bars in the theme color. */
    static void window(Activity a) {
        Window w = a.getWindow();
        w.setBackgroundDrawable(new ColorDrawable(BG));
        w.setStatusBarColor(BG);
        w.setNavigationBarColor(BG);
    }

    static int dp(Context c, float v) { return Math.round(v * c.getResources().getDisplayMetrics().density); }

    static TextView text(Context c, String s, float size, int color) {
        TextView t = new TextView(c);
        t.setText(s); t.setTextSize(size); t.setTextColor(color);
        return t;
    }
    private static GradientDrawable shape(Context c, int fill, int stroke) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill); g.setCornerRadius(dp(c, 8));
        if (stroke != 0) g.setStroke(dp(c, 3), stroke);
        return g;
    }
    static Button button(Context c, String s, boolean strong, View.OnClickListener l) {
        Button b = new Button(c);
        b.setText(s); b.setAllCaps(false); b.setTextSize(16); b.setTextColor(strong ? ON_GREEN : TEXT);
        b.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        b.setPadding(dp(c, 18), dp(c, 12), dp(c, 18), dp(c, 12));
        b.setMinHeight(dp(c, 52)); b.setStateListAnimator(null);
        int fill = strong ? GREEN : PANEL;
        StateListDrawable d = new StateListDrawable();  // a clear outline when chosen with a gamepad
        d.addState(new int[]{android.R.attr.state_focused}, shape(c, fill, FOCUS));
        d.addState(new int[]{}, shape(c, fill, 0));
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(0x40ffffff), d, null));
        b.setOnClickListener(l);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.topMargin = dp(c, 8);
        b.setLayoutParams(p);
        return b;
    }
}
