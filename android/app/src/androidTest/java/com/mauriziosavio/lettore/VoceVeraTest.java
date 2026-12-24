package com.mauriziosavio.lettore;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.After;
import org.junit.Assume;
import org.junit.Before;
import org.junit.FixMethodOrder;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.MethodSorters;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.BooleanSupplier;

/**
 * Su un Android vero (l'emulatore della filiera): la libreria nativa, il modello, l'AudioTrack
 * e il servizio. Il pacchetto della voce, fatto da voce-lettore/prepara.py, ce lo mette la
 * filiera in /data/local/tmp; senza, le prove che ne hanno bisogno si saltano.
 */
@RunWith(AndroidJUnit4.class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
public class VoceVeraTest {
    private static final String T = "ProvaVoce", PACCHETTO = "/data/local/tmp/voce-lettore.zip";
    private final Context c = InstrumentationRegistry.getInstrumentation().getTargetContext();
    private final Handler main = new Handler(Looper.getMainLooper());
    private Magazzino magazzino;

    @Before public void monta() throws Exception {
        assertEquals("com.mauriziosavio.lettore", c.getPackageName());
        File radice = new File(c.getNoBackupFilesDir(), "voce-lettore");
        magazzino = new Magazzino(radice, VociLettore.SUPERTONIC);
    }

    @After public void smonta() throws Exception {
        ReadingService.fermaStatica();
        c.getSharedPreferences("lettura", Context.MODE_PRIVATE).edit().putString("voce", "").commit();
        SystemClock.sleep(500);
    }

    /** Come se lo scaricamento fosse appena finito: controllo delle impronte e attivazione sono quelli veri. */
    private void installa() throws Exception {
        if (magazzino.installato()) return;
        Assume.assumeTrue("manca " + PACCHETTO, new File(PACCHETTO).canRead());
        File parte = new File(magazzino.cartella().getParentFile(), VociLettore.SUPERTONIC.nome + ".parte");
        //noinspection ResultOfMethodCallIgnored
        parte.getParentFile().mkdirs();
        try (FileInputStream in = new FileInputStream(PACCHETTO); FileOutputStream out = new FileOutputStream(parte)) {
            byte[] b = new byte[1 << 16];
            for (int n; (n = in.read(b)) > 0; ) out.write(b, 0, n);
        }
        long t = SystemClock.elapsedRealtime();
        magazzino.installa();
        Log.i(T, "installazione in " + (SystemClock.elapsedRealtime() - t) + " ms");
        assertTrue(magazzino.installato());
    }

    private static void aspetta(String cosa, long ms, BooleanSupplier s) {
        long fine = SystemClock.elapsedRealtime() + ms;
        while (!s.getAsBoolean()) {
            if (SystemClock.elapsedRealtime() > fine) throw new AssertionError("mai: " + cosa);
            SystemClock.sleep(50);
        }
    }

    /** L'AudioTrack vero, con uno che ascolta quello che gli si dà. */
    private static final class Spia implements Uscita {
        final UscitaAudio vera = new UscitaAudio();
        volatile long scritti = 0;
        volatile double energia = 0;
        final java.io.ByteArrayOutputStream audio = new java.io.ByteArrayOutputStream();
        @Override public boolean apri(int hz) { return vera.apri(hz); }
        @Override public int soglia() { return vera.soglia(); }
        @Override public float velocita(float r) { return vera.velocita(r); }
        @Override public long usciti() { return vera.usciti(); }
        @Override public void taglia() { vera.taglia(); }
        @Override public void chiudi() { vera.chiudi(); }
        @Override public int scrivi(short[] p, int da, int n) {
            int k = vera.scrivi(p, da, n);
            for (int i = da; i < da + k; i++) {
                energia += (double) p[i] * p[i];
                audio.write(p[i] & 255);
                audio.write(p[i] >> 8);
            }
            if (k > 0) scritti += k;
            return k;
        }
    }

    @Test public void a_treFrasiVereDalMotoreAllAltoparlante() throws Exception {
        installa();
        String[] frasi = {"La pioggia aveva smesso di cadere da poco.", "«Perché no?» rispose lei, senza voltarsi.", "Sì!"};
        List<String> eventi = Collections.synchronizedList(new ArrayList<>());
        List<Long> quando = Collections.synchronizedList(new ArrayList<>());
        Spia[] spia = {null};
        MotoreNeurale m = new MotoreNeurale(new SintesiSherpa(PonteLettore.di(c)), () -> spia[0] = new Spia(),
            main::post, r -> new Thread(r, "voce-neurale"), new Andatura(Andatura.PASSI) {
                @Override synchronized boolean basta() { return false; } // l'emulatore può essere lento
            }, SystemClock::elapsedRealtime, 4);
        long inizio = SystemClock.elapsedRealtime();
        main.post(() -> {
            m.ascolta(new MotoreVoce.Ascolto() {
                private void e(String x) { quando.add(SystemClock.elapsedRealtime()); eventi.add(x); }
                @Override public void suPronto(boolean ok) { }
                @Override public void suInizio(String id) { e("inizio " + id); }
                @Override public void suParola(String id, int da) { }
                @Override public void suFine(String id) { e("fine " + id); }
                @Override public void suErrore(String id, int codice) { e("errore " + id + " " + m.guasto()); }
            });
            m.prepara();
            for (int i = 0; i < frasi.length; i++) {
                m.parla(frasi[i], "f" + i, i == 0);
                m.silenzio(300, "s" + i);
            }
        });
        aspetta("l'ultima frase: " + eventi, 120_000, () -> eventi.contains("fine s2") || eventi.toString().contains("errore"));
        Log.i(T, "eventi " + eventi + " primo suono dopo " + (quando.get(0) - inizio) + " ms");
        assertEquals("[inizio f0, fine f0, inizio s0, fine s0, inizio f1, fine f1, inizio s1, fine s1, inizio f2, fine f2, inizio s2, fine s2]",
            eventi.toString());
        for (int i = 0; i < 3; i++) {
            long ms = quando.get(eventi.indexOf("fine f" + i)) - quando.get(eventi.indexOf("inizio f" + i));
            Log.i(T, "«" + frasi[i] + "» " + ms + " ms");
            assertTrue(frasi[i] + " " + ms + " ms", ms > frasi[i].length() * 30L && ms < 1500 + frasi[i].length() * 400L);
        }
        Log.i(T, "memoria col modello: " + android.os.Debug.getPss() / 1024 + " MB");
        double rms = Math.sqrt(spia[0].energia / spia[0].scritti);
        Log.i(T, "volume medio " + rms + " su " + spia[0].scritti + " campioni");
        assertTrue("muta: " + rms, rms > 500);
        /* 16 bit mono 44100, senza intestazione: la filiera lo conserva, così lo si può ascoltare */
        try (FileOutputStream o = new FileOutputStream(new File(c.getFilesDir(), "prova.pcm"))) { spia[0].audio.writeTo(o); }

        /* più svelta: stessa frase, già sintetizzata, accelerata dall'AudioTrack */
        long normale = quando.get(eventi.indexOf("fine f0")) - quando.get(eventi.indexOf("inizio f0"));
        main.post(() -> { m.velocita(1.5f); m.parla(frasi[0], "v", true); });
        aspetta("la frase svelta", 30_000, () -> eventi.contains("fine v"));
        long svelta = quando.get(eventi.indexOf("fine v")) - quando.get(eventi.indexOf("inizio v"));
        Log.i(T, "a 1x " + normale + " ms, a 1,5x " + svelta + " ms");
        assertEquals(1.5, (double) normale / svelta, 0.25);
        main.post(m::chiudi);
        aspetta("rilascio del modello", 30_000, () -> aperture() == 0);
    }

    /** La rete di Android vera: rinvio di GitHub, annulla a metà, ripresa. Il file è quello di
     *  sherpa-onnx, che non è una voce: scaricato giusto fino all'ultimo byte, e poi rifiutato. */
    @Test public void e_scaricamentoDaGitHub_interrottoERipreso() throws Exception {
        File radice = new File(c.getCacheDir(), "prova-scarico");
        Magazzino m = new Magazzino(radice, new Magazzino.Pacchetto("x",
            "https://github.com/k2-fsa/sherpa-onnx/releases/download/v2.0.4/sherpa-onnx-static-link-onnxruntime-2.0.4.aar", 42_076_452L)
            .con("voce.bin", 1, "00"));
        try {
            m.scarica(Long.MAX_VALUE, new Magazzino.Avanzamento() {
                @Override public void passo(long n, long totali) { if (n > 5_000_000) m.annulla(); }
                @Override public void preparo() { }
            });
            throw new AssertionError("doveva fermarsi");
        } catch (Magazzino.Guasto g) { assertEquals("annullato", g.motivo); }
        long aMeta = m.scaricati();
        Log.i(T, "annullato a " + aMeta);
        assertTrue(aMeta > 4_000_000 && aMeta < 42_000_000);
        boolean riprendibile = new File(radice, "x.ripresa").isFile();
        long[] primo = {-1};
        String[] sha = {""};
        try {
            m.scarica(Long.MAX_VALUE, new Magazzino.Avanzamento() {
                @Override public void passo(long n, long totali) { if (primo[0] < 0) primo[0] = n; }
                @Override public void preparo() {
                    try (FileInputStream in = new FileInputStream(new File(radice, "x.parte"))) {
                        java.security.MessageDigest d = java.security.MessageDigest.getInstance("SHA-256");
                        byte[] b = new byte[1 << 16];
                        for (int n; (n = in.read(b)) > 0; ) d.update(b, 0, n);
                        sha[0] = new java.math.BigInteger(1, d.digest()).toString(16);
                    } catch (Exception e) { sha[0] = String.valueOf(e); }
                }
            });
            throw new AssertionError("non è una voce");
        } catch (Magazzino.Guasto g) { assertEquals("scaricamento", g.motivo); }
        assertEquals("riprende solo se c'è un ETag forte", riprendibile ? aMeta : 0, primo[0]);
        assertEquals("a8a733aeec4da28f0a22375606ee1c7d8b9c7125babd707a9a0d4e3a3975087", sha[0]);
        assertEquals(0, m.scaricati());
        m.elimina();
    }

    private int aperture() {
        return c.getSharedPreferences("voce_lettore", Context.MODE_PRIVATE).getInt("aperture", 0);
    }

    @Test public void b_collaudoEMisure() throws Exception {
        installa();
        boolean svelta = PonteLettore.di(c).collauda();
        Log.i(T, "collaudo: svelta=" + svelta + " " + PonteLettore.di(c).dettagli());
        /* i passi appena scelti valgono per i motori già montati, non dal prossimo avvio */
        int scelti = c.getSharedPreferences("voce_lettore", Context.MODE_PRIVATE).getInt("passi", -1);
        assertTrue(PonteLettore.di(c).dettagli(), PonteLettore.di(c).dettagli().contains(", passi " + scelti + ","));
        assertFalse(PonteLettore.di(c).bloccata());
        SintesiSherpa libro = new SintesiSherpa(PonteLettore.di(c));
        try {
            libro.carica();
            assertEquals("il costruttore non assolve la generazione", 1, aperture());
            libro.genera("Una prima frase.", 4, Andatura.PASSI);
            assertEquals("protetta anche la seconda", 1, aperture());
        } finally { libro.libera(); }
        assertEquals("il collaudo non resta tra gli utenti", 0, aperture());
    }

    private static List<String> libro() {
        List<String> l = new ArrayList<>();
        for (int i = 0; i < 30; i++) l.add(i % 2 == 0 ? "La casa era vuota." : "Nessuno rispose, e lui aprì la porta.");
        return l;
    }

    private void leggi(int da) {
        List<String> f = libro();
        int[] pagine = new int[f.size()], pause = new int[f.size()];
        java.util.Arrays.fill(pagine, 1);
        java.util.Arrays.fill(pause, 250);
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> ReadingService.caricaCoda(c, f, pagine, pause,
            da, 1f, "Prova", 1, "prova-emulatore", "1", new ArrayList<>(), new int[0], new int[0], null, new int[] { 0 }, false));
    }

    private int[] pos() { return ReadingService.posizione(c, new String[1]); }

    /** Il servizio col motore di sistema: le posizioni avanzano, pausa e stop fermano davvero. */
    @Test public void c_ilServizioConLaVoceDiSistema() {
        leggi(0);
        aspetta("la terza frase", 120_000, () -> pos()[0] >= 2 && pos()[1] == 1);
        Log.i(T, "sistema: voce «" + ReadingService.voceInUso() + "»");
        assertEquals(-1, VociLettore.numero(ReadingService.voceInUso()));
        pausaEStop();
    }

    @Test public void d_ilServizioConLaVoceDelLettore_poiLaSiElimina() throws Exception {
        installa();
        PonteLettore.di(c).sblocca();
        c.getSharedPreferences("lettura", Context.MODE_PRIVATE).edit().putString("voce", "lettore-it-6").commit();
        leggi(4);
        aspetta("due frasi avanti", 120_000, () -> pos()[0] >= 6 && pos()[1] == 1);
        assertEquals("lettore-it-6", ReadingService.voceInUso());
        ReadingService.pausaStatica();
        aspetta("pausa", 5000, () -> pos()[1] == 0);
        int ferma = pos()[0];
        SystemClock.sleep(2500);
        assertEquals("in pausa non si muove", ferma, pos()[0]);
        leggi(ferma);
        aspetta("riprende", 60_000, () -> pos()[0] > ferma && pos()[1] == 1);
        /* togliere la voce mentre legge: continua quella di sistema */
        java.util.concurrent.atomic.AtomicBoolean eliminata = new java.util.concurrent.atomic.AtomicBoolean();
        PonteLettore.di(c).elimina(o -> eliminata.set(o.optBoolean("ok")));
        /* Il passaggio alla voce di sistema precede la cancellazione sul filo di lavoro. */
        aspetta("cancellata", 60_000, eliminata::get);
        assertTrue(VociLettore.numero(ReadingService.voceInUso()) < 0);
        int qui = pos()[0];
        assertFalse(magazzino.installato());
        aspetta("e va avanti", 120_000, () -> pos()[0] > qui + 1 && pos()[1] == 1);
        pausaEStop();
    }

    private void pausaEStop() {
        ReadingService.pausaStatica();
        aspetta("pausa", 5000, () -> pos()[1] == 0);
        int ferma = pos()[0];
        SystemClock.sleep(2000);
        assertEquals(ferma, pos()[0]);
        ReadingService.fermaStatica();
        aspetta("servizio chiuso", 10_000, () -> ReadingService.chiaveCorrente().isEmpty());
        assertNotEquals(-1, pos()[0]);
    }
}
