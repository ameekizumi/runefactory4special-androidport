package com.amee.rf4s;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import java.util.Locale;

/**
 * Theme chooser: ready made color combinations (some with a background gradient) plus a free editor for the
 * background (one color or a two color gradient), the accent color and the card/panel color.
 */
final class Theme {
    static final int DEFAULT_ACCENT = 0x2f7d5d;

    interface Pick { void picked(int rgb); }
    static final class Preset {
        final String nameEn, nameId;
        final int accent, bg1, bg2, card;
        final String dir;
        Preset(String en, String id, int accent, int bg1, int bg2, int card, String dir) {
            this.nameEn = en; this.nameId = id; this.accent = accent; this.bg1 = bg1; this.bg2 = bg2; this.card = card; this.dir = dir;
        }
    }
    static final Preset[] PRESETS = {
        new Preset("Default green", "Hijau bawaan", 0x2f7d5d, 0, 0, 0, "v"),
        new Preset("Ocean gradient", "Gradasi laut", 0x3fa7d6, 0x0b2239, 0x123b42, 0x12333d, "v"),
        new Preset("Sunset gradient", "Gradasi senja", 0xff8a3d, 0x1b0f24, 0x3a1a1f, 0x2a1a24, "v"),
        new Preset("Forest gradient", "Gradasi hutan", 0x5cc98a, 0x0c1a12, 0x152a1d, 0x163022, "d"),
        new Preset("Sakura gradient", "Gradasi sakura", 0xf06292, 0x241018, 0x16101c, 0x2d1824, "h"),
        new Preset("Midnight blue", "Biru tengah malam", 0x4c8bf5, 0x0a1020, 0, 0x141d33, "v"),
        new Preset("Purple night", "Ungu malam", 0xa78bfa, 0x130e24, 0x241540, 0x1e1838, "v"),
        new Preset("Neon night", "Neon malam", 0x2dd4bf, 0x06131a, 0x1a0b24, 0x10202a, "d"),
        new Preset("Coffee", "Kopi", 0xc08b5e, 0x17110c, 0x251a12, 0x2a1f16, "v"),
        new Preset("Autumn", "Musim gugur", 0xd9772b, 0x1d130b, 0x2b1a0f, 0x2e2015, "v"),
        new Preset("Monochrome", "Monokrom", 0xb8c2cc, 0x111418, 0, 0x1c2128, "v"),
        new Preset("Light", "Terang", 0x2f7d5d, 0xf2f5f0, 0xdfe9e3, 0xffffff, "v"),
    };

    private Theme() { }

    static String hex(int rgb) { return String.format(Locale.ROOT, "%06x", rgb & 0xffffff); }
    private static int parse(String s, int fallback) {
        try { return s == null ? fallback : Integer.parseInt(s, 16); } catch (NumberFormatException e) { return fallback; }
    }
    static String label(Settings s) {
        String a = "#" + s.themeAccent().toUpperCase(Locale.ROOT);
        if (s.themeBg2() != null) return a + " · " + L.t("gradient", "gradasi");
        if (s.themeBg1() != null || s.themeCard() != null) return a + " · " + L.t("custom", "kustom");
        return a;
    }
    private static int resolveBg1(int accent, int v) { return v != 0 ? v : Ui.autoBg(accent); }
    private static int resolveCard(int accent, int v) { return v != 0 ? v : Ui.autoCard(accent); }

    private static GradientDrawable.Orientation orientation(String dir) {
        return "h".equals(dir) ? GradientDrawable.Orientation.LEFT_RIGHT
            : "d".equals(dir) ? GradientDrawable.Orientation.TL_BR : GradientDrawable.Orientation.TOP_BOTTOM;
    }
    private static GradientDrawable previewBg(Activity a, int bg1, int bg2, String dir, float radius) {
        GradientDrawable g;
        if (bg2 != 0) g = new GradientDrawable(orientation(dir), new int[]{0xff000000 | bg1, 0xff000000 | bg2});
        else { g = new GradientDrawable(); g.setColor(0xff000000 | bg1); }
        g.setCornerRadius(Ui.dp(a, radius));
        g.setStroke(Math.max(1, Ui.dp(a, 1)), 0x44ffffff);
        return g;
    }
    /** A second gradient color that is clearly different from the first one. */
    private static int gradientEnd(int bg1) {
        float[] hsv = new float[3];
        Color.colorToHSV(0xff000000 | (bg1 & 0xffffff), hsv);
        if (Ui.luminance(0xff000000 | bg1) < 0.2f) hsv[2] = Math.min(0.95f, hsv[2] * 2.6f + 0.12f);
        else hsv[2] = Math.max(0.05f, hsv[2] * 0.55f);
        hsv[1] = Math.min(1f, hsv[1] * 1.15f);
        return Color.HSVToColor(hsv) & 0xffffff;
    }

