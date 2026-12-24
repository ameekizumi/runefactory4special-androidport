package com.amee.rf4s;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;

/** Colors, shapes and view builders. All colors follow the chosen theme; the layout follows a clean card style. */
final class Ui {
    static int TEXT, DIM, GREEN, PANEL, BG, BG1, BG2, OK, ON_GREEN, CARD, BACK;
    static String GRADIENT = "v";
    static final int FOCUS = 0xffe9d9a6;

    private static final Typeface MEDIUM = Typeface.create("sans-serif-medium", Typeface.NORMAL);
    private static final float[] HSV = new float[3];

    static { applyPalette(0x2f7d5d, 0, 0, 0, "v"); }

    /** Background the accent color alone gives (used when no own background is chosen). */
    static int autoBg(int rgb) {
        Color.colorToHSV(0xff000000 | (rgb & 0xffffff), HSV);
        return Color.HSVToColor(new float[]{HSV[0], HSV[1] * 0.5f, 0.1f});
    }
    /** Card color the accent color alone gives (used when no own card color is chosen). */
    static int autoCard(int rgb) {
        Color.colorToHSV(0xff000000 | (rgb & 0xffffff), HSV);
        return Color.HSVToColor(new float[]{HSV[0], HSV[1] * 0.45f, 0.155f});
    }
    static float luminance(int c) {
        return (0.2126f * Color.red(c) + 0.7152f * Color.green(c) + 0.0722f * Color.blue(c)) / 255f;
    }
    static int mix(int a, int b, float t) {
        return Color.rgb(Math.round(Color.red(a) * (1 - t) + Color.red(b) * t),
            Math.round(Color.green(a) * (1 - t) + Color.green(b) * t),
            Math.round(Color.blue(a) * (1 - t) + Color.blue(b) * t));
    }

    /** Rebuilds every color from the accent color alone (the usual look). */
    static void setAccent(int rgb) { applyPalette(rgb, 0, 0, 0, "v"); }

    /**
     * Rebuilds every color of the app. {@code bg1}, {@code bg2} (optional gradient end) and {@code card} can be own
     * colors; 0 means they are derived from the accent color. Text colors switch between light and dark depending on
     * how bright the background and the cards are.
     */
    static void applyPalette(int accentRgb, int bg1, int bg2, int card, String dir) {
        int a = 0xff000000 | (accentRgb & 0xffffff);
        Color.colorToHSV(a, HSV);
        float h = HSV[0], s = HSV[1];
        GREEN = a;
        GRADIENT = "h".equals(dir) || "d".equals(dir) ? dir : "v";
        BG1 = bg1 != 0 ? (0xff000000 | (bg1 & 0xffffff)) : Color.HSVToColor(new float[]{h, s * 0.5f, 0.1f});
        BG2 = bg2 != 0 ? (0xff000000 | (bg2 & 0xffffff)) : 0;
        BG = BG1;
        BACK = Color.HSVToColor(new float[]{h, s * 0.5f, 0.075f});
        CARD = card != 0 ? (0xff000000 | (card & 0xffffff)) : Color.HSVToColor(new float[]{h, s * 0.45f, 0.155f});
        Color.colorToHSV(CARD, HSV);
        PANEL = Color.HSVToColor(new float[]{HSV[0], HSV[1], Math.min(1f, HSV[2] * 1.42f + 0.02f)});
        Color.colorToHSV(a, HSV);
        h = HSV[0]; s = HSV[1];
        int midBg = BG2 != 0 ? mix(BG1, BG2, 0.5f) : BG1;
        boolean light = (luminance(midBg) + luminance(CARD)) / 2f > 0.5f;
        if (light) {
            TEXT = Color.HSVToColor(new float[]{h, Math.min(0.6f, s * 0.4f + 0.05f), 0.13f});
            DIM = Color.HSVToColor(new float[]{h, Math.min(0.5f, s * 0.25f + 0.04f), 0.36f});
            OK = Color.HSVToColor(new float[]{h, Math.min(0.9f, Math.max(0.5f, s * 0.8f)), 0.34f});
        } else {
            TEXT = Color.HSVToColor(new float[]{h, s * 0.04f, 0.955f});
            DIM = Color.HSVToColor(new float[]{h, Math.min(0.6f, s * 0.17f + 0.04f), 0.74f});
            OK = Color.HSVToColor(new float[]{h, Math.min(0.9f, s * 0.8f), 0.88f});
        }
        // a light accent needs dark letters on it, a dark one light letters
        ON_GREEN = luminance(a) > 0.45f ? Color.HSVToColor(new float[]{h, s * 0.6f, 0.12f}) : (light ? 0xfff4f8f5 : TEXT);
    }
    private static int parseHex(String v, int fallback) {
        try { return v == null ? fallback : Integer.parseInt(v, 16); } catch (NumberFormatException e) { return fallback; }
    }
    static void apply(Settings s) {
        int accent = parseHex(s.themeAccent(), 0x2f7d5d);
        String b1 = s.themeBg1(), b2 = s.themeBg2(), c = s.themeCard();
        applyPalette(accent, b1 != null ? parseHex(b1, 0) : 0, b2 != null ? parseHex(b2, 0) : 0, c != null ? parseHex(c, 0) : 0, s.themeDir());
    }

