package com.lhdcprobe;

import android.app.Application;
import android.content.Context;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Global crash capture and app initialization. */
public class App extends Application {

    private static final String CRASH_FILE = "crash.txt";

    @Override
    public void onCreate() {
        super.onCreate();
        // Detect device language on first launch (Chinese or English) and apply saved locale.
        try {
            String lang = LocaleHelper.initAndGetLanguage(this);
            LocaleHelper.apply(lang);
        } catch (Throwable t) {
            Log.e("LHDCProbe", "LocaleHelper initialization failed", t);
        }
        // Resident auto-fix: armed on process startup (A2DP reconnect broadcast -> API fix).
        try {
            DirectorCore.get(this);
        } catch (Throwable t) {
            Log.e("LHDCProbe", "DirectorCore initialization failed", t);
        }
    }

    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(base);
        final Thread.UncaughtExceptionHandler previous =
                Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, throwable) -> {
            try {
                File file = new File(getFilesDir(), CRASH_FILE);
                StringWriter sw = new StringWriter();
                PrintWriter pw = new PrintWriter(sw);
                pw.println(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date()));
                pw.println("thread=" + thread.getName());
                throwable.printStackTrace(pw);
                pw.flush();
                FileOutputStream fos = new FileOutputStream(file);
                fos.write(sw.toString().getBytes("UTF-8"));
                fos.close();
                Log.e("LHDCProbe", "crash captured: " + sw);
            } catch (Throwable ignored) {
            }
            if (previous != null) {
                previous.uncaughtException(thread, throwable);
            } else {
                android.os.Process.killProcess(android.os.Process.myPid());
            }
        });
    }

    public static File crashFile(Context context) {
        return new File(context.getFilesDir(), CRASH_FILE);
    }
}
