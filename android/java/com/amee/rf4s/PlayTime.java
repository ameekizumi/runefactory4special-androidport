package com.amee.rf4s;

/** Total play time, shown in the pause menu and in the full settings. Counted only while the game really runs. */
final class PlayTime {
    private PlayTime() { }

    /** "2h 5m", "34m 12s" or "45s", in the app language. */
    static String format(long sec) {
        if (sec < 0) sec = 0;
        long h = sec / 3600, m = sec % 3600 / 60, s = sec % 60;
        if (h > 0) return h + L.t("h ", "j ") + m + L.t("m", "m");
        if (m > 0) return m + L.t("m ", "m ") + s + L.t("s", "d");
        return s + L.t("s", "d");
    }

    static String label(long sec) {
        return L.t("Total play time: ", "Total waktu bermain: ") + format(sec);
    }
}
