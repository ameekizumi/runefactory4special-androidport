package com.amee.rf4s;

import android.content.Context;
import android.util.Log;
import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Performance and event lines written to the game log from the Java side (layout, orientation, mod loading). */
final class Perf {
    private static final SimpleDateFormat FMT = new SimpleDateFormat("HH:mm:ss.SSS", Locale.ROOT);
    private Perf() { }

    static synchronized void log(Context c, String msg) {
        Log.i("rf4s", msg);
        try {
            File f = new File(c.getExternalFilesDir(null), "log.txt");
            try (OutputStreamWriter w = new OutputStreamWriter(new FileOutputStream(f, true), "UTF-8")) {
                w.write("java " + FMT.format(new Date()) + " " + msg + "\n");
            }
        } catch (Exception ignored) { }
    }
}
