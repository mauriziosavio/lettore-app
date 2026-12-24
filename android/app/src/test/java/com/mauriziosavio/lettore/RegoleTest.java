package com.mauriziosavio.lettore;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;

public class RegoleTest {
    @Test public void n2_unSaltoPerUnAltroLibroOSenzaChiaveNonToccaNulla() {
        for (boolean leggi : new boolean[]{true, false}) {
            assertEquals(Regole.Salto.RIFIUTA, Regole.salto("B", "A", true, leggi, 7, 1f));
            assertEquals(Regole.Salto.RIFIUTA, Regole.salto("", "A", true, leggi, 7, 1f));
            assertEquals(Regole.Salto.RIFIUTA, Regole.salto(null, "A", true, leggi, 7, 1f));
            assertEquals(Regole.Salto.APPLICA, Regole.salto("A", "A", true, leggi, 7, 1f));
        }
    }

    @Test public void n2_senzaLibroNelServizioSoloIlSegnalibro() {
        assertEquals(Regole.Salto.SOLO_SEGNALIBRO, Regole.salto("A", "", false, false, 7, 1f));
        assertEquals("per leggere ci vuole play", Regole.Salto.RIFIUTA, Regole.salto("A", "", false, true, 7, 1f));
        assertEquals("di quale libro?", Regole.Salto.RIFIUTA, Regole.salto("", "", false, false, 7, 1f));
    }

    @Test public void soloLaVelocitaValePerQualunqueLibro() {
        assertEquals(Regole.Salto.SOLO_VELOCITA, Regole.salto("B", "A", true, false, -1, 1.2f));
        assertEquals(Regole.Salto.SOLO_VELOCITA, Regole.salto("A", "A", true, false, -1, 1.2f));
        assertEquals(Regole.Salto.SOLO_VELOCITA, Regole.salto("A", "", false, false, -1, 1.2f));
        assertEquals("con leggi è un play", Regole.Salto.RIFIUTA, Regole.salto("B", "A", true, true, -1, 1.2f));
        assertEquals("con una posizione è un salto", Regole.Salto.RIFIUTA, Regole.salto("B", "A", true, false, 3, 1.2f));
        assertEquals("senza velocità non è niente", Regole.Salto.RIFIUTA, Regole.salto("B", "A", true, false, -1, 0));
    }

    private static final int[] PAGINE = {1, 1, 2, 2, 2, 4, 4, 5, 5, 5};

    @Test public void n9_paginaPrimaFrase() {
        assertEquals(0, Regole.frasePerPagina(PAGINE, 7, 1));
        assertEquals(2, Regole.frasePerPagina(PAGINE, 7, 2));
        assertEquals("pagina 3 senza testo: la prima dopo", 5, Regole.frasePerPagina(PAGINE, 7, 3));
        assertEquals(7, Regole.frasePerPagina(PAGINE, 7, 5));
    }

    @Test public void n9_oltreLaFineNonSiPerdeIlSegno() {
        assertEquals(-1, Regole.frasePerPagina(PAGINE, 7, 900));
        assertEquals(-1, Regole.frasePerPagina(PAGINE, 0, 6));
        assertEquals("ultime pagine bianche: l'inizio dell'ultima col testo", 7, Regole.frasePerPagina(PAGINE, 7, 7));
        assertEquals(-1, Regole.frasePerPagina(new int[0], 7, 1));
        assertEquals(-1, Regole.frasePerPagina(null, 7, 1));
        assertEquals(-1, Regole.frasePerPagina(PAGINE, 7, 0));
    }

    @Test public void n11_aFreddoVinceLaVelocitaSalvata() {
        assertEquals(1.2f, Regole.velocita(1.2f, 1f), 0);
        assertEquals("mai cambiata da quando si salva a parte", 0.9f, Regole.velocita(0, 0.9f), 0);
        assertEquals(1f, Regole.velocita(0, 0), 0);
    }

    @Test public void n10_playSuUnLibroFinitoVuolDireDaCapo() {
        assertEquals(0, Regole.daDove(99, true, true, 99));
        assertEquals("altra frase, scelta apposta", 40, Regole.daDove(40, true, true, 99));
        assertEquals("ultima frase, ma non finito", 99, Regole.daDove(99, true, false, 99));
        assertEquals("un altro libro", 99, Regole.daDove(99, false, true, 99));
    }

    @Test public void n12_prefsEFileDiDueLibriDiversi() {
        assertEquals(5000, Regole.posizioneAFreddo("A", "A", 5000, 12));
        assertEquals("la posizione di B non vale per A", 12, Regole.posizioneAFreddo("A", "B", 5000, 12));
        assertEquals(0, Regole.posizioneAFreddo("A", "B", 5000, 0));
        assertEquals(0, Regole.posizioneAFreddo("A", "A", -1, 0));
    }

