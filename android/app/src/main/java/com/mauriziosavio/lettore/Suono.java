package com.mauriziosavio.lettore;

/**
 * Dai campioni del modello a quelli da suonare: via i silenzi ai bordi (il modello ne mette
 * mezzo secondo prima e mezzo dopo, tra le frasi sarebbe un secondo di troppo), volume
 * uguale da una frase all'altra, bordi senza scatti. Funzioni pure.
 */
final class Suono {
    private Suono() { }

    private static final float BERSAGLIO = 0.1f;    // -20 dB, la media della voce parlata
    private static final float GUADAGNO_MAX = 2.5f, GUADAGNO_MIN = 0.5f, PICCO_MAX = 0.97f;
    private static final int TESTA_MS = 25, CODA_MS = 90;

    /** null = non c'è voce: silenzio, rumore di fondo o numeri rotti. */
    static short[] prepara(float[] x, int hertz) {
        if (x == null) return null;
        int w = hertz / 100, k = x.length / w;       // finestre da 10 ms
        if (k < 5) return null;
        float[] e = new float[k];
        float forte = 0;
        for (int i = 0; i < k; i++) {
            float s = 0;
            for (int j = i * w; j < (i + 1) * w; j++) s += x[j] * x[j];
            if (Float.isNaN(s) || Float.isInfinite(s)) return null;
            e[i] = s / w;
            forte = Math.max(forte, e[i]);
        }
        if (forte < 1e-5f) return null;               // -50 dB nel punto più forte
        float soglia = forte * 1e-4f;                 // 40 dB sotto
        int a = 0, b = k - 1;
        while (a < b && e[a] < soglia) a++;
        while (b > a && e[b] < soglia) b--;
        if (b - a < 4) return null;                   // un colpo, non una parola
        double somma = 0;
        int piene = 0;
        for (int i = a; i <= b; i++) if (e[i] > forte * 1e-2f) { somma += e[i]; piene++; }
        float rms = (float) Math.sqrt(somma / Math.max(1, piene));
        int da = Math.max(0, a * w - hertz * TESTA_MS / 1000);
        int fino = Math.min(x.length, (b + 1) * w + hertz * CODA_MS / 1000);
        float picco = 0;
        for (int i = da; i < fino; i++) picco = Math.max(picco, Math.abs(x[i]));
        float g = Math.max(GUADAGNO_MIN, Math.min(GUADAGNO_MAX, BERSAGLIO / rms));
        g = Math.min(g, PICCO_MAX / picco);
        short[] y = new short[fino - da];
        int sfuma = Math.min(hertz / 200, y.length / 2); // 5 ms
        for (int i = 0; i < y.length; i++) {
            float v = x[da + i] * g;
            if (i < sfuma) v *= (float) i / sfuma;
            int r = y.length - 1 - i;
            if (r < sfuma) v *= (float) r / sfuma;
            y[i] = (short) Math.round(v * 32767f);
        }
        return y;
    }

    /** La pausa dopo un pezzo che NON chiude la frase: il modello mette le sue solo dentro un
     *  pezzo. Dopo la fine di una frase ci pensa la Regia. */
    static int pausaMs(String pezzo) {
        for (int i = pezzo.length() - 1; i >= 0; i--) {
            char c = pezzo.charAt(i);
            if (c == ',' || c == ')' || c == '—' || c == '–') return 120;
            if (";:.!?…".indexOf(c) >= 0) return 230;
            if (Character.isLetterOrDigit(c)) return 0;
        }
        return 0;
    }
}
