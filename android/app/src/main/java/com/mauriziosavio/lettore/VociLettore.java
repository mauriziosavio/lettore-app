package com.mauriziosavio.lettore;

/** Le voci dentro l'app: nomi, etichette e il pacchetto che le contiene (tutte e quattro:
 *  il modello è uno solo). Scelte al banco tra le dieci di Supertonic 3. */
final class VociLettore {
    private VociLettore() { }

    static final String PACCHETTO = "lettore-it", PREFISSO = PACCHETTO + "-";

    /** Il numero è quello della voce nel modello, dalla migliore. */
    private static final int[] NUMERI = {4, 6, 0, 8};
    private static final String[] ETICHETTE = {
        "Donna, tono medio", "Uomo, tono basso", "Donna, tono chiaro", "Uomo, tono medio"};

    /* L'indirizzo è quello dove il proprietario pubblicherà il pacchetto fatto da
       voce-lettore/prepara.py: finché non c'è, lo scaricamento risponde "scaricamento".
       Le impronte sono dei file dentro, uguali a quelle del pacchetto ufficiale di sherpa-onnx. */
    static final Magazzino.Pacchetto SUPERTONIC = new Magazzino.Pacchetto("supertonic3-1",
        "https://github.com/mauriziosavio/lettore-app/releases/download/voce-lettore-1/voce-lettore-1.zip", 124_000_000L)
        .con("duration_predictor.int8.onnx", 3_700_147, "c3eb91414d5ff8a7a239b7fe9e34e7e2bf8a8140d8375ffb14718b1c639325db")
        .con("text_encoder.int8.onnx", 36_416_150, "c7befd5ea8c3119769e8a6c1486c4edc6a3bc8365c67621c881bbb774b9902ff")
        .con("vector_estimator.int8.onnx", 78_400_833, "20cd86fa5c6effedfda0e7cffe5b0569ca401c440a0c3a1d72bf39286c0db3fd")
        .con("vocoder.int8.onnx", 25_991_073, "e923d60f53f95eb1ce235f1dc33ec56d9c057823c96fa6f8acf98f32b0da6152")
        .con("tts.json", 8_253, "42078d3aef1cd43ab43021f3c54f47d2d75ceb4e75f627f118890128b06a0d09")
        .con("unicode_indexer.bin", 262_144, "8402ca48e5189a8950138580b0fff64db6f072f24ac07cd54ba8b2fbb9883b30")
        .con("voice.bin", 517_168, "67d5209b0ee8ce6c74105ffbe12fe6a7628aea3b4ba2fcb308a4a67938a93ce8")
        /* la licenza del modello viaggia col modello: lo chiede la licenza */
        .con("AVVISO.txt", 1_670, "8acbd07784ebed0aecdd85bb324cf96865916fe565ee788097b0bd78c6fcc3ce")
        .con("LICENZA-CODICE.txt", 1_070, "0dfe0d0ba84416fe3879d9a34f4909d8d0137c78d1e95834177b0414ac096fa2")
        .con("LICENZA-MODELLO.txt", 15_007, "0d944a9110fed9a9602d60e0423a272903e7bd21ab060490774efc77c2275e9f");

    static int quante() { return NUMERI.length; }
    static String nome(int k) { return PREFISSO + NUMERI[k]; }
    static String nomeDi(int numero) { return PREFISSO + numero; }
    static String etichetta(int k) { return ETICHETTE[k]; }

    /** 4 per "lettore-it-4"; -1 se non è una voce del Lettore. */
    static int numero(String nome) {
        for (int n : NUMERI) if (nomeDi(n).equals(nome)) return n;
        return -1;
    }
}
