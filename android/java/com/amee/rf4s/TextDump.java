package com.amee.rf4s;

import android.app.Activity;
import android.os.Environment;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.RandomAccessFile;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Diagnostic helper: copies the game's own text archives (rf3mc.*, rf3Txt*, rf4Txt*, rf3.mc) out of the bundled
 * .mbundle archives into Download/rf4s-texts so the Indonesian mod can be lined up with the PC text order.
 */
final class TextDump {
    private TextDump() { }

    static void export(Activity a, String gameDir, Runnable onDone) {
        new Thread(() -> {
            String msg;
            try {
                msg = run(gameDir);
            } catch (Exception e) {
                msg = L.t("Export failed: ", "Ekspor gagal: ") + e;
            }
            final String m = msg;
            a.runOnUiThread(() -> {
                GameFiles.say(a, m);
                if (onDone != null) onDone.run();
            });
        }, "text-dump").start();
    }

    private static boolean isText(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        return n.contains("rf3mc") || n.contains("rf3txt") || n.contains("rf4txt") || n.endsWith("rf3.mc") || n.endsWith("em.bin");
    }

    private static String run(String gameDir) throws Exception {
        File bundle = new File(gameDir, "Bundle");
        File manifest = new File(bundle, "Manifest.plist");
        if (!manifest.isFile()) throw new IOException("Bundle/Manifest.plist not found");
        Object root = plist(readAll(manifest));
        File out = new File(Environment.getExternalStorageDirectory(), "Download/rf4s-texts");
        if (!out.isDirectory() && !out.mkdirs()) throw new IOException("cannot make " + out);
        StringBuilder idx = new StringBuilder();
        int count = 0;
        long bytes = 0;
        if (root instanceof Map) {
            Map<?, ?> m = (Map<?, ?>) root;
            List<Map<?, ?>> bundles = new ArrayList<>();
            Object bo = m.get("bundles");
            if (bo instanceof List) {
                for (Object o : (List<?>) bo) if (o instanceof Map) bundles.add((Map<?, ?>) o);
            } else {
                for (Map.Entry<?, ?> e : m.entrySet()) {
                    if (e.getValue() instanceof Map) {
                        Map<String, Object> b = new LinkedHashMap<>();
                        b.put("bundleName", e.getKey());
                        b.put("files", e.getValue());
                        bundles.add(b);
                    }
                }
            }
            for (Map<?, ?> b : bundles) {
                String bundleName = String.valueOf(b.get("bundleName"));
                Object fo = b.get("files");
                if (!(fo instanceof Map)) continue;
                Map<?, ?> files = (Map<?, ?>) fo;
                File bf = new File(bundle, bundleName);
                if (!bf.isFile()) { idx.append("missing bundle\t").append(bundleName).append('\n'); continue; }
                try (RandomAccessFile raf = new RandomAccessFile(bf, "r")) {
                    for (Map.Entry<?, ?> fe : files.entrySet()) {
                        String name = String.valueOf(fe.getKey());
                        if (!isText(name) || !(fe.getValue() instanceof Map)) continue;
                        Map<?, ?> meta = (Map<?, ?>) fe.getValue();
                        long size = num(meta.get("size")), off = num(meta.get("offset"));
                        if (size <= 0 || size > (64L << 20) || off < 0 || off + size > bf.length()) {
                            idx.append("skipped\t").append(name).append('\t').append(size).append('\t').append(off).append('\n');
                            continue;
                        }
                        byte[] data = new byte[(int) size];
                        raf.seek(off);
                        raf.readFully(data);
                        File dst = new File(out, name.replace('\\', '/').replace('/', '~'));
                        try (FileOutputStream o = new FileOutputStream(dst)) { o.write(data); }
                        idx.append(bundleName).append('\t').append(name).append('\t').append(size).append('\t').append(off).append('\n');
                        count++;
                        bytes += size;
                    }
                }
            }
        }
        try (Writer w = new OutputStreamWriter(new FileOutputStream(new File(out, "index.txt")), StandardCharsets.UTF_8)) { w.write(idx.toString()); }
        return L.t("Exported ", "Berhasil ekspor ") + count + L.t(" game text files (", " file teks asli game (") + (bytes / 1048576) + " MB) -> " + out.getAbsolutePath();
    }

    private static long num(Object o) {
        if (o instanceof Number) return ((Number) o).longValue();
        if (o instanceof String) {
            try { return Long.parseLong((String) o); } catch (NumberFormatException e) { return -1; }
        }
        return -1;
    }

    private static byte[] readAll(File f) throws IOException {
        try (FileInputStream i = new FileInputStream(f); ByteArrayOutputStream o = new ByteArrayOutputStream()) {
            byte[] b = new byte[65536];
            for (int n; (n = i.read(b)) > 0; ) o.write(b, 0, n);
            return o.toByteArray();
        }
    }

