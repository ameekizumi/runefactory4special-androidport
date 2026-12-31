package com.amee.rf4s;

import android.app.Activity;
import android.app.Dialog;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Environment;
import android.provider.OpenableColumns;
import android.util.Log;
import java.nio.file.Files;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * Importing and exporting the save files. The game keeps one file per save slot (rf4_s00.sav, rf4_s01.sav, ...) and
 * one system file (rf4_sys.sav). A save therefore travels as a zip that holds at least one slot file and rf4_sys.sav.
 * Importing into a slot that already has a save asks: cancel, overwrite, or keep both (the new save goes to the next
 * empty slot). Export writes one zip per slot (slot file + system file) into the Download folder.
 */
final class Saves {
    static final int REQ_IMPORT = 2;
    private static final String SAVE_NAME = "(?i)rf4_(s\\d\\d|sys)\\.sav";
    private static final long MAX_ONE = 64L << 20;
    private static final int MAX_SLOT = 20;  // the game has 20 save slots: rf4_s01.sav ... rf4_s20.sav

    private Saves() { }

    static void pickImport(Activity a) {
        a.startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), REQ_IMPORT);
    }

    /** Slot numbers found in the save folder (rf4_sNN.sav), ascending. */
    static List<Integer> slots(Activity a) {
        List<Integer> out = new ArrayList<>();
        File[] fs = Settings.saveDir(a).listFiles();
        if (fs != null) for (File f : fs) {
            String n = f.getName().toLowerCase(Locale.ROOT);
            if (!f.isFile() || f.length() == 0 || !n.startsWith("rf4_s") || !n.endsWith(".sav") || n.length() != 11) continue;
            String digits = n.substring(5, 7);
            if (!digits.matches("\\d\\d")) continue;
            int k = Integer.parseInt(digits);
            if (k < 1 || k > MAX_SLOT) continue;
            if (!out.contains(k)) out.add(k);
        }
        Collections.sort(out);
        return out;
    }
    static String slotFile(int n) { return String.format(Locale.ROOT, "rf4_s%02d.sav", n); }
    private static int slotOf(String name) { return Integer.parseInt(name.substring(5, 7)); }

    /** "Saves loaded: 2 slots stored" … for the save row of the settings. */
    static String status(Activity a) {
        List<Integer> s = slots(a);
        if (s.isEmpty()) {
            File sys = new File(Settings.saveDir(a), "rf4_sys.sav");
            return sys.isFile() && sys.length() > 0 ? L.t("No saved games yet (only game settings)", "Belum ada save (baru pengaturan game)")
                : L.t("No saves yet", "Belum ada save");
        }
        return L.t("Saves loaded: " + s.size() + (s.size() == 1 ? " slot stored" : " slots stored"),
            "Save dimuat: " + s.size() + " slot tersimpan");
    }

    static boolean handleResult(Activity a, int req, int res, Intent d, Runnable changed) {
        return handleResult(a, req, res, d, changed, null);
    }

    /**
     * true when this result belonged to the save import picker (cancelled included). changed runs after the files
     * were imported; when restart is given the "imported" message asks to restart the game (in-game import).
     */
    static boolean handleResult(Activity a, int req, int res, Intent d, Runnable changed, Runnable restart) {
        if (req != REQ_IMPORT) return false;
        if (res != Activity.RESULT_OK || d == null || d.getData() == null) return true;
        importZip(a, d.getData(), changed, restart);
        return true;
    }

    private static void importZip(Activity a, Uri u, Runnable changed, Runnable restart) {
        File tmp = new File(a.getCacheDir(), "import");
        Mods.deleteTree(tmp);
        tmp.mkdirs();
        boolean hasSys = false;
        List<String> slotFiles = new ArrayList<>();
        try (ZipInputStream z = new ZipInputStream(new BufferedInputStream(a.getContentResolver().openInputStream(u)))) {
            for (ZipEntry e; (e = z.getNextEntry()) != null; ) {
                String n = e.getName().replace('\\', '/');
                n = n.substring(n.lastIndexOf('/') + 1).toLowerCase(Locale.ROOT);
                if (e.isDirectory() || !n.matches(SAVE_NAME)) continue;
                saveTo(z, new File(tmp, n));
                if (n.endsWith("sys.sav")) hasSys = true;
                else if (!slotFiles.contains(n)) slotFiles.add(n);
            }
        } catch (Exception e) {
            GameFiles.say(a, L.t("The zip could not be read: ", "Zip tidak bisa dibaca: ") + e.getMessage());
            return;
        }
        if (slotFiles.isEmpty() || !hasSys) {
            GameFiles.say(a, L.t("A save zip must hold the slot file(s) (rf4_s00.sav, rf4_s01.sav, ...) together with rf4_sys.sav. Pick a zip exported by this app or one that has both.",
                "Zip save harus berisi file slot (rf4_s00.sav, rf4_s01.sav, ...) bersama rf4_sys.sav. Pilih zip yang diekspor aplikasi ini atau zip yang berisi keduanya."));
            return;
        }
        Collections.sort(slotFiles);
        List<Integer> used = slots(a);
        List<String> conflicts = new ArrayList<>();
        for (String n : slotFiles) if (used.contains(slotOf(n))) conflicts.add(n);
        if (conflicts.isEmpty()) { doImport(a, tmp, slotFiles, hasSys, true, used, changed, restart); return; }
        final Dialog[] holder = new Dialog[1];
        LinearLayout content = Ui.column(a);
        StringBuilder names = new StringBuilder();
        for (String n : conflicts) { if (names.length() > 0) names.append(", "); names.append(n.subSequence(4, 7)); }
        TextView msg = Ui.text(a, L.t("This save already has a save in slot " + names + ".",
            "Slot " + names + " sudah terisi save."), 15, Ui.TEXT);
        msg.setLineSpacing(0, 1.15f);
        content.addView(msg);
        TextView sub = Ui.text(a, L.t("Overwrite it, or keep the old save: the conflicting save goes to the next empty slot, while the other saves in the zip stay in their own slots.",
            "Timpa save yang ada, atau biarkan save lama: save yang bentrok dipindah ke slot kosong berikutnya, sedangkan save lain di zip tetap di slotnya masing-masing."), 13, Ui.DIM);
        sub.setPadding(0, Ui.dp(a, 6), 0, 0);
        sub.setLineSpacing(0, 1.15f);
        content.addView(sub);
        LinearLayout btns = new LinearLayout(a);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        btns.setPadding(0, Ui.dp(a, 14), 0, 0);
        btns.addView(Ui.rowButton(a, L.t("Cancel", "Batal"), false, v -> holder[0].dismiss()));
        final boolean withSys = hasSys;
        btns.addView(Ui.rowButton(a, L.t("Overwrite", "Timpa"), false, v -> { holder[0].dismiss(); doImport(a, tmp, slotFiles, withSys, true, used, changed, restart); }));
        btns.addView(Ui.rowButton(a, L.t("Empty slot", "Slot kosong"), true, v -> { holder[0].dismiss(); doImport(a, tmp, slotFiles, withSys, false, used, changed, restart); }));
        Dialog d = Ui.sheet(a, L.t("Slot already used", "Slot sudah terisi"), content, btns, false);
        holder[0] = d;
        d.show();
    }

    private static void doImport(Activity a, File tmp, List<String> slotFiles, boolean hasSys, boolean overwrite, List<Integer> usedBefore, Runnable changed, Runnable restart) {
        final android.app.ProgressDialog pd = new android.app.ProgressDialog(a);
        pd.setMessage(L.t("Importing saves…", "Mengimpor save…"));
        pd.setCancelable(false);
        try { pd.show(); } catch (Throwable ignored) { }
        new Thread(() -> {
            File dir = Settings.saveDir(a);
            Map<Integer, Integer> moves = new HashMap<>();  // target slot -> source slot (metadata record)
            StringBuilder done = new StringBuilder();
            String err = null;
            try {
                // Slots that will be taken: the ones already in the folder plus the imported saves that keep their number
                // (a slot that is free now stays the slot of that imported save). A save whose slot is occupied is only
                // moved to a slot that is still free after those are reserved: importing saves 1 and 2 into a folder that
                // already has slot 1 gives slot 3 to save 1 and keeps save 2 in slot 2 (it must not land on save 2).
                Set<Integer> claimed = new HashSet<>(usedBefore);
                List<Integer> conflicts = new ArrayList<>();
                for (String n : slotFiles) {
                    int k = slotOf(n);
                    if (usedBefore.contains(k)) conflicts.add(k);
                    else claimed.add(k);
                }
                Collections.sort(conflicts);
                Map<Integer, Integer> targets = new HashMap<>();
                for (int k : conflicts) {
                    if (overwrite) { targets.put(k, k); continue; }
                    int to = nextFree(claimed, k);
                    if (to < 0) throw new IOException(L.t("no empty save slot is left", "tidak ada slot save kosong lagi"));
                    targets.put(k, to);
                    claimed.add(to);
                }
                File oldSys = new File(dir, "rf4_sys.sav");
                byte[] currentSys = readValidSys(oldSys);  // keep the current slot records of untouched slots
                for (String n : slotFiles) {
                    int k = slotOf(n), to = targets.containsKey(k) ? targets.get(k) : k;
                    if (to < 1 || to > MAX_SLOT) throw new IOException(L.t("slot " + to + " does not exist in the game", "slot " + to + " tidak ada di game"));
                    String target = slotFile(to);
                    File f = new File(dir, target);
                    if (f.exists()) {
                        File bak = new File(dir, target + ".bak");
                        bak.delete();
                        if (!f.renameTo(bak)) throw new IOException("could not back up " + target);
                    }
                    try (InputStream i = new FileInputStream(new File(tmp, n)); OutputStream o = new FileOutputStream(f)) { copy(i, o); }
                    if (fixSlotCrc(f)) Perf.log(a, "saves: repaired slot checksum " + target);
                    moves.put(to, k);
                    done.append("\n  ").append(target);
                    if (to != k) done.append(L.t("  (from slot ", "  (dari slot ") + k + ")");
                }
                byte[] importedSys = readValidSys(new File(tmp, "rf4_sys.sav"));
                if (importedSys == null) throw new IOException(L.t("rf4_sys.sav in the zip is not a valid save file", "rf4_sys.sav di zip bukan file save yang valid"));
                File sysTo = new File(dir, "rf4_sys.sav");
                if (sysTo.exists()) {
                    File bak = new File(dir, "rf4_sys.sav.bak");
                    bak.delete();
                    if (!sysTo.renameTo(bak)) throw new IOException("could not back up rf4_sys.sav");
                }
                mergeSys(sysTo, currentSys, importedSys, moves, slots(a));
                done.append("\n  rf4_sys.sav");
                Perf.log(a, "saves: imported " + slotFiles.size() + " slot(s), sys merged (" + moves.size() + " metadata record(s))");
            } catch (Exception e) {
                err = L.t("Import failed: ", "Impor gagal: ") + e.getMessage();
            }
            final String ferr = err, fdone = done.toString();
            final int moved = moves.size();
            a.runOnUiThread(() -> {
                try { pd.dismiss(); } catch (Throwable ignored) { }
                if (ferr != null) { GameFiles.say(a, ferr); return; }
                if (changed != null) changed.run();
                String msg = L.t("Imported:", "Berhasil impor:") + fdone + "\n\n"
                    + L.t("The save that was in a slot is kept as .bak. rf4_sys.sav now records the imported save(s) (" + moved + " slot record(s) updated).",
                         "Save yang sebelumnya di slot disimpan sebagai .bak. rf4_sys.sav sekarang mencatat save hasil impor (" + moved + " record slot diperbarui).");
                if (restart != null) {
                    Ui.dialog(a, L.t("Restart the game?", "Mulai ulang game?"),
                        msg + "\n" + L.t("The game reads its saves at start. Restart now to see the imported saves?", "Game membaca save saat mulai. Mulai ulang sekarang untuk melihat save hasil impor?"),
                        L.t("Restart now", "Mulai ulang"), restart, L.t("Later", "Nanti"), null);
                } else {
                    GameFiles.say(a, msg);
                }
            });
        }, "save-import").start();
    }

    /** Reads rf4_sys.sav bytes when the file has the RF4D header, else null. */
    private static byte[] readValidSys(File f) {
        if (!f.isFile()) return null;
        try {
            byte[] b = Files.readAllBytes(f.toPath());
            if (b.length < 16 || b[0] != 'R' || b[1] != 'F' || b[2] != '4' || b[3] != 'D') return null;
            return b;
        } catch (Exception e) { return null; }
    }

    /**
     * Writes the merged system save: the slot records of the imported slots come from the zip's system save (even when
     * the slot keeps its number, i.e. Overwrite), records of all other slots and the rest of the system save stay from
     * the current file. The slot bitmap matches the slot files now on disk and the CRC32 at offset 4 is rebuilt.
     */
    private static void mergeSys(File sysTo, byte[] current, byte[] imported, Map<Integer, Integer> moves, List<Integer> present) throws IOException {
        byte[] base = current != null ? current.clone() : imported.clone();
        int meta = 0x4F0, rec = 0xA4;
        for (Map.Entry<Integer, Integer> mv : moves.entrySet()) {
            int to = mv.getKey(), from = mv.getValue();
            int fo = meta + (from - 1) * rec, too = meta + (to - 1) * rec;
            if (fo < 0 || fo + rec > imported.length || too < 0 || too + rec > base.length) continue;
            System.arraycopy(imported, fo, base, too, rec);
        }
        if (base.length < 16) throw new IOException(L.t("rf4_sys.sav is too short", "rf4_sys.sav terlalu pendek"));
        for (int idx = 0; idx < MAX_SLOT; idx++) {
            int off = 8 + (idx >> 5) * 4;
            if (off + 4 > base.length) break;
            int w = (base[off] & 255) | (base[off + 1] & 255) << 8 | (base[off + 2] & 255) << 16 | (base[off + 3] & 255) << 24;
            int m = 1 << (idx & 31);
            int nw = present.contains(idx + 1) ? (w | m) : (w & ~m);
            base[off] = (byte) nw; base[off + 1] = (byte) (nw >> 8); base[off + 2] = (byte) (nw >> 16); base[off + 3] = (byte) (nw >> 24);
        }
        java.util.zip.CRC32 crc = new java.util.zip.CRC32();
        crc.update(base, 8, base.length - 8);
        long v = crc.getValue();
        base[4] = (byte) v; base[5] = (byte) (v >> 8); base[6] = (byte) (v >> 16); base[7] = (byte) (v >> 24);
        try (FileOutputStream fo = new FileOutputStream(sysTo)) { fo.write(base); fo.flush(); fo.getFD().sync(); }
    }

    /**
     * A slot file starts with the CRC32 (IEEE, little endian) of the next 0x223A4 bytes; the game refuses a slot whose
     * CRC does not match ("corrupt save"). A save edited by a tool/transfer keeps the old CRC unless it is rebuilt here.
     */
    private static boolean fixSlotCrc(File f) {
        try {
            byte[] b = Files.readAllBytes(f.toPath());
            int dataLen = 0x223A4;
            if (b.length < 4 + dataLen) return false;
            java.util.zip.CRC32 crc = new java.util.zip.CRC32();
            crc.update(b, 4, dataLen);
            int want = (int) crc.getValue();
            int old = (b[0] & 255) | (b[1] & 255) << 8 | (b[2] & 255) << 16 | (b[3] & 255) << 24;
            if (old == want) return false;
            b[0] = (byte) want; b[1] = (byte) (want >> 8); b[2] = (byte) (want >> 16); b[3] = (byte) (want >> 24);
            Files.write(f.toPath(), b);
            return true;
        } catch (Exception e) { return false; }
    }

    /** Next slot number after from that is not taken yet: 1..20, wrapping once. */
    private static int nextFree(Set<Integer> used, int from) {
        for (int k = from + 1; k <= MAX_SLOT; k++) if (!used.contains(k)) return k;
        for (int k = 1; k < from; k++) if (!used.contains(k)) return k;
        return -1;
    }

    /**
     * Makes the slot bitmap of rf4_sys.sav say exactly which slot files are in the save folder. rf4_sys.sav holds a
     * 64-bit slot bitmap at offset 8 (bit = slot - 1, two 32-bit words) and a CRC32 (IEEE) of the bytes from offset 8 at
     * offset 4 (little endian). The game's save menu only shows slots whose bit is set, so a save copied to another
     * slot number (or a zip whose system file came from a folder with other slots) needs this.
     */
    private static void patchSysSlots(File sys, List<Integer> present, List<int[]> renames) {
        if (!sys.isFile()) return;
        try {
            byte[] b = Files.readAllBytes(sys.toPath());
            if (b.length < 16 || b[0] != 'R' || b[1] != 'F' || b[2] != '4' || b[3] != 'D') return;
            boolean changed = false;
            int fixes = 0;  // CRC from offset 8 onward has to be rebuilt for any patch below
            for (int idx = 0; idx < MAX_SLOT; idx++) {  // slots 1..20 -> bits 0..19 of the first word
                int off = 8 + (idx >> 5) * 4;
                if (off + 4 > b.length) break;
                int w = (b[off] & 255) | (b[off + 1] & 255) << 8 | (b[off + 2] & 255) << 16 | (b[off + 3] & 255) << 24;
                int m = 1 << (idx & 31);
                boolean want = present.contains(idx + 1);
                int nw = want ? (w | m) : (w & ~m);
                if (nw == w) continue;
                b[off] = (byte) nw; b[off + 1] = (byte) (nw >> 8); b[off + 2] = (byte) (nw >> 16); b[off + 3] = (byte) (nw >> 24);
                changed = true;
            }
            // The save menu shows each slot's name, farm name and costume from a metadata record in the system save:
            // 0xA4 bytes per slot at 0x4F0 + (slot - 1) * 0xA4. A slot copied to another number takes the record of its
            // original slot, so those details show at once instead of staying empty until the save is loaded.
            for (int[] rn : renames) {
                int from = rn[0] - 1, to = rn[1] - 1;
                int ro = 0x4F0, rs = 0xA4;
                if (from < 0 || from >= MAX_SLOT || to < 0 || to >= MAX_SLOT || from == to) continue;
                if (ro + (Math.max(from, to) + 1) * rs > b.length) continue;
                System.arraycopy(b, ro + from * rs, b, ro + to * rs, rs);
                changed = true;
            }
            if (!changed) return;
            java.util.zip.CRC32 crc = new java.util.zip.CRC32();
            crc.update(b, 8, b.length - 8);
            long v = crc.getValue();
            b[4] = (byte) v; b[5] = (byte) (v >> 8); b[6] = (byte) (v >> 16); b[7] = (byte) (v >> 24);
            Files.write(sys.toPath(), b);
        } catch (Exception e) {
            Log.w("rf4s", "could not update rf4_sys.sav: " + e);
        }
    }

    private static void saveTo(InputStream i, File to) throws IOException {
        long total = 0;
        try (OutputStream o = new FileOutputStream(to)) {
            byte[] b = new byte[65536];
            for (int k; (k = i.read(b)) > 0; ) {
                total += k;
                if (total > MAX_ONE) throw new IOException(to.getName() + " is too large to be a save");
                o.write(b, 0, k);
            }
        }
    }

    /** One zip with every save slot file and the one system save (rf4_sys.sav, the slot registry) into Download. */
    static void exportNow(Activity a) {
        File dir = Settings.saveDir(a);
        List<Integer> sl = slots(a);
        if (sl.isEmpty()) { GameFiles.say(a, L.t("There are no saves to export yet.", "Belum ada save untuk diekspor.")); return; }
        File sys = new File(dir, "rf4_sys.sav");
        if (!sys.isFile() || sys.length() == 0) {
            GameFiles.say(a, L.t("rf4_sys.sav is missing, so the saves cannot be packed. Make a save in the game once.", "rf4_sys.sav tidak ada, jadi save tidak bisa dikemas. Simpan game sekali dulu."));
            return;
        }
        final android.app.ProgressDialog pd = new android.app.ProgressDialog(a);
        pd.setMessage(L.t("Exporting saves…", "Mengekspor save…"));
        pd.setCancelable(false);
        try { pd.show(); } catch (Throwable ignored) { }
        final List<Integer> slF = new ArrayList<>(sl);
        new Thread(() -> {
            File outDir = new File(Environment.getExternalStorageDirectory(), "Download");
            String ts = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new Date());
            File zip = new File(outDir, "rf4s-saves-" + ts + ".zip");
            String err = null;
            try (FileOutputStream fo = new FileOutputStream(zip)) {
                ZipOutputStream z = new ZipOutputStream(new BufferedOutputStream(fo));
                for (int k : slF) put(z, new File(dir, slotFile(k)), slotFile(k));
                put(z, sys, "rf4_sys.sav");
                z.finish(); z.flush(); fo.flush(); fo.getFD().sync();
            } catch (Exception e) { err = e.getMessage(); }
            // make sure the zip is on disk before the user is told (and before any restart / file manager copy)
            try { Thread.sleep(err == null ? 250 : 0); } catch (InterruptedException ignored) { }
            final String ferr = err;
            a.runOnUiThread(() -> {
                try { pd.dismiss(); } catch (Throwable ignored) { }
                if (ferr != null) { GameFiles.say(a, L.t("Export failed: ", "Ekspor gagal: ") + ferr); return; }
                GameFiles.say(a, L.t("Exported " + slF.size() + (slF.size() == 1 ? " save slot" : " save slots") + " and rf4_sys.sav into one zip in Download:\n",
                    "Berhasil ekspor " + slF.size() + " slot save" + " dan rf4_sys.sav ke satu zip di Download:\n") + zip.getAbsolutePath());
            });
        }, "save-export").start();
    }

    private static void put(ZipOutputStream z, File f, String name) throws IOException {
        z.putNextEntry(new ZipEntry(name));
        try (InputStream i = new FileInputStream(f)) { copy(i, z); }
        z.closeEntry();
    }

    private static void copy(InputStream i, OutputStream o) throws IOException {
        byte[] b = new byte[65536];
        for (int k; (k = i.read(b)) > 0; ) o.write(b, 0, k);
    }
}
