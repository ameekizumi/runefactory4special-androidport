package com.amee.rf4s;

import android.app.Activity;
import android.app.Dialog;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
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
        /** save the app settings (controls, screen layout, theme, ...) to a file in Download */
        void onExportSettings();
        /** pick an app settings file and restore it */
        void onImportSettings();
        /** save the mods' own save data (mod_saves/*.sav) into a text file in Download */
        void onExportModSaves();
        /** pick a mod save file and restore it (only enabled mods' data is read by the game) */
        void onImportModSaves();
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
    private ScrollView curScroll;
    private int keepScroll = -1;
    /** Builds the open page again and keeps the scroll position, so a change in the list does not jump back to the top. */
    void refresh() {
        int y = curScroll != null ? curScroll.getScrollY() : 0;
        keepScroll = Math.max(0, y);
        show(page);
    }
    /** Back button or Android Back: true when a page took it. */
    boolean onBack() {
        if (page == PAGE_CHEATS) { show(PAGE_MAIN); return true; }
        return false;
    }

    private void show(int p) {
        page = p;
        root.removeAllViews();
        curScroll = null;
        root.addView(p == PAGE_MAIN ? mainPage() : cheatsPage(), new FrameLayout.LayoutParams(-1, -1));
        final int y = keepScroll;
        keepScroll = -1;
        if (y > 0 && curScroll != null) {
            final ScrollView sc = curScroll;
            sc.post(() -> {
                View kid = sc.getChildAt(0);
                int max = kid == null ? 0 : Math.max(0, kid.getHeight() - sc.getHeight());
                sc.scrollTo(0, Math.min(y, max));
            });
        }
    }
    private View scroll(View body) {
        ScrollView s = new ScrollView(a);
        s.setFillViewport(true);
        FrameLayout f = new FrameLayout(a);
        int w = Math.min(Ui.dp(a, 680), a.getResources().getDisplayMetrics().widthPixels);
        f.addView(body, new FrameLayout.LayoutParams(w, -2, Gravity.CENTER_HORIZONTAL));
        s.addView(f);
        curScroll = s;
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
        col.addView(Ui.actionRow(a, Saves.status(a), null, null));
        col.addView(Ui.actionRow(a, L.t("Import saves from a .zip", "Impor save dari .zip"),
            L.t("A zip with the slot file(s) (rf4_s00.sav, rf4_s01.sav, ...) and rf4_sys.sav. If the slot is used: cancel, overwrite, or save to the next empty slot",
                "Zip berisi file slot (rf4_s00.sav, rf4_s01.sav, ...) dan rf4_sys.sav. Jika slot terisi: batal, timpa, atau simpan ke slot kosong berikutnya"),
            v -> {
                if (!GameFiles.hasFiles()) GameFiles.askFiles(a); else host.onImportSaves();
            }));
        col.addView(Ui.actionRow(a, L.t("Export saves to Download (.zip)", "Ekspor save ke Download (.zip)"),
            L.t("One zip with every save slot and the one rf4_sys.sav (the slot registry)",
                "Satu zip berisi semua slot save dan rf4_sys.sav (pencatat slot)"),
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
        }
        Ui.ToggleRow fps = Ui.toggleRow(a, L.t("Show frame rate", "Tampilkan FPS"), null, set.get("fps", "off").equals("on"),
            (b, checked) -> { set.set("fps", checked ? "on" : "off"); host.onSetting("fps"); });
        col.addView(fps.view);
        choiceControl(col, L.t("FPS limit", "Batas FPS"),
            L.t("Auto keeps 60 fps and only shows 30 fps (frameskip, game speed stays normal) while the phone cannot hold 60, then tries 60 again. A fixed value always shows that many frames. The resolution is not changed.",
                "Otomatis memakai 60 fps dan hanya menampilkan 30 fps (frameskip, kecepatan game tetap normal) saat HP belum mampu 60, lalu mencoba 60 lagi. Nilai tetap selalu menampilkan sebanyak itu. Resolusi tidak diubah."),
            "fps.limit", new String[]{"auto", "60", "45", "30", "15"}, new String[]{L.t("Auto", "Otomatis"), "60 fps", "45 fps", "30 fps", "15 fps"});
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
            set.portrait() ? L.t("Portrait mode always shows the second screen under the game.", "Mode potret selalu menampilkan layar kedua di bawah game.")
                : L.t("Portrait puts the second screen under the game", "Mode potret menaruh layar kedua di bawah game"),
            "orient", new String[]{"landscape", "portrait"}, new String[]{L.t("Landscape", "Lanskap"), L.t("Portrait", "Potret")});
        sliderControl(col, L.t("Render resolution", "Resolusi render"),
            L.t("Lower draws at a smaller size and stretches it over the picture: cooler phone, steadier frames when warm",
                "Lebih rendah menggambar di ukuran lebih kecil lalu diregangkan ke seluruh gambar: HP lebih dingin, frame lebih stabil saat panas"),
            "render.scale", 40, 100, 5);
        col.addView(Ui.choiceRow(a, L.t("Theme color", "Warna tema"), L.t("Color of this app and its menus", "Warna aplikasi ini dan menunya"),
            Theme.label(set), v -> Theme.pick(a, set, () -> { Ui.apply(set); host.onRebuild(); })).view);
        col.addView(Ui.choiceRow(a, L.t("Language", "Bahasa"), L.t("Language of this app, not the game", "Bahasa aplikasi ini, bukan bahasanya game"),
            set.lang().equals("id") ? "Bahasa Indonesia" : "English", v -> chooseLanguage()).view);

        // mods
        col.addView(Ui.sectionLabel(a, L.t("Mods", "Mod")));
        java.util.List<Mods.Mod> mods = Mods.list(a);
        if (host.inGame() && Mods.pending(a)) {
            LinearLayout pc = Ui.card(a);
            pc.addView(Ui.medium(a, L.t("Mod changes wait for a restart", "Perubahan mod menunggu restart"), 15, Ui.TEXT));
            TextView ps = Ui.text(a, L.t("The running game still uses the mods from the last start. Restart to keep these changes, or cancel them.",
                "Game yang sedang jalan masih memakai mod dari start terakhir. Restart untuk menyimpan perubahan ini, atau batalkan."), 13, Ui.DIM);
            ps.setPadding(0, Ui.dp(a, 4), 0, 0);
            ps.setLineSpacing(0, 1.15f);
            pc.addView(ps);
            LinearLayout pb = new LinearLayout(a);
            pb.setOrientation(LinearLayout.HORIZONTAL);
            pb.addView(Ui.rowButton(a, L.t("Restart game", "Mulai ulang game"), true, v -> host.onRestartGame()));
            pb.addView(Ui.rowButton(a, L.t("Cancel changes", "Batalkan perubahan"), false, v -> { Mods.cancelPending(a); refresh(); }));
            pc.addView(pb);
            col.addView(pc);
        }
        if (mods.isEmpty()) col.addView(Ui.note(a, L.t("No mods installed yet. Install one from a .zip file, for example from Nexus Mods or a translation.",
            "Belum ada mod terpasang. Pasang dari file .zip, misalnya dari Nexus Mods atau terjemahan.")));
        for (int i = 0; i < mods.size(); i++) {
            final Mods.Mod m = mods.get(i);
            final int pos = i, count = mods.size();
            LinearLayout card = Ui.card(a);
            LinearLayout head = new LinearLayout(a);
            head.setOrientation(LinearLayout.HORIZONTAL);
            head.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout tx = Ui.column(a);
            tx.addView(Ui.medium(a, m.name, 16, Ui.TEXT));
            String whatEn = m.files > 0 ? m.files + (m.files == 1 ? " file" : " files") : "";
            String whatId = m.files > 0 ? m.files + " file" : "";
            if (m.code) {
                whatEn += (whatEn.isEmpty() ? "" : " · ") + m.patches + (m.patches == 1 ? " code patch" : " code patches");
                whatId += (whatId.isEmpty() ? "" : " · ") + m.patches + " patch kode";
            }
            if (whatEn.isEmpty()) { whatEn = "0 files"; whatId = "0 file"; }
            if (m.version != null && !m.version.isEmpty()) { whatEn += " · v" + m.version; whatId += " · v" + m.version; }
            TextView sub = Ui.text(a, L.t(whatEn + " · priority " + (pos + 1) + (pos == 0 ? " (wins)" : ""),
                whatId + " · urutan " + (pos + 1) + (pos == 0 ? " (tertinggi)" : "")), 13, Ui.DIM);
            sub.setPadding(0, Ui.dp(a, 3), 0, 0);
            tx.addView(sub);
            head.addView(tx, new LinearLayout.LayoutParams(0, -2, 1));
            final Switch[] sw = {Ui.makeSwitch(a, m.enabled, null)};
            sw[0].setOnCheckedChangeListener((b, checked) -> {
                if (checked == m.enabled) return;
                Mods.setEnabled(a, m.id, checked);
                refresh();  // keeps the scroll position; the pending card above the list offers restart or cancel
            });
            head.addView(sw[0]);
            card.addView(head);
            LinearLayout btns = new LinearLayout(a);
            btns.setOrientation(LinearLayout.HORIZONTAL);
            // widths: the row is split in 3 parts: Remove takes 2 parts; the move area takes 1 part (shared by 1 or 2 arrows)
            int arrows = (pos < count - 1 ? 1 : 0) + (pos > 0 ? 1 : 0);
            float aw = arrows == 2 ? 0.5f : 1f;
            btns.addView(Ui.flexButton(a, L.t("Remove", "Hapus"), false, 2f, v -> askRemoveMod(m)));
            if (pos < count - 1) btns.addView(Ui.flexButton(a, "▼", false, aw, v -> moveMod(m, 1)));
            if (pos > 0) btns.addView(Ui.flexButton(a, "▲", false, aw, v -> moveMod(m, -1)));
            card.addView(btns);
            if (m.plugin) {
                String info = "plugin " + m.pluginVersion + " (api " + m.pluginApi + ", " + (m.pluginHooks.isEmpty() ? "0 hook" : m.pluginHooks) + ")";
                if (m.pluginTrusted) {
                    card.addView(Ui.note(a, L.t("Trusted plugin, digest " + shortDigest(m.pluginDigest), "Plugin tepercaya, digest " + shortDigest(m.pluginDigest))));
                } else {
                    card.addView(Ui.note(a, L.t(info + " · not trusted yet: the app does not load it. Only trust a plugin you know.",
                        info + " · belum diizinkan: app tidak memuatnya. Izinkan hanya plugin yang kamu percaya.")));
                    card.addView(Ui.rowButton(a, L.t("Trust this plugin", "Izinkan plugin ini"), false, v -> { Mods.trustPlugin(a, m.id, m.pluginDigest); refresh(); }));
                }
            }
            if (m.description != null && !m.description.isEmpty()) card.addView(Ui.note(a, m.description));
            if (m.author != null && !m.author.isEmpty()) card.addView(Ui.note(a, L.t("by ", "oleh ") + m.author));
            String missingReq = Mods.checkRequires(mods, m);
            if (!missingReq.isEmpty()) card.addView(Ui.note(a, L.t("Needs: " + missingReq + " (missing or switched off)", "Butuh: " + missingReq + " (tidak ada atau nonaktif)")));
            if (m.settings != null && m.settings.length() > 0)
                card.addView(Ui.rowButton(a, L.t("Mod settings (" + m.settings.length() + ")", "Pengaturan mod (" + m.settings.length() + ")"), false, v -> modSettingsDialog(m)));
            col.addView(card);
        }
        col.addView(Ui.actionRow(a, L.t("Install mod from .zip", "Pasang mod dari .zip"),
            L.t("Pick a mod archive (Nexus Mods, translations, ...)", "Pilih arsip mod (Nexus Mods, terjemahan, ...)"),
            v -> chooseModZip()));
        col.addView(Ui.note(a, L.t("A mod is laid over the game files without changing them and is on as soon as it is installed. When two mods carry the same file, the one higher in this list wins: use ▲ and ▼ to move a mod up or down. In game the changes wait for a restart: the card above the list offers Restart game (keep changes) or Cancel changes.",
            "Mod dipasang di atas file game tanpa mengubahnya dan langsung aktif setelah dipasang. Jika dua mod punya file yang sama, mod yang lebih atas di daftar ini yang dipakai: pakai ▲ dan ▼ untuk menggeser mod. Di dalam game perubahannya menunggu restart: kartu di atas daftar menawarkan Mulai ulang game (simpan perubahan) atau Batalkan perubahan.")));

        // mod save data (separate from the game's own saves)
        col.addView(Ui.sectionLabel(a, L.t("Mod save data", "Save data mod")));
        col.addView(Ui.actionRow(a, L.t("Export mod saves", "Ekspor save mod"),
            L.t("The data that active mods keep for themselves (party mod roster, ...) into Download/rf4s-mod-saves-<date>.txt",
                "Data milik mod yang aktif (daftar rekan mod party, ...) ke Download/rf4s-mod-saves-<tanggal>.txt"),
            v -> host.onExportModSaves()));
        col.addView(Ui.actionRow(a, L.t("Import mod saves", "Impor save mod"),
            L.t("Restore the data of installed mods from a mod save file; only mods that are on load their data when the game starts",
                "Pulihkan data mod terpasang dari file save mod; hanya mod yang aktif memuat datanya saat game mulai"),
            v -> host.onImportModSaves()));
        col.addView(Ui.note(a, L.t("Mod save data lives in its own files (mod_saves/<mod>.sav), separate from the game save slots. A mod's data is loaded only while that mod is enabled; switching the mod off keeps its data on disk.",
            "Save data mod disimpan di file sendiri (mod_saves/<mod>.sav), terpisah dari slot save game. Data sebuah mod hanya dimuat saat mod itu aktif; mematikan mod tidak menghapus datanya.")));

        // cheats
        col.addView(Ui.sectionLabel(a, L.t("Cheats", "Cheat")));
        col.addView(Ui.choiceRow(a, L.t("Cheats", "Cheat"),
            L.t("Cheats the game starts with", "Cheat yang dipakai saat game mulai"),
            Cheats.count(set) == 0 ? L.t("Off", "Nonaktif") : Cheats.count(set) + L.t(" on", " aktif"),
            v -> { cheatSnapshot = Cheats.chosen(set); show(PAGE_CHEATS); }).view);
        // app settings backup
        col.addView(Ui.sectionLabel(a, L.t("App settings backup", "Cadangan setelan aplikasi")));
        col.addView(Ui.actionRow(a, L.t("Export app settings", "Ekspor setelan aplikasi"),
            L.t("Controls, screen layout, theme and other app settings into Download/rf4s-settings-<date>.txt",
                "Kontrol, tata letak layar, tema dan setelan aplikasi lain ke Download/rf4s-settings-<tanggal>.txt"),
            v -> host.onExportSettings()));
        col.addView(Ui.actionRow(a, L.t("Import app settings", "Impor setelan aplikasi"),
            L.t("Pick a settings file to restore controls, screen layout, theme and more (the game source stays as it is)",
                "Pilih file setelan untuk memulihkan kontrol, tata letak layar, tema dan lainnya (sumber game tetap)"),
            v -> host.onImportSettings()));
        // log
        col.addView(Ui.sectionLabel(a, L.t("Log", "Log")));
        col.addView(Ui.actionRow(a, L.t("Export log", "Ekspor log"),
            L.t("Saves the log into Download/rf4s-log-<date>.txt and shows the full path",
                "Menyimpan log ke Download/rf4s-log-<tanggal>.txt dan menampilkan alamat lengkapnya"),
            v -> host.onExportLog()));
        col.addView(Ui.note(a, L.t("The same log is always written to Android/data/com.amee.rf4s/files/log.txt, and the previous run to log.txt.old.",
            "Log yang sama selalu ditulis ke Android/data/com.amee.rf4s/files/log.txt, dan sesi sebelumnya ke log.txt.old.")));
        // diagnostics for mod development
        col.addView(Ui.sectionLabel(a, L.t("Diagnostics (mod development)", "Diagnostik (pengembangan mod)")));
        Ui.ToggleRow trace = Ui.toggleRow(a, L.t("Game code trace", "Jejak kode game"),
            L.t("Samples the game machine code that runs 250 times a second into its own code-trace.txt (a separate file; its lines start with ##), to see which code of RF4S.exe a mod should change. The main log only gets two marked lines. Needs a game restart.",
                "Mengambil sampel kode mesin game yang berjalan 250 kali per detik ke code-trace.txt tersendiri (file terpisah; barisnya diawali ##), untuk melihat kode RF4S.exe mana yang perlu diubah sebuah mod. Log utama hanya mendapat dua baris bertanda. Perlu mulai ulang game."),
            "on".equals(set.get("diag.codetrace", "off")),
            (b, checked) -> { set.set("diag.codetrace", checked ? "on" : "off"); host.onSetting("diag.codetrace"); });
        col.addView(trace.view);
        Ui.ToggleRow devmenu = Ui.toggleRow(a, L.t("Developer test menus (＊)", "Menu tes pengembang (＊)"),
            L.t("The game still contains the developers' own test scripts (choice lists starting with ＊, e.g. ＊Skip / ＊Cheating Conversation / ＊Invite, and the developer map-enter scenes ＊Debug Start …). Off (default) disables them in the script the game has loaded (each such menu and every entry of the two dev banks becomes an empty return — no ＊ dialog, no forced protagonist); on shows them as the data has them. Nothing on disk changes and another script version is left alone.",
                "Game masih menyimpan skrip tes pengembang (daftar pilihan berawalan ＊, mis. ＊Skip / ＊Cheating Conversation / ＊Invite, dan scene masuk-map dev ＊Debug Start …). Mati (default) menonaktifkannya di skrip yang sudah dimuat (tiap menu itu dan setiap entry dua bank dev menjadi return kosong — tanpa dialog ＊ dan tanpa protagonist dipaksa); nyala menampilkannya seperti data aslinya. Tidak ada yang berubah di disk dan skrip versi lain tidak disentuh."),
            "on".equals(set.get("debugmenu", "off")),
            (b, checked) -> { set.set("debugmenu", checked ? "on" : "off"); host.onSetting("debugmenu"); });
        col.addView(devmenu.view);
        col.addView(Ui.note(a, L.t("Code trace writes code-trace.txt next to log.txt (it is included in Export log inside a clearly marked CODE TRACE section).",
            "Jejak kode menulis code-trace.txt di sebelah log.txt (ikut disertakan di Ekspor log dalam bagian CODE TRACE yang ditandai jelas).")));
        col.addView(Ui.note(a, L.t("Game version " + versionName(a) + " · Rune Factory 4 Special Android port",
            "Versi aplikasi " + versionName(a) + " · Port Android Rune Factory 4 Special")));
        return scroll(col);
    }

    /** The mod.json "settings" of one mod: switches and numbers, stored as modset.<mod>.<key> and read by scripts. */
    private void modSettingsDialog(Mods.Mod m) {
        LinearLayout content = Ui.column(a);
        content.setPadding(0, Ui.dp(a, 6), 0, 0);
        final Dialog[] holder = new Dialog[1];
        final Settings st = new Settings(a);
        for (int i = 0; i < m.settings.length(); i++) {
            final org.json.JSONObject s = m.settings.optJSONObject(i);
            if (s == null) continue;
            final String key = s.optString("key", "").replaceAll("\\s", "");
            if (key.isEmpty()) continue;
            final String label = s.optString("label", key);
            final String type = s.optString("type", "bool");
            final String pref = "modset." + m.id + "." + key + ".";
            if (type.equals("bool")) {
                content.addView(Ui.toggleRow(a, label, s.optString("hint", ""), Mods.settingValue(st, m, s).equals("1"),
                    (b, checked) -> st.set(pref, checked ? "1" : "0")).view);
            } else if (type.equals("number")) {
                final int min = s.optInt("min", 0), max = s.optInt("max", 1000), step = Math.max(1, s.optInt("step", 1));
                LinearLayout row = Ui.card(a);
                final TextView tv = Ui.medium(a, "", 15, Ui.TEXT);
                final Runnable show = () -> tv.setText(label + "\n" + Mods.settingValue(st, m, s));
                tv.setLineSpacing(0, 1.2f);
                row.addView(tv);
                LinearLayout br = new LinearLayout(a);
                br.setOrientation(LinearLayout.HORIZONTAL);
                final int[] deltas = {-step * 10, -step, step, step * 10};
                final String[] txt = {"-10", "-", "+", "+10"};
                for (int k = 0; k < deltas.length; k++) {
                    final int d = deltas[k];
                    Button b = Ui.rowButton(a, txt[k], false, null);
                    b.setOnClickListener(v -> {
                        int cur; try { cur = Integer.parseInt(Mods.settingValue(st, m, s)); } catch (Exception e) { cur = min; }
                        int nv = Math.max(min, Math.min(max, cur + d));
                        st.set(pref, "" + nv); show.run();
                    });
                    br.addView(b);
                }
                row.addView(br);
                show.run();
                content.addView(row);
            } else {
                content.addView(Ui.note(a, label + " (" + type + ") — " + Mods.settingValue(st, m, s)));
            }
        }
        LinearLayout buttons = new LinearLayout(a);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        buttons.setPadding(0, Ui.dp(a, 14), 0, 0);
        buttons.addView(Ui.rowButton(a, L.t("Done", "Selesai"), true, v -> { holder[0].dismiss(); refresh(); }));
        Dialog d = Ui.sheet(a, m.name, content, buttons, true);
        holder[0] = d;
        d.show();
    }

    private static String shortDigest(String d) { return d == null ? "?" : (d.length() > 12 ? d.substring(0, 12) + "…" : d); }

    private static String versionName(Activity a) {
        try { return a.getPackageManager().getPackageInfo(a.getPackageName(), 0).versionName; } catch (Exception e) { return ""; }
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

    /** Moves a mod up (-1) or down (+1); the list is drawn again in place, in game the change waits for the restart card. */
    private void moveMod(final Mods.Mod m, int delta) {
        Mods.move(a, m.id, delta);
        refresh();
    }

    private void askRemoveMod(final Mods.Mod m) {
        Ui.dialog(a, L.t("Remove this mod?", "Hapus mod ini?"),
            m.name + "\n\n" + L.t(host.inGame() ? "Its files are removed from the app when the game restarts (Cancel changes in the mod list brings them back until then). The game files are not touched."
                    : "Its files are removed from the app. The game files are not touched.",
                host.inGame() ? "File mod dihapus dari aplikasi saat game di-restart (Batalkan perubahan di daftar mod mengembalikannya sampai saat itu). File game tidak disentuh."
                    : "File mod dihapus dari aplikasi. File game tidak disentuh."),
            L.t("Remove", "Hapus"), () -> {
                Mods.remove(a, m.id, host.inGame());
                refresh();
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
    /** A percentage setting as a slider row (card with a title and a SeekBar), saved and applied while dragging. */
    private void sliderControl(LinearLayout col, String title, String sub, String key, int min, int max, int step) {
        LinearLayout card = Ui.card(a);
        int cur = 100;
        try { cur = Integer.parseInt(set.get(key, "100").trim()); } catch (NumberFormatException ignored) { }
        cur = Math.max(min, Math.min(max, cur));
        LinearLayout head = new LinearLayout(a);
        head.setOrientation(LinearLayout.HORIZONTAL);
        TextView t = Ui.medium(a, title, 16, Ui.TEXT);
        head.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
        TextView v = Ui.medium(a, cur + "%", 15, Ui.GREEN);
        head.addView(v);
        card.addView(head);
        if (sub != null) {
            TextView s = Ui.text(a, sub, 13, Ui.DIM);
            s.setPadding(0, Ui.dp(a, 4), 0, 0);
            s.setLineSpacing(0, 1.15f);
            card.addView(s);
        }
        SeekBar sb = Ui.seekBar(a, (max - min) / step, (cur - min) / step);
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar b, int p, boolean user) {
                int pct = min + p * step;
                v.setText(pct + "%");
                if (user) { set.set(key, "" + pct); host.onSetting(key); }
            }
            @Override public void onStartTrackingTouch(SeekBar b) { }
            @Override public void onStopTrackingTouch(SeekBar b) { }
        });
        card.addView(sb, new LinearLayout.LayoutParams(-1, -2));
        col.addView(card);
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
