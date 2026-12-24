package com.mauriziosavio.lettore;

/** Dove finiscono i campioni: un AudioTrack ({@link UscitaAudio}), nelle prove uno finto.
 *  Nessun metodo aspetta, a parte {@link #apri}. */
interface Uscita {
    /** Prepara l'uscita; innocuo se è già aperta. false = Android non la dà. */
    boolean apri(int hertz);

    /** Quanti campioni deve avere in pancia prima di cominciare a suonare. */
    int soglia();

    /** Mette in coda fino a n campioni e dice quanti ne ha presi (0 = piena, meno di 0 = guasta). */
    int scrivi(short[] pcm, int da, int n);

    /** Quanto in fretta suonare, senza cambiare il tono. Da chiamare a pancia vuota. */
    void velocita(float r);

    /** Campioni usciti davvero dall'ultimo {@link #taglia}. */
    long usciti();

    /** Silenzio immediato: butta quello che era in coda e il conto riparte da zero. */
    void taglia();

    void chiudi();
}
