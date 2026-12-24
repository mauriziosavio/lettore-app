package com.mauriziosavio.lettore;

import com.k2fsa.sherpa.onnx.GenerationConfig;
import com.k2fsa.sherpa.onnx.OfflineTts;
import com.k2fsa.sherpa.onnx.OfflineTtsConfig;
import com.k2fsa.sherpa.onnx.OfflineTtsSupertonicModelConfig;

import java.io.File;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * Supertonic 3 dentro sherpa-onnx. In memoria ce n'è al massimo UNO per tutta l'app (pesa
 * centinaia di MB): chi legge il libro e chi fa sentire l'assaggio passano dallo stesso
 * lucchetto, e il modello se ne va quando non serve più a nessuno dei due.
 */
final class SintesiSherpa implements Sintesi {

    /** Quello che serve per aprirlo. */
    interface Casa {
        /** La cartella coi file già controllati; lancia se non c'è. */
        File cartella() throws Exception;
        int fili();
        /** Si sta per entrare nella libreria nativa: se l'app muore, alla prossima si saprà. */
        void entro();
        void uscito();
    }

    private static final Object LUCCHETTO = new Object();
    private static OfflineTts modello;
    private static int hertz;
    private static boolean parlato;      // questo modello ha già prodotto audio
    private static final Set<Object> UTENTI = new HashSet<>();

    private final Casa casa;

    SintesiSherpa(Casa c) { casa = c; }

    @Override
    public void carica() throws Exception {
        synchronized (LUCCHETTO) {
            UTENTI.add(this);
            if (modello == null) apri(casa.fili());
        }
    }

    private void apri(int fili) throws Exception {
        String d = casa.cartella().getPath() + "/";
        OfflineTtsConfig c = new OfflineTtsConfig();
        c.getModel().setSupertonic(new OfflineTtsSupertonicModelConfig(
            d + "duration_predictor.int8.onnx", d + "text_encoder.int8.onnx", d + "vector_estimator.int8.onnx",
            d + "vocoder.int8.onnx", d + "tts.json", d + "unicode_indexer.bin", d + "voice.bin"));
        c.getModel().setNumThreads(fili);
        c.getModel().setProvider("cpu");
        c.setMaxNumSentences(1);
        parlato = false;
        casa.entro();
        try { modello = new OfflineTts(null, c); } finally { casa.uscito(); } // un'eccezione non è un crash
        hertz = modello.sampleRate();
    }

    @Override public int hertz() { synchronized (LUCCHETTO) { return hertz; } }

    @Override
    public float[] genera(String testo, int voce, int passi) throws Exception {
        synchronized (LUCCHETTO) {
            carica(); // l'altro utente può averlo liberato
            GenerationConfig g = new GenerationConfig();
            g.setSid(voce);
            g.setNumSteps(passi);
            g.setSpeed(1f);
            g.setExtra(Collections.singletonMap("lang", "it"));
            if (parlato) return modello.generateWithConfig(testo, g).getSamples();
            casa.entro();
            try { return modello.generateWithConfig(testo, g).getSamples(); } finally { parlato = true; casa.uscito(); }
        }
    }

    @Override
    public void libera() {
        synchronized (LUCCHETTO) {
            UTENTI.remove(this);
            if (UTENTI.isEmpty()) chiudi();
        }
    }

    private static void chiudi() {
        OfflineTts m = modello;
        modello = null;
        if (m != null) m.release();
    }

    /** Quanto ci mette, con quel numero di fili, rispetto alla durata dell'audio (la prima
     *  sintesi non conta: scalda). Lancia se quello che esce non è una voce. */
    float prova(int fili, String testo, int voce, int passi) throws Exception {
        synchronized (LUCCHETTO) {
            chiudi();
            apri(fili);
            try {
                genera("Prova.", voce, passi);
                long t0 = System.nanoTime();
                float[] x = genera(testo, voce, passi);
                float secondi = (System.nanoTime() - t0) / 1e9f;
                short[] pcm = Suono.prepara(x, hertz);
                if (pcm == null || pcm.length < hertz) throw new IllegalStateException("prova muta");
                return secondi * hertz / x.length;
            } finally { chiudi(); }  // chi sta leggendo lo riapre, coi fili giusti
        }
    }
}