    // ---- the Muteki binary plist reader Manifest.plist needs (26-byte trailer, root at top_object + 8,
    //      dictionary references are always 4 bytes; falls back to the Apple layout if that does not fit)
    static Object plist(byte[] b) throws IOException {
        if (b.length < 40 || b[0] != 'b' || b[1] != 'p' || b[2] != 'l' || b[3] != 'i' || b[4] != 's' || b[5] != 't')
            throw new IOException("Manifest.plist is not a binary plist");
        Exception first = null;
        try {
            int t = b.length - 26;
            int os = b[t] & 0xff, rs = b[t + 1] & 0xff;
            long num = be(b, t + 2, 8), top = be(b, t + 10, 8), tab = be(b, t + 18, 8);
            if ((os == 4 || os == 8) && rs >= 1 && rs <= 8 && num > 0 && tab >= 8 && tab + num * os <= b.length - 26) {
                return new P(b, os, rs, tab).at((int) (top + 8), 0);
            }
        } catch (Exception e) { first = e; }
        try {
            int os = b[b.length - 26] & 0xff, rs = b[b.length - 25] & 0xff;
            long num = be(b, b.length - 24, 8), top = be(b, b.length - 16, 8), tab = be(b, b.length - 8, 8);
            if (os < 1 || os > 8 || rs < 1 || rs > 8 || num <= 0 || top >= num || tab < 8 || tab + num * os > b.length - 32)
                throw new IOException("bad plist trailer");
            return new P(b, os, rs, tab).ref((int) top, 0);
        } catch (Exception e) {
            throw new IOException("bad plist trailer" + (first != null ? " (" + first + ")" : ""));
        }
    }
    private static long be(byte[] b, long off, int n) {
        long v = 0;
        for (int i = 0; i < n; i++) v = (v << 8) | (b[(int) (off + i)] & 0xff);
        return v;
    }
    private static final class P {
        final byte[] b; final int os, rs; final long tab;
        P(byte[] b, int os, int rs, long tab) { this.b = b; this.os = os; this.rs = rs; this.tab = tab; }
        long len(int at, int info) { return info != 15 ? info : be(b, at, 1 << (b[at] & 15)); }
        int start(int at, int info) { return info != 15 ? at : at + 1 + (1 << (b[at] & 15)); }
        Object ref(int idx, int depth) throws IOException {
            if (idx < 0) throw new IOException("bad ref");
            long off = be(b, tab + (long) idx * os, os);
            if (off < 0 || off >= b.length - 1) throw new IOException("bad object offset");
            return at((int) off, depth);
        }
        Object at(int at, int depth) throws IOException {
            if (depth > 64) throw new IOException("plist too deep");
            if (at < 0 || at >= b.length - 1) throw new IOException("bad object offset");
            int marker = b[at] & 0xff, type = marker >> 4, info = marker & 15;
            int p = at + 1;
            switch (type) {
                case 0x0: return info == 9 ? Boolean.TRUE : info == 8 ? Boolean.FALSE : null;
                case 0x1: {
                    int n = 1 << info;
                    if (n > 8 || p + n > b.length) throw new IOException("bad int");
                    long v = 0;
                    for (int i = 0; i < n; i++) v = (v << 8) | (b[p + i] & 0xff);  // 8 bytes are signed in Java's long
                    return v;
                }
                case 0x2: {
                    int n = 1 << info;
                    if (n == 4) return (double) Float.intBitsToFloat((int) be(b, p, 4));
                    if (n == 8) return Double.longBitsToDouble(be(b, p, 8));
                    return null;
                }
                case 0x3: return null;
                case 0x4: return null;  // data blobs are not part of the manifest
                case 0x5: {
                    long n = len(p, info);
                    int s = start(p, info);
                    if (n < 0 || s + n > b.length) throw new IOException("bad ascii string");
                    return new String(b, s, (int) n, StandardCharsets.ISO_8859_1);
                }
                case 0x6: {
                    long n = len(p, info);
                    int s = start(p, info);
                    if (n < 0 || n > (1 << 20) || s + n * 2 > b.length) throw new IOException("bad utf16 string");
                    return new String(b, s, (int) n * 2, StandardCharsets.UTF_16BE);
                }
                case 0x8: return be(b, p, Math.min(8, info + 1));
                case 0xA: {
                    long n = len(p, info);
                    int s = start(p, info);
                    if (n < 0 || n > 10000000 || s + n * rs > b.length) throw new IOException("bad array");
                    List<Object> l = new ArrayList<>((int) n);
                    for (int i = 0; i < n; i++) l.add(ref((int) be(b, s + (long) i * rs, rs), depth + 1));
                    return l;
                }
                case 0xD: {
                    long n = len(p, info);
                    int s = start(p, info);
                    if (n < 0 || n > 10000000 || s + n * 8 > b.length) throw new IOException("bad dict");  // Muteki: refs are 4 bytes
                    Map<String, Object> m = new LinkedHashMap<>();
                    for (int i = 0; i < n; i++) {
                        Object k = ref((int) be(b, s + (long) i * 4, 4), depth + 1);
                        Object v = ref((int) be(b, s + ((long) n + i) * 4, 4), depth + 1);
                        m.put(String.valueOf(k), v);
                    }
                    return m;
                }
                default: return null;
            }
        }
    }
}
