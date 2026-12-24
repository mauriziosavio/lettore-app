package com.mauriziosavio.lettore;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.List;

/** Il comportamento di fondo della lettura: avanzare, fermarsi, saltare, riprovare. */
public class RegiaTest extends BancoDiProva {

    @Test public void n3_libroVuotoNonApreUnaSessioneMuta() {
        leggi(frasi(0), 0);
        assertFalse(regia.haLibro());
        assertFalse(regia.suona());
        assertFalse(casa.statAperta);
        assertTrue(casa.mosse.isEmpty());
    }

    @Test public void n3_seIlSegnoSuperaLaFineSiLeggeLUltimaFrase() {
        List<String> f = frasi(3);
        leggi(f, Integer.MAX_VALUE);
        assertEquals(2, casa.segnalibro);
        orologio.avanza(60_000);
        assertEquals(f.subList(2, 3), motore.testiSentiti());
        assertTrue(regia.finito());
    }

    @Test public void f8_ilSaltoDaFermoConfermaSubitoLaNuovaPosizione() {
        leggi(frasi(6), 1);
        regia.pausa();
        regia.salta(4, 0, false);
        assertEquals("stato:4:false", casa.eventi.get(casa.eventi.size() - 1));
        assertEquals(4, casa.segnalibro);
        assertFalse(regia.suona());
    }

    @Test public void n14_ottoOreSenzaCambiarePagina() {
        leggi(frasi(12_000), 0);
        orologio.avanza(8 * 3_600_000L);
        assertTrue(regia.suona());
        assertTrue(casa.rinnovi >= 3);
        regia.pausa();
        int n = casa.rinnovi;
        orologio.avanza(8 * 3_600_000L);
        assertEquals(n, casa.rinnovi);
        regia.riprendi(-1, 0);
        assertTrue(casa.rinnovi > n);
        regia.chiudi();
        n = casa.rinnovi;
        orologio.avanza(8 * 3_600_000L);
        assertEquals(n, casa.rinnovi);
    }

    @Test public void leggeTuttoInOrdineEFinisce() {
        List<String> f = frasi(4);
        leggi(f, 0);
        orologio.avanza(60_000);
        assertEquals(f, motore.testiSentiti());
        assertEquals(1, casa.libriFiniti);
        assertFalse(regia.suona());
        assertEquals("fine:-1:false", casa.eventi.get(casa.eventi.size() - 1));
        assertFalse(casa.statAperta);
    }

    @Test public void pausaEferma() {
        leggi(frasi(4), 1);
        orologio.avanza(500);
        regia.pausa();
        int prima = motore.sentiti.size();
        orologio.avanza(60_000);
        assertEquals(prima, motore.sentiti.size());
        assertEquals(1, casa.segnalibro);
        assertFalse(regia.suona());
    }

    @Test public void saltoDuranteLaPausaTraDueFrasi() {
        List<String> f = frasi(6);
        leggi(f, 0);
        orologio.avanza(50 + 1 + f.get(0).length() * 70L + 100); // dentro il silenzio dopo la prima
        regia.salta(4, 0, true);
        orologio.avanza(60_000);
        assertEquals(Arrays.asList(f.get(0), f.get(4), f.get(5)), motore.testiSentiti());
    }

    @Test public void focusSospesoRiprendeMaNonDopoUnaPausaVoluta() {
        leggi(frasi(3), 0);
        orologio.avanza(500);
        regia.focusSospeso();
        assertFalse(regia.suona());
        regia.focusTornato();
        assertTrue(regia.suona());
        orologio.avanza(300);
        regia.focusSospeso();
        regia.pausa();
        regia.focusTornato();
        assertFalse(regia.suona());
    }

    @Test public void ilTimerFermaLaLettura() {
        leggi(frasi(50), 0);
        regia.timer(10_000);
        orologio.avanza(9_000);
        assertTrue(regia.suona());
        orologio.avanza(2_000);
        assertFalse(regia.suona());
    }

    @Test public void motoreMutoNonSfogliaIlLibro() {
        motore.copione = t -> MotoreFinto.Sorte.MUTA;
        leggi(frasi(20), 5);
        orologio.avanza(120_000);
        assertFalse(regia.suona());
        assertEquals("il segnalibro torna alla prima frase muta", 5, casa.segnalibro);
    }

    @Test public void unaSolaFraseMutaVieneSaltata() {
        List<String> f = frasi(4);
        motore.copione = t -> t.equals(f.get(1)) ? MotoreFinto.Sorte.MUTA : MotoreFinto.Sorte.NORMALE;
        leggi(f, 0);
        orologio.avanza(120_000);
        assertEquals(Arrays.asList(f.get(0), f.get(2), f.get(3)), motore.testiSentiti());
    }
}
