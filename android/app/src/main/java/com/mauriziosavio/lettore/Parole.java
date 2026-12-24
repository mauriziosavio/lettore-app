package com.mauriziosavio.lettore;

import java.util.ArrayList;
import java.util.List;

/**
 * Quando comincia ogni parola: il modello non lo dice, si stima. La voce tiene un passo quasi
 * costante, quindi conta la lunghezza delle parole; i silenzi che si vedono nell'audio dopo una
 * virgola o un punto sono punti fermi, e l'errore non si trascina da una parte all'altra.
 */
final class Parole {
    private Parole() { }

    private static final int SILENZIO_MIN = 9; // finestre da 10 ms

    /** {primo carattere della parola, campione da cui si sente}, in ordine. */
    static int[][] tempi(String t, short[] pcm, int hertz) {
        List<int[]> parole = new ArrayList<>();         // {inizio, fine}
        for (int i = 0; i < t.length(); ) {
            while (i < t.length() && Character.isWhitespace(t.charAt(i))) i++;
            int a = i;
            while (i < t.length() && !Character.isWhitespace(t.charAt(i))) i++;
            if (i > a && peso(t, a, i) > 0) parole.add(new int[]{a, i});
        }
        int n = parole.size();
        int[][] r = new int[n][];
        if (n == 0) return r;
        List<int[]> silenzi = silenzi(pcm, hertz);      // {da, a} in campioni
        List<Integer> tagli = new ArrayList<>();        // la parola k chiude un inciso
        for (int k = 0; k + 1 < n; k++) if (pausa(t, parole.get(k))) tagli.add(k);
        int[][] scelti = abbina(t, parole, tagli, silenzi, pcm.length);
        int k = 0, da = 0;
        for (int c = 0; c <= tagli.size(); c++) {
            int[] s = c < tagli.size() ? scelti[c] : null;
            if (c < tagli.size() && s == null) continue; // pausa non trovata: si va dritti alla prossima
            int ultima = c < tagli.size() ? tagli.get(c) : n - 1;
            int a = s != null ? s[0] : pcm.length;
            float tutto = 0, qui = 0;
            for (int j = k; j <= ultima; j++) tutto += peso(t, parole.get(j)[0], parole.get(j)[1]);
            for (int j = k; j <= ultima; j++) {
                r[j] = new int[]{parole.get(j)[0], da + (int) ((a - da) * qui / tutto)};
                qui += peso(t, parole.get(j)[0], parole.get(j)[1]);
            }
            k = ultima + 1;
            if (s != null) da = s[1];
        }
        return r;
    }

    /** Lettere pronunciate, più un po' per lo stacco. 0 = solo segni. */
    private static float peso(String t, int a, int b) {
        float p = 0;
        for (int i = a; i < b; i++) {
            char c = t.charAt(i);
            if (Character.isDigit(c)) p += 4;
            else if (Character.isLetter(c)) p += c == 'h' || c == 'H' ? 0.2f : 1;
        }
        return p == 0 ? 0 : p + 0.8f;
    }

    private static boolean pausa(String t, int[] parola) {
        for (int i = parola[1] - 1; i > parola[0]; i--) {
            char c = t.charAt(i);
            if (",;:.!?…)—–".indexOf(c) >= 0) return true;
            if (Character.isLetterOrDigit(c)) return false;
        }
        return false;
    }

    /** A ogni punteggiatura il silenzio più vicino a dove dovrebbe cadere, in ordine. */
    private static int[][] abbina(String t, List<int[]> parole, List<Integer> tagli, List<int[]> silenzi, int fine) {
        int[][] r = new int[tagli.size()][];
        float tutto = 0;
        for (int[] p : parole) tutto += peso(t, p[0], p[1]);
        float voce = fine;
        for (int[] s : silenzi) voce -= s[1] - s[0];
        int primo = 0;
        for (int c = 0; c < r.length; c++) {
            float qui = 0;
            for (int j = 0; j <= tagli.get(c); j++) qui += peso(t, parole.get(j)[0], parole.get(j)[1]);
            float atteso = voce * qui / tutto, prima = 0, meglio = Float.MAX_VALUE;
            int quale = -1;
            for (int s = 0; s < silenzi.size(); s++) {
                float parlato = silenzi.get(s)[0] - prima;   // quanta voce c'è stata fin qui
                prima += silenzi.get(s)[1] - silenzi.get(s)[0];
                if (s < primo) continue;
                float d = Math.abs(parlato - atteso);
                if (d < meglio) { meglio = d; quale = s; }
            }
            if (quale < 0 || meglio > voce * 0.12f) continue;
            r[c] = silenzi.get(quale);
            primo = quale + 1;
        }
        return r;
    }

    private static List<int[]> silenzi(short[] x, int hertz) {
        int w = hertz / 100, k = x.length / w;
        float[] e = new float[k];
        float forte = 0;
        for (int i = 0; i < k; i++) {
            float s = 0;
            for (int j = i * w; j < (i + 1) * w; j++) s += (float) x[j] * x[j];
            e[i] = s / w;
            forte = Math.max(forte, e[i]);
        }
        List<int[]> r = new ArrayList<>();
        int da = -1;
        for (int i = 0; i <= k; i++) {
            boolean zitto = i < k && e[i] < forte * 5e-4f;
            if (zitto && da < 0) da = i;
            if (zitto || da < 0) continue;
            if (i < k && da > 0 && i - da >= SILENZIO_MIN) r.add(new int[]{da * w, i * w});
            da = -1;
        }
        return r;
    }
}
