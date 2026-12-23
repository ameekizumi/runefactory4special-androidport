package com.amee.rf4s;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Everything the second screen shows and how it is laid out. It draws through {@link Gfx} and knows nothing about Android,
 * so the same code also draws the previews on the PC (tools/Preview.java).
 */
final class Deck {
    /** A picture: its size, and the part of it that is not empty */
    static class Pic { float w, h, l, t, r, b; }

    interface Gfx {
        void box(float x, float y, float w, float h, float round, int top, int bottom);
        void frame(float x, float y, float w, float h, float round, float thick, int color);
        void dot(float x, float y, float r, int color);
        void line(float x1, float y1, float x2, float y2, float thick, int color, float dash);
        /** style: 0 plain, 1 bold, 2 italic; align: 0 left, 1 centre, 2 right; y is the base line */
        void text(String s, float x, float y, float size, int style, int align, int color);
        float width(String s, float size, int style);
        void image(Pic p, float x, float y, float w, float h, float alpha);
        void clip(float x, float y, float w, float h);
        void unclip();
        /** null while it is still loading or when the game has no such picture */
        Pic pic(String name, boolean trim, int times);
    }

    static final class Item { int count; String pic; }
    static final class Dot { String pic; float x, y; boolean inside; }
    static final class State {
        String scene = "off";  // off (title), movie, event (cutscene), talk, field, menu
        boolean play;
        int season, day, hour, minute, weather, hp, hpMax, rp, rpMax, level, money;
        float x, y;
        String map = "", face = "", title = "", detail = "", flavor = "", icon = "", place = "";
        final List<Dot> people = new ArrayList<>();
        final List<Item> items = new ArrayList<>();

        static State read(String text) {
            State s = new State();
            for (String l : text.split("\n")) {
                int sp = l.indexOf(' ');
                String k = sp < 0 ? l : l.substring(0, sp), v = sp < 0 ? "" : l.substring(sp + 1);
                String[] a = v.split(" ");
                try {
                    switch (k) {
                        case "play": s.play = v.equals("1"); break;
                        case "scene": s.scene = v; break;
                        case "time": s.season = n(a, 1); s.day = n(a, 2); s.hour = n(a, 3); s.minute = n(a, 4); break;
                        case "weather": s.weather = n(a, 0); break;
                        case "stat": s.hp = n(a, 0); s.hpMax = n(a, 1); s.rp = n(a, 2); s.rpMax = n(a, 3); s.level = n(a, 4); break;
                        case "money": s.money = n(a, 0); break;
                        case "pic": s.map = v; break;
                        case "place": s.place = plain(v); break;
                        case "me": s.x = n(a, 0); s.y = n(a, 1); s.face = a.length > 2 ? a[2] : ""; break;
                        case "npc": { Dot d = new Dot(); d.pic = a[0]; d.x = n(a, 1); d.y = n(a, 2); d.inside = a.length > 3; s.people.add(d); break; }
                        case "item": if (a.length > 3 && n(a, 0) == 1) { Item i = new Item(); i.count = n(a, 2); i.pic = a[3]; s.items.add(i); } break;
                        case "title": s.title = plain(v); break;
                        case "detail": s.detail = plain(v); break;
                        case "flavor": s.flavor = plain(v); break;
                        case "icon": s.icon = v; break;
                        default:
                    }
                } catch (RuntimeException ignored) { }
            }
            return s;
        }
        private static int n(String[] a, int i) { return Integer.parseInt(a[i]); }
        private static String plain(String v) { return v.replace('\u0001', '\n').trim(); }
    }

    // colours taken from the 3DS bottom screen
    static final int PAPER1 = 0xfff6f4b4, PAPER2 = 0xffdde78e, GRID = 0x50c2a94a, INK = 0xff3b3418, GREEN1 = 0xff5c9a3a, GREEN2 = 0xff2c6420, GOLD = 0xffe8c35a,
        TEAL1 = 0xff2f9dae, TEAL2 = 0xff14606f, BROWN1 = 0xff6a4a26, BROWN2 = 0xff3a2510, CREAM = 0xfffffbe6, SHADE = 0x60201a08;

