package com.mauriziosavio.lettore;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/** I conti dell'ascolto, con un disco finto: quello che c'è scritto è quello che resta se il
 *  processo muore. */
public class StatisticheTest {
    private static final class Disco implements Statistiche.Disco {
        long totale = 500, oggi = 100;
        int libri = 2;
        String giorno = "2026-12-24";
        @Override public long totale() { return totale; }
        @Override public String giorno() { return giorno; }
        @Override public long oggi() { return oggi; }
        @Override public int libri() { return libri; }
        @Override public void scrivi(long t, String g, long o, int l) { totale = t; giorno = g; oggi = o; libri = l; }
    }

    private final Disco disco = new Disco();
    private final Statistiche s = new Statistiche();

    @Test public void f24_ilRipristinoDuranteLAscoltoFinisceSubitoSulDisco() {
        s.parte(1_000);
        s.unisci(disco, 54_000, "2026-12-24", 800, 1, 0); // 53 secondi ancora da scrivere
        assertEquals("se il processo muore adesso non si perde nulla", 800, disco.totale);
        assertEquals("la sessione riparte da qui", 0, s.sessione(54_000));
        s.ferma(disco, 64_000, "2026-12-24");
        assertEquals(810, disco.totale);
        assertEquals(163, disco.oggi);
    }

    @Test public void unaCopiaCheComprendeLaSessioneNonLaContaDueVolte() {
        s.parte(1_000);
        s.unisci(disco, 42_000, "2026-12-24", 500 + 41, 1, 100 + 41);
        assertEquals(541, disco.totale);
        assertEquals(141, disco.oggi);
        assertEquals(2, disco.libri);
    }

    @Test public void daFermiUnisceSenzaAprireSessioni() {
        s.unisci(disco, 9_000, "2026-12-24", 100, 7, 40);
        assertEquals(500, disco.totale);
        assertEquals(100, disco.oggi);
        assertEquals(7, disco.libri);
        assertEquals(0, s.sessione(99_000));
    }

    @Test public void ognunoNelSuoGiorno() {
        s.parte(1_000);
        s.versa(disco, 200_000, "2026-12-24"); // troppo presto
        assertEquals(500, disco.totale);
        s.versa(disco, 301_000, "2026-12-25");
        assertEquals(800, disco.totale);
        assertEquals(300, disco.oggi);
        assertEquals("continua a contare", 9, s.sessione(310_000));
    }
}
