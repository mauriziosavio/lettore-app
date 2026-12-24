package com.mauriziosavio.lettore;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** Le cose che vanno storte: mai muti con scritto "in lettura", mai testo saltato per un errore. */
public class GuastiTest extends BancoDiProva {
    private static final String INDICE =
        "Rossi, Mario, 12, 45, 78, 112, 134, 156, 178, 201, 223, 245, 267, 289, 301, 323, 345, 367, 389, 401, 423, 445";

    /* ---- N1 ---- */

    @Test public void n1_unaRigaDiNumeriLentissimaSiLeggeUnaVoltaSola() {
        motore.msCarattere = t -> t.equals(INDICE) ? 400 : 70; // la riga dura 45 s: con la vecchia stima ripartiva da capo a 18 s
        List<String> f = Arrays.asList(INDICE, "Fine dell'indice analitico, si riprende.");
        leggi(f, 0);
        orologio.avanza(300_000);
        assertEquals(f, motore.testiSentiti());
    }

    @Test public void n1_conGliAvvisiDiParolaLaGuardiaSegueLaVoce() {
        motore.diceParole = true;
        motore.msCarattere = t -> t.equals(INDICE) ? 1500 : 70; // quasi tre minuti di riga: conta che avanzi, non quanto dura
        List<String> f = Arrays.asList(INDICE, "Fine dell'indice analitico, si riprende.");
        leggi(f, 0);
        orologio.avanza(600_000);
        assertEquals(f, motore.testiSentiti());
    }

    @Test public void n1_unMotoreIncantatoHaTentativiContatiENonSaltaLaFrase() {
        List<String> f = frasi(5);
        motore.copione = t -> t.equals(f.get(2)) ? MotoreFinto.Sorte.BLOCCATA : MotoreFinto.Sorte.NORMALE;
        leggi(f, 1);
        orologio.avanza(20 * 60_000);
        assertFalse(regia.suona());
        assertEquals(2, casa.segnalibro);
        assertTrue(casa.ha("errore:voce:false"));
        assertEquals(1, casa.quanti("voceko"));
        assertFalse(motore.testiSentiti().contains(f.get(3)));
        assertTrue(motore.preparazioni <= 3);
    }

    @Test public void n1_unIncantoPassaggeroSiSupera() {
        List<String> f = frasi(3);
        int[] volte = {0};
        motore.copione = t -> t.equals(f.get(1)) && volte[0]++ == 0
            ? MotoreFinto.Sorte.SENZA_NOTIZIE : MotoreFinto.Sorte.NORMALE;
        leggi(f, 0);
        orologio.avanza(120_000);
        assertEquals(f, motore.testiSentiti());
        assertEquals(0, casa.quanti("errore"));
    }

    /* ---- N3 ---- */

    @Test public void n3_senzaReteSiPassaAllaVoceDelTelefonoDallaStessaFrase() {
        List<String> f = frasi(4);
        motore.copione = t -> motore.voce.equals("scelta") && !t.equals(f.get(0))
            ? MotoreFinto.Sorte.ERRORE_RETE : MotoreFinto.Sorte.NORMALE;
        leggi(f, 0);
        orologio.avanza(120_000);
        assertEquals("nessuna frase persa né ripetuta", f, motore.testiSentiti());
        assertEquals(1, casa.quanti("voceko:1:true"));
        assertEquals(0, casa.quanti("errore"));
    }

    @Test public void n3_seCedeAncheLaRiservaPausaConAvviso() {
        motore.copione = t -> MotoreFinto.Sorte.ERRORE;
        leggi(frasi(10), 3);
        orologio.avanza(60_000);
        assertFalse(regia.suona());
        assertEquals(3, casa.segnalibro);
        assertEquals(1, casa.quanti("voceko"));
        assertEquals(1, casa.quanti("errore:voce:false"));
        assertEquals("tre prove per voce", 6, Collections.frequency(motore.consegnati, frasi(10).get(3)));
        int prima = motore.consegnati.size();
        orologio.avanza(600_000);
        assertEquals("fermi davvero", prima, motore.consegnati.size());
    }

