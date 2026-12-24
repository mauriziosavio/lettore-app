package com.mauriziosavio.lettore;

/**
 * Il modello che trasforma un testo in campioni audio: in pratica Supertonic dentro
 * sherpa-onnx ({@link SintesiSherpa}), nelle prove uno finto. Ogni metodo blocca finché non ha
 * finito, e una sintesi cominciata non si può interrompere: mai dal thread principale. Se
 * chiamano in due (un motore che si chiude mentre un altro nasce) si mette in fila da sé.
 */
interface Sintesi {
    /** Mette il modello in memoria, se non c'è già: può volerci un secondo o due. */
    void carica() throws Exception;

    /** Campioni al secondo di quello che esce da {@link #genera}. */
    int hertz();

    /** Campioni tra -1 e 1, sempre alla velocità naturale: chiedere al modello di correre gli fa
     *  mangiare le parole (a 1,5× ne sbaglia una su dieci, a 1,75× quattro). Se qualcosa non va lancia: anche un Error (memoria, libreria). */
    float[] genera(String testo, int voce, int passi) throws Exception;

    /** Restituisce la memoria del modello; la prossima genera() lo ricarica. */
    void libera();
}
