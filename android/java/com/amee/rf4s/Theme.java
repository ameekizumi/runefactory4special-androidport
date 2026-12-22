package com.amee.rf4s;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import java.util.Locale;

/** Picks the app color: one of the ready made colors, or any color with hue, saturation and brightness. */
final class Theme {
    /** Accent colors of the ready made choices, the usual green first. */
    static final int[] PRESETS = {
        0x2f7d5d,  // green
        0x1f8a8a,  // teal
        0x2f6ac7,  // blue
        0x5b4fc4,  // indigo
        0x8a3fb8,  // purple
        0xc23f7e,  // pink
        0xc9433f,  // red
        0xc76a1f,  // orange
        0xb08a1f,  // gold
        0x5c6b73,  // slate
    };

    private Theme() { }

    static String hex(int rgb) { return String.format(Locale.ROOT, "%06x", rgb & 0xffffff); }
    static String label(Settings s) { return "#" + s.theme().toUpperCase(Locale.ROOT); }

    /** Opens the color picker. {@code changed} runs after a color was saved. */
    static void pick(Activity a, Settings set, Runnable changed) {
        LinearLayout l = new LinearLayout(a);
        l.setOrientation(LinearLayout.VERTICAL);
        int p = Ui.dp(a, 20);
        l.setPadding(p, Ui.dp(a, 8), p, 0);

        final float[] hsv = new float[3];
        Color.colorToHSV(0xff000000 | Integer.parseInt(set.theme(), 16), hsv);

        final View swatch = new View(a);
        final GradientDrawable sg = new GradientDrawable();
        sg.setCornerRadius(Ui.dp(a, 12));
        swatch.setBackground(sg);
        l.addView(swatch, new LinearLayout.LayoutParams(-1, Ui.dp(a, 56)));

        final TextView hex = Ui.text(a, "", 15, Ui.TEXT);
        hex.setGravity(Gravity.CENTER);
        hex.setPadding(0, Ui.dp(a, 6), 0, Ui.dp(a, 6));
        l.addView(hex);

        final SeekBar[] bars = new SeekBar[3];
        final Runnable show = () -> {
            int c = 0xff000000 | Color.HSVToColor(hsv);
            sg.setColor(c);
            hex.setText("#" + hex(c));
        };

        // ready made colors: two rows of five
        for (int r = 0; r < 2; r++) {
            LinearLayout row = new LinearLayout(a);
            row.setOrientation(LinearLayout.HORIZONTAL);
            for (int i = 0; i < 5; i++) {
                final int c = PRESETS[r * 5 + i];
                Button b = new Button(a);
                GradientDrawable g = new GradientDrawable();
                g.setCornerRadius(Ui.dp(a, 10));
                g.setColor(0xff000000 | c);
                g.setStroke(Ui.dp(a, c == (0xff000000 | Color.HSVToColor(hsv)) ? 4 : 1), 0x66ffffff);
                b.setBackground(g);
                b.setStateListAnimator(null);
                b.setText("");
                b.setContentDescription("Color #" + hex(c));
                b.setMinimumHeight(Ui.dp(a, 44));
                b.setPadding(0, 0, 0, 0);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, Ui.dp(a, 44), 1);
                lp.setMargins(Ui.dp(a, 3), Ui.dp(a, 4), Ui.dp(a, 3), Ui.dp(a, 4));
                b.setLayoutParams(lp);
                b.setOnClickListener(v -> {
                    Color.colorToHSV(0xff000000 | c, hsv);
                    bars[0].setProgress(Math.round(hsv[0]));
                    bars[1].setProgress(Math.round(hsv[1] * 100));
                    bars[2].setProgress(Math.round(hsv[2] * 100) - 5);
                    show.run();
                });
                row.addView(b);
            }
            l.addView(row);
        }

        String[] names = {"Hue", "Saturation", "Brightness"};
        int[] maxes = {359, 100, 95};  // brightness runs from 5% to 100%
        int[] cur = {Math.round(hsv[0]), Math.round(hsv[1] * 100), Math.round(hsv[2] * 100) - 5};
        for (int i = 0; i < 3; i++) {
            final int k = i;
            LinearLayout row = new LinearLayout(a);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            TextView t = Ui.text(a, names[i], 15, Ui.DIM);
            t.setLayoutParams(new LinearLayout.LayoutParams(Ui.dp(a, 96), -2));
            row.addView(t);
            SeekBar s = new SeekBar(a);
            s.setMax(maxes[i]);
            s.setProgress(Math.max(0, Math.min(maxes[i], cur[i])));
            s.setKeyProgressIncrement(1);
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
            bars[i] = s;
            l.addView(row);
        }
        show.run();

        new AlertDialog.Builder(a)
            .setTitle("Theme color")
            .setView(l)
            .setPositiveButton("Apply", (d, w) -> {
                set.set("theme", hex(Color.HSVToColor(hsv)));
                changed.run();
            })
            .setNeutralButton("Default", (d, w) -> {
                set.set("theme", Settings.DEFAULT_THEME);
                changed.run();
            })
            .setNegativeButton("Cancel", null)
            .show();
    }
}
