package com.amee.rf4s;

import android.app.Activity;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * The Cheats page of the settings and of the Back menu. The settings keep the choices the game starts with; changes in
 * the Back menu count until the game is closed. The numbers are those of runtime/rt_cheat.cpp.
 */
final class Cheats {
    private static final int ON = 0, MULT = 1, SPEED = 2;
    private static native void nativeSet(int id, int value);
    private static native int nativeGet(int id);

    private final Activity a;
    private final LinearLayout l;
    private final Settings set;  // null in the running game
    private final Runnable onChange;
    private Cheats(Activity a, LinearLayout l, Settings set, Runnable onChange) {
        this.a = a; this.l = l; this.set = set; this.onChange = onChange;
    }

    private static final int SWITCHES = 20;  // cheats below this number are switches and speeds, the others change a value of the loaded game
    private static final int SPEEDS = 1 << 5 | 1 << 6 | 1 << 8 | 1 << 13 | 1 << 15 | 1 << 17 | 1 << 19;
    private static int off(int id) { return (SPEEDS >> id & 1) != 0 ? 100 : 0; }
    private static int chosen(Settings s, int id) {
        try { return Integer.parseInt(s.get("cheat." + id, "" + off(id))); } catch (NumberFormatException e) { return off(id); }
    }
    /** What the settings have chosen, as "number:value,number:value". */
    static String chosen(Settings s) {
        StringBuilder o = new StringBuilder();
        for (int i = 0; i < SWITCHES; i++) if (chosen(s, i) != off(i)) o.append(o.length() > 0 ? "," : "").append(i).append(':').append(chosen(s, i));
        return o.toString();
    }
    static int count(Settings s) { String c = chosen(s); return c.isEmpty() ? 0 : c.split(",").length; }
    static void clear(Settings s) { for (int i = 0; i < SWITCHES; i++) if (chosen(s, i) != off(i)) s.set("cheat." + i, "" + off(i)); }
    static void restore(Settings s, String csv) { s.restoreCheats(csv); }
    private int get(int id) { return set == null ? nativeGet(id) : chosen(set, id); }
    private void put(int id, int v) { if (set == null) nativeSet(id, v); else set.set("cheat." + id, "" + v); }

    static void fill(Activity a, LinearLayout l, Settings set) { fill(a, l, set, null); }
    /** {@code onChange} runs after a choice the game needs to be restarted for (only when a Settings is given). */
    static void fill(Activity a, LinearLayout l, Settings set, Runnable onChange) {
        Cheats c = new Cheats(a, l, set, onChange);
        c.note(set != null
            ? L.t("The game starts with the cheats you choose here. Anything you save with them on stays in your save, so export your saves first.",
                  "Game dimulai dengan cheat yang kamu pilih di sini. Apa pun yang kamu simpan saat cheat aktif akan tersimpan di save, jadi ekspor save dulu.")
            : L.t("Changes here count until you close the game. Choose the cheats for every start in More settings. Anything you save with them on stays in your save, so keep a copy of it first.",
                  "Perubahan di sini berlaku sampai game ditutup. Pilih cheat untuk setiap mulai di Setelan lebih banyak. Apa pun yang kamu simpan saat cheat aktif tersimpan di save, jadi buat salinannya dulu."));
        c.head(L.t("Player", "Pemain"));
        c.item(L.t("God mode (attacks miss you)", "Mode dewa (serangan meleset)"), 0, ON);
        c.item(L.t("Infinite HP", "HP tak terbatas"), 1, ON);
        c.item(L.t("Infinite RP", "RP tak terbatas"), 2, ON);
        c.item(L.t("Companions: infinite HP", "Rekan: HP tak terbatas"), 3, ON);
        c.item(L.t("One hit kill", "Sekali pukul mati"), 7, ON);
        c.item(L.t("Damage", "Kerusakan serangan"), 8, MULT);
        c.head(L.t("Time", "Waktu"));
        c.item(L.t("Freeze the time of day", "Bekukan waktu"), 4, ON);
        c.item(L.t("Time of day speed", "Kecepatan waktu"), 5, SPEED);
        c.item(L.t("Game speed", "Kecepatan game"), 6, SPEED);
        if (set == null) {
            c.head(L.t("Money and materials", "Uang dan material"));
            c.number(L.t("Money", "Uang"), 20, 2000000000, 10000);
            c.number(L.t("Prince/Princess Points", "Poin Pangeran/Putri"), 21, POINTS_MAX, 1000);
            c.number(L.t("Lumber", "Kayu"), 22, 50000, 100);
            c.number(L.t("Material stone", "Batu material"), 23, 50000, 100);
            c.number(L.t("Compost level", "Level kompos"), 24, 50000, 100);
            c.number(L.t("Tourists", "Turis"), 25, TOURISTS_MAX, 100);
        }
        c.head(L.t("Items and farm", "Item dan ladang"));
        c.item(L.t("Items are not used up", "Item tidak berkurang"), 9, ON);
        if (set == null) {
            c.number(L.t("Amount of the backpack item", "Jumlah item di tas"), 26, 9, 1);
            c.note(L.t("This is the item your cursor was on last in the backpack.", "Ini item yang terakhir berada di kursor tas."));
        }
        c.item(L.t("Infinite fodder", "Pakan ternak tak terbatas"), 10, ON);
        c.item(L.t("Infinite water in the watering can", "Air penyiram tak terbatas"), 11, ON);
        c.head(L.t("Experience", "Pengalaman"));
        c.item(L.t("Max experience from the next fight", "EXP maksimal dari pertarungan berikutnya"), 12, ON);
        c.item(L.t("Experience", "Pengalaman (EXP)"), 13, MULT);
        c.item(L.t("Max skill experience", "EXP skill maksimal"), 14, ON);
        c.item(L.t("Skill experience", "EXP skill"), 15, MULT);
        c.head(L.t("Friendship", "Persahabatan"));
        c.item(L.t("Max villager friendship from the next gain", "Persahabatan warga maksimal"), 16, ON);
        c.item(L.t("Villager friendship", "Persahabatan warga"), 17, MULT);
        c.item(L.t("Max monster friendship from the next gain", "Persahabatan monster maksimal"), 18, ON);
        c.item(L.t("Monster friendship", "Persahabatan monster"), 19, MULT);
        if (set != null) c.note(L.t("Money, points, materials and item amounts can be changed while you play: press Android Back and open Cheats.",
            "Uang, poin, material, dan jumlah item bisa diubah saat bermain: tekan Back Android lalu buka Cheat."));
    }
    private static final int POINTS_MAX = 99999, TOURISTS_MAX = 99999999;

