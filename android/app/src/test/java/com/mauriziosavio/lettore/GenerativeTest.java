package com.mauriziosavio.lettore;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Before;
import org.junit.Test;

import java.util.Arrays;
import java.util.List;

/** Le voci generative: brani corti, e al primo inciampo la voce classica. */
public class GenerativeTest extends BancoDiProva {
    private static final String P1 = "Quando il treno entrò finalmente nella stazione, i viaggiatori erano ormai così stanchi che nessuno si mosse;";
    private static final String P2 = "poi, uno alla volta, raccolsero le valigie, i cappotti e i bambini addormentati, e scesero in silenzio nella nebbia.";
    private static final List<String> F = Arrays.asList("Capitolo primo.", P1 + " " + P2, "Fuori non c'era nessuno ad aspettarli.");

    @Before public void generativa() { motore.generativa = true; }

    @Test public void laFraseLungaSiDivideMaRestaUna() {
        leggi(F, 0);
        orologio.avanza(60_000);
        assertEquals(Arrays.asList(F.get(0), P1, P2, F.get(2)), motore.testiSentiti());
        assertTrue("tra le parti nessuna pausa", motore.silenzioDopo(1) <= 1);
        assertEquals(PAUSA, motore.silenzioDopo(2));
        assertEquals(1, casa.quanti("pos:1:"));
        assertEquals(1, casa.quanti("pos:2:"));
    }

    @Test public void leParoleTornanoAlPostoGiustoNellaFraseIntera() {
        motore.diceParole = true;
        leggi(F, 1);
        orologio.avanza(60_000);
        int raccolsero = F.get(1).indexOf("raccolsero");
        assertTrue(casa.ha("parola:1:" + raccolsero));
        assertTrue(casa.ha("parola:1:0"));
    }

    @Test public void alPrimoErroreVoceClassicaDaDoveSiEra() {
        motore.copione = t -> motore.delicata() && t.equals(P2) ? MotoreFinto.Sorte.ERRORE : MotoreFinto.Sorte.NORMALE;
        leggi(F, 0);
        orologio.avanza(60_000);
        assertEquals(Arrays.asList(F.get(0), P1, P2, F.get(2)), motore.testiSentiti());
        assertEquals(1, casa.quanti("voceko:1:true"));
        assertEquals("riserva", motore.voce);
    }

    @Test public void alSecondoFintoSuccessoVoceClassica() {
        motore.copione = t -> motore.delicata() ? MotoreFinto.Sorte.MUTA : MotoreFinto.Sorte.NORMALE;
        leggi(F, 0);
        orologio.avanza(60_000);
        assertEquals(F, motore.testiSentiti());
        assertEquals(1, casa.quanti("voceko"));
        assertEquals("due prove con la generativa, poi la riserva", 3, java.util.Collections.frequency(motore.consegnati, F.get(0)));
    }

    @Test public void seSiIncantaDueVolteVoceClassica() {
        motore.copione = t -> motore.delicata() ? MotoreFinto.Sorte.BLOCCATA : MotoreFinto.Sorte.NORMALE;
        leggi(F, 2);
        orologio.avanza(120_000);
        assertEquals(F.get(2), motore.testiSentiti().get(motore.sentiti.size() - 1));
        assertEquals("riserva", motore.voce);
        assertTrue(casa.ha("fine:-1:false"));
    }

    @Test public void senzaVoceClassicaSiRiprovaEPoiCiSiFerma() {
        motore.haRiserva = false;
        motore.copione = t -> MotoreFinto.Sorte.ERRORE;
        leggi(F, 1);
        orologio.avanza(60_000);
        assertFalse(regia.suona());
        assertTrue(casa.ha("errore:voce:false"));
        assertEquals(1, casa.segnalibro);
    }
}