    State s = new State();
    boolean bag;
    int held = -1;          // the tab under the finger
    float scroll;
    private float w, h, u, dark = 1, card, scrollMax;  // dark and card glide between 0 and 1
    private long last;
    private State shown = new State();  // the last description, kept while its card slides away
    final float[][] tab = new float[3][4];
    final float[] body = new float[4];

    private static int alpha(int c, float a) { return c & 0xffffff | Math.round((c >>> 24) * a) << 24; }
    private static float glide(float v, float to, float step) { return v < to ? Math.min(to, v + step) : Math.max(to, v - step); }
    private static float ease(float v) { return v * v * (3 - 2 * v); }

    /** True while something still moves, so that the screen has to be drawn again soon */
    boolean moving() { return dark < 1; }
    /** Touch does nothing while the screen is dark or a description covers it */
    boolean usable() { return dark < 0.5f && card < 0.5f; }

    void draw(Gfx g, float w, float h, long ms) {
        this.w = w; this.h = h;
        u = Math.min(w / 640, h / 480);
        float step = last == 0 ? 1 : Math.min(100, ms - last) / 1000f; last = ms;
        boolean calm = !s.play || s.scene.equals("off") || s.scene.equals("event") || s.scene.equals("movie"), talk = !calm && s.scene.equals("talk");
        boolean info = !calm && !talk && (!s.detail.isEmpty() || !s.flavor.isEmpty());
        if (info) shown = s;
        dark = glide(dark, calm ? 1 : talk ? 0.5f : 0, step * 2.2f);
        card = glide(card, info ? 1 : 0, step * 5);
        float d = ease(dark);

        if (d < 1) {
            g.box(0, 0, w, h, 0, PAPER1, PAPER2);
            float top = 62 * u, foot = 66 * u, side = 136 * u;
            paper(g, top, h - foot);
            body[0] = 14 * u; body[1] = top + 12 * u; body[2] = w - side - 22 * u; body[3] = h - top - foot - 24 * u;
            if (bag) bag(g); else map(g, ms);
            if (card < 1) tabs(g, side, top, h - foot);
            if (card > 0) card(g, ease(card), top, foot);
            header(g, top);
            footer(g, foot);
        }
        if (d > 0) night(g, d);
    }

    /** Title screen, movies and cutscenes: next to nothing, so the eyes stay on the game */
    private void night(Gfx g, float d) {
        g.box(0, 0, w, h, 0, alpha(0xff0a100d, d), alpha(0xff040605, d));
        if (s.play && s.scene.equals("talk")) return;  // only dimmed
        Pic p = g.pic("title_logo_eng", true, 2);
        if (p == null) return;
        float k = Math.min(w * 0.46f / p.w, h * 0.4f / p.h);
        g.image(p, (w - p.w * k) / 2, (h - p.h * k) / 2, p.w * k, p.h * k, 0.16f * d);
    }

    private void paper(Gfx g, float y0, float y1) {
        float cell = 96 * u;
        for (float x = cell * 0.6f; x < w; x += cell) g.line(x, y0, x, y1, 1.2f * u, GRID, 7 * u);
        for (float y = y0 + cell * 0.6f; y < y1; y += cell) g.line(0, y, w, y, 1.2f * u, GRID, 7 * u);
    }
    private String clock() { return String.format(Locale.ROOT, "%d:%02d", s.hour, s.minute); }

