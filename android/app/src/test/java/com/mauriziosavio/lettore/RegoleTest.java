package com.mauriziosavio.lettore;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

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
}
