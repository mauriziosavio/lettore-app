package com.mauriziosavio.lettore;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Random;

/** Il timer: minuti e «Fine del capitolo». Mai una parola tagliata, e il segnalibro sulla
 *  prima frase non ancora sentita. */
public class TimerTest extends BancoDiProva {
    private static final int[] CAPITOLI = {0, 5, 10, 15};

    private void leggiCapitoli(List<String> f, int da) {
        int[] pause = new int[f.size()];
        Arrays.fill(pause, PAUSA);
        regia.carica(f, pause, da, 1f);
        regia.capitoli(CAPITOLI);
        regia.avviaNuovo();
    }

    private void fermoSu(int pos, String evento) {
        assertFalse(regia.suona());
        assertEquals(pos, regia.pos());
        assertEquals(pos, casa.segnalibro);
        int n = casa.eventi.size();
        assertEquals(evento + ":" + pos + ":false", casa.eventi.get(n - 2)); // prima il perché, poi lo stato
        assertEquals("stato:" + pos + ":false", casa.eventi.get(n - 1));
    }

    @Test public void n19_f16_accesoNelSilenzioDiFineCapitolo() {
        for (boolean silenzi : new boolean[]{true, false}) {
            monta();
            motore.accettaSilenzi = silenzi;
            List<String> f = frasi(20);
            leggiCapitoli(f, 4);
            orologio.avanza(51 + durata(f.get(4)) + PAUSA / 2);
            regia.timerCapitolo();
            fermoSu(5, "timercapitolo");
            orologio.avanza(60_000);
            assertEquals(f.subList(4, 5), motore.testiSentiti());
        }
    }

    @Test public void f17_titoloEUnaFraseFannoUnCapitolo() {
        leggi(frasi(8), 0);
        regia.capitoli(new int[]{0, 1, 3, 5});
        regia.timerCapitolo();
        orologio.avanza(60_000);
        fermoSu(3, "timercapitolo");
        assertEquals(3, motore.sentiti.size());
    }

    @Test public void n20_ilSegnalibroNonAnnunciaAudioMaiUscito() {
        leggi(frasi(5), 1);
        regia.timer(500);
        orologio.avanza(60_000);
        fermoSu(2, "timer");
        assertFalse(casa.ha("pos:2:true"));
    }

    @Test public void n21_cambioVoceMentreSiFinisceIlPeriodo() {
        leggi(Arrays.asList("Fra le case,", "dietro il ponte.", "Oltre."), 0);
        regia.timer(500);
        orologio.avanza(600);
        regia.voceCambiata();
        orologio.avanza(60_000);
        fermoSu(2, "timer");
        assertFalse(motore.testiSentiti().contains("Oltre."));
    }

    @Test public void f19_f20_primaDelServizioRestaLaDurataScelta() {
        Regole.Timer t = Regole.Timer.fra(45 * 60_000L, orologio.adesso());
        orologio.avanza(44 * 60_000L);
        assertEquals(60_000, t.resto(orologio.adesso()));
        assertEquals(45, t.minuti(), 0);
        regia.impostaTimer(t);
        assertEquals(60_000, regia.timerResto());
        leggi(frasi(50), 0);
        orologio.avanza(61_000);
        assertTrue(casa.finito == null); // finisce la frase prima di offrire il timer
        orologio.avanza(5_000);
        assertEquals(45, casa.finito.minuti(), 0);
        assertFalse(casa.finito.capitolo);
        assertEquals(0, regia.timer().minuti(), 0);
    }

    @Test public void f19_f20_capitoloInAttesaEScadenzaSenzaLettura() {
        Regole.Timer t = Regole.Timer.fra(500, orologio.adesso());
        orologio.avanza(1_000);
        regia.impostaTimer(t);
        assertEquals(0, regia.timerResto());
        assertTrue(casa.finito == null);
        regia.impostaTimer(Regole.Timer.CAPITOLO);
        assertTrue(regia.timer().capitolo);
        assertEquals(0, regia.timer().minuti(), 0);
        leggiCapitoli(frasi(10), 4);
        orologio.avanza(10_000);
        assertTrue(casa.finito.capitolo);
        assertEquals(0, casa.finito.minuti(), 0);
        fermoSu(5, "timercapitolo");
    }

