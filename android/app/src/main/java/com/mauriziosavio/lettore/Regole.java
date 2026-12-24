package com.mauriziosavio.lettore;

/** Piccole decisioni del servizio che non hanno bisogno di Android (e quindi si provano). */
final class Regole {
    private Regole() { }

    enum Salto { APPLICA, SOLO_VELOCITA, SOLO_SEGNALIBRO, RIFIUTA }

    /**
     * Cosa fare di un salta() arrivato dal JS. Nel servizio può esserci un libro diverso
     * da quello aperto nell'app (fatto partire da Android Auto o dalla notifica): un
     * comando per un altro libro, o che non dice per quale, non deve spostarlo né
     * toccarne il segnalibro. Con RIFIUTA il JS riceve {ok:false} e manda play().
     * Fa eccezione la sola velocità (a < 0, niente leggi): è di chi ascolta, vale per
     * qualunque libro e non ne sposta nessuno.
     */
    static Salto salto(String richiesta, String nelServizio, boolean haLibro, boolean leggi,
                       int a, float rate) {
        String r = richiesta != null ? richiesta : "", s = nelServizio != null ? nelServizio : "";
        if (a < 0 && !leggi && rate > 0) return Salto.SOLO_VELOCITA;
        if (haLibro) return r.equals(s) ? Salto.APPLICA : Salto.RIFIUTA;
        /* senza libro in memoria non si può leggere (sarebbe un "in lettura" muto) */
        return leggi || r.isEmpty() ? Salto.RIFIUTA : Salto.SOLO_SEGNALIBRO;
    }

    /**
     * Prima frase della pagina pg (pagine cresce con le frasi: ricerca binaria), -1 se la
     * pagina non esiste: chi ha chiesto "pagina 900" di un libro di 300 è stato capito
     * male, e finire sull'ultima frase gli farebbe perdere il segno. Le pagine finali
     * senza testo portano all'inizio dell'ultima pagina che ne ha.
     */
    static int frasePerPagina(int[] pagine, int numPages, int pg) {
        if (pagine == null || pagine.length == 0 || pg <= 0) return -1;
        int ultima = pagine[pagine.length - 1];
        if (pg > Math.max(ultima, numPages)) return -1;
        pg = Math.min(pg, ultima);
        int lo = 0, hi = pagine.length - 1;
        while (lo < hi) {
            int m = (lo + hi) >>> 1;
            if (pagine[m] >= pg) hi = m; else lo = m + 1;
        }
        return lo;
    }

    /** A freddo comanda la velocità salvata a ogni cambio; quella scritta nel file del
     *  libro è solo quella dell'ultimo play. */
    static float velocita(float salvata, float nelLibro) {
        return salvata > 0 ? salvata : nelLibro > 0 ? nelLibro : 1f;
    }
}
