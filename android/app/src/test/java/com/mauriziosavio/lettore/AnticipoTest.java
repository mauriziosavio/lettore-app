package com.mauriziosavio.lettore;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** N16: la coda con anticipo e le sue corse. */
public class AnticipoTest extends BancoDiProva {

    /** Arriva a metà del silenzio dopo la prima frase. */
    private void finoAlSilenzio(List<String> f) {
        orologio.avanza(50 + 1 + durata(f.get(0)) + PAUSA / 2);
        assertEquals(1, motore.sentiti.size());
        assertTrue(regia.suona());
    }

    @Test public void ilSilenzioVeroEQuelloVoluto() {
        List<String> f = frasi(6);
        leggi(f, 0);
        orologio.avanza(60_000);
        for (int k = 0; k < 5; k++) assertEquals(PAUSA, motore.silenzioDopo(k));
    }

    /** Le pause arrivano dal JS per la velocità 1×: a voce più svelta si accorciano, ma mai
     *  sotto il 45%; a voce più lenta si allungano. Anche cambiando velocità a libro fermo. */
    @Test public void lePauseSeguonoLaVelocita() {
        float[] velocita = { 1f, 1.5f, 3f, 0.8f };
        long[] attese = { PAUSA, Math.round(PAUSA / 1.5f), Math.round(PAUSA * 0.45f), Math.round(PAUSA / 0.8f) };
        for (int k = 0; k < velocita.length; k++) {
            monta();
            leggi(frasi(6), 0);
            regia.pausa();
            regia.salta(-1, velocita[k], false);
            regia.salta(0, 0, true);
            orologio.avanza(60_000);
            assertEquals("a " + velocita[k], attese[k], motore.silenzioDopo(2), 1);
        }
    }

    @Test public void dueFrasiAvantiMaMaiDiPiu() {
        List<String> f = frasi(10);
        leggi(f, 0);
        orologio.avanza(100);
        assertEquals(f.subList(0, 3), motore.consegnati);
        orologio.avanza(durata(f.get(0)) + PAUSA);
        assertEquals(f.subList(0, 4), motore.consegnati);
    }

    @Test public void laPosizioneEQuellaCheSiSente() {
        List<String> f = frasi(4);
        leggi(f, 0);
        finoAlSilenzio(f);
        assertEquals("nel silenzio si è ancora sulla frase appena detta", 0, regia.pos());
        orologio.avanza(PAUSA);
        assertEquals(1, regia.pos());
        assertEquals(1, casa.segnalibro);
        assertEquals(1, casa.quanti("pos:1:true"));
    }

    @Test public void pausaTraFineEInizioSuccessivo() {
        List<String> f = frasi(4);
        leggi(f, 0);
        finoAlSilenzio(f);
        regia.pausa();
        orologio.avanza(60_000);
        assertEquals("la frase già in coda non parte", 1, motore.sentiti.size());
        assertEquals(0, casa.segnalibro);
        regia.salta(-1, 0, true);
        orologio.avanza(60_000);
        assertEquals(f, motore.testiSentiti().subList(1, 5));
    }

    @Test public void saltoDuranteIlSilenzio() {
        List<String> f = frasi(8);
        leggi(f, 0);
        finoAlSilenzio(f);
        regia.salta(5, 0, true);
        orologio.avanza(60_000);
        assertEquals(Arrays.asList(f.get(0), f.get(5), f.get(6), f.get(7)), motore.testiSentiti());
    }

    @Test public void cambioDiVelocitaRifaLaCoda() {
        List<String> f = frasi(4);
        leggi(f, 0);
        orologio.avanza(1_000);
        regia.salta(0, 2f, true);
        orologio.avanza(60_000);
        for (MotoreFinto.Brano b : motore.sentiti.subList(1, 5)) assertEquals(2f, b.velocita, 0);
        assertEquals(f, motore.testiSentiti().subList(1, 5));
    }

