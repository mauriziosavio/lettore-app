package com.mauriziosavio.lettore;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.List;
import java.util.Random;

/** Sequenze a caso di avvisi persi, doppi e in ritardo, con comandi in mezzo: mai bloccati «in
 *  lettura», mai una frase saltata. I semi sono fissi: un fallimento si ripete. */
public class CasoEventiTest extends BancoDiProva {

    @Test(timeout = 60_000) public void avvisiACasoEComandiInMezzo() {
        for (int seme = 0; seme < 2000; seme++) prova(seme);
    }

    private void prova(int seme) {
        monta();
        final Random r = new Random(seme);
        final boolean parole = r.nextBoolean();
        final double perdi = r.nextInt(3) == 0 ? 0.05 : 0;
        motore.diceParole = parole;
        motore.silenziVeri = r.nextInt(6) != 0;
        motore.accettaSilenzi = r.nextInt(6) != 0;
        motore.diceInizio = r.nextInt(6) != 0;
        motore.generativa = r.nextInt(3) == 0;
        final MotoreVoce.Ascolto vero = motore.ascolto;
        motore.ascolto = new MotoreVoce.Ascolto() {
            long libero = 0;
            void porta(Runnable q) {
                if (r.nextDouble() < perdi) return;
                long ora = orologio.adesso();
                libero = Math.max(libero, ora + (r.nextInt(20) == 0 ? r.nextInt(900) : 0));
                Runnable due = r.nextDouble() < 0.1 ? () -> { q.run(); q.run(); } : q;
                if (libero <= ora) due.run(); else orologio.tra(due, libero - ora);
            }
            @Override public void suPronto(boolean ok) { vero.suPronto(ok); }
            @Override public void suInizio(String id) { long o = orologio.adesso(); porta(() -> vero.suInizio(id, o)); }
            @Override public void suParola(String id, int da) { porta(() -> vero.suParola(id, da)); }
            @Override public void suFine(String id) { long o = orologio.adesso(); porta(() -> vero.suFine(id, o)); }
            @Override public void suErrore(String id, int c) { porta(() -> vero.suErrore(id, c)); }
        };
        List<String> f = frasi(12);
        f.set(3, "* * *");
        f.set(5, "Sì.");
        f.set(7, "Una frase lunga assai, con virgole, e ancora parole e parole e parole, per chi ha fiato, fine.");
        leggi(f, 0);
        for (int k = 0; k < 6; k++) {
            orologio.avanza(r.nextInt(9000));
            int m = r.nextInt(6);
            if (m == 0) { regia.focusSospeso(); orologio.avanza(r.nextInt(3000)); regia.focusTornato(); }
            else if (m == 1) regia.salta(-1, r.nextBoolean() ? 1.5f : 1f, false);
            else if (m == 2) { regia.pausa(); orologio.avanza(500); regia.salta(-1, 0, true); }
        }
        orologio.avanza(3_600_000);
        assertFalse("seme " + seme + ": ancora «in lettura» dopo un'ora", regia.suona());
        if (perdi > 0) return;
        assertTrue("seme " + seme + ": non arrivato in fondo", casa.libriFiniti >= 1);
        assertEquals("seme " + seme, 0, casa.quanti("voceko"));
        if (parole) return; // dopo il navigatore si riprende da una virgola: le frasi non sono più intere
        for (int i = 0; i < f.size(); i++)
            if (i != 3) assertTrue("seme " + seme + ": saltata " + i, motore.testiSentiti().contains(f.get(i)));
    }
}