    private void head(String s) { l.addView(Ui.sectionLabel(a, s)); }
    private void note(String s) { l.addView(Ui.note(a, s)); }
    private void item(String name, int id, int kind) {
        int[] v = kind == ON ? new int[]{0, 1} : kind == MULT ? new int[]{100, 200, 300, 500, 1000, 5000} : new int[]{100, 150, 200, 300, 500, 25, 50, 75};
        Ui.ChoiceRow row = Ui.choiceRow(a, name, null, "", null);
        Runnable show = () -> {
            int n = get(id);
            boolean on = n != v[0];
            String val = kind == ON ? (on ? L.t("On", "Aktif") : L.t("Off", "Nonaktif"))
                : n == 100 ? L.t("Normal", "Normal") : n % 100 == 0 ? "x" + n / 100 : "x" + n / 100f;
            row.value.setText(val);
            row.value.setTextColor(on ? Ui.OK : Ui.DIM);
        };
        row.view.setOnClickListener(x -> {
            int n = get(id), i = 0;
            while (i < v.length && v[i] != n) i++;
            put(id, v[(i + 1) % v.length]);
            show.run();
            if (set != null && onChange != null) onChange.run();
        });
        row.view.setFocusable(true); row.view.setClickable(true);
        show.run();
        l.addView(row.view);
    }
    /** Minus, the value and plus; works with a gamepad, and holding a button goes faster. */
    private void number(String name, int id, int max, int step) {
        LinearLayout card = Ui.card(a);
        TextView t = Ui.medium(a, "", 16, Ui.TEXT);
        Runnable show = () -> {
            int n = nativeGet(id);
            t.setText(name + "\n" + (n < 0 ? (id == 26 ? L.t("none selected", "belum ada yang dipilih") : L.t("load a game first", "muat game dulu"))
                : String.format("%,d", n)));
        };
        t.setLineSpacing(0, 1.2f);
        card.addView(t);
        LinearLayout row = new LinearLayout(a);
        int[] d = step == 1 ? new int[]{-1, 1, 0} : new int[]{-step * 10, -step, step, step * 10, 0};
        for (int k : d) {
            Button b = Ui.rowButton(a, k == 0 ? L.t("Max", "Maks") : (k > 0 ? "+" : "-") + shorten(Math.abs(k)), false, null);
            b.setGravity(Gravity.CENTER);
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
        card.addView(row);
        show.run();
        l.addView(card);
    }
    private static String shorten(int n) { return n >= 1000 ? n / 1000 + "k" : "" + n; }
}