    @Test public void cambioDiVoceRifaLaCodaDallaFraseCheSiSente() {
        List<String> f = frasi(3);
        leggi(f, 0);
        orologio.avanza(1_000);
        regia.voceCambiata();
        orologio.avanza(60_000);
        assertEquals(Arrays.asList(f.get(0), f.get(0), f.get(1), f.get(2)), motore.testiSentiti());
    }

    @Test public void ilTimerNelSilenzioFermaTutto() {
        List<String> f = frasi(4);
        leggi(f, 0);
        regia.timer(51 + durata(f.get(0)) + 50);
        orologio.avanza(60_000);
        assertFalse(regia.suona());
        assertEquals(1, motore.sentiti.size());
    }

    @Test public void focusPersoNelSilenzioERipresa() {
        List<String> f = frasi(4);
        leggi(f, 0);
        finoAlSilenzio(f);
        regia.focusSospeso();
        orologio.avanza(30_000);
        assertEquals(1, motore.sentiti.size());
        regia.focusTornato();
        orologio.avanza(60_000);
        assertEquals(f.get(3), motore.testiSentiti().get(motore.sentiti.size() - 1));
        assertFalse(regia.suona());
    }

    @Test public void iCallbackDelGiroPrimaNonContano() {
        motore.consegnaAncheDopoFerma = true; // avvisi già in viaggio quando si salta
        List<String> f = frasi(20);
        leggi(f, 0);
        orologio.avanza(500);
        regia.salta(10, 0, true);
        orologio.avanza(durata(f.get(0))); // arriva la fine della frase 0
        assertEquals(10, regia.pos());
        regia.pausa();
        orologio.avanza(60_000);
        assertEquals(10, casa.segnalibro);
        assertFalse(regia.suona());
        assertEquals(0, casa.quanti("errore"));
    }

    @Test public void unSaltoMentreSiAspettaDiRiprovare() {
        List<String> f = frasi(8);
        motore.copione = t -> t.equals(f.get(0)) ? MotoreFinto.Sorte.ERRORE : MotoreFinto.Sorte.NORMALE;
        leggi(f, 0);
        orologio.avanza(100); // errore arrivato, nuova prova fra 700 ms
        regia.salta(5, 0, true);
        orologio.avanza(60_000);
        assertEquals("la prova in sospeso non riavvia la frase", f.subList(5, 8), motore.testiSentiti());
    }

    @Test public void avvisiInRitardoMentreSiAspettaDiRiprovare() {
        List<String> f = frasi(8);
        int[] volte = {0};
        motore.copione = t -> t.equals(f.get(0)) && volte[0]++ == 0
            ? MotoreFinto.Sorte.ERRORE : MotoreFinto.Sorte.NORMALE;
        List<String> viste = new ArrayList<>();
        leggi(f, 0);
        orologio.avanza(51);
        for (MotoreFinto.Brano b : motore.coda) viste.add(b.id);
        orologio.avanza(100);
        for (String id : viste) { regia.suInizio(id); regia.suFine(id); }
        assertEquals(0, regia.pos());
        orologio.avanza(60_000);
        assertEquals(f, motore.testiSentiti());
    }

    @Test public void fineEInizioDoppi() {
        motore.fineDoppia = true;
        List<String> f = frasi(5);
        leggi(f, 0);
        orologio.avanza(100);
        String id = "u" + motore.sentiti.get(0).id.substring(1);
        regia.suInizio(id);
        regia.suInizio(id);
        orologio.avanza(60_000);
        assertEquals(f, motore.testiSentiti());
        assertEquals(1, casa.quanti("fine"));
        for (int i = 1; i < 5; i++) assertEquals(1, casa.quanti("pos:" + i + ":"));
    }

    @Test public void unaFineMaiArrivataNonFermaLaLettura() {
        List<String> f = frasi(5);
        motore.copione = t -> t.equals(f.get(1)) ? MotoreFinto.Sorte.SENZA_FINE : MotoreFinto.Sorte.NORMALE;
        leggi(f, 0);
        orologio.avanza(60_000);
        assertEquals("l'inizio della frase dopo vale come fine", f, motore.testiSentiti());
        assertEquals(0, casa.quanti("errore"));
    }

