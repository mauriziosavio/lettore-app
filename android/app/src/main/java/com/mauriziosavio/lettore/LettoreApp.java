package com.mauriziosavio.lettore;

import android.app.Application;

/** Registratore di crash: se l'app cade, il motivo finisce in crash.txt e alla riapertura
 *  viene mostrato all'utente (via LetturaService.crash()). Sta qui e non nell'Activity
 *  perché il servizio può nascere da solo, da Android Auto o dalle cuffie. */
public class LettoreApp extends Application {
    @Override
    public void onCreate() {
        super.onCreate();
        try {
            final java.io.File dir = getFilesDir();
            final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
            Thread.setDefaultUncaughtExceptionHandler((t, e) -> {
                try (java.io.PrintWriter pw = new java.io.PrintWriter(new java.io.File(dir, "crash.txt"))) {
                    e.printStackTrace(pw);
                } catch (Throwable ignored) { }
                if (prev != null) prev.uncaughtException(t, e);
            });
        } catch (Throwable ignored) { }
    }
}
