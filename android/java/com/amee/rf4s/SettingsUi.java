package com.amee.rf4s;

import android.app.Activity;
import android.app.Dialog;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import java.util.Arrays;

/**
 * The full settings screen. It is the start screen when the game folder is not found yet, and the "More settings" screen
 * that covers the running game (which stays paused). Choices that need a new start of the game ask first.
 */
final class SettingsUi {
    interface Host {
        /** true while the game is running under this screen */
        boolean inGame();
        void onBack();
        /** language or theme changed: the screen is built again */
        void onRebuild();
        /** a setting that can also be applied live (layout, touch, second screen, fps, mod) changed */
        void onSetting(String key);
        void onRestartGame();
        void onStartGame();
        void onChooseGame();
        void onImportSaves();
        void onExportSaves();
        void onMessage(String s);
        void onExportGameTexts();
        void onScreenMapEdit();
        /** choose a .sqsh game image instead of a game folder */
        void onChooseGameImage();
        /** save the game log to a file the player picks */
        void onExportLog();
        /** pick a mod .zip file and install it */
        void onPickModZip();
    }

    private static final int PAGE_MAIN = 0, PAGE_CHEATS = 1;
    private final Activity a;
    private final Settings set;
    private final Host host;
    private final FrameLayout root;
    private int page = PAGE_MAIN;
    private String cheatSnapshot = "";

    SettingsUi(Activity a, Settings set, Host host) {
        this.a = a; this.set = set; this.host = host;
        root = new FrameLayout(a);
        root.setBackground(Ui.backgroundDrawable(a));
        show(PAGE_MAIN);
    }
    View root() { return root; }
    /** Builds the open page again, for example after a setting or a file changed. */
    void refresh() { show(page); }
    /** Back button or Android Back: true when a page took it. */
    boolean onBack() {
        if (page == PAGE_CHEATS) { show(PAGE_MAIN); return true; }
        return false;
    }

    private void show(int p) {
        page = p;
        root.removeAllViews();
        root.addView(p == PAGE_MAIN ? mainPage() : cheatsPage(), new FrameLayout.LayoutParams(-1, -1));
    }
    private View scroll(View body) {
        ScrollView s = new ScrollView(a);
        s.setFillViewport(true);
        FrameLayout f = new FrameLayout(a);
        int w = Math.min(Ui.dp(a, 680), a.getResources().getDisplayMetrics().widthPixels);
        f.addView(body, new FrameLayout.LayoutParams(w, -2, Gravity.CENTER_HORIZONTAL));
        s.addView(f);
        return s;
    }
    private LinearLayout pageColumn() {
        LinearLayout col = Ui.column(a);
                int p = Ui.dp(a, 16);
        col.setPadding(p, 0, p, Ui.dp(a, 36));
        return col;
    }

