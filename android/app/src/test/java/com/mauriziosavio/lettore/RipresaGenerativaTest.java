package com.mauriziosavio.lettore;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.List;

/** Le voci generative annunciano le parole con l'orologio di 1×, su una griglia di 200 ms. Dopo
 *  un avviso del navigatore non si deve saltare neanche una parola, a nessuna velocità. */
public class RipresaGenerativaTest extends BancoDiProva {
    /* senza punteggiatura vicina: si riprende proprio dalla parola annunciata */
    private static final String T = "Quando il treno entrò finalmente nella stazione i viaggiatori erano ormai così stanchi che nessuno si mosse";
    private static final int MS = MotoreFinto.MS_CARATTERE;

    @Test public void nessunaParolaSaltata() {
        for (float v : new float[]{0.8f, 0.9f, 1f, 1.2f, 1.5f, 1.75f})
            for (long dopo = 300; dopo < T.length() * MS / Marcatori.ritmo(v) - 200; dopo += 170) prova(v, dopo);
    }

    private void prova(float v, long dopo) {
        monta();
        final double r = Marcatori.ritmo(v); // quanto corre davvero il motore
        motore.msCarattere = t -> Math.round(MS * v / r);
        final Marcatori m = new Marcatori();
        final MotoreVoce.Ascolto vero = motore.ascolto;
        final long[] parte = {-1};
        motore.ascolto = new MotoreVoce.Ascolto() {
            @Override public void suPronto(boolean ok) { vero.suPronto(ok); }
            @Override public void suInizio(String id) {
                vero.suInizio(id);
                if (parte[0] >= 0 || !id.startsWith("u")) return;
                parte[0] = orologio.adesso();
                m.consegna(id, T, v);
                m.inizio(id, orologio.adesso());
                for (int k = 0; k < T.length(); k++) {
                    if (k > 0 && T.charAt(k - 1) != ' ') continue;
                    final int da = k, a = T.indexOf(' ', k) < 0 ? T.length() : T.indexOf(' ', k);
                    orologio.tra(() -> suParola(id, m.parola(id, da, a, orologio.adesso())), (long) k * MS / 200 * 200);
                }
            }
            @Override public void suParola(String id, int da) { if (da >= 0) vero.suParola(id, da); }
            @Override public void suFine(String id) { vero.suFine(id); }
            @Override public void suErrore(String id, int c) { vero.suErrore(id, c); }
        };
        List<String> f = Arrays.asList(T, "Fuori non c'era nessuno.");
        regia.carica(f, new int[]{300, 300}, 0, v);
        regia.avviaNuovo();
        while (parte[0] < 0) orologio.avanza(1);
        orologio.avanza(dopo);
        int sentito = (int) (dopo * r / MS); // il carattere a cui è arrivata la voce
        regia.focusSospeso();
        orologio.avanza(2_000);
        regia.focusTornato();
        orologio.avanza(10);
        String resto = motore.testiSentiti().get(1);
        assertTrue(T.endsWith(resto));
        int riparte = T.length() - resto.length(), prossima = T.indexOf(' ', sentito) + 1;
        if (prossima == 0) prossima = T.length();
        assertTrue(v + "× dopo " + dopo + " ms: sentito fino a " + sentito + ", riparte da " + riparte, riparte <= prossima);
        orologio.avanza(60_000);
        assertEquals(f.get(1), motore.testiSentiti().get(2));
    }
}
