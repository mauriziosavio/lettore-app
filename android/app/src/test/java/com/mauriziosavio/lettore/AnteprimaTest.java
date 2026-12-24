package com.mauriziosavio.lettore;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public class AnteprimaTest {
    private final List<String> avvisi = new ArrayList<>();
    private Anteprima a;

    @Before public void monta() { a = new Anteprima((stato, nome) -> avvisi.add(stato + ":" + nome)); }

    @Test public void finisceConLUltimaParteUnaVoltaSola() {
        int g = a.nuova("v1");
        a.suFine(Anteprima.id(g, 0)); // la seconda parte non è ancora consegnata
        a.ultimaParte(g, 1);
        a.suFine(Anteprima.id(g, 0));
        assertTrue(avvisi.isEmpty());
        a.suFine(Anteprima.id(g, 1));
        a.suFine(Anteprima.id(g, 1));
        a.suErrore(Anteprima.id(g, 1));
        assertFalse(a.ferma());
        assertEquals(Arrays.asList("fine:v1"), avvisi);
    }

    @Test public void fermataAvvisaENonParlaPiu() {
        int g = a.nuova("v1");
        assertTrue(a.ferma());
        assertFalse("il motore pronto in ritardo non parla", a.vale(g));
        assertEquals(Arrays.asList("fine:v1"), avvisi);
    }

    @Test public void unaNuovaPrendeIlPostoSenzaAvvisoDellaPrima() {
        int g1 = a.nuova("v1");
        a.ultimaParte(g1, 0);
        int g2 = a.nuova("v2");
        a.ultimaParte(g2, 0);
        a.suFine(Anteprima.id(g1, 0));
        a.suErrore(Anteprima.id(g1, 0));
        a.fallita(g1);
        assertTrue(avvisi.isEmpty());
        a.suErrore(Anteprima.id(g2, 0));
        assertEquals(Arrays.asList("errore:v2"), avvisi);
    }
}
