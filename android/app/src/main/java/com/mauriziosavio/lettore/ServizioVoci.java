package com.mauriziosavio.lettore;

import java.util.List;

/**
 * Chi sa quali voci generative esistono per questo telefono e le fa scaricare: in pratica
 * ML Kit di Google (VociMlKit, solo con -PvociGoogle), nelle prove uno finto. Serve SOLO a questo: a
 * leggere è sempre android.speech.tts. Tutti i metodi aspettano la risposta (mai sul thread
 * principale) e si possono interrompere.
 */
interface ServizioVoci {
    /* gli stessi numeri di FeatureStatus */
    int NO = 0, SCARICABILE = 1, INSCARICAMENTO = 2, PRONTA = 3;

    /* perché NO: gli stessi numeri di FeatureStatusResult.UnavailableReason */
    int IGNOTO = 1, PASSEGGERO = 2, ANDROID_VECCHIO = 3, TELEFONO = 4, LINGUA = 5,
        GOOGLE_MANCA = 6, GOOGLE_VECCHIO = 7, VOCE_RITIRATA = 8;

    final class Voce {
        final String nome;       // come in TextToSpeech: "it-it-x-star02-local"
        final int stato, perche;
        Voce(String nome, int stato, int perche) { this.nome = nome; this.stato = stato; this.perche = perche; }
    }

    interface Avanzamento { void passo(long scaricati, long totali); } // totali 0 = non si sa

    /** Le voci italiane offerte; vuoto = nessuna, e allora si chiede {@link #perche}. */
    List<Voce> voci() throws Exception;

    int perche() throws Exception;

    int stato(String nome) throws Exception;

    /** Scarica e aspetta la fine. Risponde null se è andata bene, se no quello che ha detto
     *  Google, parola per parola (vedi {@link VociNaturali#esito}). */
    String scarica(String nome, Avanzamento a) throws Exception;

    /** Le ultime risposte grezze, per «Copia dettagli». */
    String grezzo();
}
