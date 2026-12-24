package com.mauriziosavio.lettore;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/** ▶ dopo una pausa lunga riparte dalla frase prima, per ritrovare il filo. */
public class RipresaMorbidaTest extends BancoDiProva {
    private static final int MINUTO = 60_000;
    private static final int[] CAPOVERSI = {0, 1, 5, 9};

    @Override public void monta() {
        super.monta();
        leggi(frasi(12), 3);
        regia.capoversi(CAPOVERSI, -1);
        orologio.avanza(500);
    }

    /** Dove si riparte premendo ▶ dopo una pausa. */
    private int dopo(int minuti) {
        regia.pausa();
        orologio.avanza((long) minuti * MINUTO);
        regia.riprendi(-1, 0);
        return regia.pos();
    }

    @Test public void dopoUndiciMinutiUnaFrasePrima() { assertEquals(2, dopo(11)); }
    @Test public void dopoNoveMinutiLaStessa() { assertEquals(3, dopo(9)); }

    @Test public void maiOltreIlCapoversoOUnTitolo() {
        for (int c : CAPOVERSI) {
            regia.salta(c, 0, true);
            assertEquals(c, dopo(60));
        }
    }

    @Test public void anchePerLaNotteInSonnoProfondo() {
        regia.pausa();
        orologio.dormi(8 * 60L * MINUTO);
        regia.riprendi(3, 0); // l'app dice dov'è: è lo stesso punto
        assertEquals(2, regia.pos());
        assertEquals("stato:2:true", casa.eventi.get(casa.eventi.size() - 1)); // la pagina lo segue
    }

    @Test public void nonSeCiSiESpostati() {
        regia.pausa();
        orologio.avanza(30 * MINUTO);
        regia.salta(7, 0, false); // un tocco nell'indice, da fermo
        regia.riprendi(-1, 0);
        assertEquals(7, regia.pos());
        regia.pausa();
        orologio.avanza(30 * MINUTO);
        regia.riprendi(8, 0); // ▶ su un'altra frase
        assertEquals(8, regia.pos());
    }

    @Test public void nonAllaVoceCheRitornaDaSola() {
        regia.focusSospeso();
        orologio.avanza(30 * MINUTO);
        regia.focusTornato();
        assertEquals(3, regia.pos());
    }

    @Test public void unaSecondaPausaNonFaRipartireIlConto() {
        regia.pausa();
        orologio.avanza(6 * MINUTO);
        regia.pausa();
        orologio.avanza(6 * MINUTO);
        regia.riprendi(-1, 0);
        assertEquals(2, regia.pos());
    }

    @Test public void unaVoltaSola() {
        assertEquals(2, dopo(11));
        assertEquals(2, dopo(1));
    }

    @Test public void mentreLeggeNonTornaIndietro() {
        orologio.avanza(1_000);
        regia.riprendi(-1, 0);
        assertEquals(3, regia.pos());
    }

    @Test public void aLibroFinitoSiRicomincia() {
        regia.salta(11, 0, true);
        orologio.avanza(30 * MINUTO);
        regia.riprendi(-1, 0);
        assertEquals(0, regia.pos());
    }

    @Test public void libroRiconsegnatoOServizioRinato() {
        for (boolean dolce : new boolean[]{true, false}) {
            regia.pausa();
            regia.carica(frasi(12), null, 3, 1f);
            regia.capoversi(CAPOVERSI, 11 * MINUTO); // il servizio sa dalle preferenze da quanto era fermo
            regia.avviaNuovo(dolce);
            assertEquals(dolce ? 2 : 3, regia.pos());
            assertEquals(regia.pos(), casa.segnalibro);
        }
        regia.pausa();
        regia.carica(frasi(12), null, 3, 1f);
        regia.capoversi(CAPOVERSI, -1); // non si sa: si riparte da lì
        regia.avviaNuovo(true);
        assertEquals(3, regia.pos());
    }

    @Test public void senzaSapereICapoversiNonSiTocca() {
        assertEquals(3, Regole.ripresa(3, 60 * MINUTO, null));
        assertEquals(0, Regole.ripresa(0, 60 * MINUTO, new int[0]));
    }

    @Test public void dopoIlTimerSiRiparteDallUltimaSentita() {
        regia.timer(200);
        orologio.avanza(MINUTO);
        assertEquals(4, regia.pos());
        orologio.avanza(9 * 60L * MINUTO); // la mattina dopo
        regia.riprendi(-1, 0);
        assertEquals(3, regia.pos());
    }
}