    /** The app background: one color, or a two color gradient in the chosen direction. */
    static Drawable backgroundDrawable(Context c) {
        if (BG2 == 0) return new ColorDrawable(BG1);
        GradientDrawable.Orientation o = "h".equals(GRADIENT) ? GradientDrawable.Orientation.LEFT_RIGHT
            : "d".equals(GRADIENT) ? GradientDrawable.Orientation.TL_BR : GradientDrawable.Orientation.TOP_BOTTOM;
        return new GradientDrawable(o, new int[]{BG1, BG2});
    }

    /** Paints the window background and the system bars in the theme color. */
    static void window(Activity a) {
        Window w = a.getWindow();
        w.setBackgroundDrawable(backgroundDrawable(a));
        w.setStatusBarColor(BG1);
        w.setNavigationBarColor(BG1);
    }

    static int dp(Context c, float v) { return Math.round(v * c.getResources().getDisplayMetrics().density); }

    static TextView text(Context c, CharSequence s, float size, int color) {
        TextView t = new TextView(c);
        t.setText(s); t.setTextSize(size); t.setTextColor(color);
        return t;
    }
    static TextView medium(Context c, CharSequence s, float size, int color) {
        TextView t = text(c, s, size, color);
        t.setTypeface(MEDIUM);
        return t;
    }

