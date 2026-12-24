package com.mauriziosavio.lettore;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** La Regia vera sopra i due motori: quello neurale (vero, col modello finto) e quello di
 *  sistema (finto). L'orologio e l'altoparlante vanno avanti insieme. */
public class RegiaNeuraleTest extends BancoNeurale {
    private OrologioFinto orologio;
    private MotoreFinto sistema;
    private MotoreDoppio doppio;
    private CasaFinta casa;
    private Regia regia;
    private int scelta = 4;
    private final List<String> frasi = new ArrayList<>();

    @Before public void montaRegia() {
        orologio = new OrologioFinto();
        ora = orologio::adesso;
        sistema = new MotoreFinto(orologio);
        casa = new CasaFinta();
        doppio = new MotoreDoppio(sistema, motore, () -> scelta, motore::voce);
        regia = new Regia(doppio, orologio, casa);
        casa.regia = regia;
        for (int i = 0; i < 40; i++) frasi.add("Frase " + (char) ('a' + i % 26) + i / 26 + " del libro, letta piano.");
    }

    private void leggi(int da) {
        int[] pause = new int[frasi.size()];
        Arrays.fill(pause, 300);
        regia.carica(frasi, pause, da, 1f);
        regia.avviaNuovo();
    }

    private void passa(long ms) {
        for (long f = 0; f < ms; f += 50) {
            Altoparlante a = uscita();
            if (a != null && !a.chiuso) { a.suona(HZ / 20); assesta(); }
            smaltisci();
            orologio.avanza(50);
            smaltisci();
        }
    }

    private void parte() { finche("la voce esce", () -> uscita() != null && uscita().scritti >= HZ); }

    @Test public void leggeInOrdineESempreConAnticipo() {
        leggi(0);
        parte();
        assertEquals(0, regia.pos());
        passa(10_000);
        assertTrue("frase " + regia.pos(), regia.pos() >= 3 && regia.pos() <= 6);
        assertTrue(regia.suona());
        assertTrue(modello.chiesti.size() > regia.pos() + 2);
        assertTrue(casa.quanti("parola:") > 10);
        assertEquals(0, casa.quanti("voceko"));
        assertTrue(sistema.sentiti.isEmpty());
        assertEquals("il motore di sistema non si tiene legato", 0, sistema.preparazioni);
    }

    @Test public void guastoAMetaLibro_continuaLaVoceDiSistemaDallaStessaFrase() {
        modello.guasti.put(frasi.get(2), new RuntimeException("rotto"));
        leggi(0);
        parte();
        passa(12_000);
        assertEquals(1, casa.quanti("voceko:2:true"));
        assertTrue(regia.suona());
        assertFalse(doppio.neurale());
        assertEquals("riparte da quella non detta", frasi.get(2), sistema.testiSentiti().get(0));
        assertTrue(regia.pos() > 2);
        assertEquals("in pausa non ci è mai andata", 0, casa.quanti("stato:2:false"));
        /* e per tutto questo play non si torna indietro */
        regia.salta(10, 0, true);
        passa(3000);
        assertFalse(doppio.neurale());
        /* al prossimo ▶ da fermi si ridà fiducia */
        regia.pausa();
        modello.guasti.clear();
        regia.salta(-1, 0, true);
        smaltisci();
        assertTrue(doppio.neurale());
    }

    @Test public void modelloCheNonSiCarica_nessunSilenzioConScrittoInLettura() {
        modello.guastoCarico = new UnsatisfiedLinkError("libsherpa-onnx-jni.so");
        leggi(5);
        finche("cede", () -> casa.ha("voceko:5:true"));
        passa(2000);
        assertTrue(regia.suona());
        assertEquals(frasi.get(5), sistema.testiSentiti().get(0));
    }

    @Test public void nemmenoLaVoceDiSistema_pausaConAvviso() {
        modello.guastoCarico = new OutOfMemoryError();
        sistema.nascePronto = false;
        leggi(0);
        finche("cede", () -> casa.quanti("voceko") == 1);
        passa(60_000);
        assertFalse(regia.suona());
        assertEquals(1, casa.quanti("errore:motore"));
    }