    // ---- main page
    private View mainPage() {
        LinearLayout col = pageColumn();
        boolean inGame = host.inGame();
        col.addView(Ui.topBar(a, inGame ? L.t("More settings", "Setelan lebih banyak") : "Rune Factory 4 Special", inGame ? v -> host.onBack() : null));

        // game folder and saves
        col.addView(Ui.sectionLabel(a, L.t("Game", "Permainan")));
        if (!inGame) {
            String e = GameFiles.problem(set.game());
            boolean isImg = GameFiles.isImage(set.game());
            LinearLayout card = Ui.card(a);
            card.addView(Ui.medium(a, (e == null ? "✔  " : "○  ") + (e == null
                ? (isImg ? L.t("Game file loaded", "File game siap") : L.t("Game folder loaded", "Folder game siap"))
                : (isImg ? L.t("Game file not found", "File game belum ditemukan") : L.t("Game folder not found", "Folder game belum ditemukan"))), 16, e == null ? Ui.OK : Ui.TEXT));
            TextView det = Ui.text(a, e == null ? set.game() : e, 13, Ui.DIM);
            det.setPadding(0, Ui.dp(a, 6), 0, 0);
            det.setLineSpacing(0, 1.15f);
            card.addView(det);
            col.addView(card);
            Button start = Ui.button(a, L.t("Start game", "Mulai bermain"), true, v -> {
                if (GameFiles.problem(set.game()) == null) host.onStartGame(); else chooseGameSource();
            });
            if (e != null) start.setAlpha(0.5f);
            col.addView(start);
        } else {
            LinearLayout card = Ui.card(a);
            card.addView(Ui.medium(a, "✔  " + L.t("Game running", "Game sedang berjalan"), 16, Ui.OK));
            TextView det = Ui.text(a, L.t("The game stays paused under this screen. Settings that need a restart ask first.",
                "Game tetap dijeda di balik layar ini. Pengaturan yang butuh restart akan bertanya dulu.") + "\n" + PlayTime.label(set.playSeconds()), 13, Ui.DIM);
            det.setPadding(0, Ui.dp(a, 6), 0, 0);
            det.setLineSpacing(0, 1.15f);
            card.addView(det);
            col.addView(card);
        }
        // the game source can be changed at any time (one row: it asks whether a PC folder or a .sqsh image);
        // inside the game it asks to restart first
        boolean img = GameFiles.isImage(set.game());
        col.addView(Ui.actionRow(a, L.t("Choose game file", "Pilih file game"),
            set.game().isEmpty() ? L.t("Not chosen yet \u00b7 PC folder or .sqsh image", "Belum dipilih \u00b7 folder PC atau image .sqsh")
                : (img ? L.t("Sqsh image: ", "Image sqsh: ") : L.t("Folder: ", "Folder: ")) + set.game(),
            v -> chooseGameSource()));
        if (inGame) col.addView(Ui.note(a, L.t("Changing the game folder or file needs a new start of the game.",
            "Mengganti folder atau file game perlu memulai ulang game.")));
        // keep the game in memory while other apps are used
        Ui.ToggleRow keepRow = Ui.toggleRow(a, L.t("Keep running in background", "Tetap berjalan di latar belakang"),
            L.t("A small notification keeps the game alive while you open other apps", "Notifikasi kecil menjaga game tetap hidup saat kamu membuka aplikasi lain"),
            set.keepAlive(), null);
        keepRow.toggle.setOnCheckedChangeListener((b, checked) -> {
            if (checked == set.keepAlive()) return;
            set.set("keepalive", checked ? "on" : "off");
            host.onSetting("keepalive");
        });
        col.addView(keepRow.view);
        col.addView(Ui.sectionLabel(a, L.t("Saves", "Save")));
        col.addView(Ui.actionRow(a, GameFiles.saveStatus(a), null, null));
        col.addView(Ui.actionRow(a, L.t("Import saves (.zip or .sav)", "Impor save (.zip atau .sav)"),
            L.t("Pick a zip holding rf4_s00.sav, rf4_s01.sav, rf4_sys.sav ... or several .sav files at once (one file per slot). Same names are replaced, old ones kept as .bak, other slots stay",
                "Pilih zip berisi rf4_s00.sav, rf4_s01.sav, rf4_sys.sav ... atau beberapa file .sav sekaligus (satu file per slot). Nama sama diganti, yang lama jadi .bak, slot lain tetap"),
            v -> {
                if (!GameFiles.hasFiles()) GameFiles.askFiles(a); else host.onImportSaves();
            }));
        col.addView(Ui.actionRow(a, L.t("Export saves to a zip", "Ekspor save ke zip"),
            L.t("Every slot file plus the system file into one zip (backup or move to your PC)", "Semua file slot plus file sistem ke satu zip (backup atau pindahkan ke PC)"),
            v -> host.onExportSaves()));

        // controls
        col.addView(Ui.sectionLabel(a, L.t("Controls", "Kontrol")));
        choiceControl(col, L.t("Button layout", "Layout tombol"), L.t("The controller the game shows button pictures for", "Controller yang gambarnya dipakai game untuk tombol"),
            "layout", new String[]{"xbox", "nintendo"}, new String[]{"Xbox", "Nintendo"});
        choiceControl(col, L.t("Touch buttons", "Tombol sentuh"), L.t("Touches outside the controls still reach the game", "Sentuhan di luar tombol tetap diteruskan ke game"),
            "touch", new String[]{"auto", "on", "off"},
            new String[]{L.t("Only without a gamepad", "Hanya tanpa gamepad"), L.t("Always", "Selalu"), L.t("Never", "Tidak pernah")});
        boolean hasSecond = SecondScreen.find(a, a.getWindowManager().getDefaultDisplay()) != null;
        if (!set.portrait()) {
            Ui.ToggleRow second = Ui.toggleRow(a, L.t("Second screen", "Layar kedua"),
                hasSecond ? L.t("Map, clock, money and bag on the second display", "Peta, jam, uang, dan tas di layar kedua")
                    : L.t("No second display found", "Layar kedua tidak ditemukan"),
                set.second(), (b, checked) -> { set.set("second", checked ? "on" : "off"); host.onSetting("second"); });
            second.toggle.setEnabled(hasSecond || set.second());
            col.addView(second.view);
        } else {
            col.addView(Ui.note(a, L.t("Portrait mode shows the second screen under the game at all times.",
                "Mode potret selalu menampilkan layar kedua di bawah game.")));
        }
        Ui.ToggleRow fps = Ui.toggleRow(a, L.t("Show frame rate", "Tampilkan FPS"), null, set.get("fps", "off").equals("on"),
            (b, checked) -> { set.set("fps", checked ? "on" : "off"); host.onSetting("fps"); });
        col.addView(fps.view);
        if (host.inGame()) {
            col.addView(Ui.actionRow(a, L.t("Game & second screen layout", "Pemetaan layar game & layar kedua"),
                L.t("Move and resize the game picture and the second screen (16:9 game, saved per orientation)",
                    "Geser dan ubah ukuran gambar game dan layar kedua (game 16:9, tersimpan per orientasi)"),
                v -> host.onScreenMapEdit()));
        }
        col.addView(Ui.note(a, L.t("Move buttons, change the size of each one and reset the layout from the in-game pause menu: Controller layout.",
            "Geser tombol, ubah ukuran masing-masing, dan reset layout dari menu jeda dalam game: Controller layout.")));

        // look
        col.addView(Ui.sectionLabel(a, L.t("Appearance", "Tampilan")));
        choiceControl(col, L.t("Screen orientation", "Orientasi layar"),
            L.t("Portrait puts the second screen under the game", "Mode potret menaruh layar kedua di bawah game"),
            "orient", new String[]{"landscape", "portrait"}, new String[]{L.t("Landscape", "Lanskap"), L.t("Portrait", "Potret")});
        col.addView(Ui.choiceRow(a, L.t("Theme color", "Warna tema"), L.t("Color of this app and its menus", "Warna aplikasi ini dan menunya"),
            Theme.label(set), v -> Theme.pick(a, set, () -> { Ui.apply(set); host.onRebuild(); })).view);
        col.addView(Ui.choiceRow(a, L.t("Language", "Bahasa"), L.t("Language of this app, not the game", "Bahasa aplikasi ini, bukan bahasanya game"),
            set.lang().equals("id") ? "Bahasa Indonesia" : "English", v -> chooseLanguage()).view);

        // mods
        col.addView(Ui.sectionLabel(a, L.t("Mods", "Mod")));
        java.util.List<Mods.Mod> mods = Mods.list(a);
        if (mods.isEmpty()) col.addView(Ui.note(a, L.t("No mods installed yet. Install one from a .zip file, for example from Nexus Mods or a translation.",
            "Belum ada mod terpasang. Pasang dari file .zip, misalnya dari Nexus Mods atau terjemahan.")));
        for (int i = 0; i < mods.size(); i++) {
            final Mods.Mod m = mods.get(i);
            final int pos = i;
            LinearLayout card = Ui.card(a);
            LinearLayout head = new LinearLayout(a);
            head.setOrientation(LinearLayout.HORIZONTAL);
            head.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout tx = Ui.column(a);
            tx.addView(Ui.medium(a, m.name, 16, Ui.TEXT));
            TextView sub = Ui.text(a, L.t(m.files + (m.files == 1 ? " file" : " files") + " · priority " + (pos + 1) + (pos == 0 ? " (wins)" : ""),
                m.files + " file · urutan " + (pos + 1) + (pos == 0 ? " (tertinggi)" : "")), 13, Ui.DIM);
            sub.setPadding(0, Ui.dp(a, 3), 0, 0);
            tx.addView(sub);
            head.addView(tx, new LinearLayout.LayoutParams(0, -2, 1));
            final boolean[] quiet = {false};
            final Switch[] sw = {Ui.makeSwitch(a, m.enabled, null)};
            sw[0].setOnCheckedChangeListener((b, checked) -> {
                if (quiet[0] || checked == m.enabled) return;
                Mods.setEnabled(a, m.id, checked);
                if (host.inGame()) {
                    confirmRestart(L.t("Turning a mod on or off needs a new start of the game.",
                        "Mengaktifkan atau mematikan mod perlu memulai ulang game."), () -> {
                            Mods.setEnabled(a, m.id, m.enabled);
                            quiet[0] = true;
                            sw[0].setChecked(m.enabled);
                            quiet[0] = false;
                        });
                }
            });
            head.addView(sw[0]);
            card.addView(head);
            LinearLayout btns = new LinearLayout(a);
            btns.setOrientation(LinearLayout.HORIZONTAL);
            if (pos > 0) btns.addView(Ui.rowButton(a, L.t("Move to top", "Pindah ke atas"), false, v -> moveModToTop(m)));
            btns.addView(Ui.rowButton(a, L.t("Remove", "Hapus"), false, v -> askRemoveMod(m)));
            card.addView(btns);
            col.addView(card);
        }
        col.addView(Ui.actionRow(a, L.t("Install mod from .zip", "Pasang mod dari .zip"),
            L.t("Pick a mod archive (Nexus Mods, translations, ...)", "Pilih arsip mod (Nexus Mods, terjemahan, ...)"),
            v -> chooseModZip()));
        col.addView(Ui.note(a, L.t("A mod is laid over the game files without changing them and is on as soon as it is installed. When two mods carry the same file, the one higher in this list wins: move an important mod to the top so a newer mod cannot cover it. Changing mods needs a new start of the game.",
            "Mod dipasang di atas file game tanpa mengubahnya dan langsung aktif setelah dipasang. Jika dua mod punya file yang sama, mod yang lebih atas di daftar ini yang dipakai: pindahkan mod penting ke atas agar tidak tertimpa mod baru. Mengubah mod perlu memulai ulang game.")));

        // cheats
        col.addView(Ui.sectionLabel(a, L.t("Cheats", "Cheat")));
        col.addView(Ui.choiceRow(a, L.t("Cheats", "Cheat"),
            L.t("Cheats the game starts with", "Cheat yang dipakai saat game mulai"),
            Cheats.count(set) == 0 ? L.t("Off", "Nonaktif") : Cheats.count(set) + L.t(" on", " aktif"),
            v -> { cheatSnapshot = Cheats.chosen(set); show(PAGE_CHEATS); }).view);
        // log
        col.addView(Ui.sectionLabel(a, L.t("Log", "Log")));
        col.addView(Ui.actionRow(a, L.t("Export log", "Ekspor log"),
            L.t("Saves the log into Download/rf4s-log-<date>.txt and shows the full path",
                "Menyimpan log ke Download/rf4s-log-<tanggal>.txt dan menampilkan alamat lengkapnya"),
            v -> host.onExportLog()));
        col.addView(Ui.note(a, L.t("The same log is always written to Android/data/com.amee.rf4s/files/log.txt, and the previous run to log.txt.old.",
            "Log yang sama selalu ditulis ke Android/data/com.amee.rf4s/files/log.txt, dan sesi sebelumnya ke log.txt.old.")));
        col.addView(Ui.note(a, L.t("Game version 0.9.9 · Rune Factory 4 Special Android port", "Versi aplikasi 0.9.9 · Port Android Rune Factory 4 Special")));
        return scroll(col);
    }

