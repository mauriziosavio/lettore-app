package com.mauriziosavio.lettore;

/**
 * Taglia una frase lunga in parti che il motore regge. Le voci generative di Google
 * hanno un tetto di circa 11 secondi per brano: oltre, troncano o falliscono. Per tutto
 * il resto del programma la frase resta UNA: i tagli sono un fatto tra regia e motore.
 */
final class Brani {
    private Brani() { }

    private static final int RESTO_MINIMO = 25; // meglio non lasciare una coda di due parole

    /** Dove finisce la parte di t che comincia a "da" e pesa al massimo "max": alla
     *  punteggiatura forte, se no a una virgola, se no a uno spazio. */
    static int fine(String t, int da, int max) {
        int n = t.length(), a = da, peso = 0;
        while (a < n && peso + peso(t.charAt(a)) <= max) peso += peso(t.charAt(a++));
        if (a >= n) return n;
        if (a == da) a = da + 1;
        int minimo = da + (a - da) * 2 / 5, forte = -1, virgola = -1, spazio = -1;
        for (int k = da + 1; k <= a; k++) {
            if (!Character.isWhitespace(t.charAt(k))) continue; // "1,5" e "l'11:30" non si toccano
            if (n - k < RESTO_MINIMO && spazio > minimo) break;
            spazio = k;
            if (k < minimo) continue;
            char c = t.charAt(k - 1);
            if (";:.!?…—–".indexOf(c) >= 0) forte = k;
            else if (c == ',' || c == ')') virgola = k;
        }
        if (forte > 0) return forte;
        if (virgola > 0) return virgola;
        if (spazio > da) return spazio;
        /* una parola sola più lunga del massimo: taglio netto, ma non dentro un carattere doppio */
        return a > da + 1 && Character.isHighSurrogate(t.charAt(a - 1)) ? a - 1 : a;
    }

    /** Da dove riprendere dopo un'interruzione alla parola k: dall'ultimo segno di
     *  punteggiatura vicino, se no dall'inizio di quella parola. */
    static int ripresa(String t, int k) {
        k = Math.min(k, t.length() - 1);
        while (k > 0 && !Character.isWhitespace(t.charAt(k - 1))) k--;
        for (int j = k; j > 1 && k - j < 60; j--)
            if (Character.isWhitespace(t.charAt(j - 1)) && ",;:.!?…)—–".indexOf(t.charAt(j - 2)) >= 0) return j;
        return Math.max(0, k);
    }

    /** Il primo carattere utile da k in poi: lo spazio del taglio non si legge. */
    static int prossimo(String t, int k) {
        while (k < t.length() && Character.isWhitespace(t.charAt(k))) k++;
        return k;
    }

    /** Una cifra si pronuncia in quanto quattro lettere ("1987"). */
    private static int peso(char c) { return Character.isDigit(c) ? 4 : 1; }
}
