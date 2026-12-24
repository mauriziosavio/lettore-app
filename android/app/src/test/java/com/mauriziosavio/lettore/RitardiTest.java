package com.mauriziosavio.lettore;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.function.ToLongFunction;

/** Il thread principale occupato per un attimo: gli avvisi si elaborano tardi, ma portano
 *  l'ora in cui sono arrivati. Nessun giudizio sul motore per colpa nostra. */
public class RitardiTest extends BancoDiProva {

    /** Consegna gli avvisi in ritardo e in ordine, con l'ora vera. */
    private final class Lento implements MotoreVoce.Ascolto {
        final MotoreVoce.Ascolto vero = motore.ascolto;
        ToLongFunction<String> ritardo = k -> 0;  // "I"/"F" + id
        ToLongFunction<String> bugia = k -> 0;    // quanto sbaglia l'ora
        private long libero = 0;

        Lento() { motore.ascolto = this; }

        private void porta(String chi, java.util.function.LongConsumer r) {
            long ora = orologio.adesso(), detta = ora + bugia.applyAsLong(chi);
            libero = Math.max(libero, ora + ritardo.applyAsLong(chi));
            if (libero <= ora) r.accept(detta);
            else orologio.tra(() -> r.accept(detta), libero - ora);
        }
        @Override public void suPronto(boolean ok) { vero.suPronto(ok); }
        @Override public void suInizio(String id) { porta("I" + id, q -> vero.suInizio(id, q)); }
        @Override public void suParola(String id, int da) { porta("P" + id, q -> vero.suParola(id, da)); }
        @Override public void suFine(String id) { porta("F" + id, q -> vero.suFine(id, q)); }
        @Override public void suErrore(String id, int c) { porta("E" + id, q -> vero.suErrore(id, c)); }
    }

    private void leggi(List<String> f, int pausa, float rate) {
        int[] p = new int[f.size()];
        Arrays.fill(p, pausa);
        regia.carica(f, p, 0, rate);
        regia.avviaNuovo();
    }

    /** Vero se dopo un minuto si accodano ancora silenzi: la coda con anticipo è viva. */
    private boolean anticipoVivo() {
        orologio.avanza(30_000);
        int prima = motore.silenzi.size();
        orologio.avanza(30_000);
        return motore.silenzi.size() > prima;
    }

    @Test public void r2_ritardoDi21msNonSpegneLAnticipo() {
        new Lento().ritardo = k -> k.matches("Is\\d+-3") ? 21 : 0;
        leggi(frasi(40), 40, 1f); // la pausa «taglio» del JS
        assertTrue(anticipoVivo());
    }

    @Test public void r2_aUnoEMezzoBastavano15ms() {
        new Lento().ritardo = k -> k.matches("Is\\d+-3") ? 15 : 0;
        leggi(frasi(60), 40, 1.5f);
        assertTrue(anticipoVivo());
    }

    @Test public void r2_unSoloSilenzioFintoNonBasta() {
        new Lento().bugia = k -> k.matches("Is\\d+-3") ? 250 : 0;
        leggi(frasi(40), 300, 1f);
        assertTrue(anticipoVivo());
    }

    @Test public void r2_dueDiFilaSi() {
        new Lento().bugia = k -> k.matches("Is\\d+-[34]") ? 250 : 0;
        leggi(frasi(40), 300, 1f);
        assertFalse(anticipoVivo());
    }

    private List<String> conFraseCorta() {
        List<String> f = frasi(6);
        f.set(2, "Nessuno rispose.");
        return f;
    }

    @Test public void r3_ritardoNonRipeteLaFrase() {
        new Lento().ritardo = k -> k.matches("Iu\\d+-2-0") ? 800 : 0;
        List<String> f = conFraseCorta();
        leggi(f, 300, 1f);
        orologio.avanza(60_000);
        assertEquals(f, motore.testiSentiti());
    }

    @Test public void r3_ritardoNonCambiaLaVoceGenerativa() {
        motore.generativa = true;
        new Lento().ritardo = k -> k.matches("Iu\\d+-2-0") ? 800 : 0;
        leggi(conFraseCorta(), 300, 1f);
        orologio.avanza(60_000);
        assertEquals(0, casa.quanti("voceko"));
        assertEquals("scelta", motore.voce);
    }

    /** Una frase davvero muta una volta sola si ripete (il testo non si salta mai), con la stessa voce. */
    @Test public void r3_generativaMutaUnaVoltaSolaSiRiprovaConLei() {
        motore.generativa = true;
        List<String> f = conFraseCorta();
        int[] volte = {0};
        motore.copione = t -> t.equals(f.get(2)) && volte[0]++ == 0 ? MotoreFinto.Sorte.MUTA : MotoreFinto.Sorte.NORMALE;
        leggi(f, 300, 1f);
        orologio.avanza(60_000);
        assertEquals(1, Collections.frequency(motore.testiSentiti(), f.get(2)));
        assertEquals(f, motore.testiSentiti());
        assertEquals(0, casa.quanti("voceko"));
    }
}