    @Test public void f20_iMinutiRimandatiAlPlayNonCambianoLaProposta() {
        long ora = orologio.adesso();
        Regole.Timer t = Regole.Timer.fra(45 * 60_000L, ora);
        ora += 10 * 60_000 + 2_500;
        Regole.Timer ripetuto = Regole.Timer.richiesta(34 * 60_000 + 57_000, 45 * 60_000, ora);
        assertEquals(45, ripetuto.minuti(), 0);
        assertEquals(34 * 60_000 + 57_000, ripetuto.resto(ora));
        assertEquals(30, Regole.Timer.richiesta(30 * 60_000, 0, ora).minuti(), 0);
        assertEquals(0.5, Regole.Timer.richiesta(30_000, 0, ora).minuti(), 0);
        assertEquals(0, Regole.Timer.richiesta(0, 0, ora).minuti(), 0);
        assertEquals("finito il tempo non c'è niente da rimettere", 0, Regole.Timer.richiesta(0, 45 * 60_000, ora).minuti(), 0);
    }

    @Test public void f20_soloSpegnimentiNegliUltimiQuindiciMinuti() {
        long ora = orologio.adesso();
        assertFalse(Regole.Timer.recente(0, ora));
        assertFalse(Regole.Timer.recente(ora + 1, ora));
        assertTrue(Regole.Timer.recente(ora, ora));
        assertTrue(Regole.Timer.recente(ora - 899_999, ora));
        assertFalse(Regole.Timer.recente(ora - 900_000, ora));
        regia.timer(100);
        orologio.avanza(500);
        assertTrue(casa.finito == null);
    }

    /* ---- minuti ---- */

    @Test public void iMinutiFinisconoLaFraseCominciata() {
        List<String> f = frasi(10);
        leggi(f, 2);
        regia.timer(500); // scade a metà della prima frase
        orologio.avanza(1_000);
        assertTrue(regia.suona());
        assertEquals(0, regia.timerResto());
        orologio.avanza(60_000);
        assertEquals(f.subList(2, 3), motore.testiSentiti());
        fermoSu(3, "timer");
        regia.salta(-1, 0, true); // ▶: si va avanti, e il timer non c'è più
        orologio.avanza(120_000);
        assertEquals(f.subList(2, 10), motore.testiSentiti());
    }

    @Test public void iMinutiFinisconoTuttoIlPeriodoSpezzato() {
        List<String> f = Arrays.asList("Una frase lunghissima, divisa in pezzi,", "che continua ancora qui senza fermarsi,",
            "e finisce solo «adesso».", "Un'altra frase.", "Fine.");
        leggi(f, 0);
        regia.timer(500);
        orologio.avanza(60_000);
        assertEquals(f.subList(0, 3), motore.testiSentiti());
        fermoSu(3, "timer");
    }

    @Test public void unPeriodoSenzaFineNonTieneSvegliTuttaLaNotte() {
        String[] pezzi = new String[30];
        Arrays.fill(pezzi, "un elenco di cose senza nessun punto,");
        leggi(Arrays.asList(pezzi), 0);
        regia.timer(500);
        orologio.avanza(120_000);
        assertEquals(4, motore.sentiti.size());
        fermoSu(4, "timer");
    }

    @Test public void iMinutiConUnMotoreCheNonDiceQuandoComincia() {
        motore.diceInizio = false;
        List<String> f = frasi(6);
        leggi(f, 0);
        regia.timer(500);
        orologio.avanza(60_000);
        assertEquals(f.subList(0, 1), motore.testiSentiti());
        fermoSu(1, "timer");
    }

    @Test public void iMinutiNelSilenzioNonFannoRidireLaFrase() {
        List<String> f = frasi(6);
        leggi(f, 0);
        regia.timer(51 + durata(f.get(0)) + 50);
        orologio.avanza(60_000);
        assertEquals(1, motore.sentiti.size());
        fermoSu(1, "timer");
    }

    @Test public void iMinutiSullUltimaFraseFinisconoIlLibro() {
        leggi(frasi(3), 2);
        regia.timer(500);
        orologio.avanza(60_000);
        assertTrue(casa.ha("fine:-1:false"));
        assertEquals(0, casa.quanti("timer"));
    }

    @Test public void telefonataMentreSiFinivaLaFrase() {
        leggi(frasi(6), 0);
        regia.timer(500);
        orologio.avanza(800);
        regia.focusSospeso();
        fermoSu(0, "timer");
        regia.focusTornato();
        orologio.avanza(60_000);
        assertFalse(regia.suona()); // dopo la telefonata non riparte: era ora di dormire
    }

    @Test public void pausaMentreSiFinivaLaFrasePoiPlayNonSiFermaPiu() {
        List<String> f = frasi(6);
        leggi(f, 0);
        regia.timer(500);
        orologio.avanza(800);
        regia.pausa();
        regia.salta(-1, 0, true);
        orologio.avanza(120_000);
        assertTrue(casa.ha("fine:-1:false"));
    }

    @Test public void vocePiantataMentreSiFinivaLaFrase() {
        motore.copione = t -> MotoreFinto.Sorte.BLOCCATA;
        leggi(frasi(6), 0);
        regia.timer(500);
        orologio.avanza(120_000);
        fermoSu(0, "timer");
        assertEquals(1, motore.sentiti.size()); // non ricomincia da capo in piena notte
    }