    @Test public void n3_senzaUnAltraVocePausaSubito() {
        motore.haRiserva = false;
        motore.copione = t -> MotoreFinto.Sorte.ERRORE_RETE;
        leggi(frasi(3), 0);
        orologio.avanza(60_000);
        assertFalse(regia.suona());
        assertEquals(0, casa.quanti("voceko"));
        assertTrue(casa.ha("errore:voce:false"));
    }

    @Test public void n21_ilPlaySuccessivoRiprovaLaVoceScelta() {
        boolean[] rete = {false};
        motore.copione = t -> !rete[0] && motore.voce.equals("scelta")
            ? MotoreFinto.Sorte.ERRORE_RETE : MotoreFinto.Sorte.NORMALE;
        leggi(frasi(30), 0);
        orologio.avanza(10_000);
        assertEquals("riserva", motore.voce);
        regia.pausa();
        rete[0] = true;
        regia.salta(-1, 0, true);
        orologio.avanza(5_000);
        assertEquals("scelta", motore.voce);
        assertEquals(1, casa.quanti("voceko"));
    }

    @Test public void motoreMutoAvvisa() {
        motore.copione = t -> MotoreFinto.Sorte.MUTA;
        leggi(frasi(9), 2);
        orologio.avanza(120_000);
        assertTrue(casa.ha("errore:muto:false"));
        assertEquals(2, casa.segnalibro);
    }

    @Test public void ancheLeFrasiCortissimeSmascheranoUnMotoreMuto() {
        motore.copione = t -> MotoreFinto.Sorte.MUTA;
        leggi(Collections.nCopies(200, "Sì."), 0);
        orologio.avanza(300_000);
        assertFalse(regia.suona());
        assertEquals(0, casa.segnalibro);
    }

    @Test public void unaRigaDiSoliSegniNonEUnGuasto() {
        List<String> f = Arrays.asList(frasi(1).get(0), "* * *", "— … —", "...", frasi(2).get(1));
        motore.copione = t -> t.contains("frase") ? MotoreFinto.Sorte.NORMALE : MotoreFinto.Sorte.MUTA;
        leggi(f, 0);
        orologio.avanza(60_000);
        assertEquals(Arrays.asList(f.get(0), f.get(4)), motore.testiSentiti());
        assertEquals(0, casa.quanti("voceko"));
    }

    /* ---- N5 ---- */

    @Test public void n5_motoreCheNonSiAvviaPausaConAvvisoEPlayRiprova() {
        motore.nascePronto = false;
        List<String> f = frasi(3);
        leggi(f, 1);
        orologio.avanza(60_000);
        assertFalse(regia.suona());
        assertTrue(casa.ha("errore:motore:false"));
        assertEquals(1, casa.segnalibro);
        assertEquals(6, motore.preparazioni);
        motore.nascePronto = true;
        regia.salta(-1, 0, true);
        orologio.avanza(60_000);
        assertEquals(f.subList(1, 3), motore.testiSentiti());
    }

    @Test public void n5_motoreCheNonRispondeMai() {
        motore.preparaRisponde = false;
        leggi(frasi(3), 0);
        orologio.avanza(10 * 60_000);
        assertFalse(regia.suona());
        assertTrue(casa.ha("errore:motore:false"));
    }

    @Test public void motoreCheRifiutaTuttoVieneRicreatoDueVoltePoiCiSiFerma() {
        leggi(frasi(3), 0);
        orologio.avanza(100);
        motore.parlaAccetta = false;
        regia.salta(1, 0, true);
        orologio.avanza(120_000);
        assertEquals(3, motore.preparazioni); // la prima più due
        assertFalse(regia.suona());
        assertTrue(casa.ha("errore:motore:false"));
        assertEquals("prima di arrendersi si prova la classica, una volta", 1, casa.quanti("voceko"));
        assertEquals(1, casa.segnalibro);
    }

    /* ---- N6 ---- */

