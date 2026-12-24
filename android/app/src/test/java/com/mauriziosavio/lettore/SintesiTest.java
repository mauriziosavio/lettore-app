package com.mauriziosavio.lettore;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.Test;

/** Gli stessi lucchetti e lo stesso registro di Sherpa. Al posto del JNI,
 *  un modello che possiamo fermare esattamente all'ingresso di genera(). */
public class SintesiTest extends BancoNeurale {
    private static final String FRASE = "Questa è la prova della voce.";
    private final AtomicLong oraMs = new AtomicLong();
    private final Sintesi.Memoria memoria = new Sintesi.Memoria((d, n) -> {
        modello.carica();
        return modello;
    }, oraMs::get);
    private int disco, scritture;

    private Sintesi.Crash riavvio() {
        return new Sintesi.Crash(disco, n -> { disco = n; scritture++; return true; });
    }

    private Sintesi.Condivisa utente() {
        Sintesi.Crash registro = riavvio();
        return new Sintesi.Condivisa(memoria, new Sintesi.Casa() {
            @Override public File cartella() { return new File("."); }
            @Override public int fili() { return 2; }
            @Override public void entro() { registro.entro(); }
            @Override public void uscito(boolean ok) { registro.uscito(ok); }
        });
    }

    @Test public void ilCollaudoNonTrattieneIlModelloNeancheSeFallisce() throws Exception {
        for (boolean errore : new boolean[]{true, false}) {
            if (errore) modello.guasti.put(FRASE, new IllegalStateException());
            else modello.guasti.clear();
            try { utente().prova(2, FRASE, 4, 5); assertFalse(errore); }
            catch (IllegalStateException e) { assertTrue(errore); }
            Sintesi libro = utente(), assaggio = utente();
            libro.carica();
            assaggio.carica();
            assaggio.libera();
            assertTrue(modello.inMemoria);
            libro.libera();
            assertFalse(modello.inMemoria);
        }
    }

    @Test public void ilSegnoResisteAllaCostruzioneEAlleFrasiSuccessive() throws Exception {
        disco = 1; // un processo morto in precedenza
        Sintesi s = utente();
        s.carica();
        try {
            assertTrue("se muore alla prima frase", riavvio().bloccata());
            for (int i = 0; i < 10; i++) s.genera(FRASE, 4, 5);
            assertTrue("se muore all'undicesima", riavvio().bloccata());
            assertEquals(1, scritture);
        } finally { s.libera(); }
        assertEquals(0, disco);
        assertEquals(2, scritture);
        s.carica();
        assertTrue("anche alla riapertura", riavvio().verifica());
        s.libera();
    }

    @Test public void unaScaldataOUnEccezioneNonCancellanoIlCrashPrecedente() throws Exception {
        disco = 1;
        Sintesi s = utente();
        s.carica();
        s.libera();
        assertEquals(1, disco);
        modello.guastoCarico = new UnsatisfiedLinkError();
        assertThrows(UnsatisfiedLinkError.class, s::carica);
        assertEquals(1, disco);
        assertFalse(riavvio().bloccata());
    }

    @Test public void rimozioneDopoLUscitaDelNativo() throws Exception {
        CountDownLatch avanti = new CountDownLatch(1);
        modello.blocchi.put(FRASE, avanti);
        motore = nuovo(utente());
        motore.prepara();
        motore.parla(FRASE, "a", true);
        finche("entrato", () -> modello.chiesti.contains(FRASE));
        motore.chiudi();
        java.util.concurrent.FutureTask<Boolean> cancella = new java.util.concurrent.FutureTask<>(() -> {
            memoria.elimina(() -> {
                assertEquals(0, (int) avanti.getCount());
                assertFalse(modello.inMemoria);
            });
            return true;
        });
        Thread t = new Thread(cancella);
        t.start();
        finche("aspetta il lucchetto", () -> cancella.isDone() || t.getState() == Thread.State.TIMED_WAITING);
        assertFalse(cancella.isDone());
        avanti.countDown();
        assertTrue(cancella.get(5, TimeUnit.SECONDS));
    }

    @Test public void sintesiIncantata_nonSiAccodanoFiliAlRiavvioDellaLettura() {
        CountDownLatch avanti = new CountDownLatch(1);
        modello.blocchi.put(FRASE, avanti);
        motore = nuovo(utente());
        motore.prepara();
        motore.parla(FRASE, "a", true);
        finche("in JNI", () -> modello.chiesti.contains(FRASE));
        motore.chiudi();
        oraMs.set(Sintesi.Memoria.LIMITE_MS + 1);
        for (int i = 0; i < 10; i++) {
            MotoreNeurale altro = nuovo(utente());
            altro.prepara();
            assertFalse(altro.creato());
            altro.chiudi();
        }
        assertEquals(2, fili.size());
        avanti.countDown();
        finche("ritorno tardivo", () -> !fili.get(1).isAlive());
        assertTrue(memoria.bloccata());
        assertFalse("liberato solo dopo il ritorno", modello.inMemoria);
    }

    @Test public void incantataMentreSiLegge_avvisaSenzaAspettareIlRitorno() {
        CountDownLatch avanti = new CountDownLatch(1);
        modello.blocchi.put(FRASE, avanti);
        motore = nuovo(utente());
        registra();
        motore.prepara();
        motore.parla(FRASE, "a", true);
        finche("in JNI", () -> modello.chiesti.contains(FRASE));
        oraMs.set(Sintesi.Memoria.LIMITE_MS + 1);
        finche("errore", () -> ha("errore:a:-3"));
        assertFalse(motore.creato());
        assertTrue(modello.inMemoria);
        avanti.countDown();
        finche("rilasciata", () -> !modello.inMemoria);
        assertTrue(memoria.bloccata());
    }
}