    /** One row for the game source: asks whether it is the PC folder or a .sqsh image file, then opens that picker. */
    private void chooseGameSource() {
        if (GameFiles.askFiles(a)) return;
        final boolean img = GameFiles.isImage(set.game());
        LinearLayout content = Ui.column(a);
        content.setPadding(0, Ui.dp(a, 6), 0, 0);
        final Dialog[] holder = new Dialog[1];
        content.addView(Ui.actionRow(a, L.t("PC game folder", "Folder game PC"),
            (img || set.game().isEmpty() ? L.t("The folder with RF4S.exe from your Steam copy", "Folder berisi RF4S.exe dari salinan Steam kamu")
                : L.t("Now in use: ", "Sedang dipakai: ") + set.game()),
            v -> { holder[0].dismiss(); host.onChooseGame(); }));
        content.addView(Ui.actionRow(a, L.t(".sqsh game file", "File game .sqsh"),
            (img ? L.t("Now in use: ", "Sedang dipakai: ") + set.game()
                : L.t("One compressed game image (zstd or gzip), read without unpacking", "Satu image game terkompresi (zstd atau gzip), dibaca tanpa diekstrak")),
            v -> { holder[0].dismiss(); host.onChooseGameImage(); }));
        LinearLayout buttons = new LinearLayout(a);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        buttons.setPadding(0, Ui.dp(a, 14), 0, 0);
        buttons.addView(Ui.rowButton(a, L.t("Cancel", "Batal"), false, v -> holder[0].dismiss()));
        Dialog d = Ui.sheet(a, L.t("Choose game file", "Pilih file game"), content, buttons, false);
        holder[0] = d;
        d.show();
    }