    @Test public void n6_primoPianoPoiFocusPoiVoce() {
        leggi(frasi(2), 0);
        orologio.avanza(1000);
        regia.pausa();
        casa.mosse.clear();
        regia.salta(-1, 0, true);
        orologio.avanza(10);
        assertEquals(Arrays.asList("primo piano", "focus", "presenti", "voce"), casa.mosse.subList(0, 4));
    }

    @Test public void n6_focusNegatoNonSiLegge() {
        casa.focus = Regia.Casa.NEGATO;
        leggi(frasi(2), 0);
        orologio.avanza(60_000);
        assertTrue(motore.consegnati.isEmpty());
        assertFalse(regia.suona());
        assertFalse(casa.statAperta);
        assertTrue(casa.ha("errore:focus:false"));
        assertFalse("niente audio nostro sopra la telefonata", casa.mosse.contains("presenti"));
        regia.focusTornato();
        assertFalse("negato non vuol dire promesso", regia.suona());
    }

    @Test public void n6_focusRimandatoSiLeggeQuandoArriva() {
        casa.focus = Regia.Casa.DOPO;
        List<String> f = frasi(2);
        leggi(f, 0);
        orologio.avanza(60_000);
        assertTrue(motore.consegnati.isEmpty());
        assertTrue(regia.attesaFocus());
        casa.focus = Regia.Casa.CONCESSO;
        regia.focusTornato();
        orologio.avanza(60_000);
        assertEquals(f, motore.testiSentiti());
    }

    @Test public void v10_seAndroidNegaIlPrimoPianoNonSiLeggeESiAvvisa() {
        casa.primoPianoNegato = true;
        leggi(frasi(3), 1);
        orologio.avanza(60_000);
        assertFalse(regia.suona());
        assertTrue(motore.consegnati.isEmpty());
        assertFalse("né focus né audio nostro", casa.mosse.contains("focus") || casa.mosse.contains("presenti"));
        assertFalse("mai annunciata in lettura", casa.ha("stato:1:true"));
        assertEquals(1, casa.quanti("errore:motore:false"));
        assertEquals(1, casa.segnalibro);
        assertFalse(casa.statAperta);
        casa.primoPianoNegato = false;
        regia.salta(-1, 0, true);
        orologio.avanza(60_000);
        assertEquals(frasi(3).subList(1, 3), motore.testiSentiti());
    }

    /* ---- N10 ---- */

    @Test public void n10_aLibroFinitoSiRicominciaDallInizio() {
        List<String> f = frasi(3);
        leggi(f, 2);
        orologio.avanza(60_000);
        assertTrue(regia.finito());
        assertEquals(2, casa.segnalibro);
        motore.sentiti.clear();
        regia.salta(-1, 0, true);
        orologio.avanza(60_000);
        assertEquals(f, motore.testiSentiti());
    }

    @Test public void n10_spostarsiDopoLaFineAnnullaIlRicominciare() {
        List<String> f = frasi(4);
        leggi(f, 3);
        orologio.avanza(60_000);
        regia.spostati(-1);
        motore.sentiti.clear();
        regia.salta(-1, 0, true);
        orologio.avanza(1_000);
        assertEquals(f.get(2), motore.testiSentiti().get(0));
    }

    /* ---- una frase pronunciabile non sentita non si salta MAI ---- */

    @Test public void v5_unaSolaFraseMutaCiSiFermaLiConLAvviso() {
        List<String> f = frasi(5);
        motore.copione = t -> t.equals(f.get(1)) ? MotoreFinto.Sorte.MUTA : MotoreFinto.Sorte.NORMALE;
        leggi(f, 0);
        orologio.avanza(120_000);
        assertFalse(regia.suona());
        assertEquals(1, casa.segnalibro);
        assertEquals(1, regia.pos());
        assertEquals(1, casa.quanti("errore:muto:false"));
        assertEquals(f.subList(0, 1), motore.testiSentiti());
        assertEquals("tre prove con la scelta, tre con la classica", 6, Collections.frequency(motore.consegnati, f.get(1)));
    }

