package com.mauriziosavio.lettore;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** Le parole annunciate dalle voci generative, riportate dove la voce è davvero. */
public class MarcatoriTest {
    private static final String T = "Quando il treno entrò finalmente nella stazione, i viaggiatori erano ormai così stanchi che nessuno si mosse, e la nebbia copriva i binari.";
    private static final double MS = 70; // un carattere a 1×

    /** Fa dire T a un motore; scala = i suoi avvisi tengono conto della velocità. Torna lo scarto
     *  massimo, in caratteri, tra la parola annunciata e quella che si sente. */
    private static int scarto(Marcatori m, String id, float rate, boolean scala) {
        double r = Marcatori.ritmo(rate), durata = T.length() * MS / r;
        int peggio = 0;
        m.consegna(id, T, rate);
        m.inizio(id, 1000);
        for (int k = 0; k < T.length(); k++) {
            if (k > 0 && T.charAt(k - 1) != ' ') continue;
            double quando = Math.ceil(k * MS / 200) * 200 / (scala ? r : 1); // griglia di 200 ms
            if (quando > durata) break; // l'audio è già finito: l'avviso non arriva
            int a = T.indexOf(' ', k) < 0 ? T.length() : T.indexOf(' ', k);
            int detta = m.parola(id, k, a, 1000 + (long) quando);
            assertTrue("inizio di parola", detta == 0 || T.charAt(detta - 1) == ' ');
            peggio = Math.max(peggio, Math.abs(detta - (int) (quando * r / MS)));
        }
        m.fine(id, 1000 + (long) durata);
        return peggio;
    }

    @Test public void aOgniVelocitaLaParolaEQuellaCheSiSente() {
        for (float v : new float[]{0.8f, 0.9f, 1f, 1.1f, 1.2f, 1.35f, 1.5f, 1.75f}) {
            Marcatori m = new Marcatori();
            for (int k = 0; k < 6; k++) assertTrue(v + "×", scarto(m, "u" + k, v, false) <= 20);
        }
    }

    @Test public void seIlMotoreScalaGiaDaSoloSiSmetteDiCorreggere() {
        for (float v : new float[]{0.8f, 1.35f, 1.75f}) {
            Marcatori m = new Marcatori();
            scarto(m, "a", v, true);
            for (int k = 0; k < 6; k++) assertTrue(v + "×", scarto(m, "u" + k, v, true) <= 20);
        }
    }

    @Test public void iCaratteriDoppiValgonoUno() {
        Marcatori m = new Marcatori();
        m.consegna("u", "Che 😀 bello, davvero", 1f);
        m.inizio("u", 0);
        assertEquals("Che 😀 ".length(), m.parola("u", 6, 12, 10));
    }

    @Test public void avvisiInsensatiIgnoratiEVociClassicheIntatte() {
        Marcatori m = new Marcatori();
        m.consegna("u", "Due parole", 1f);
        assertEquals(-1, m.parola("u", 4800, 4806, 5)); // il numero del campione al posto del carattere
        assertEquals(-1, m.parola("u", 4, 4, 5));
        assertEquals(-1, m.parola("u", -1, 3, 5));
        assertEquals(37, m.parola("classica", 37, 40, 5));
        m.svuota();
        m.fine("u", 9);
    }

    @Test public void ilRitmoVeroDelMotore() {
        assertEquals(1f, Marcatori.ritmo(1f), 1e-6);
        assertEquals(0.875f, Marcatori.ritmo(0.8f), 1e-6);
        assertEquals(1.75f, Marcatori.ritmo(1.75f), 1e-6);
    }
}