    private void chooseGameImage() {
        if (!GameFiles.askFiles(a)) host.onChooseGameImage();
    }

    /** The app language is picked from a small list that shows the language in use and the other one. */
    private void chooseLanguage() {
        final Dialog[] holder = new Dialog[1];
        LinearLayout content = Ui.column(a);
        content.setPadding(0, Ui.dp(a, 6), 0, 0);
        final String cur = set.lang();
        final String[][] langs = {{"en", "English"}, {"id", "Bahasa Indonesia"}};
        for (final String[] lg : langs) {
            final boolean on = cur.equals(lg[0]);
            content.addView(Ui.actionRow(a, (on ? "✓  " : "    ") + lg[1],
                on ? L.t("Currently used", "Sedang digunakan") : L.t("Tap to use this language", "Ketuk untuk memakai bahasa ini"),
                v -> {
                    holder[0].dismiss();
                    if (on) return;
                    set.set("lang", lg[0]);
                    L.apply(set);
                    host.onRebuild();
                }));
        }
        LinearLayout buttons = new LinearLayout(a);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        buttons.setPadding(0, Ui.dp(a, 14), 0, 0);
        buttons.addView(Ui.rowButton(a, L.t("Cancel", "Batal"), false, v -> holder[0].dismiss()));
        Dialog d = Ui.sheet(a, L.t("App language", "Bahasa aplikasi"), content, buttons, false);
        holder[0] = d;
        d.show();
    }

