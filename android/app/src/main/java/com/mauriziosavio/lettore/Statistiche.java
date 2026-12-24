package com.mauriziosavio.lettore;

/**
 * I conti dell'ascolto: secondi di oggi e in tutto, libri finiti. Senza Android, così si
 * provano: il servizio dice l'ora e dove stanno i numeri. Tutto sul thread principale
 * (sessione() si legge anche da altri).
 */
final class Statistiche {
    /** Dove stanno i conti (nel telefono: le preferenze). */
    interface Disco {
        long totale();
        String giorno();  // il giorno a cui si riferisce oggi()
        long oggi();
        int libri();
        void scrivi(long totale, String giorno, long oggi, int libri);
    }

    private volatile long inizio = 0; // da quando sta leggendo (0 = non legge)

    void parte(long ora) { if (inizio == 0) inizio = ora; }

    /** Secondi di ascolto non ancora scritti. */
    long sessione(long ora) {
        long i = inizio;
        return i == 0 ? 0 : Math.max(0, (ora - i) / 1000);
    }

    void ferma(Disco d, long ora, String giorno) {
        if (inizio == 0) return;
        long sec = (ora - inizio) / 1000;
        inizio = 0;
        if (sec <= 0 || sec > 24 * 3600) return;
        long og = giorno.equals(d.giorno()) ? d.oggi() : 0;
        d.scrivi(d.totale() + sec, giorno, og + sec, d.libri());
    }

    /** Ogni 5 minuti i secondi vanno al sicuro: un processo ucciso non si porta via la
     *  serata, e a cavallo di mezzanotte ognuno finisce nel suo giorno. */
    void versa(Disco d, long ora, String giorno) {
        if (inizio == 0 || ora - inizio < 5 * 60_000) return;
        ferma(d, ora, giorno);
        parte(ora);
    }

    /** Da una copia di sicurezza: resta il numero più alto. Prima si versa la sessione aperta
     *  (la copia può già comprenderla): sul disco finisce subito il totale intero, e un
     *  processo ucciso un momento dopo non perde i secondi appena ripristinati. */
    void unisci(Disco d, long ora, String giorno, long totale, int libri, long oggi) {
        boolean leggeva = inizio != 0;
        ferma(d, ora, giorno);
        long og = giorno.equals(d.giorno()) ? d.oggi() : 0;
        d.scrivi(Math.max(d.totale(), totale), giorno, Math.max(og, oggi), Math.max(d.libri(), libri));
        if (leggeva) parte(ora);
    }
}
