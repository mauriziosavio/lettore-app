package com.mauriziosavio.lettore;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.List;

/** Navigatore, telefonate e timer che si incrociano; e un motore senza italiano. */
public class InterruzioniTest extends BancoDiProva {
    private static final List<String> F = Arrays.asList(
        "Il vecchio aprì la porta, guardò la strada deserta, e tornò a sedersi accanto al fuoco.",
        "Nessuno venne a cercarlo quella notte.", "E nemmeno la notte dopo.");

    @Test public void n7_laParolaPrimaDelRipiegoNonValePerLaFraseNuova() {
        motore.diceParole = true;
        motore.generativa = true;
        motore.copione = t -> t.equals(F.get(1)) && motore.delicata()
            ? MotoreFinto.Sorte.ERRORE : MotoreFinto.Sorte.NORMALE;
        leggi(F, 0);
        orologio.avanza(51 + durata(F.get(0)) + PAUSA + 50);
        assertEquals(1, regia.pos());
        assertEquals("riserva", motore.voce);
        regia.focusSospeso(); // la seconda frase non è ancora partita
        regia.focusTornato();
        orologio.avanza(60_000);
        assertEquals(F, motore.testiSentiti());
    }

    @Test public void n22_dopoIlNavigatoreSiRiprendeDallUltimaVirgola() {
        motore.diceParole = true;
        leggi(F, 0);
        orologio.avanza(51 + 70L * (F.get(0).indexOf("deserta") + 2));
        regia.focusSospeso();
        orologio.avanza(2_000);
        regia.focusTornato();
        orologio.avanza(60_000);
        assertEquals("guardò la strada deserta, e tornò a sedersi accanto al fuoco.", motore.testiSentiti().get(1));
        assertEquals(F.subList(1, 3), motore.testiSentiti().subList(2, 4));
        assertTrue("il karaoke conta dall'inizio della frase", casa.ha("parola:0:" + F.get(0).indexOf("tornò")));
    }

    @Test public void n22_nelSilenzioNonSiRipeteLaFraseGiaDetta() {
        leggi(F, 0);
        orologio.avanza(51 + durata(F.get(0)) + PAUSA / 2);
        regia.focusSospeso();
        orologio.avanza(2_000);
        regia.focusTornato();
        orologio.avanza(60_000);
        assertEquals(F, motore.testiSentiti());
    }

    @Test public void n22_senzaAvvisiDiParolaSiRipeteLaFrase() {
        leggi(F, 1);
        orologio.avanza(1_000);
        regia.focusSospeso();
        regia.focusTornato();
        orologio.avanza(60_000);
        assertEquals(Arrays.asList(F.get(1), F.get(1), F.get(2)), motore.testiSentiti());
    }

    @Test public void n22_unaPausaVolutaRiprendeDaCapoFrase() {
        motore.diceParole = true;
        leggi(F, 0);
        orologio.avanza(4_000);
        regia.focusSospeso();
        regia.pausa();
        regia.salta(-1, 0, true);
        orologio.avanza(1_000);
        assertEquals(F.get(0), motore.testiSentiti().get(1));
    }

    @Test public void n23_timerScadutoInSonnoProfondoDuranteLaTelefonata() {
        leggi(F, 0);
        regia.timer(60_000);
        orologio.avanza(1_000);
        regia.focusSospeso();
        orologio.dormi(10 * 60_000); // nessuna sveglia ha suonato
        regia.focusTornato();
        assertFalse(regia.suona());
        orologio.avanza(60_000);
        assertEquals(1, motore.sentiti.size());
        regia.salta(-1, 0, true); // ma un play voluto non lo ferma il timer di ieri
        orologio.avanza(60_000);
        assertTrue(casa.ha("fine:-1:false"));
    }

    @Test public void n33_senzaItalianoSiAvvisaUnaVoltaESiLegge() {
        motore.haItaliano = false;
        leggi(F, 0);
        orologio.avanza(60_000);
        assertEquals(F, motore.testiSentiti());
        assertEquals(1, casa.quanti("errore:lingua:true"));
    }
}
