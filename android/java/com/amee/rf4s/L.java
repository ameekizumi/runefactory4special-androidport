package com.amee.rf4s;

/** The language of the app itself: English or Bahasa Indonesia. Every text is written in both, side by side. */
final class L {
    private static boolean id;
    private L() { }
    static void apply(Settings s) { id = "id".equals(s.lang()); }
    static boolean id() { return id; }
    static String t(String en, String in) { return id ? in : en; }
}