    // ---- shapes
    static GradientDrawable round(Context c, int fill, float radiusDp, int strokeColor) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setCornerRadius(dp(c, radiusDp));
        if (strokeColor != 0) g.setStroke(Math.max(1, dp(c, 1)), strokeColor);
        return g;
    }
    /** Rounded shape with a clear focus outline for gamepad use and a ripple for touch. */
    static Drawable pressable(Context c, int fill, float radiusDp, int strokeColor) {
        StateListDrawable d = new StateListDrawable();
        d.addState(new int[]{android.R.attr.state_focused}, round(c, fill, radiusDp, FOCUS));
        d.addState(new int[]{android.R.attr.state_pressed}, round(c, fill, radiusDp, 0x66ffffff));
        d.addState(new int[]{}, round(c, fill, radiusDp, strokeColor));
        return new RippleDrawable(ColorStateList.valueOf(0x33ffffff), d, null);
    }

    // ---- basic views
    static Button button(Context c, String s, boolean strong, View.OnClickListener l) {
        Button b = new Button(c);
        b.setText(s); b.setAllCaps(false); b.setTextSize(15);
        b.setTypeface(MEDIUM);
        b.setTextColor(strong ? ON_GREEN : TEXT);
        b.setGravity(Gravity.CENTER);
        b.setPadding(dp(c, 16), dp(c, 12), dp(c, 16), dp(c, 12));
        b.setMinHeight(dp(c, 52));
        b.setStateListAnimator(null);
        b.setBackground(pressable(c, strong ? GREEN : PANEL, 14, strong ? 0 : 0x22ffffff));
        b.setOnClickListener(l);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.topMargin = dp(c, 8);
        b.setLayoutParams(p);
        return b;
    }
    /** A button that sits in a row of several buttons of the same width. */
    static Button rowButton(Context c, String s, boolean strong, View.OnClickListener l) {
        return flexButton(c, s, strong, 1f, l);
    }
    /** A button in a row that shares the width by its weight (e.g. weight 2 for a wide button out of three parts). */
    static Button flexButton(Context c, String s, boolean strong, float weight, View.OnClickListener l) {
        Button b = button(c, s, strong, l);
        b.setPadding(0, 0, 0, 0);
        b.setTextSize(14);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, dp(c, 46), weight);
        p.setMargins(dp(c, 3), dp(c, 6), dp(c, 3), 0);
        b.setLayoutParams(p);
        return b;
    }

    static LinearLayout column(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    /** A padded rounded box that groups related rows. */
    static LinearLayout card(Context c) {
        LinearLayout v = column(c);
        v.setBackground(round(c, CARD, 16, 0x1fffffff));
        int p = dp(c, 16);
        v.setPadding(p, p, p, p);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(c, 10);
        v.setLayoutParams(lp);
        return v;
    }

    static TextView sectionLabel(Context c, String s) {
        TextView t = text(c, s.toUpperCase(java.util.Locale.ROOT), 12, DIM);
        t.setTypeface(MEDIUM);
        t.setLetterSpacing(0.12f);
        t.setPadding(dp(c, 6), dp(c, 18), 0, 0);
        return t;
    }
    static TextView heading(Context c, String s, float size) {
        return medium(c, s, size, TEXT);
    }

    /** A top bar with an optional round back button (the arrow is drawn centred in the circle). */
    static View topBar(Context c, String title, View.OnClickListener back) {
        LinearLayout bar = new LinearLayout(c);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(c, 16), dp(c, 12), dp(c, 16), dp(c, 8));
        if (back != null) {
            BackButton b = new BackButton(c);
            b.setBackground(pressable(c, PANEL, 22, 0x22ffffff));
            b.setLayoutParams(new LinearLayout.LayoutParams(dp(c, 44), dp(c, 44)));
            b.setFocusable(true);
            b.setOnClickListener(back);
            b.setContentDescription(L.t("Back", "Kembali"));
            bar.addView(b);
        }
        TextView t = heading(c, title, 22);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(0, -2, 1);
        tp.leftMargin = dp(c, back != null ? 12 : 4);
        bar.addView(t, tp);
        return bar;
    }
    /** Round back button whose chevron is drawn by hand, so it sits exactly in the middle of the circle. */
    private static final class BackButton extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        BackButton(Context c) {
            super(c);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
        }
        @Override protected void onDraw(Canvas canvas) {
            float w = getWidth(), h = getHeight();
            float cx = w / 2f, cy = h / 2f;
            float x = dp(getContext(), 1f), arm = 6.2f * x, half = 5.6f * x;
            paint.setColor(TEXT);
            paint.setStrokeWidth(Math.max(2f, 2.4f * x));
            path.reset();
            path.moveTo(cx + arm * 0.75f, cy - half);
            path.lineTo(cx - arm * 0.85f, cy);
            path.lineTo(cx + arm * 0.75f, cy + half);
            canvas.drawPath(path, paint);
        }
    }

    // ---- rows
    private static LinearLayout rowBase(Context c, boolean clickable, View.OnClickListener l) {
        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        int p = dp(c, 14);
        row.setPadding(p, dp(c, 12), p, dp(c, 12));
        row.setMinimumHeight(dp(c, 60));
        row.setBackground(clickable ? pressable(c, CARD, 14, 0x1fffffff) : round(c, CARD, 14, 0x1fffffff));
        if (clickable) { row.setFocusable(true); row.setClickable(true); row.setOnClickListener(l); }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(c, 8);
        row.setLayoutParams(lp);
        return row;
    }
    private static LinearLayout texts(Context c, CharSequence title, CharSequence sub, TextView[] titleOut) {
        LinearLayout col = column(c);
        TextView t = medium(c, title, 16, TEXT);
        col.addView(t);
        if (titleOut != null) titleOut[0] = t;
        if (sub != null && sub.length() > 0) {
            TextView d = text(c, sub, 13, DIM);
            d.setPadding(0, dp(c, 3), 0, 0);
            col.addView(d);
        }
        return col;
    }
    /** Simple row with a title, a subtitle and an arrow on the right. */
    static LinearLayout actionRow(Context c, String title, String sub, View.OnClickListener l) {
        LinearLayout row = rowBase(c, l != null, l);
        row.addView(texts(c, title, sub, null), new LinearLayout.LayoutParams(0, -2, 1));
        if (l != null) {
            TextView arrow = text(c, "›", 24, DIM);
            arrow.setPadding(dp(c, 8), 0, dp(c, 2), 0);
            row.addView(arrow);
        }
        return row;
    }
    /** Row whose value can be updated in place; tapping it calls the listener. */
    static final class ChoiceRow { LinearLayout view; TextView value; TextView title; TextView sub; }
    static ChoiceRow choiceRow(Context c, String title, String sub, String value, View.OnClickListener l) {
        ChoiceRow r = new ChoiceRow();
        LinearLayout row = rowBase(c, true, l);
        TextView[] t = new TextView[1];
        row.addView(texts(c, title, sub, t), new LinearLayout.LayoutParams(0, -2, 1));
        r.title = t[0];
        TextView v = medium(c, value == null ? "" : value, 15, GREEN);
        v.setGravity(Gravity.END);
        v.setPadding(dp(c, 10), 0, dp(c, 2), 0);
        row.addView(v);
        r.value = v;
        r.view = row;
        return r;
    }
    /** The switch used by the toggle rows (and by rows that need their own layout). */
    static Switch makeSwitch(Context c, boolean checked, CompoundButton.OnCheckedChangeListener l) {
        Switch sw = new Switch(c);
        sw.setShowText(false);
        sw.setChecked(checked);
        sw.setFocusable(false);
        sw.setThumbTintList(new ColorStateList(new int[][]{{android.R.attr.state_checked}, {}}, new int[]{0xffffffff, 0xffc7d0cc}));
        sw.setTrackTintList(new ColorStateList(new int[][]{{android.R.attr.state_checked}, {}}, new int[]{GREEN, 0xff3d4642}));
        if (l != null) sw.setOnCheckedChangeListener(l);
        return sw;
    }
    /** Row with a switch on the right; the whole row toggles it. */
    static final class ToggleRow { LinearLayout view; Switch toggle; }
    static ToggleRow toggleRow(Context c, String title, String sub, boolean checked, CompoundButton.OnCheckedChangeListener l) {
        ToggleRow r = new ToggleRow();
        LinearLayout row = rowBase(c, false, null);
        row.addView(texts(c, title, sub, null), new LinearLayout.LayoutParams(0, -2, 1));
        Switch sw = makeSwitch(c, checked, l);
        row.addView(sw);
        row.setFocusable(true); row.setClickable(true);
        row.setOnClickListener(v -> { if (sw.isEnabled()) sw.toggle(); });
        r.toggle = sw; r.view = row;
        return r;
    }
    static SeekBar seekBar(Context c, int max, int progress) {
        SeekBar s = new SeekBar(c);
        s.setMax(max);
        s.setProgress(Math.max(0, Math.min(max, progress)));
        s.setKeyProgressIncrement(1);
        s.setProgressTintList(ColorStateList.valueOf(GREEN));
        s.setThumbTintList(ColorStateList.valueOf(GREEN));
        s.setProgressBackgroundTintList(ColorStateList.valueOf(0xff3d4642));
        s.setPadding(dp(c, 6), 0, dp(c, 6), 0);
        return s;
    }
    /** A small explanatory sentence. */
    static TextView note(Context c, String s) {
        TextView t = text(c, s, 13, DIM);
        t.setPadding(dp(c, 6), dp(c, 10), dp(c, 6), dp(c, 2));
        t.setLineSpacing(0, 1.15f);
        return t;
    }

    // ---- dialogs in the theme colors (the plain Android dialog stays grey whatever the theme is)
    /** A card dialog: title on top, the content (inside a scroll area when tall) and a row of buttons below. */
    static Dialog sheet(Activity a, CharSequence title, View content, View buttons, boolean scrollable) {
        Dialog d = new Dialog(a);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout card = column(a);
        card.setBackground(round(a, CARD, 20, 0x2bffffff));
        int p = dp(a, 18);
        card.setPadding(p, p, p, p);
        if (title != null) card.addView(medium(a, title, 19, TEXT));
        if (content != null) {
            if (scrollable) {
                ScrollView sc = new ScrollView(a);
                sc.setClipToPadding(false);
                sc.addView(content);
                int h = Math.max(dp(a, 140), (int) (a.getResources().getDisplayMetrics().heightPixels * 0.6f));
                card.addView(sc, new LinearLayout.LayoutParams(-1, h));
            } else {
                card.addView(content);
            }
        }
        if (buttons != null) card.addView(buttons);
        d.setContentView(card);
        Window w = d.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(0));
            w.setLayout(Math.min((int) (a.getResources().getDisplayMetrics().widthPixels * 0.86f), dp(a, 440)), ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        return d;
    }
    /**
     * A themed confirmation or message dialog. Backing out or tapping outside counts as the negative choice.
     * Pass null for the labels that should not appear.
     */
    static Dialog dialog(Activity a, CharSequence title, CharSequence message, String positive, Runnable onPositive, String negative, Runnable onNegative) {
        LinearLayout body = column(a);
        if (message != null && message.length() > 0) {
            TextView m = text(a, message, 14, DIM);
            m.setLineSpacing(0, 1.2f);
            m.setPadding(0, dp(a, 10), 0, 0);
            body.addView(m);
        }
        final Dialog[] holder = new Dialog[1];
        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(a, 14), 0, 0);
        if (negative != null) row.addView(rowButton(a, negative, false, v -> { holder[0].dismiss(); if (onNegative != null) onNegative.run(); }));
        if (positive != null) row.addView(rowButton(a, positive, true, v -> { holder[0].dismiss(); if (onPositive != null) onPositive.run(); }));
        Dialog d = sheet(a, title, body, row, false);
        holder[0] = d;
        d.setOnCancelListener(di -> { if (onNegative != null) onNegative.run(); });
        d.show();
        return d;
    }
}