    private void header(Gfx g, float top) {
        g.box(0, top, w, 7 * u, 0, SHADE, 0);
        g.box(0, 0, w, top, 0, TEAL1, TEAL2);
        g.box(0, 0, w, top * 0.45f, 0, 0x30ffffff, 0x08ffffff);
        g.box(0, top - 3 * u, w, 3 * u, 0, GOLD, 0xffb98a2a);
        float x = 14 * u, c = top / 2 - 1.5f * u, i = 38 * u;
        Pic p = g.pic(String.format(Locale.ROOT, "icon_season%02d_eng", s.season + 1), true, 4);
        if (p != null) { g.image(p, x, c - i / 2, i, i, 1); x += i + 10 * u; }
        String day = L.t("Day ", "Hari ") + s.day;
        g.text(day, x, c + 9 * u, 25 * u, 1, 0, CREAM); x += g.width(day, 25 * u, 1) + 18 * u;
        boolean night = s.hour >= 18 || s.hour < 6;
        p = g.pic(String.format(Locale.ROOT, "icon_weather%02d", night && s.weather == 0 ? 12 : s.weather + 1), true, 4);
        if (p != null) { g.image(p, x, c - i / 2, i, i, 1); x += i + 10 * u; }
        g.text(clock(), x, c + 9 * u, 25 * u, 1, 0, CREAM);
        // money
        String m = String.format(Locale.ROOT, "%,d", s.money);
        float mw = g.width(m, 24 * u, 1), bw = Math.max(150 * u, mw + 62 * u), bx = w - bw - 12 * u;
        g.box(bx, c - 20 * u, bw, 40 * u, 20 * u, 0x70062c34, 0x50062c34);
        g.frame(bx, c - 20 * u, bw, 40 * u, 20 * u, 1.5f * u, 0x60ffffff);
        g.dot(w - 33 * u, c, 14.5f * u, 0xffa8741a); g.dot(w - 33 * u, c, 12.5f * u, 0xffffd85c);
        g.text("G", w - 33 * u, c + 6.5f * u, 18 * u, 1, 1, 0xff7a4c08);
        g.text(m, w - 56 * u, c + 8.5f * u, 24 * u, 1, 2, CREAM);
    }

    private void footer(Gfx g, float foot) {
        float y = h - foot, c = y + foot / 2 + 1.5f * u;
        g.box(0, y - 6 * u, w, 6 * u, 0, 0, SHADE);
        g.box(0, y, w, foot, 0, GREEN1, GREEN2);
        g.box(0, y, w, 3 * u, 0, GOLD, 0xffb98a2a);
        float x = 12 * u, f = 50 * u;
        g.dot(x + f / 2, c, f / 2 + 2 * u, GOLD); g.dot(x + f / 2, c, f / 2, 0xffe6f2c8);
        Pic p = g.pic(s.face.replace("face_s_", "face_"), true, 3);
        if (p != null) fit(g, p, x + 4 * u, c - f / 2 + 4 * u, f - 8 * u, f - 8 * u, 1);
        x += f + 12 * u;
        String lv = "Lv " + s.level;
        g.text(lv, x, c + 8 * u, 23 * u, 1, 0, CREAM); x += Math.max(62 * u, g.width(lv, 23 * u, 1) + 18 * u);
        float bw = (w - x - 14 * u - 18 * u) / 2;
        gauge(g, "HP", x, c, bw, s.hp, s.hpMax, s.hp * 4 < s.hpMax ? 0xffff8a6a : 0xffb4f06a, s.hp * 4 < s.hpMax ? 0xffd02818 : 0xff3f9c1c);
        gauge(g, "RP", x + bw + 18 * u, c, bw, s.rp, s.rpMax, 0xff9ad4ff, 0xff2a62d8);
    }
    private void gauge(Gfx g, String name, float x, float c, float bw, int v, int max, int c1, int c2) {
        g.text(name, x, c - 3 * u, 17 * u, 1, 0, CREAM);
        g.text(v + " / " + max, x + bw, c - 3 * u, 17 * u, 1, 2, CREAM);
        float y = c + 5 * u, bh = 13 * u, part = max > 0 ? Math.max(0, Math.min(1, v / (float) max)) : 0;
        g.box(x, y, bw, bh, bh / 2, 0xb0122a0c, 0x90203a14);
        if (part > 0) g.box(x + 2 * u, y + 2 * u, Math.max(bh - 4 * u, (bw - 4 * u) * part), bh - 4 * u, bh / 2 - 2 * u, c1, c2);
        g.frame(x, y, bw, bh, bh / 2, 1.3f * u, 0xd0f3dfa0);
    }

