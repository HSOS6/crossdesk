package cn.crossdesk.mobile;

import android.app.Application;

import java.io.File;
import java.io.PrintWriter;
import java.io.StringWriter;

/** Initialize localization before any activity, background service or model. */
public final class CrossDeskApplication extends Application {
    private static Application instance;

    @Override public void onCreate() {
        super.onCreate();
        instance = this;
        L10n.initialize(this);
        installCrashLog();
    }

    /**
     * A crash on the device is otherwise invisible: keep the last stack in
     * Android/data/cn.crossdesk.mobile/files/crash.txt.
     */
    static void log(Throwable error) {
        try {
            Application app = instance;
            if (app == null || error == null) return;
            StringWriter trace = new StringWriter();
            error.printStackTrace(new PrintWriter(trace));
            File directory = app.getExternalFilesDir(null);
            if (directory == null) directory = app.getFilesDir();
            if (directory == null) return;
            if (!directory.isDirectory()) directory.mkdirs();
            PrintWriter out = new PrintWriter(new File(directory, "crash.txt"), "UTF-8");
            out.println(new java.util.Date().toString());
            out.println("version: " + app.getPackageManager().getPackageInfo(app.getPackageName(), 0).versionName);
            android.content.SharedPreferences settings = app.getSharedPreferences("settings", MODE_PRIVATE);
            out.println("server: " + settings.getString("host", "") + ":" + settings.getInt("port", 0));
            out.println();
            out.print(trace.toString());
            out.close();
        } catch (Throwable ignored) {
        }
    }

    private void installCrashLog() {
        final Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, error) -> {
            log(error);
            if (previous != null) previous.uncaughtException(thread, error);
        });
    }
}
