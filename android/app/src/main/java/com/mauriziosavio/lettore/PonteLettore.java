package com.mauriziosavio.lettore;

import android.app.ActivityManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.Process;
import android.os.StatFs;
import android.os.SystemClock;

import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;

import java.io.File;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Il telefono visto dalla voce del Lettore: dove sta il modello, se il telefono è adatto,
 * temperatura, eventi al JS, e i motori già montati. Vive quanto il processo, come
 * {@link PonteVoci}: uno scaricamento non si perde se Android ricrea l'Activity.
 */
final class PonteLettore implements VoceLettore.Casa, Sintesi.Casa {
    private static final long MEMORIA_MINIMA = 2_800_000_000L; // i telefoni "da 3 GB" ne dichiarano un po' meno
    private static final String PROVA =
        "La pioggia aveva smesso di cadere da poco, ma l'aria sapeva ancora di terra bagnata.";

    @android.annotation.SuppressLint("StaticFieldLeak") // tiene solo il contesto dell'applicazione
    private static PonteLettore unico;

    static synchronized PonteLettore di(Context c) {
        if (unico == null) unico = new PonteLettore(c.getApplicationContext());
        return unico;
    }

    private final Context contesto;
    private final SharedPreferences memo;
    private final ExecutorService fili = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "voce-lettore");
        t.setDaemon(true);
        return t;
    });
    private final Sintesi.Crash crash;
    private final Magazzino magazzino;
    private final VoceLettore voce;
    private final Andatura andatura;
    private boolean sentinella = false;

    private PonteLettore(Context c) {
        contesto = c;
        memo = c.getSharedPreferences("voce_lettore", Context.MODE_PRIVATE);
        crash = new Sintesi.Crash(memo.getInt("aperture", 0),
            n -> memo.edit().putInt("aperture", n).commit());
        magazzino = new Magazzino(new File(c.getNoBackupFilesDir(), "voce-lettore"), VociLettore.SUPERTONIC);
        voce = new VoceLettore(magazzino, this, fili);
        andatura = new Andatura(memo.getInt("passi", Andatura.PASSI));
    }

    /** Il numero della voce del Lettore scelta e utilizzabile; -1 = si legge con quella di sistema. */
    int vocePerLeggere() {
        int n = VociLettore.numero(scelta());
        if (n < 0) return -1;
        return voce.installata() ? n : MotoreDoppio.RISERVA;
    }

    /** Un motore nuovo: il modello sotto è lo stesso per tutti. */
    MotoreNeurale motore(Handler main) {
        guardaTemperatura();
        return new MotoreNeurale(new SintesiSherpa(this), UscitaAudio::new, main::post, r -> new Thread(() -> {
            try { Process.setThreadPriority(Process.THREAD_PRIORITY_FOREGROUND); } catch (Throwable ignored) { }
            r.run();
        }, "voce-neurale"), andatura, SystemClock::elapsedRealtime, 0);
    }

    private synchronized void guardaTemperatura() {
        if (sentinella || Build.VERSION.SDK_INT < 29) return;
        sentinella = true;
        try {
            PowerManager pm = (PowerManager) contesto.getSystemService(Context.POWER_SERVICE);
            pm.addThermalStatusListener(andatura::calore); // risponde subito con lo stato di adesso
        } catch (Throwable ignored) { }
    }

    /* ---- verso il JS ---- */

    static final String AVVISO = "È una voce artificiale: il modello Supertonic 3 di Supertone Inc., con licenza "
        + "Open RAIL-M. Scaricandola ne accetti le regole d'uso: niente usi illegali o per ingannare, imitare o "
        + "danneggiare qualcuno, e se condividi quello che legge va detto che la voce è generata da una macchina.";

    private String licenze() {
        try (java.io.InputStream in = contesto.getAssets().open("licenze/voce-lettore.txt")) {
            java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
            byte[] x = new byte[8192];
            for (int n; (n = in.read(x)) > 0; ) b.write(x, 0, n);
            return b.toString("UTF-8");
        } catch (Throwable t) { return AVVISO; }
    }

    /** Vedi {@link LetturaServicePlugin#voceLettore}. */
    void quadro(boolean licenze, PonteVoci.Risposta r) {
        fili.execute(() -> {
            JSObject o = new JSObject();
            VociNaturali.Riga p = voce.adesso();
            boolean no = p.stato.equals(VociNaturali.NO);
            o.put("stato", no ? "nondisponibile" : "ok");
            o.put("motivo", no ? p.motivo : "");
            o.put("pacchetto", riga(p));
            o.put("peso", VociLettore.SUPERTONIC.peso);
            o.put("occupa", VociLettore.SUPERTONIC.aperto());
            JSArray a = new JSArray();
            for (int k = 0; k < VociLettore.quante(); k++) {
                JSObject j = new JSObject();
                j.put("id", VociLettore.nome(k));
                j.put("nome", VociLettore.nome(k));
                j.put("etichetta", VociLettore.etichetta(k));
                j.put("stato", p.stato);
                j.put("motivo", p.motivo);
                a.put(j);
            }
            o.put("voci", a);
            o.put("avviso", AVVISO);
            if (licenze) o.put("licenze", licenze());
            r.ecco(o);
        });
    }

    boolean scarica() { return voce.scarica(); }
    boolean annulla() { return voce.annulla(); }
    boolean disponibile() { return voce.installata(); }

    void elimina(PonteVoci.Risposta r) {
        fili.execute(() -> {
            JSObject o = new JSObject();
            boolean ok = false;
            try { ok = voce.elimina(); } catch (Throwable ignored) { }
            o.put("ok", ok);
            if (ok) notizia(voce.adesso());
            r.ecco(o);
        });
    }

    /** Le righe per voci(): solo se si possono usare adesso. */
    void aggiungi(JSArray voci) {
        if (!voce.installata()) return;
        for (int k = 0; k < VociLettore.quante(); k++) {
            JSObject j = new JSObject();
            j.put("nome", VociLettore.nome(k));
            j.put("etichetta", "Lettore: " + VociLettore.etichetta(k));
            j.put("predefinita", false);
            j.put("quality", 400);
            j.put("latency", 300);
            j.put("needsNetwork", false);
            j.put("notInstalled", false);
            j.put("generativa", false);
            j.put("lettore", true);
            voci.put(j);
        }
    }

    String dettagli() {
        VociNaturali.Riga p = voce.adesso();
        return "Voce del Lettore: " + p.stato + (p.motivo.isEmpty() ? "" : " (" + p.motivo + ")")
            + ", fili " + fili() + ", passi " + andatura.passi()
            + ", collaudo " + memo.getFloat("rapporto", 0) + ", adesso " + andatura.media()
            + (voce.guasto().isEmpty() ? "" : "\n  guasto: " + voce.guasto());
    }

    private static JSObject riga(VociNaturali.Riga x) {
        JSObject j = new JSObject();
        j.put("id", x.id);
        j.put("nome", x.id);
        j.put("etichetta", "Voce del Lettore");
        j.put("stato", x.stato);
        j.put("motivo", x.motivo);
        if (x.percento >= 0) j.put("percento", x.percento);
        if (x.scaricati > 0) j.put("scaricati", x.scaricati);
        return j;
    }

    /* ---- VoceLettore.Casa ---- */

    @Override
    public boolean adatto() {
        boolean abi = false;
        for (String a : Build.SUPPORTED_64_BIT_ABIS)
            abi |= a.equals("arm64-v8a") || diProva() && a.equals("x86_64");
        if (!abi) return false;
        try {
            ActivityManager am = (ActivityManager) contesto.getSystemService(Context.ACTIVITY_SERVICE);
            ActivityManager.MemoryInfo m = new ActivityManager.MemoryInfo();
            am.getMemoryInfo(m);
            return !am.isLowRamDevice() && (diProva() || m.totalMem >= MEMORIA_MINIMA);
        } catch (Throwable t) { return true; }
    }

    /** Gli APK di prova girano anche sull'emulatore, che è un PC. */
    private boolean diProva() { return (contesto.getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0; }

    @Override
    public void notizia(VociNaturali.Riga r) {
        JSObject o = riga(r);
        o.put("azione", "scaricamento");
        if (r.stato.equals(VociNaturali.PRONTA)) {
            o.put("scelta", r.scelta);
            o.put("voce", VociLettore.nome(0));
        }
        LetturaServicePlugin.emitVoce(o);
    }

    @Override public boolean bloccata() { return crash.bloccata() || SintesiSherpa.MEMORIA.bloccata(); }
    @Override public void sblocca() { crash.uscito(true); }

    @Override public void ferma() throws Exception {
        /* impostaVoce ha solo accodato il cambio. Aspettiamo che passi, anche se
           il servizio è appena nato, senza far aspettare il thread principale. */
        Handler main = new Handler(Looper.getMainLooper());
        CountDownLatch fatto = new CountDownLatch(1);
        main.post(() -> {
            AssaggioLettore.fermaTutti();
            if (VociLettore.numero(ReadingService.voceInUso()) >= 0) ReadingService.riapplicaVoce();
            main.post(fatto::countDown);
        });
        if (!fatto.await(15, TimeUnit.SECONDS) || VociLettore.numero(ReadingService.voceInUso()) >= 0)
            throw new IllegalStateException("voce ancora in uso");
    }

    @Override public void senzaModello(Runnable via) throws Exception {
        SintesiSherpa.MEMORIA.elimina(via);
    }

    @Override public Object lucchettoScelta() { return ReadingService.class; }
    @Override public String scelta() { return MotoreSistema.scelta(contesto); }
    @Override public void scegli(String nome) { ReadingService.impostaVoce(contesto, nome); }
    @Override public void riapplica() { ReadingService.riapplicaVoce(); }

    @Override
    public long spazioLibero() {
        try { return new StatFs(contesto.getFilesDir().getPath()).getAvailableBytes(); }
        catch (Throwable t) { return Long.MAX_VALUE; }
    }

    @Override
    public boolean naturaleInstallata() {
        for (Voci.Voce v : PonteVoci.di(contesto).motore())
            if (v.generativa && v.italiana() && v.sulDispositivo()) return true;
        return false;
    }

    /** Due fili o quattro? Dipende dal telefono: si prova. Quattro solo se guadagnano davvero,
     *  perché scaldano di più. */
    @Override
    public boolean collauda() throws Exception {
        SintesiSherpa s = new SintesiSherpa(this);
        int voce0 = VociLettore.numero(VociLettore.nome(0));
        int scelti = 2;
        float r = s.prova(2, PROVA, voce0, Andatura.PASSI);
        if (Runtime.getRuntime().availableProcessors() >= 6) {
            float q = s.prova(4, PROVA, voce0, Andatura.PASSI);
            if (q < r * 0.8f) { r = q; scelti = 4; }
        }
        int passi = andatura.collaudo(r);
        memo.edit().putInt("fili", scelti).putInt("passi", passi).putFloat("rapporto", r).apply();
        return r * passi / Andatura.PASSI < 0.85f;
    }

    /* ---- Sintesi.Casa ---- */

    @Override
    public File cartella() {
        if (!voce.installata() || !magazzino.verificato(crash.verifica()))
            throw new IllegalStateException("modello assente, alterato o bloccato");
        return magazzino.cartella();
    }

    @Override public int fili() { return memo.getInt("fili", 2); }
    @Override public void entro() { crash.entro(); }
    @Override public void uscito(boolean parlato) { crash.uscito(parlato); }
}