    @Test public void v5_lUltimaFraseMutaNonDichiaraLaFine() {
        for (int mute = 1; mute <= 2; mute++) {
            monta();
            List<String> f = frasi(4);
            int da = f.size() - mute;
            motore.copione = t -> f.indexOf(t) >= da ? MotoreFinto.Sorte.MUTA : MotoreFinto.Sorte.NORMALE;
            leggi(f, 0);
            orologio.avanza(120_000);
            assertFalse(regia.suona());
            assertFalse(regia.finito());
            assertEquals(0, casa.libriFiniti);
            assertEquals(0, casa.quanti("fine"));
            assertEquals(da, casa.segnalibro);
            assertTrue(casa.ha("errore:muto:false"));
        }
    }

    @Test public void v5_unaFraseButtataViaSenzaAvvisiNonContaComeSentita() {
        List<String> f = frasi(5);
        int[] volte = {0};
        motore.accettaSilenzi = true;
        motore.copione = t -> t.equals(f.get(2)) && volte[0]++ == 0
            ? MotoreFinto.Sorte.SALTATA : MotoreFinto.Sorte.NORMALE;
        leggi(f, 0);
        orologio.avanza(120_000);
        assertEquals(f, motore.testiSentiti());
        assertTrue(regia.finito());
    }

    @Test public void v5_laRigaDiSoliSegniPassaAncheSeIlMotoreSbaglia() {
        List<String> f = Arrays.asList(frasi(1).get(0), "* * *", frasi(2).get(1), "— … —");
        motore.copione = t -> t.contains("frase") ? MotoreFinto.Sorte.NORMALE : MotoreFinto.Sorte.ERRORE;
        leggi(f, 0);
        orologio.avanza(60_000);
        assertEquals(Arrays.asList(f.get(0), f.get(2)), motore.testiSentiti());
        assertTrue(regia.finito());
        assertEquals(0, casa.quanti("errore"));
    }

    /* ---- ogni resa del motore passa dall'unico ripiego sulla classica ---- */

    @Test public void v11_laVoceCheRifiutaDiParlareCedeAllaClassicaSullaStessaFrase() {
        for (boolean generativa : new boolean[]{false, true}) {
            monta();
            motore.generativa = generativa;
            motore.rifiutaScelta = true;
            List<String> f = frasi(4);
            leggi(f, 1);
            orologio.avanza(120_000);
            assertEquals(f.subList(1, 4), motore.testiSentiti());
            assertEquals(1, casa.quanti("voceko:1:true"));
            assertEquals(0, casa.quanti("errore"));
        }
    }

    @Test public void v11_laVoceDelLettoreCheNonSiPreparaCedeAllaClassica() {
        MotoreFinto neurale = new MotoreFinto(orologio);
        neurale.generativa = true;
        neurale.nascePronto = false; // fili non partiti, o sintesi occupata
        regia = new Regia(new MotoreDoppio(motore, neurale, () -> 0, v -> { }), orologio, casa);
        casa.regia = regia;
        List<String> f = frasi(4);
        leggi(f, 1);
        orologio.avanza(10_000);
        assertEquals("subito, non dopo mezzo minuto di silenzio", f.get(1), motore.testiSentiti().get(0));
        orologio.avanza(60_000);
        assertEquals(f.subList(1, 4), motore.testiSentiti());
        assertEquals(1, casa.quanti("voceko:1:true"));
        assertEquals(0, casa.quanti("errore"));
    }

    /* ---- callback strani ---- */

    @Test public void unaFineDoppiaNonFaSaltareUnaFrase() {
        motore.fineDoppia = true;
        List<String> f = frasi(4);
        leggi(f, 0);
        orologio.avanza(60_000);
        assertEquals(f, motore.testiSentiti());
        assertEquals(1, casa.quanti("fine"));
    }

    @Test public void senzaLibroNonSiFingeDiLeggere() {
        regia.salta(3, 1.5f, true);
        assertFalse(regia.suona());
        assertEquals(1.5f, regia.rate(), 0);
    }
}
