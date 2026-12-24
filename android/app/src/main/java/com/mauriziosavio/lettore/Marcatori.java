package com.mauriziosavio.lettore;

import java.util.HashMap;
import java.util.Map;

/**
 * Le voci generative dicono a che parola sono, ma in modo tutto loro:
 *  - contano i caratteri per intero (code point): un'emoji sposta di uno tutto il seguito;
 *  - l'orologio delle parole è quello della velocità 1×: a 1,5× l'avviso arriva tardi, a
 *    0,8× in anticipo, e l'evidenziazione (e il punto di ripresa dopo il navigatore) sbaglia.
 * Qui le posizioni tornano quelle vere. Se il motore un giorno le scalasse da solo ce ne si
 * accorge a fine brano, confrontando l'ultima parola annunciata con la durata, e si smette
 * di correggere. Per le voci classiche non si tocca niente.
 *
 * I metodi arrivano da thread diversi (consegna dal principale, avvisi dal Binder).
 */
final class Marcatori {
    private static final class Brano {
        String testo;
        float ritmo;
        long inizio = -1, quando;
        int ultima = -1, avvisi = 0;
    }

    private final Map<String, Brano> brani = new HashMap<>();
    private int prove = 0; // > 0 = le posizioni vanno corrette, < 0 = sono già giuste

    /** La velocità vera per quella chiesta: sotto 1× il motore di Google rallenta la metà
     *  (0,8 → 0,875), con tutte le voci. */
    static float ritmo(float r) {
        return r >= 1 ? Math.min(r, 4f) : 0.5f + (Math.max(r, 0.2f) - 0.2f) / 0.8f * 0.5f;
    }

    synchronized void consegna(String id, String testo, float velocita) {
        Brano b = new Brano();
        b.testo = testo;
        b.ritmo = ritmo(velocita);
        brani.put(id, b);
    }

    synchronized void svuota() { brani.clear(); }

    synchronized void inizio(String id, long ora) {
        Brano b = brani.get(id);
        if (b != null) b.inizio = ora;
    }

    /** Il carattere a cui è davvero la voce; -1 = avviso senza senso, da ignorare. */
    synchronized int parola(String id, int da, int a, long ora) {
        Brano b = brani.get(id);
        if (b == null) return da; // voce classica
        String t = b.testo;
        if (da < 0 || a <= da || a > t.codePointCount(0, t.length())) return -1;
        int k = t.offsetByCodePoints(0, da);
        b.ultima = k;
        b.quando = ora;
        b.avvisi++;
        if (prove < 0 || b.ritmo == 1f) return k;
        k = Math.min(t.length() - 1, Math.round(k * b.ritmo));
        while (k > 0 && !Character.isWhitespace(t.charAt(k - 1))) k--;
        return k;
    }

    synchronized void fine(String id, long ora) {
        Brano b = brani.remove(id);
        /* serve un brano lungo e una velocità lontana da 1×, se no è solo rumore */
        if (b == null || b.inizio < 0 || b.avvisi < 5 || b.testo.length() < 60 || ora - b.inizio < 2500
            || Math.abs(Math.log(b.ritmo)) < 0.12) return;
        /* quanto testo annunciato per quanto tempo: 1 = orologio giusto, 1/ritmo = quello di 1× */
        double q = ((double) b.ultima / b.testo.length()) / ((double) (b.quando - b.inizio) / (ora - b.inizio));
        if (!(q > 0) || Double.isInfinite(q)) return;
        boolean daCorreggere = Math.abs(Math.log(q * b.ritmo)) < Math.abs(Math.log(q));
        prove = Math.max(-3, Math.min(3, prove + (daCorreggere ? 1 : -1)));
    }
}