    private static long impronta(String frase, int pausa, String chiave, byte[] copertina) {
        return Regole.impronta(Arrays.asList("Prima.", frase), new int[]{1, 1}, new int[]{pausa, 80},
            Collections.singletonList("Capitolo 1"), new int[]{0}, new int[]{1}, copertina, chiave, "titolo");
    }

    @Test public void n17_unLibroUgualeNonSiRiscriveUnoCambiatoSi() {
        long base = impronta("Seconda.", 420, "A", null);
        assertEquals(base, impronta("Seconda.", 420, "A", null));
        assertNotEquals(base, impronta("Secunda.", 420, "A", null)); // pronuncia cambiata
        assertNotEquals(base, impronta("Seconda.", 300, "A", null));
        assertNotEquals(base, impronta("Seconda.", 420, "B", null));
        assertNotEquals(base, impronta("Seconda.", 420, "A", new byte[]{1}));
        assertNotEquals(0, base);
    }

    @Test public void n17_riprendiServeSoloLoStessoTesto() {
        assertTrue(Regole.giaInMano("A", "v1", "A", "v1"));
        assertFalse(Regole.giaInMano("A", "v2", "A", "v1"));
        assertFalse(Regole.giaInMano("B", "v1", "A", "v1"));
        assertFalse("senza versione non si può sapere", Regole.giaInMano("A", "", "A", ""));
        assertFalse(Regole.giaInMano(null, null, "A", "v1"));
    }

    @Test public void n18_laStessaVoceNonFaRicominciareLaFrase() {
        assertFalse(Regole.voceDaCambiare("v1", "v1", "v1"));
        assertFalse("scelta quella già predefinita", Regole.voceDaCambiare("v1", "", "v1"));
        assertFalse("in uso la riserva: la scelta si riprova al prossimo play", Regole.voceDaCambiare("v1", "v1", "v2"));
        assertTrue(Regole.voceDaCambiare("v2", "v1", "v1"));
        assertTrue(Regole.voceDaCambiare("v2", "", ""));
    }

    @Test public void n27_chiPuoSfogliareIlCatalogo() {
        assertTrue(Regole.clienteAmmesso("com.google.android.projection.gearhead"));
        assertTrue(Regole.clienteAmmesso("com.android.systemui"));
        assertFalse(Regole.clienteAmmesso("com.esempio.curiosa"));
        assertFalse(Regole.clienteAmmesso(null));
    }

    @Test public void n26_avvioRifiutoAnnullamentoEPreparazione() {
        Regole.Scaricamento s = new Regole.Scaricamento();
        Runnable ignora = () -> { };
        assertFalse(s.esegui(true, ignora));
        assertFalse(s.esegui(false, () -> s.notizia("no", "telefono", false)));
        assertTrue(s.esegui(false, () -> s.notizia("inscaricamento", "", false)));
        assertFalse(s.esegui(false, ignora)); // secondo tocco
        assertTrue(s.esegui(true, ignora));
        s.notizia("inscaricamento", "", true);
        assertFalse(s.esegui(true, ignora));
        s.notizia("inscaricamento", "", false);
        s.notizia("inscaricamento", "preparo", true);
        assertFalse(s.esegui(true, ignora));
        assertTrue(s.esegui(false, this::accettato)); // il ponte nuovo risponde direttamente
        assertFalse(s.esegui(true, this::rifiutato));
    }

    private boolean accettato() { return true; }
    private boolean rifiutato() { return false; }

    @Test public void f24_ilRipristinoDuranteLAscoltoNonSommaDueVolteLaSessione() {
        long salvati = 500, copia = salvati + 41;
        assertEquals(500, Regole.unisciSecondi(salvati, copia, 41));
        assertEquals(500, Regole.unisciSecondi(salvati, copia, 53));
        assertEquals(800, Regole.unisciSecondi(salvati, 800, 53) + 53);
        assertEquals(800, Regole.unisciSecondi(salvati, 800, 0));
        assertEquals(500, Regole.unisciSecondi(salvati, Long.MIN_VALUE, 41));
    }

    /** Una telefonata lunga: ci si dichiara attivi prima dei 10 minuti di Android 16. */
    @Test public void telefonataLunga() {
        assertEquals(Regole.Attesa.NORMALE, Regole.attesa(0));
        assertEquals("un avviso del navigatore non cambia niente", Regole.Attesa.NORMALE, Regole.attesa(3_000));
        assertEquals("al primo controllo", Regole.Attesa.TIENI, Regole.attesa(Regole.ATTESA_PASSO));
        assertTrue(Regole.ATTESA_PASSO < 10 * 60_000L);
        assertEquals(Regole.Attesa.TIENI, Regole.attesa(60 * 60_000L));
        assertEquals(Regole.Attesa.BASTA, Regole.attesa(2 * 60 * 60_000L));
    }
}
