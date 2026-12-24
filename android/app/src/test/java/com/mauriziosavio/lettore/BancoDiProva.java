package com.mauriziosavio.lettore;

import org.junit.Before;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Regia vera, tutto il resto finto. */
abstract class BancoDiProva {
    static final int PAUSA = 300;
    OrologioFinto orologio;
    MotoreFinto motore;
    CasaFinta casa;
    Regia regia;

    static List<String> frasi(int n) {
        List<String> l = new ArrayList<>();
        for (int i = 0; i < n; i++) l.add("Questa è la frase numero " + i + ", detta con calma.");
        return l;
    }

    @Before public void monta() {
        orologio = new OrologioFinto();
        motore = new MotoreFinto(orologio);
        casa = new CasaFinta();
        motore.casa = casa;
        regia = new Regia(motore, orologio, casa);
        casa.regia = regia;
    }

    void leggi(List<String> f, int da) {
        int[] pause = new int[f.size()];
        Arrays.fill(pause, PAUSA);
        regia.carica(f, pause, da, 1f);
        regia.avviaNuovo();
    }

    static long durata(String t) { return (long) t.length() * MotoreFinto.MS_CARATTERE; }
}
