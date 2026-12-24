package com.mauriziosavio.lettore;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;

/** I difetti della revisione 06 (regia e servizio), dove la JVM ci arriva. Il resto è in
 *  androidTest/ServizioVeroTest, sull'emulatore. */
public class SecondoGiroTest extends BancoDiProva {
    @Rule public TemporaryFolder cartella = new TemporaryFolder();

    /* ---- timer scaduto e focus promesso per dopo ---- */

    @Test public void n21_coiMinutiScadutiUnFocusPromessoNonFaRipartire() {
        leggi(Arrays.asList("Fra le case,", "dietro il ponte.", "Oltre."), 0);
        regia.timer(500);
        orologio.avanza(600); // scaduto: si sta finendo il periodo
        casa.focus = Regia.Casa.DOPO;
        regia.voceCambiata();
        assertFalse(regia.suona());
        assertFalse("il focus promesso va lasciato", regia.attesaFocus());
        assertTrue("il timer si può riproporre", casa.finito != null);
        assertEquals(1, casa.quanti("timer:"));
        casa.focus = Regia.Casa.CONCESSO;
        int sentiti = motore.sentiti.size();
        regia.focusTornato();
        orologio.avanza(60 * 60_000);
        assertFalse(regia.suona());
        assertEquals(sentiti, motore.sentiti.size());
    }

    /* ---- il timer che sopravvive al servizio ---- */

    @Test public void n19_siConservaSoloQuelloNonScaduto() {
        long ora = orologio.adesso();
        Regole.Timer t = Regole.Timer.fra(45 * 60_000L, ora);
        assertEquals(t, t.daTenere(ora + 60_000));
        assertEquals(Regole.Timer.SPENTO, t.daTenere(ora + 45 * 60_000L));
        assertEquals(Regole.Timer.CAPITOLO, Regole.Timer.CAPITOLO.daTenere(ora));
        assertEquals(Regole.Timer.SPENTO, Regole.Timer.SPENTO.daTenere(ora));
    }

    @Test public void n20_siRimetteInPariSoloQuandoLoDiceLaPagina() {
        long ora = orologio.adesso(), m = 60_000;
        assertEquals("35 minuti scelti adesso, con 45 in corso", 35, Regole.Timer.richiesta(35 * m, 0, ora).minuti(), 0);
        Regole.Timer t = Regole.Timer.richiesta(35 * m, 45 * m, ora); // arrivato quando vuole il ponte
        assertEquals(45, t.minuti(), 0);
        assertEquals(35 * m, t.resto(ora));
    }

    /* ---- ogni comando accettato ha la sua risposta ---- */

    @Test public void n8_ancheLaSolaVelocitaDaFermoHaIlSuoStato() {
        leggi(frasi(5), 2);
        regia.pausa();
        int prima = casa.quanti("stato:2:false");
        regia.salta(-1, 1.5f, false);
        assertEquals(1.5f, regia.rate(), 0);
        assertEquals(prima + 1, casa.quanti("stato:2:false"));
    }

    /* ---- libro finito consegnato in pausa ---- */

    @Test public void n8_unLibroFinitoConsegnatoInPausaRestaDoveLoSiEMesso() {
        List<String> f = frasi(5);
        int[] pause = new int[5];
        regia.consegna(f, pause, 4, 1f, true, false);
        assertEquals(4, regia.pos());
        assertTrue("resta finito: il prossimo ▶ ricomincia", regia.finito());
        regia.riprendi(-1, 0);
        assertEquals(0, regia.pos());
        regia.pausa();
        regia.consegna(f, pause, 4, 1f, true, true);
        assertEquals("chi vuole ascoltare ricomincia subito", 0, regia.pos());
    }

    @Test public void n8_unaFraseSceltaConUnSaltoNonVieneSostituita() {
        assertTrue(Regole.finitoLi(99, true, true, 99, false));
        assertFalse(Regole.finitoLi(99, true, true, 99, true));
        assertFalse(Regole.finitoLi(40, true, true, 99, false));
        assertFalse(Regole.finitoLi(99, false, true, 99, false));
        assertFalse(Regole.finitoLi(99, true, false, 99, false));
    }

    /* ---- fine del capitolo detta dalla pagina ---- */

    private void finoAllaFineDelCapitolo(int[] inizi, int[] fini, int da, int attesa) {
        monta();
        int[] pause = new int[10];
        Arrays.fill(pause, PAUSA);
        regia.carica(frasi(10), pause, da, 1f);
        regia.capitoli(inizi, fini);
        regia.avviaNuovo();
        regia.timerCapitolo();
        orologio.avanza(120_000);
        assertFalse(regia.suona());
        assertEquals(attesa, regia.pos());
        assertEquals(1, casa.quanti("timercapitolo:" + attesa));
    }

