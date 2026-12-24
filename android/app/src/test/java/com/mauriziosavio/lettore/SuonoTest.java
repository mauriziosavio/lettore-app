package com.mauriziosavio.lettore;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class SuonoTest {
    private static final int HZ = 44100;

    /** Un tono da "da" ad "a" secondi, dentro "tutto" secondi di silenzio (o quasi). */
    private static float[] tono(double tutto, double da, double a, double forza) {
        float[] x = new float[(int) (tutto * HZ)];
        for (int i = 0; i < x.length; i++) x[i] = (float) (1e-4 * Math.sin(i * 0.9));
        for (int i = (int) (da * HZ); i < a * HZ; i++) x[i] = (float) (forza * Math.sin(i * 0.05));
        return x;
    }

    @Test public void viaIlSilenzioAiBordi() {
        short[] y = Suono.prepara(tono(3, 0.5, 2.4, 0.2), HZ);
        assertEquals(1.9 + 0.025 + 0.09, y.length / (double) HZ, 0.02);
        assertEquals(0, y[0]);
        assertEquals(0, y[y.length - 1]);
    }

    @Test public void stessoVolumeDaVociDiverse() {
        double[] rms = new double[2];
        for (int k = 0; k < 2; k++) {
            short[] y = Suono.prepara(tono(2, 0.2, 1.8, k == 0 ? 0.09 : 0.25), HZ);
            for (int i = HZ / 2; i < HZ; i++) rms[k] += (double) y[i] * y[i] / (HZ / 2.0);
        }
        assertEquals(0, 10 * Math.log10(rms[0] / rms[1]), 0.3);
    }

    @Test public void maiOltreIlMassimo() {
        float[] x = tono(1, 0.1, 0.9, 0.05);
        x[HZ / 2] = 0.9f; // un picco solo
        int m = 0;
        for (short v : Suono.prepara(x, HZ)) m = Math.max(m, Math.abs(v));
        assertTrue(String.valueOf(m), m <= 32000 && m > 30000);
    }

    @Test public void senzaVoceNiente() {
        assertNull(Suono.prepara(null, HZ));
        assertNull(Suono.prepara(new float[0], HZ));
        assertNull(Suono.prepara(new float[HZ], HZ));
        float[] rotto = tono(1, 0.1, 0.9, 0.2);
        rotto[20000] = Float.NaN;
        assertNull(Suono.prepara(rotto, HZ));
    }

    @Test public void pausaSoloDopoLaPunteggiatura() {
        assertEquals(120, Suono.pausaMs("aprì la porta,"));
        assertEquals(230, Suono.pausaMs("aprì la porta;"));
        assertEquals(230, Suono.pausaMs("«Vieni!»"));
        assertEquals(0, Suono.pausaMs("aprì la"));
    }

    @Test public void paroleAgganciateAlleVirgole() {
        String t = "Aprì, guardò la stanza vuota e poi, piano, uscì.";
        /* 0-0,4 s "Aprì"; pausa; 0,7-2,3; pausa; 2,6-3,0; pausa; 3,3-3,7 */
        short[] x = new short[(int) (3.7 * HZ)];
        double[][] voce = {{0, 0.4}, {0.7, 2.3}, {2.6, 3.0}, {3.3, 3.7}};
        for (double[] v : voce) for (int i = (int) (v[0] * HZ); i < v[1] * HZ - 1; i++) x[i] = (short) (6000 * Math.sin(i * 0.05));
        int[][] p = Parole.tempi(t, x, HZ);
        assertEquals(9, p.length);
        assertArrayEquals(new int[]{0, 0}, p[0]);
        assertEquals(t.indexOf("guardò"), p[1][0]);
        assertEquals(0.7, p[1][1] / (double) HZ, 0.02);
        assertEquals(2.6, p[7][1] / (double) HZ, 0.02);
        assertEquals(3.3, p[8][1] / (double) HZ, 0.02);
        for (int i = 1; i < p.length; i++) assertTrue(p[i][1] > p[i - 1][1]);
    }

    @Test public void paroleSenzaSilenziRiconoscibili() {
        short[] x = new short[HZ];
        java.util.Arrays.fill(x, (short) 5000);
        int[][] p = Parole.tempi("Uno, due - tre.", x, HZ);
        assertEquals(3, p.length); // il trattino non è una parola
        assertEquals(0, Parole.tempi("...", x, HZ).length);
    }
}