    /* ---- fine del capitolo ---- */

    @Test public void siFermaDopoLUltimaFraseDelCapitolo() {
        List<String> f = frasi(20);
        leggiCapitoli(f, 6);
        regia.timerCapitolo();
        orologio.avanza(300_000);
        assertEquals(f.subList(6, 10), motore.testiSentiti());
        assertFalse("il capitolo dopo non va nemmeno preparato", motore.consegnati.contains(f.get(10)));
        fermoSu(10, "timercapitolo");
        assertFalse(regia.fineCapitolo());
    }

    @Test public void accesoSullUltimaFraseConIlSeguitoGiaPronto() {
        List<String> f = frasi(20);
        leggiCapitoli(f, 4);
        orologio.avanza(1_000);
        assertTrue(motore.consegnati.contains(f.get(6)));
        regia.timerCapitolo();
        orologio.avanza(60_000);
        assertEquals(f.subList(4, 5), motore.testiSentiti());
        fermoSu(5, "timercapitolo");
    }

    @Test public void saltandoAUnAltroCapitoloValeLaFineDiQuello() {
        List<String> f = frasi(20);
        leggiCapitoli(f, 1);
        regia.timerCapitolo();
        orologio.avanza(1_000);
        regia.salta(12, 0, true);
        orologio.avanza(300_000);
        assertEquals(f.subList(12, 15), motore.testiSentiti().subList(1, 4));
        fermoSu(15, "timercapitolo");
    }

    @Test public void restaAccesoDopoPausaTelefonataECambioDiVoce() {
        List<String> f = frasi(20);
        leggiCapitoli(f, 6);
        regia.timerCapitolo();
        orologio.avanza(1_000);
        regia.pausa();
        regia.salta(-1, 0, true);
        orologio.avanza(1_000);
        regia.focusSospeso();
        orologio.avanza(20 * 60_000);
        regia.focusTornato();
        orologio.avanza(1_000);
        regia.voceCambiata();
        orologio.avanza(300_000);
        fermoSu(10, "timercapitolo");
    }

    @Test public void spentoAllUltimoMomentoSiVaAvanti() {
        List<String> f = frasi(20);
        leggiCapitoli(f, 8);
        regia.timerCapitolo();
        orologio.avanza(51 + durata(f.get(8)) + PAUSA + 1_000); // si sente la 9, l'ultima del capitolo
        assertEquals(9, regia.pos());
        regia.timer(0);
        orologio.avanza(300_000);
        assertEquals(f.subList(8, 20), motore.testiSentiti());
    }

    @Test public void lUltimoCapitoloFinisceColLibro() {
        leggiCapitoli(frasi(20), 17);
        regia.timerCapitolo();
        orologio.avanza(300_000);
        assertTrue(casa.ha("fine:-1:false"));
        assertFalse(regia.fineCapitolo());
        assertEquals(0, casa.quanti("timer"));
    }

    @Test public void iMinutiSostituisconoIlCapitoloEViceversa() {
        List<String> f = frasi(20);
        leggiCapitoli(f, 1);
        regia.timerCapitolo();
        regia.timer(60 * 60_000);
        assertFalse(regia.fineCapitolo());
        regia.timerCapitolo();
        assertEquals(0, regia.timerResto());
        regia.timer(500);
        orologio.avanza(60_000);
        fermoSu(2, "timer");
    }

    @Test public void unSegnoMutoAFineCapitoloNonFaPassareOltre() {
        List<String> f = frasi(20);
        f.set(9, "* * *");
        motore.copione = t -> t.equals("* * *") ? MotoreFinto.Sorte.MUTA : MotoreFinto.Sorte.NORMALE;
        leggiCapitoli(f, 8);
        regia.timerCapitolo();
        orologio.avanza(300_000);
        fermoSu(10, "timercapitolo");
    }

