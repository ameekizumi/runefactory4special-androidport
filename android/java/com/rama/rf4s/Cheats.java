package com.rama.rf4s;

import android.app.Activity;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/** The Cheats page of the Back menu. Everything is off when the game starts; the numbers are those of runtime/rt_cheat.cpp. */
final class Cheats {
    private static final int ON = 0, MULT = 1, SPEED = 2;
    private static native void nativeSet(int id, int value);
    private static native int nativeGet(int id);

    private final Activity a;
    private final LinearLayout l;
    private Cheats(Activity a, LinearLayout l) { this.a = a; this.l = l; }

    static void fill(Activity a, LinearLayout l) {
        Cheats c = new Cheats(a, l);
        c.note("Cheats are off each time the game starts. Anything you save with them on stays in your save, so keep a copy of it first.");
        c.head("Player");
        c.item("God mode (attacks miss you)", 0, ON);
        c.item("Infinite HP", 1, ON);
        c.item("Infinite RP", 2, ON);
        c.item("Companions: infinite HP", 3, ON);
        c.item("One hit kill", 7, ON);
        c.item("Damage", 8, MULT);
        c.head("Time");
        c.item("Freeze the time of day", 4, ON);
        c.item("Time of day speed", 5, SPEED);
        c.item("Game speed", 6, SPEED);
        c.head("Money and materials");
        c.number("Money", 20, 2000000000, 10000);
        c.number("Prince/Princess Points", 21, POINTS_MAX, 1000);
        c.number("Lumber", 22, 50000, 100);
        c.number("Material stone", 23, 50000, 100);
        c.number("Compost level", 24, 50000, 100);
        c.number("Tourists", 25, TOURISTS_MAX, 100);
        c.head("Items and farm");
        c.item("Items are not used up", 9, ON);
        c.number("Amount of the backpack item", 26, 9, 1);
        c.note("This is the item your cursor was on last in the backpack.");
        c.item("Infinite fodder", 10, ON);
        c.item("Infinite water in the watering can", 11, ON);
        c.head("Experience");
        c.item("Max experience from the next fight", 12, ON);
        c.item("Experience", 13, MULT);
        c.item("Max skill experience", 14, ON);
        c.item("Skill experience", 15, MULT);
        c.head("Friendship");
        c.item("Max villager friendship from the next gain", 16, ON);
        c.item("Villager friendship", 17, MULT);
        c.item("Max monster friendship from the next gain", 18, ON);
        c.item("Monster friendship", 19, MULT);
    }
    private static final int POINTS_MAX = 99999, TOURISTS_MAX = 99999999;

    private void head(String s) {
        TextView t = Ui.text(a, s, 18, 0xffe9d9a6);
        t.setPadding(Ui.dp(a, 4), Ui.dp(a, 20), 0, 0);
        l.addView(t);
    }
    private void note(String s) {
        TextView t = Ui.text(a, s, 14, Ui.DIM);
        t.setPadding(Ui.dp(a, 4), Ui.dp(a, 8), 0, 0);
        l.addView(t);
    }
    private void item(String name, int id, int kind) {
        int[] v = kind == ON ? new int[]{0, 1} : kind == MULT ? new int[]{100, 200, 300, 500, 1000, 5000} : new int[]{100, 150, 200, 300, 500, 25, 50, 75};
        Button b = Ui.button(a, "", false, null);
        Runnable show = () -> {
            int n = nativeGet(id);
            boolean on = n != v[0];
            b.setText((on ? "✓  " : "") + name + ": " + (kind == ON ? on ? "On" : "Off" : n == 100 ? "Normal" : n % 100 == 0 ? "x" + n / 100 : "x" + n / 100f));
            b.setTextColor(on ? 0xff9fe3bf : Ui.TEXT);
        };
        b.setOnClickListener(x -> {
            int n = nativeGet(id), i = 0;
            while (i < v.length && v[i] != n) i++;
            nativeSet(id, v[(i + 1) % v.length]);
            show.run();
        });
        show.run();
        l.addView(b);
    }
    /** Minus, the value and plus; works with a gamepad, and holding a button goes faster. */
    private void number(String name, int id, int max, int step) {
        TextView t = Ui.text(a, "", 16, Ui.TEXT);
        Runnable show = () -> { int n = nativeGet(id); t.setText(name + ": " + (n < 0 ? id == 26 ? "none selected" : "load a game first" : String.format("%,d", n))); };
        t.setPadding(Ui.dp(a, 18), Ui.dp(a, 12), 0, 0);
        l.addView(t);
        LinearLayout row = new LinearLayout(a);
        int[] d = step == 1 ? new int[]{-1, 1, 0} : new int[]{-step * 10, -step, step, step * 10, 0};
        for (int k : d) {
            Button b = Ui.button(a, k == 0 ? "Max" : (k > 0 ? "+" : "-") + shorten(Math.abs(k)), false, null);
            b.setGravity(Gravity.CENTER); b.setTextSize(14); b.setPadding(0, 0, 0, 0);
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, Ui.dp(a, 46), 1);
            p.setMargins(Ui.dp(a, 2), Ui.dp(a, 6), Ui.dp(a, 2), 0);
            b.setLayoutParams(p);
            Runnable add = () -> {
                int n = nativeGet(id);
                if (n >= 0) nativeSet(id, k == 0 ? max : (int) Math.max(step == 1 ? 1 : 0, Math.min(max, (long) n + k)));
                show.run();
            };
            b.setOnClickListener(x -> add.run());
            if (k != 0) b.setOnLongClickListener(x -> {
                b.post(new Runnable() { @Override public void run() { if (b.isPressed() && b.isAttachedToWindow()) { add.run(); b.postDelayed(this, 60); } } });
                return true;
            });
            row.addView(b);
        }
        l.addView(row);
        show.run();
    }
    private static String shorten(int n) { return n >= 1000 ? n / 1000 + "k" : "" + n; }
}