    @Test public void unErroreInAnticipoNonTagliaLaFraseCheSiSente() {
        List<String> f = frasi(5);
        motore.copione = t -> t.equals(f.get(2)) && motore.voce.equals("scelta")
            ? MotoreFinto.Sorte.ERRORE : MotoreFinto.Sorte.NORMALE;
        leggi(f, 0);
        orologio.avanza(60_000);
        assertEquals(f, motore.testiSentiti());
        assertEquals(1, casa.quanti("voceko:2:true"));
    }

    @Test public void unaVoceCheDiventaMutaASorpresaTornaAllaPrimaFraseMuta() {
        List<String> f = frasi(12);
        motore.copione = t -> f.indexOf(t) >= 4 ? MotoreFinto.Sorte.MUTA : MotoreFinto.Sorte.NORMALE;
        leggi(f, 0);
        orologio.avanza(120_000);
        assertEquals(f.subList(0, 4), motore.testiSentiti());
        assertEquals(4, casa.segnalibro);
        assertTrue(casa.ha("errore:muto:false"));
    }

    @Test public void motoreMortoAMetaCodaRiparteDallaStessaFrase() {
        List<String> f = frasi(6);
        leggi(f, 0);
        orologio.avanza(51 + durata(f.get(0)) + PAUSA + 100);
        motore.ferma(); // il processo del motore è caduto: nessuno avviserà
        orologio.avanza(120_000);
        List<String> attese = new ArrayList<>(f.subList(0, 2));
        attese.addAll(f.subList(1, 6));
        assertEquals(attese, motore.testiSentiti());
    }

    @Test public void motoreMortoNelSilenzioRiparteDallaFraseDopo() {
        List<String> f = frasi(4);
        leggi(f, 0);
        finoAlSilenzio(f);
        motore.ferma();
        orologio.avanza(120_000);
        assertEquals(f, motore.testiSentiti());
    }

    /* ---- motori che si comportano male: una frase per volta ---- */

    @Test public void motoreCheNonDiceQuandoComincia() {
        motore.diceInizio = false;
        List<String> f = frasi(6);
        leggi(f, 0);
        orologio.avanza(60_000);
        assertEquals(f, motore.testiSentiti());
        for (int i = 1; i < 6; i++) assertEquals(1, casa.quanti("pos:" + i + ":"));
        assertTrue(Math.abs(motore.silenzioDopo(3) - PAUSA) < 20);
        assertEquals(0, casa.quanti("voceko"));
        assertEquals("smascherato alla prima frase, poi una per volta", 6 + 2, motore.consegnati.size());
    }

    @Test public void motoreSenzaSilenzi() {
        motore.accettaSilenzi = false;
        List<String> f = frasi(5);
        leggi(f, 0);
        orologio.avanza(60_000);
        assertEquals(f, motore.testiSentiti());
        assertTrue(Math.abs(motore.silenzioDopo(2) - PAUSA) < 20);
    }

    @Test public void motoreConSilenziFinti() {
        motore.silenziVeri = false;
        List<String> f = frasi(8);
        leggi(f, 0);
        orologio.avanza(60_000);
        assertEquals(f, motore.testiSentiti());
        assertTrue("dopo i primi le pause tornano vere", Math.abs(motore.silenzioDopo(5) - PAUSA) < 20);
    }

    @Test public void motoreConSilenziInErrore() {
        motore.silenziInErrore = true;
        List<String> f = frasi(5);
        leggi(f, 0);
        orologio.avanza(60_000);
        assertEquals(f, motore.testiSentiti());
        assertEquals(0, casa.quanti("voceko"));
    }

    @Test public void motoreCheAccettaUnSoloBranoPerVolta() {
        List<String> f = frasi(4);
        leggi(f, 0);
        orologio.avanza(60); // la prima parte, poi rifiuta il resto fino a metà
        motore.parlaAccetta = false;
        orologio.avanza(2 * (durata(f.get(0)) + PAUSA));
        motore.parlaAccetta = true;
        orologio.avanza(60_000);
        assertEquals(f, motore.testiSentiti());
    }
}