    @Test public void n17_etichettaSottotitoloETestoSonoUnCapitoloSolo() {
        // 0 «Capitolo primo», 1 sottotitolo, 2-4 testo; 5 il capitolo dopo
        finoAllaFineDelCapitolo(new int[]{0, 2, 5}, new int[]{4, 4, 9}, 0, 5);
    }

    @Test public void n17_ilFrontespizioNonEUnCapitolo() {
        finoAllaFineDelCapitolo(new int[]{0, 2, 6}, new int[]{-1, 5, 9}, 0, 6);
    }

    @Test public void n17_senzaFValeLaRegolaDiPrima() {
        finoAllaFineDelCapitolo(new int[]{0, 2, 5}, null, 0, 2);
        finoAllaFineDelCapitolo(new int[]{0, 2, 5}, new int[]{-1, -1, -1}, 0, 2);
    }

    /* ---- voce nuova, tentativi nuovi ---- */

    @Test public void vociNuoveNonEreditanoIRifiutiEIMotoriRicreati() {
        motore.parlaAccetta = false;
        leggi(frasi(3), 0);
        orologio.avanza(8_000); // due motori già ricreati: quello dopo sarebbe la resa
        assertTrue(regia.suona());
        regia.voceCambiata();
        orologio.avanza(6_000);
        assertTrue("la voce nuova ha i suoi tentativi", regia.suona());
        motore.parlaAccetta = true;
        orologio.avanza(2_000);
        assertEquals(0, casa.quanti("errore"));
        assertFalse(motore.sentiti.isEmpty());
    }

    @Test public void vociNuoveNonEreditanoLePreparazioniFallite() {
        motore.nascePronto = false;
        leggi(frasi(3), 0);
        orologio.avanza(21_000); // quattro preparazioni fallite su sei
        assertTrue(regia.suona());
        regia.voceCambiata();
        orologio.avanza(21_000);
        assertTrue(regia.suona());
        assertEquals(0, casa.quanti("errore"));
        orologio.avanza(120_000);
        assertFalse("ma i tentativi restano contati", regia.suona());
        assertEquals(1, casa.quanti("errore:motore"));
    }

    @Test public void vociNuoveNonEreditanoITentativiMutiDellaPrima() {
        List<String> f = frasi(4);
        motore.copione = t -> t.equals(f.get(1)) ? MotoreFinto.Sorte.MUTA : MotoreFinto.Sorte.NORMALE;
        leggi(f, 1);
        for (int k = 0; k < 600 && java.util.Collections.frequency(motore.consegnati, f.get(1)) < 3; k++)
            orologio.avanza(100);
        int prima = java.util.Collections.frequency(motore.consegnati, f.get(1));
        regia.voceCambiata();
        orologio.avanza(120_000);
        assertEquals("la voce nuova ha i suoi tre tentativi, e la classica i suoi",
            prima + 6, java.util.Collections.frequency(motore.consegnati, f.get(1)));
        assertEquals(1, casa.quanti("errore:muto"));
        assertEquals(1, regia.pos());
    }

    /* ---- file arrivato a metà, copie abbandonate ---- */

    @Test public void n13_unFileArrivatoAMetaHaIlSuoMotivo() {
        IOException e = assertThrows(IOException.class, () -> NomeFile.copia(
            new ByteArrayInputStream(new byte[7]), new ByteArrayOutputStream(), 100, 10, () -> false));
        assertEquals("incompleto", NomeFile.motivo(e));
        assertEquals("grande", NomeFile.motivo(new NomeFile.TroppoGrande()));
        assertEquals("lettura", NomeFile.motivo(new IOException("copia interrotta")));
    }

    @Test public void leCopieAbbandonateNonSiAccumulano() throws Exception {
        File dir = cartella.getRoot();
        File vecchia = NomeFile.nuovaCopia(dir), recente = NomeFile.nuovaCopia(dir), altro = cartella.newFile("libro.json");
        long ora = System.currentTimeMillis();
        assertTrue(vecchia.setLastModified(ora - 25 * 60 * 60_000L));
        assertTrue(recente.setLastModified(ora - 60 * 60_000L));
        assertTrue(altro.setLastModified(ora - 25 * 60 * 60_000L));
        File nuova = NomeFile.nuovaCopia(dir);
        assertFalse(vecchia.exists());
        assertTrue("può avere ancora il selettore aperto", recente.exists());
        assertTrue(altro.exists());
        assertTrue(nuova.exists());
    }
}