    @Test public void conMotoriDiOgniCarattereSiFermaSempreLi() {
        Random caso = new Random(7);
        for (int giro = 0; giro < 2_000; giro++) {
            monta();
            final Random r = new Random(caso.nextLong());
            motore.diceInizio = r.nextInt(4) > 0;
            motore.diceParole = r.nextBoolean();
            motore.accettaSilenzi = r.nextInt(4) > 0;
            motore.silenziVeri = r.nextInt(4) > 0;
            motore.fineDoppia = r.nextBoolean();
            motore.consegnaAncheDopoFerma = r.nextBoolean();
            if (motore.diceInizio && motore.accettaSilenzi) // qualche avviso di fine si perde
                motore.copione = t -> r.nextInt(6) == 0 ? MotoreFinto.Sorte.SENZA_FINE : MotoreFinto.Sorte.NORMALE;
            List<String> f = frasi(20);
            int da = r.nextInt(14);
            leggiCapitoli(f, da);
            orologio.avanza(r.nextInt(3_000));
            int fine = (regia.pos() / 5 + 1) * 5;
            regia.timerCapitolo(); // nel silenzio finale può già avere spostato il segno
            orologio.avanza(600_000);
            String dove = "giro " + giro;
            if (fine == 20) { assertTrue(dove, casa.ha("fine:-1:false")); continue; }
            assertFalse(dove, regia.suona());
            assertEquals(dove, fine, regia.pos());
            assertTrue(dove, motore.testiSentiti().containsAll(f.subList(da, fine)));
            assertFalse(dove, motore.testiSentiti().contains(f.get(fine)));
            assertEquals(dove, 1, casa.quanti("timercapitolo"));
        }
    }

    /* ---- le regole ---- */

    @Test public void unaParteSubitoSeguitaDalCapitoloNonEUnaFine() {
        int[] c = {0, 1, 9, 10};
        assertFalse(Regole.fineCapitolo(c, 0));
        assertTrue(Regole.fineCapitolo(c, 8));
        assertFalse(Regole.fineCapitolo(c, 9));
        assertFalse(Regole.fineCapitolo(c, 5));
        assertFalse(Regole.fineCapitolo(new int[0], 5));
        assertTrue(Regole.fineCapitolo(new int[]{4}, 3)); // la dedica prima del primo capitolo
    }

    @Test public void qualiFrasiChiudonoUnPeriodo() {
        for (String s : new String[]{"Ecco.", "«Vieni?»", "Mario disse:", "E poi… ", "(davvero!)", "“Sì.”"})
            assertTrue(s, Regole.chiudePeriodo(s, 100));
        for (String s : new String[]{"Ma se,", "e allora", "«Vieni», ", ""}) assertFalse(s, Regole.chiudePeriodo(s, 100));
        assertTrue(Regole.chiudePeriodo("Capitolo tre", 950));
    }

    /* ---- le fermate dette dalla pagina (play con "fini") ---- */

    @Test public void v7_siFermaAllaFineDellaProsaPrimaDelPrimoCapitolo() {
        List<String> f = frasi(12);
        leggi(f, 0);
        /* prosa senza titolo (0..2), poi il capitolo 1 (3..11): per la regola del nativo la prosa
           non è un capitolo, e il timer si leggerebbe anche tutto il primo */
        regia.capitoli(new int[]{3}, new int[]{11});
        regia.fermate(new int[]{2, 11});
        regia.timerCapitolo();
        orologio.avanza(60_000);
        fermoSu(3, "timercapitolo");
        assertEquals(f.subList(0, 3), motore.testiSentiti());
    }

    @Test public void v7_conLeFermateNonContanoNeFNeLaRegolaPropria() {
        leggi(frasi(12), 0);
        regia.capitoli(new int[]{0, 4}, new int[]{3, 11});
        regia.fermate(new int[]{6});
        regia.timerCapitolo();
        orologio.avanza(60_000);
        fermoSu(7, "timercapitolo");
        /* un elenco vuoto vuol dire «da nessuna parte»; il libro dopo torna alle regole di prima */
        monta();
        leggi(frasi(12), 0);
        regia.capitoli(new int[]{0, 4}, new int[]{3, 11});
        regia.fermate(new int[0]);
        regia.timerCapitolo();
        orologio.avanza(60_000);
        assertTrue(regia.finito());
        monta();
        leggiCapitoli(frasi(12), 0);
        regia.timerCapitolo();
        orologio.avanza(60_000);
        fermoSu(5, "timercapitolo");
    }

    /* ---- lo stop disdice il timer e lo dice ---- */

    @Test public void v6_loStopAvvisaCheIlTimerEDisdetto() {
        for (boolean capitolo : new boolean[]{false, true}) {
            monta();
            leggi(frasi(20), 0);
            if (capitolo) regia.timerCapitolo();
            else regia.timer(60 * 60_000L);
            orologio.avanza(500);
            regia.disdiciTimer();
            regia.pausa();
            assertEquals(1, casa.quanti("annullato"));
            assertEquals(Regole.Timer.SPENTO, regia.timer());
            regia.disdiciTimer(); // senza timer non c'è niente da dire
            assertEquals(1, casa.quanti("annullato"));
        }
    }

    @Test public void v6_ancheSeSiStavaSoloFinendoLaFrase() {
        leggi(frasi(20), 0);
        regia.timer(1_000);
        orologio.avanza(1_500); // scaduto a metà frase: la sta finendo
        assertTrue(regia.suona());
        regia.disdiciTimer();
        regia.pausa();
        assertEquals(1, casa.quanti("annullato"));
    }

}
