package com.mauriziosavio.lettore;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.pm.PackageInfo;
import android.os.Build;
import android.os.StatFs;
import android.os.SystemClock;
import android.speech.tts.TextToSpeech;

import androidx.core.content.pm.PackageInfoCompat;

import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Il telefono visto da {@link VociNaturali}: motore vocale, preferenze, spazio, eventi al JS.
 * Vive quanto il processo, non quanto la pagina: uno scaricamento non si perde se Android
 * ricrea l'Activity. Chi parla con ML Kit (VociMlKit) c'è solo nella build di prova con
 * -PvociGoogle, e si cerca per nome: nella versione pubblica non c'è, e le voci di Google
 * risultano non disponibili e non attese. Sotto Android 11 non viene nemmeno caricata.
 */
final class PonteVoci implements VociNaturali.Casa {
    private static final String GOOGLE = Voci.MOTORE_GOOGLE, AICORE = "com.google.android.aicore";
    @android.annotation.SuppressLint("StaticFieldLeak") // tiene solo il contesto dell'applicazione
    private static PonteVoci unico;

    static synchronized PonteVoci di(Context c) {
        if (unico == null) unico = new PonteVoci(c.getApplicationContext());
        return unico;
    }

    private final Context contesto;
    private final ExecutorService fili = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "voci-naturali");
        t.setDaemon(true);
        return t;
    });
    private final ServizioVoci servizio;
    private final VociNaturali naturali;
    private final boolean inclusa = classeGoogle() != null; // ML Kit è dentro questo APK?
    private volatile String motorePredefinito = "";

    private PonteVoci(Context c) {
        contesto = c;
        ServizioVoci s = null;
        Class<?> google = Build.VERSION.SDK_INT >= 30 ? classeGoogle() : null;
        if (google != null) try {
            s = (ServizioVoci) google.getDeclaredConstructor(Context.class).newInstance(c);
        } catch (Throwable ignored) { }
        servizio = s;
        naturali = new VociNaturali(s, this, fili);
    }

    interface Risposta { void ecco(JSObject o); }

    /** null = questa versione è senza le voci di Google. */
    private static Class<?> classeGoogle() {
        try { return Class.forName("com.mauriziosavio.lettore.VociMlKit"); }
        catch (Throwable t) { return null; }
    }

    void quadro(Risposta r) {
        fili.execute(() -> {
            JSObject o = new JSObject();
            try {
                VociNaturali.Quadro q = naturali.quadro();
                JSArray a = new JSArray();
                for (VociNaturali.Riga x : q.righe) a.put(riga(x));
                o.put("stato", q.motivo.isEmpty() ? "ok" : "nondisponibile");
                o.put("motivo", q.motivo);
                o.put("voci", a);
            } catch (Throwable t) {
                o.put("stato", "nondisponibile");
                o.put("motivo", "riprova");
                o.put("voci", new JSArray());
            }
            o.put("atteso", inclusa && atteso()); // senza ML Kit la pagina non mostra la sezione
            r.ecco(o);
        });
    }

    void scarica(String id) {
        if (Voci.nomeGenerativa(id)) naturali.scarica(id);
        else notizia(new VociNaturali.Riga(id, VociNaturali.NO, "ritirata"));
    }

    void annulla(String id) { naturali.annulla(id); }

    private static JSObject riga(VociNaturali.Riga x) {
        JSObject j = new JSObject();
        j.put("id", x.id);
        j.put("nome", x.id);
        j.put("etichetta", Voci.descrizioneDi(x.id));
        j.put("stato", x.stato);
        j.put("motivo", x.motivo);
        if (x.percento >= 0) j.put("percento", x.percento);
        if (x.scaricati > 0) j.put("scaricati", x.scaricati);
        return j;
    }

    /** I telefoni che Google elenca (Pixel 8-11, Galaxy S25 e S26): se lì le voci mancano
     *  vale la pena dirlo e spiegarlo, sugli altri no. */
    private static boolean atteso() {
        String m = String.valueOf(Build.MODEL);
        return Build.VERSION.SDK_INT >= 30 && (m.matches("Pixel (8|9|10|11)([a ].*)?") || m.matches("SM-S9[34]\\d.*"));
    }

    /* ---- Casa ---- */

    @Override
    public List<Voci.Voce> motore() {
        List<Voci.Voce> l = risposta();
        return l != null ? l : new ArrayList<>();
    }

    /** Come {@link #motore}, ma distingue: null = il motore non ha risposto, che non è la
     *  stessa cosa di un elenco vuoto. */
    List<Voci.Voce> risposta() {
        CountDownLatch pronto = new CountDownLatch(1);
        int[] esito = {TextToSpeech.ERROR};
        TextToSpeech t = null;
        try {
            t = new TextToSpeech(contesto, st -> { esito[0] = st; pronto.countDown(); });
            if (!pronto.await(10, TimeUnit.SECONDS)) return null;
            motorePredefinito = String.valueOf(t.getDefaultEngine());
            if (esito[0] != TextToSpeech.SUCCESS || t.getVoices() == null) return null;
            return MotoreSistema.elenco(t);
        } catch (Throwable e) {
            return null;
        } finally {
            if (t != null) try { t.shutdown(); } catch (Throwable ignored) { }
        }
    }

    @Override public boolean motoreGoogle() { return GOOGLE.equals(motorePredefinito); }
    @Override public Object lucchettoScelta() { return ReadingService.class; }
    @Override public String scelta() { return MotoreSistema.scelta(contesto); }
    @Override public void scegli(String nome) { ReadingService.impostaVoce(contesto, nome); }

    @Override
    public long spazioLibero() {
        try { return new StatFs(contesto.getFilesDir().getPath()).getAvailableBytes(); }
        catch (Throwable t) { return Long.MAX_VALUE; }
    }

    @Override
    public void notizia(VociNaturali.Riga r) {
        JSObject o = riga(r);
        o.put("azione", "scaricamento");
        if (r.stato.equals(VociNaturali.PRONTA)) o.put("scelta", r.scelta);
        LetturaServicePlugin.emitVoce(o);
    }

    @Override public long adesso() { return SystemClock.elapsedRealtime(); }
    @Override public void dormi(long ms) throws InterruptedException { Thread.sleep(ms); }

    /* ---- «Copia dettagli» ---- */

    /** Versioni, stati grezzi e voci viste dal motore; niente titoli né testi. */
    void dettagli(boolean copia, Risposta r) {
        fili.execute(() -> {
            StringBuilder b = new StringBuilder("Lettore ").append(versione(contesto.getPackageName()))
                .append("\nTelefono: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
                .append(", Android ").append(Build.VERSION.RELEASE).append(" (API ").append(Build.VERSION.SDK_INT).append(')')
                .append("\nSpeech Recognition & Synthesis: ").append(versione(GOOGLE));
            if (inclusa) b.append(" (versione minima richiesta: 210665810)")
                .append("\nAICore: ").append(versione(AICORE));
            else b.append("\nVoci di Google: non incluse in questa versione");
            try {
                VociNaturali.Quadro q = naturali.quadro(); // rinfresca anche le risposte grezze
                b.append("\nEsito: ").append(q.motivo.isEmpty() ? "ok" : q.motivo);
                for (VociNaturali.Riga x : q.righe)
                    b.append("\n  ").append(x.id).append(": ").append(x.stato)
                        .append(x.motivo.isEmpty() ? "" : " (" + x.motivo + ")");
                if (inclusa) b.append("\nML Kit\n").append(servizio != null ? servizio.grezzo() : "non usato sotto Android 11");
                if (!naturali.guasto().isEmpty()) b.append("\nUltimo guasto: ").append(naturali.guasto());
                List<Voci.Voce> motore = motore();
                b.append("\nMotore vocale: ").append(motorePredefinito).append("\nVoci italiane del motore:");
                for (Voci.Voce v : motore) if (v.italiana())
                    b.append("\n  ").append(v.nome).append(v.daScaricare ? " (da scaricare)" : "").append(v.rete ? " (in rete)" : "");
            } catch (Throwable t) { b.append("\nGuasto: ").append(t); }
            b.append('\n').append(PonteLettore.di(contesto).dettagli());
            b.append("\nScelta: ").append(scelta()).append("\nIn uso: ").append(ReadingService.voceInUso());
            JSObject o = new JSObject();
            o.put("testo", b.toString());
            boolean copiato = false;
            if (copia) try {
                ((ClipboardManager) contesto.getSystemService(Context.CLIPBOARD_SERVICE))
                    .setPrimaryClip(ClipData.newPlainText("Lettore", b));
                copiato = true;
            } catch (Throwable ignored) { }
            o.put("copiato", copiato);
            r.ecco(o);
        });
    }

    private String versione(String pacchetto) {
        try {
            PackageInfo i = contesto.getPackageManager().getPackageInfo(pacchetto, 0);
            return i.versionName + " (" + PackageInfoCompat.getLongVersionCode(i) + ")";
        } catch (Throwable t) { return "non trovata"; }
    }
}