    @Test public void sintesiCheNonTorna_ilCaneDaGuardiaCede() {
        for (String f : frasi) modello.blocchi.put(f, new java.util.concurrent.CountDownLatch(1));
        leggi(0);
        for (int i = 0; i < 1000 && doppio.neurale(); i++) { orologio.avanza(100); smaltisci(); }
        assertFalse("dopo due attese a vuoto si cambia voce", doppio.neurale());
        assertEquals(1, casa.quanti("voceko:0:true"));
        orologio.avanza(3000);
        assertEquals(frasi.get(0), sistema.testiSentiti().get(0));
    }

    @Test public void cambioVoceALetturaInCorso_neiDueVersi() {
        leggi(0);
        parte();
        passa(1000);
        scelta = -1; // l'utente sceglie quella di sistema, o toglie la voce del Lettore
        regia.voceCambiata();
        assertTrue(uscite.get(0).silenzio());
        passa(2000);
        assertEquals(frasi.get(0), sistema.testiSentiti().get(0));
        assertTrue(regia.suona());
        finche("il modello se ne va", () -> !modello.inMemoria);
        scelta = 6;
        int pos = regia.pos();
        regia.voceCambiata();
        assertFalse(sistema.creato());
        finche("riparte", () -> uscita() != uscite.get(0) && uscita().scritti >= HZ);
        passa(500);
        assertEquals(pos, regia.pos());
        assertEquals(6, motore.voce());
        assertTrue(regia.suona());
    }

    @Test public void pausaEVelocita_laPosizioneNonSiMuove() {
        leggi(3);
        parte();
        passa(500);
        regia.pausa();
        assertTrue(uscita().silenzio());
        passa(3000);
        assertEquals(3, regia.pos());
        assertFalse(regia.suona());
        regia.salta(-1, 1.5f, true);
        parte();
        passa(300);
        assertEquals(3, regia.pos());
        int prima = regia.pos();
        for (int i = 0; i < 10; i++) regia.spostati(1); // ⏭⏭⏭
        assertEquals(prima + 10, regia.pos());
        finche("arriva", () -> uscita().scritti >= HZ);
        passa(300);
        assertEquals(prima + 10, regia.pos());
    }

    @Test public void finoInFondoAlLibro() {
        leggi(37);
        parte();
        for (int i = 0; i < 40 && regia.suona(); i++) passa(500);
        assertFalse(regia.suona());
        assertEquals(1, casa.libriFiniti);
        assertTrue(casa.ha("fine:-1:false"));
    }

    @Test public void notizieInRitardoDalMotoreARiposo_nonContano() {
        leggi(0);
        smaltisci();
        parte();
        passa(500);
        sistema.ascolta(null); // com'è già: è a riposo
        scelta = -1;
        regia.voceCambiata();
        scelta = 4;
        regia.voceCambiata(); // prima che quello di sistema sia pronto
        orologio.avanza(100);
        assertTrue(doppio.neurale());
        assertTrue(sistema.sentiti.isEmpty());
        assertTrue(regia.suona());
    }

    @Test public void laRiservaDelLettoreEUnaClassicaAncheATtsFreddo() {
        sistema.generativa = true;
        modello.guastoCarico = new UnsatisfiedLinkError();
        leggi(0);
        finche("ripiego", () -> !doppio.neurale());
        orologio.avanza(2000);
        assertFalse(sistema.sentiti.isEmpty());
        assertEquals("riserva", sistema.voce);
        assertFalse(doppio.delicata());
        assertEquals(4, scelta);
    }

    @Test public void unaVoceGiaBloccataUsaLaClassicaFinDalPrimoBrano() {
        scelta = MotoreDoppio.RISERVA;
        doppio.applicaVoce();
        sistema.generativa = true;
        leggi(0);
        orologio.avanza(2000);
        assertEquals("riserva", sistema.voce);
        assertEquals(frasi.get(0), sistema.testiSentiti().get(0));
        assertTrue(modello.chiesti.isEmpty());
    }
}
