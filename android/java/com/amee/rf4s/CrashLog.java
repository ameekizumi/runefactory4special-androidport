package com.amee.rf4s;

import android.content.Context;
import android.util.Log;
import java.io.PrintWriter;
import java.io.StringWriter;

/**
 * Writes the stack trace of an uncaught Java exception into the game log (log.txt, next to the native and perf lines)
 * before Android closes the app, so a crash can be read from the exported log. Installed once per process.
 */
final class CrashLog {
    private static boolean installed;
    private CrashLog() { }

    static synchronized void install(Context c) {
        if (installed) return;
        installed = true;
        final Context app = c.getApplicationContext();
        final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((t, e) -> {
            try {
                StringWriter sw = new StringWriter();
                e.printStackTrace(new PrintWriter(sw));
                String s = sw.toString();
                if (s.length() > 8000) s = s.substring(0, 8000) + "...";
                String msg = "CRASH (java) on thread " + t.getName() + ": " + s;
                Perf.log(app, msg);
                Log.e("rf4s", msg);
            } catch (Throwable ignored) { }
            if (prev != null) prev.uncaughtException(t, e);
        });
    }
}