    private void tabs(Gfx g, float side, float y0, float y1) {
        String[] art = {"btn_camp", "btn_note", "btn_escape"};  // bag, notebook, Escape
        float gap = 12 * u, th = Math.min((y1 - y0 - 4 * gap) / 3, side * 0.8f), tw = th * 1.243f, y = y0 + (y1 - y0 - 3 * th - 2 * gap) / 2;
        for (int i = 0; i < 3; i++) {
            boolean on = held == i;
            Pic p = g.pic(on ? art[i] + "_push" : art[i], true, 4);
            float x = w - tw + (on ? 0 : 2 * u);
            if (p != null) g.image(p, x, y, tw, th, 1);
            tab[i][0] = x; tab[i][1] = y - gap / 2; tab[i][2] = tw; tab[i][3] = th + gap;
            y += th + gap;
        }
    }

    private void map(Gfx g, long ms) {
        float x0 = body[0], y0 = body[1], bw = body[2], bh = body[3];
        Pic m = s.map.isEmpty() ? null : g.pic(s.map, false, 2);
        if (m == null) {
            if (s.map.isEmpty()) g.text(L.t("There is no map for this place", "Belum ada peta untuk tempat ini"), x0 + bw / 2, y0 + bh / 2, 21 * u, 1, 1, alpha(INK, 0.6f));
            return;
        }
        // the part of the picture that is drawn on fills the space; positions are 0 to 255 on the whole picture
        float pad = 10 * u, k = Math.min((bw - 2 * pad) / (m.r - m.l), (bh - 2 * pad) / (m.b - m.t));
        k = Math.min(k, 2.2f * 640 * u / m.w);
        float ox = x0 + bw / 2 - (m.l + m.r) / 2 * k, oy = y0 + bh / 2 - (m.t + m.b) / 2 * k, q = m.w * k / 256;
        g.image(m, ox, oy, m.w * k, m.h * k, 1);
        // people in the same place are pushed apart, so that every face can be seen
        int n = s.people.size(); float[] px = new float[n + 1], py = new float[n + 1], pr = new float[n + 1];
        for (int i = 0; i < n; i++) { Dot d = s.people.get(i); px[i] = ox + d.x * q; py[i] = oy + d.y * q; pr[i] = (d.inside ? 12 : 15) * u; }
        px[n] = ox + s.x * q; py[n] = oy + s.y * q; pr[n] = 21 * u;
        for (int turn = 0; turn < 24; turn++)
            for (int i = 0; i < n; i++) for (int j = i + 1; j <= n; j++) {
                float dx = px[j] - px[i], dy = py[j] - py[i], want = (pr[i] + pr[j]) * 0.94f, far = (float) Math.hypot(dx, dy);
                if (far >= want) continue;
                if (far < 0.01f) { dx = (float) Math.cos(i * 2.4 + j); dy = (float) Math.sin(i * 2.4 + j); far = 1; }
                float push = (want - Math.min(far, want)) / far * (j == n ? 0.9f : 0.45f);
                px[i] -= dx * push; py[i] -= dy * push;
                if (j < n) { px[j] += dx * push; py[j] += dy * push; }
            }
        for (int i = 0; i < n; i++) person(g, s.people.get(i), Math.max(x0 + pr[i], Math.min(x0 + bw - pr[i], px[i])), Math.max(y0 + pr[i], Math.min(y0 + bh - pr[i], py[i])), pr[i]);
        float x = ox + s.x * q, y = oy + s.y * q, beat = 0.5f + 0.5f * (float) Math.sin(ms / 280.0), r = 19 * u;
        g.dot(x, y, r + (5 + 6 * beat) * u, alpha(0x70ff5030, 1 - 0.7f * beat));
        g.dot(x, y, r + 3 * u, 0xffe0402a); g.dot(x, y, r, 0xfffff6dc);
        Pic f = g.pic(s.face.replace("face_s_", "face_"), true, 3);
        if (f != null) fit(g, f, x - r * 0.86f, y - r * 0.86f, r * 1.72f, r * 1.72f, 1);
    }
    private void person(Gfx g, Dot d, float x, float y, float r) {
        g.dot(x, y + 1.5f * u, r + 1.5f * u, 0x50201a08);
        g.dot(x, y, r + 1.3f * u, 0xff6b8f3a); g.dot(x, y, r, 0xfff4f7dc);
        Pic f = g.pic(d.pic.replace("face_s_", "face_"), true, 3);
        if (f == null) f = g.pic(d.pic, true, 4);
        if (f != null) fit(g, f, x - r * 0.88f, y - r * 0.88f, r * 1.76f, r * 1.76f, 1);
    }
    /** The whole picture inside a box, never stretched */
    private static void fit(Gfx g, Pic p, float x, float y, float w, float h, float a) {
        float k = Math.min(w / p.w, h / p.h);
        g.image(p, x + (w - p.w * k) / 2, y + (h - p.h * k) / 2, p.w * k, p.h * k, a);
    }

