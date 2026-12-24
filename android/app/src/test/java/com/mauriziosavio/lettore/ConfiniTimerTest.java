package com.mauriziosavio.lettore;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;

/** Le frasi dopo cui fermarsi arrivate col timer «Fine del capitolo» (timer({fini})). */
public class ConfiniTimerTest extends BancoDiProva {

    /** Come il servizio con un libro.json della 18.07.33: né fini né f. */
    private void caricaVecchio() {
        int[] pause = new int[10];
        Arrays.fill(pause, PAUSA);
        regia.carica(frasi(10), pause, 0, 1f);
        regia.capitoli(new int[0], null);
        regia.fermate(null);
    }

    private void finoAllaFine(int attesa) {
        orologio.avanza(120_000);
        assertFalse(regia.suona());
        assertEquals(attesa, regia.pos());
    }

    @Test public void unLibroRipresoDallaVersioneVecchiaSiFermaAiConfiniDelTimer() {
        caricaVecchio();
        regia.confini(new int[]{2, 9});
        regia.avviaNuovo();
        regia.timerCapitolo();
        finoAllaFine(3);
    }

    @Test public void arrivatiPrimaDelLibroNonSiPerdonoRileggendoloDalDisco() {
        regia.confini(new int[]{2, 9});
        regia.timerCapitolo();
        caricaVecchio();
        regia.avviaNuovo();
        finoAllaFine(3);
    }

    @Test public void valgonoSopraQuelliDellaConsegnaEAncheDopoUnAltroTimer() {
        caricaVecchio();
        regia.fermate(new int[]{0, 9});
        regia.confini(new int[]{2, 5, 9});
        regia.avviaNuovo();
        regia.timerCapitolo();
        finoAllaFine(3);
        regia.timerCapitolo(); // senza confini nuovi: valgono quelli
        regia.riprendi(-1, 0);
        finoAllaFine(6);
        assertArrayEquals(new int[]{2, 5, 9}, regia.confini());
    }

    @Test public void quelliDiUnAltroLibroNonSiUsano() {
        assertTrue(Regole.confiniSuoi("a", "a"));
        assertFalse(Regole.confiniSuoi("b", "a"));   // a schermo c'è b, ma si leggerà a
        assertFalse(Regole.confiniSuoi("a", ""));    // nessun libro da leggere
        assertFalse(Regole.confiniSuoi("", ""));
        assertFalse(Regole.confiniSuoi(null, "a"));  // non dicono di chi sono
        assertFalse(Regole.confiniSuoi("a", null));
    }

    @Test public void arrivatiDuranteLaPausaDopoLUltimaFraseSpengonoSubito() {
        caricaVecchio();
        regia.avviaNuovo();
        orologio.avanza(51 + durata(frasi(1).get(0)) + PAUSA / 2);
        regia.confini(new int[]{0, 9});
        regia.timerCapitolo();
        assertFalse(regia.suona());
        assertEquals(1, regia.pos());
    }
}
