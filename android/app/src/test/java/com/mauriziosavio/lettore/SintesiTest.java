package com.mauriziosavio.lettore;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.util.List;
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
    private long segno, data = 1000;     // l'orologio del muro, finto
    private boolean vecchio;             // sotto Android 11 nessuno racconta le morti

    /** Come è andata se il processo morisse adesso, di crash nativo: non tocca il disco. */
    private Sintesi.Crash riavvio() {
        return new Sintesi.Crash(disco, segno, vecchio ? null : List.of(morte(Sintesi.Crash.CRASH_NATIVO, 11)),
            (n, q) -> true, () -> data);
    }

    private Sintesi.Crash.Morte morte(int motivo, int stato) { return new Sintesi.Crash.Morte(segno + 1, motivo, stato); }

    /** Il processo dopo: giudica il segno e lo scrive. */
    private Sintesi.Crash processo(List<Sintesi.Crash.Morte> morti) {
        return new Sintesi.Crash(disco, segno, morti, (n, q) -> { disco = n; segno = q; scritture++; return true; }, () -> data);
    }

    private Sintesi.Condivisa utente() {
        Sintesi.Crash registro = processo(vecchio ? null : List.of());
        return new Sintesi.Condivisa(memoria, new Sintesi.Casa() {
            @Override public File cartella() { return new File("."); }
            @Override public int fili() { return 2; }
            @Override public void entro() { registro.entro(); }
            @Override public void parlato() { registro.parlato(); }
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

    @Test public void tornatoIlNativoBloccato_iFileSiPossonoTogliere() throws Exception {
        CountDownLatch avanti = new CountDownLatch(1);
        modello.blocchi.put(FRASE, avanti);
        motore = nuovo(utente());
        motore.prepara();
        motore.parla(FRASE, "a", true);
        finche("in JNI", () -> modello.chiesti.contains(FRASE));
        oraMs.set(Sintesi.Memoria.LIMITE_MS + 1);
        boolean[] tolta = {false};
        assertThrows("finché è dentro non si tocca niente", IllegalStateException.class,
            () -> memoria.elimina(() -> tolta[0] = true));
        assertFalse(tolta[0]);
        avanti.countDown();
        finche("rilasciata", () -> !modello.inMemoria);
        memoria.elimina(() -> tolta[0] = true);
        assertTrue(tolta[0]);
        assertTrue("la voce resta esclusa fino al riavvio", memoria.bloccata());
    }

    /** Uno swipe tra le app, un aggiornamento, la memoria finita o un riavvio non sono colpa
     *  della voce: prima bastavano due per escluderla per sempre. */
    @Test public void daAndroid11_contanoSoloICrashNativi() {
        int[][] innocue = {{1, 0}, {3, 0}, {4, 0}, {6, 0}, {10, 0}, {11, 0}, {13, 0}, {16, 0}, {2, 9}, {2, 15}};
        for (int[] m : innocue) {
            disco = 2; // uno vero in precedenza, più l'apertura in corso
            segno = 500;
            Sintesi.Crash c = processo(List.of(morte(m[0], m[1])));
            assertEquals("motivo " + m[0] + " stato " + m[1], 1, disco);
            assertEquals(0, segno);
            assertFalse(c.bloccata());
            assertTrue("quello vero resta", c.verifica());
        }
        for (int[] m : new int[][]{{5, 11}, {2, 11}, {2, 6}, {2, 7}}) {
            disco = 2;
            segno = 500;
            assertTrue("motivo " + m[0] + " stato " + m[1], processo(List.of(morte(m[0], m[1]))).bloccata());
            assertEquals(2, disco);
            assertEquals("giudicata una volta sola", 0, segno);
            assertTrue(processo(List.of()).bloccata());
        }
    }

    @Test public void laMorteDaGiudicareELaPrimaDopoIlSegno() {
        disco = 1;
        segno = 500;
        processo(List.of(new Sintesi.Crash.Morte(400, 5, 11)));      // di un processo di prima
        assertEquals("un crash vecchio non c'entra, e senza notizie non si accusa", 0, disco);
        disco = 1;
        segno = 500;
        processo(List.of(new Sintesi.Crash.Morte(900, 5, 11), new Sintesi.Crash.Morte(600, 10, 0)));
        assertEquals("chi aveva il segno è stato chiuso dall'utente", 0, disco);
        disco = 1;
        segno = 0;                        // conteggio lasciato da una versione senza l'ora
        processo(List.of());
        assertEquals(1, disco);
    }

    @Test public void sottoAndroid11_contaSoloChiMuoreAprendoOAllaPrimaFrase() throws Exception {
        vecchio = true;
        disco = 1;
        Sintesi s = utente();
        s.carica();
        assertTrue("morire aprendo conta", riavvio().bloccata());
        s.genera(FRASE, 4, 5);
        assertFalse("uscita la prima frase, chiudere l'app non è un crash", riavvio().bloccata());
        assertFalse(riavvio().verifica());
        assertEquals(0, segno);
        s.genera(FRASE, 4, 5);
        s.libera();
        assertEquals(0, disco);
    }
}