    private void bag(Gfx g) {
        float x0 = body[0], y0 = body[1], bw = body[2], bh = body[3];
        int cols = Math.max(4, Math.round(bw / (82 * u)));
        float cell = bw / cols, gap = 7 * u;
        int rows = (s.items.size() + cols - 1) / cols;
        scrollMax = Math.max(0, rows * cell - bh); scroll = Math.max(0, Math.min(scroll, scrollMax));
        if (s.items.isEmpty()) g.text(L.t("Your bag is empty", "Tas kamu masih kosong"), x0 + bw / 2, y0 + bh / 2, 21 * u, 1, 1, alpha(INK, 0.6f));
        g.clip(x0, y0 - 6 * u, bw, bh + 12 * u);
        for (int i = 0; i < s.items.size(); i++) {
            float x = x0 + i % cols * cell + gap / 2, y = y0 + i / cols * cell + gap / 2 - scroll, c = cell - gap;
            if (y > y0 + bh + 6 * u || y + c < y0 - 6 * u) continue;
            Item it = s.items.get(i);
            g.box(x, y + 2 * u, c, c, 11 * u, SHADE, SHADE);
            g.box(x, y, c, c, 11 * u, CREAM, 0xffeef0b8);
            g.frame(x, y, c, c, 11 * u, 1.8f * u, 0xffc9a23e);
            Pic p = g.pic(it.pic, true, 2);
            if (p != null) fit(g, p, x + c * 0.13f, y + c * 0.13f, c * 0.74f, c * 0.74f, 1);
            if (it.count > 1) {
                String n = "" + it.count; float nw = g.width(n, 16 * u, 1) + 12 * u;
                g.box(x + c - nw - 3 * u, y + c - 23 * u, nw, 20 * u, 10 * u, 0xe0385a20, 0xe0264414);
                g.text(n, x + c - nw / 2 - 3 * u, y + c - 7.5f * u, 16 * u, 1, 1, CREAM);
            }
        }
        g.unclip();
    }