    private void chooseModZip() {
        if (GameFiles.askFiles(a)) return;
        host.onPickModZip();
    }

    /** Puts a mod first in the list so its files win over every mod below it. */
    private void moveModToTop(final Mods.Mod m) {
        final java.util.List<String> before = Mods.order(a);
        Mods.moveToTop(a, m.id);
        if (host.inGame()) {
            confirmRestart(L.t("Changing the mod order needs a new start of the game.", "Mengubah urutan mod perlu memulai ulang game."), () -> {
                Mods.setOrder(a, before);
                host.onRebuild();
            });
        } else {
            host.onRebuild();
        }
    }

    private void askRemoveMod(final Mods.Mod m) {
        Ui.dialog(a, L.t("Remove this mod?", "Hapus mod ini?"),
            m.name + "\n\n" + L.t("Its files are removed from the app. The game files are not touched.",
                "File mod dihapus dari aplikasi. File game tidak disentuh."),
            L.t("Remove", "Hapus"), () -> {
                Mods.remove(a, m.id);
                if (host.inGame()) confirmRestart(L.t("Removing a mod needs a new start of the game.", "Menghapus mod perlu memulai ulang game."), () -> host.onRebuild());
                else host.onRebuild();
            },
            L.t("Cancel", "Batal"), null);
    }
    private void choiceControl(LinearLayout col, String title, String sub, String key, String[] vals, String[] names) {
        int start = Math.max(0, Arrays.asList(vals).indexOf(set.get(key, vals[0])));
        final int[] idx = {start};
        Ui.ChoiceRow row = Ui.choiceRow(a, title, sub, names[start], null);
        row.view.setOnClickListener(v -> {
            idx[0] = (idx[0] + 1) % vals.length;
            set.set(key, vals[idx[0]]);
            row.value.setText(names[idx[0]]);
            host.onSetting(key);
        });
        col.addView(row.view);
    }

    // ---- cheats page
    private View cheatsPage() {
        LinearLayout col = pageColumn();
        col.addView(Ui.topBar(a, L.t("Cheats", "Cheat"), v -> show(PAGE_MAIN)));
        if (host.inGame()) col.addView(Ui.note(a, L.t("Every change here needs a new start of the game, so the game asks first.",
            "Setiap perubahan di sini perlu memulai ulang game, jadi game akan bertanya dulu.")));
        String beforeAll = Cheats.chosen(set);
        col.addView(Ui.button(a, L.t("Turn all cheats off", "Matikan semua cheat"), false, v -> {
            String before = Cheats.chosen(set);
            if (before.isEmpty()) return;
            Cheats.clear(set);
            if (host.inGame()) confirmRestart(L.t("Turning all cheats off needs a new start of the game.", "Mematikan semua cheat perlu memulai ulang game."),
                () -> { Cheats.restore(set, before); show(PAGE_CHEATS); });
            show(PAGE_CHEATS);
        }));
        LinearLayout list = Ui.column(a);
        Cheats.fill(a, list, set, () -> {
            if (!host.inGame()) return;
            final String before = cheatSnapshot;
            confirmRestart(L.t("Changing a cheat needs a new start of the game.", "Mengubah cheat perlu memulai ulang game."), () -> {
                Cheats.restore(set, before);
                show(PAGE_CHEATS);
            });
        });
        col.addView(list);
        return scroll(col);
    }

    private void confirmRestart(String why, Runnable onCancel) {
        Ui.dialog(this.a, L.t("Restart the game?", "Mulai ulang game?"),
            why + "\n\n" + L.t("Restart now, or cancel to keep the old setting.", "Mulai ulang sekarang, atau batal untuk memakai pengaturan lama."),
            L.t("Restart now", "Mulai ulang"), host::onRestartGame,
            L.t("Cancel", "Batal"), onCancel);
    }
}