    private static final class CRow { LinearLayout view; GradientDrawable swatch; TextView value; }
    private static CRow colorRow(Activity a, String title, String sub, View.OnClickListener l) {
        CRow r = new CRow();
        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dp(a, 14), Ui.dp(a, 12), Ui.dp(a, 14), Ui.dp(a, 12));
        row.setMinimumHeight(Ui.dp(a, 60));
        row.setBackground(Ui.pressable(a, Ui.CARD, 14, 0x1fffffff));
        row.setFocusable(true); row.setClickable(true); row.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = Ui.dp(a, 8);
        row.setLayoutParams(lp);
        LinearLayout col = Ui.column(a);
        col.addView(Ui.medium(a, title, 16, Ui.TEXT));
        if (sub != null) { TextView d = Ui.text(a, sub, 13, Ui.DIM); d.setPadding(0, Ui.dp(a, 3), 0, 0); col.addView(d); }
        row.addView(col, new LinearLayout.LayoutParams(0, -2, 1));
        View sw = new View(a);
        r.swatch = Ui.round(a, 0xff000000, 12, 0x44ffffff);
        sw.setBackground(r.swatch);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(Ui.dp(a, 24), Ui.dp(a, 24));
        slp.leftMargin = Ui.dp(a, 8); slp.rightMargin = Ui.dp(a, 8);
        row.addView(sw, slp);
        r.value = Ui.medium(a, "", 14, Ui.GREEN);
        row.addView(r.value);
        r.view = row;
        return r;
    }
    private static String dirLabel(String d) {
        return "h".equals(d) ? L.t("Horizontal", "Horizontal")
            : "d".equals(d) ? L.t("Diagonal", "Diagonal") : L.t("Vertical", "Vertikal");
    }

    /** Opens the theme chooser. {@code changed} runs after a theme was saved. */
    static void pick(Activity a, Settings set, Runnable changed) {
        final int[] cur = new int[4];
        cur[0] = parse(set.themeAccent(), DEFAULT_ACCENT);
        String s1 = set.themeBg1(), s2 = set.themeBg2(), sc = set.themeCard();
        cur[1] = s1 != null ? parse(s1, 0) : Ui.autoBg(cur[0]);
        cur[2] = s2 != null ? parse(s2, 0) : 0;
        cur[3] = sc != null ? parse(sc, 0) : Ui.autoCard(cur[0]);
        final String[] dir = {set.themeDir()};
        final boolean[] sync = {false};
        final Runnable[] update = new Runnable[1];

        LinearLayout content = Ui.column(a);
        content.setPadding(Ui.dp(a, 2), Ui.dp(a, 8), Ui.dp(a, 2), Ui.dp(a, 4));

        // live preview
        final android.widget.FrameLayout preview = new android.widget.FrameLayout(a);
        content.addView(preview, new LinearLayout.LayoutParams(-1, Ui.dp(a, 74)));
        final View pvCard = new View(a);
        preview.addView(pvCard, new android.widget.FrameLayout.LayoutParams(Ui.dp(a, 140), Ui.dp(a, 34), Gravity.CENTER));
        final View pvAccent = new View(a);
        pvCard.setTag(pvAccent);
        ((android.view.ViewGroup) pvCard.getParent()).addView(pvAccent, new android.widget.FrameLayout.LayoutParams(Ui.dp(a, 46), Ui.dp(a, 10), Gravity.CENTER));

        content.addView(Ui.sectionLabel(a, L.t("Color combinations", "Kombinasi warna")));
        for (final Preset p : PRESETS) {
            LinearLayout row = new LinearLayout(a);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(Ui.dp(a, 10), Ui.dp(a, 8), Ui.dp(a, 12), Ui.dp(a, 8));
            row.setBackground(Ui.pressable(a, Ui.CARD, 12, 0x1fffffff));
            row.setFocusable(true); row.setClickable(true);
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2);
            rlp.topMargin = Ui.dp(a, 6);
            row.setLayoutParams(rlp);
            View sw = new View(a);
            int b1 = resolveBg1(p.accent, p.bg1), c1 = resolveCard(p.accent, p.card);
            sw.setBackground(previewBg(a, b1, p.bg2, p.dir, 8));
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(Ui.dp(a, 56), Ui.dp(a, 34));
            slp.rightMargin = Ui.dp(a, 12);
            row.addView(sw, slp);
            row.addView(Ui.medium(a, L.t(p.nameEn, p.nameId), 15, Ui.TEXT), new LinearLayout.LayoutParams(0, -2, 1));
            row.setOnClickListener(v -> {
                cur[0] = p.accent; cur[1] = b1; cur[2] = p.bg2; cur[3] = c1; dir[0] = p.dir;
                update[0].run();
            });
            content.addView(row);
        }

        content.addView(Ui.sectionLabel(a, L.t("Your own colors", "Warna sendiri")));
        final CRow bgRow = colorRow(a, L.t("Background color", "Warna latar"), L.t("One color, or the first of a gradient", "Satu warna, atau warna pertama gradasi"), null);
        bgRow.view.setOnClickListener(v -> pickColor(a, L.t("Background color", "Warna latar"), cur[1], c -> { cur[1] = c & 0xffffff; update[0].run(); }));
        content.addView(bgRow.view);

        final Ui.ToggleRow gradRow = Ui.toggleRow(a, L.t("Background gradient", "Gradasi latar"), L.t("Blend two background colors", "Gabungkan dua warna latar"), cur[2] != 0, null);
        gradRow.toggle.setOnCheckedChangeListener((b, on) -> {
            if (sync[0]) return;
            cur[2] = on ? gradientEnd(cur[1]) : 0;
            update[0].run();
        });
        content.addView(gradRow.view);

        final CRow bg2Row = colorRow(a, L.t("Second background color", "Warna latar kedua"), L.t("End of the gradient", "Warna akhir gradasi"), null);
        bg2Row.view.setOnClickListener(v -> pickColor(a, L.t("Second background color", "Warna latar kedua"),
            cur[2] != 0 ? cur[2] : gradientEnd(cur[1]), c -> { cur[2] = c & 0xffffff; update[0].run(); }));
        content.addView(bg2Row.view);

        final Ui.ChoiceRow dirRow = Ui.choiceRow(a, L.t("Gradient direction", "Arah gradasi"), null, dirLabel(dir[0]), null);
        dirRow.view.setOnClickListener(v -> {
            dir[0] = "v".equals(dir[0]) ? "h" : "h".equals(dir[0]) ? "d" : "v";
            update[0].run();
        });
        content.addView(dirRow.view);

        final CRow accentRow = colorRow(a, L.t("Accent color", "Warna aksen"), L.t("Buttons, switches, sliders and highlights", "Tombol, switch, slider, dan highlight"), null);
        accentRow.view.setOnClickListener(v -> pickColor(a, L.t("Accent color", "Warna aksen"), cur[0], c -> { cur[0] = c & 0xffffff; update[0].run(); }));
        content.addView(accentRow.view);

        final CRow cardRow = colorRow(a, L.t("Card and panel color", "Warna kartu dan panel"), L.t("The boxes and rows of the menus", "Kotak dan baris di menu"), null);
        cardRow.view.setOnClickListener(v -> pickColor(a, L.t("Card and panel color", "Warna kartu dan panel"), cur[3], c -> { cur[3] = c & 0xffffff; update[0].run(); }));
        content.addView(cardRow.view);

        update[0] = () -> {
            preview.setBackground(previewBg(a, cur[1], cur[2], dir[0], 14));
            pvCard.setBackground(Ui.round(a, 0xff000000 | cur[3], 8, 0x33ffffff));
            pvAccent.setBackground(Ui.round(a, 0xff000000 | cur[0], 5, 0));
            bgRow.swatch.setColor(0xff000000 | cur[1]); bgRow.value.setText("#" + hex(cur[1]));
            boolean grad = cur[2] != 0;
            sync[0] = true; gradRow.toggle.setChecked(grad); sync[0] = false;
            bg2Row.view.setAlpha(grad ? 1f : 0.45f);
            bg2Row.swatch.setColor(grad ? (0xff000000 | cur[2]) : 0xff555555);
            bg2Row.value.setText(grad ? "#" + hex(cur[2]) : L.t("Off", "Mati"));
            dirRow.value.setText(dirLabel(dir[0]));
            dirRow.view.setAlpha(grad ? 1f : 0.45f);
            accentRow.swatch.setColor(0xff000000 | cur[0]); accentRow.value.setText("#" + hex(cur[0]));
            cardRow.swatch.setColor(0xff000000 | cur[3]); cardRow.value.setText("#" + hex(cur[3]));
        };
        update[0].run();

        final Dialog[] holder = new Dialog[1];
        LinearLayout buttons = new LinearLayout(a);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        buttons.setPadding(0, Ui.dp(a, 14), 0, 0);
        buttons.addView(Ui.rowButton(a, L.t("Default", "Bawaan"), false, v -> {
            holder[0].dismiss();
            set.resetTheme();
            changed.run();
        }));
        buttons.addView(Ui.rowButton(a, L.t("Cancel", "Batal"), false, v -> holder[0].dismiss()));
        buttons.addView(Ui.rowButton(a, L.t("Apply", "Terapkan"), true, v -> {
            holder[0].dismiss();
            set.setTheme(hex(cur[0]), hex(cur[1]), cur[2] != 0 ? hex(cur[2]) : "", hex(cur[3]), dir[0]);
            changed.run();
        }));
        Dialog d = Ui.sheet(a, L.t("Theme colors", "Warna tema"), content, buttons, true);
        holder[0] = d;
        d.show();
    }

    /** HSV color picker for one part of the theme. */
    private static void pickColor(Activity a, String title, int initial, Pick cb) {
        LinearLayout content = Ui.column(a);
        content.setPadding(Ui.dp(a, 2), Ui.dp(a, 10), Ui.dp(a, 2), Ui.dp(a, 4));
        final float[] hsv = new float[3];
        Color.colorToHSV(0xff000000 | (initial & 0xffffff), hsv);
        final GradientDrawable sg = Ui.round(a, 0, 16, 0x33ffffff);
        View swatch = new View(a);
        swatch.setBackground(sg);
        content.addView(swatch, new LinearLayout.LayoutParams(-1, Ui.dp(a, 56)));
        final TextView hex = Ui.medium(a, "", 16, Ui.TEXT);
        hex.setGravity(Gravity.CENTER);
        hex.setPadding(0, Ui.dp(a, 8), 0, Ui.dp(a, 4));
        content.addView(hex);
        final Runnable show = () -> {
            int c = 0xff000000 | Color.HSVToColor(hsv);
            sg.setColor(c);
            hex.setText("#" + hex(c));
        };
        String[] names = {L.t("Hue", "Hue"), L.t("Saturation", "Saturasi"), L.t("Brightness", "Kecerahan")};
        int[] maxes = {359, 100, 95};
        int[] start = {Math.round(hsv[0]), Math.round(hsv[1] * 100), Math.round(hsv[2] * 100) - 5};
        for (int i = 0; i < 3; i++) {
            final int k = i;
            LinearLayout row = new LinearLayout(a);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, Ui.dp(a, 4), 0, 0);
            TextView t = Ui.text(a, names[i], 15, Ui.DIM);
            t.setLayoutParams(new LinearLayout.LayoutParams(Ui.dp(a, 96), -2));
            row.addView(t);
            SeekBar s = Ui.seekBar(a, maxes[i], Math.max(0, Math.min(maxes[i], start[i])));
            row.addView(s, new LinearLayout.LayoutParams(0, -2, 1));
            s.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override public void onProgressChanged(SeekBar b, int v, boolean user) {
                    if (k == 0) hsv[0] = Math.min(359, v);
                    else if (k == 1) hsv[1] = v / 100f;
                    else hsv[2] = (v + 5) / 100f;
                    show.run();
                }
                @Override public void onStartTrackingTouch(SeekBar b) { }
                @Override public void onStopTrackingTouch(SeekBar b) { }
            });
            content.addView(row);
        }
        show.run();
        final Dialog[] holder = new Dialog[1];
        LinearLayout buttons = new LinearLayout(a);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        buttons.setPadding(0, Ui.dp(a, 14), 0, 0);
        buttons.addView(Ui.rowButton(a, L.t("Cancel", "Batal"), false, v -> holder[0].dismiss()));
        buttons.addView(Ui.rowButton(a, L.t("Apply", "Terapkan"), true, v -> {
            holder[0].dismiss();
            cb.picked(Color.HSVToColor(hsv) & 0xffffff);
        }));
        Dialog d = Ui.sheet(a, title, content, buttons, true);
        holder[0] = d;
        d.show();
    }
}