    /** The description of what is chosen in the game's menu */
    private void card(Gfx g, float a, float top, float foot) {
        State d = shown;
        g.box(0, top, w, h - top - foot, 0, alpha(0x8c28301a, a), alpha(0x8c28301a, a));
        float m = 18 * u, x = m, y = top + m + (1 - a) * 40 * u, cw = w - 2 * m, ch = h - top - foot - 2 * m;
        g.box(x, y + 5 * u, cw, ch, 16 * u, alpha(0x70000000, a), alpha(0x70000000, a));
        g.box(x, y, cw, ch, 16 * u, alpha(0xfffdfce4, a), alpha(0xffeaf0bd, a));
        g.frame(x, y, cw, ch, 16 * u, 2.6f * u, alpha(0xffc9a23e, a));
        float in = 22 * u, tx = x + in, ty = y + in;
        float right = x + cw - in;
        Pic p = d.icon.isEmpty() ? null : g.pic(d.icon, true, 4);
        float head = 0;
        if (p != null) {
            float i = 84 * u;
            g.box(tx, ty, i, i, 13 * u, alpha(0xffffffff, a), alpha(0xffe3ebb0, a));
            g.frame(tx, ty, i, i, 13 * u, 2 * u, alpha(0xff6f9a3c, a));
            fit(g, p, tx + 9 * u, ty + 9 * u, i - 18 * u, i - 18 * u, a);
            tx += i + 18 * u; head = i;
        }
        if (!d.title.isEmpty()) {
            float size = 30 * u; while (size > 18 * u && g.width(d.title, size, 1) > right - tx) size -= u;
            List<String> t = wrap(g, d.title, size, 1, right - tx);
            float base = p != null ? ty + head / 2 + size * 0.35f - (t.size() - 1) * size * 0.6f : ty + size * 0.85f;
            for (String l : t) { g.text(l, tx, base, size, 1, 0, alpha(0xff2c5a1c, a)); base += size * 1.2f; }
            head = Math.max(head, base - size * 0.85f - ty);
        }
        ty += head + (head > 0 ? 12 * u : 0);
        if (head > 0) { g.line(x + in, ty, right, ty, 1.6f * u, alpha(0x80c9a23e, a), 0); ty += 14 * u; }
        // the largest letters with which everything fits
        float room = y + ch - in - ty, size = 25 * u;
        List<String> b, f;
        while (true) {
            b = wrap(g, d.detail, size, 0, right - x - in); f = wrap(g, d.flavor, size * 0.92f, 2, right - x - in);
            if ((b.size() + f.size() * 0.92f) * size * 1.34f + (b.isEmpty() || f.isEmpty() ? 0 : size * 0.8f) <= room || size < 12 * u) break;
            size -= u;
        }
        float ly = ty + size * 0.9f;
        for (String l : b) { g.text(l, x + in, ly, size, 0, 0, alpha(INK, a)); ly += size * 1.34f; }
        if (!b.isEmpty() && !f.isEmpty()) ly += size * 0.8f;
        for (String l : f) { g.text(l, x + in, ly, size * 0.92f, 2, 0, alpha(0xff6a6336, a)); ly += size * 1.34f * 0.92f; }
    }

    private final Map<String, List<String>> wrapped = new HashMap<>();
    List<String> wrap(Gfx g, String t, float size, int style, float max) {
        if (t.isEmpty()) return new ArrayList<>();
        String key = style + "|" + Math.round(size * 8) + "|" + Math.round(max) + "|" + t;
        List<String> o = wrapped.get(key);
        if (o != null) return o;
        if (wrapped.size() > 200) wrapped.clear();
        o = new ArrayList<>();
        for (String par : t.split("\n", -1)) {
            String line = "";
            for (String word : par.split(" ")) {
                String next = line.isEmpty() ? word : line + " " + word;
                if (g.width(next, size, style) <= max) { line = next; continue; }
                if (!line.isEmpty()) o.add(line);
                line = "";
                for (char c : word.toCharArray()) {  // a word wider than the card, or a language without spaces
                    if (!line.isEmpty() && g.width(line + c, size, style) > max) { o.add(line); line = ""; }
                    line += c;
                }
            }
            o.add(line);
        }
        wrapped.put(key, o);
        return o;
    }
}
