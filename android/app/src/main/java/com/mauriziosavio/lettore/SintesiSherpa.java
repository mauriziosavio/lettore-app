package com.mauriziosavio.lettore;

import com.k2fsa.sherpa.onnx.GenerationConfig;
import com.k2fsa.sherpa.onnx.OfflineTts;
import com.k2fsa.sherpa.onnx.OfflineTtsConfig;
import com.k2fsa.sherpa.onnx.OfflineTtsSupertonicModelConfig;

import java.io.File;
import java.util.Collections;

/** Supertonic 3 dentro sherpa-onnx. La memoria, il lucchetto e la sorveglianza sono
 *  comuni a tutta l'app. Solo qui si tocca la libreria nativa. */
final class SintesiSherpa extends Sintesi.Condivisa {
    static final Memoria MEMORIA = new Memoria(SintesiSherpa::apri, () -> System.nanoTime() / 1_000_000);

    SintesiSherpa(Casa casa) { super(MEMORIA, casa); }

    private static Sintesi apri(File cartella, int fili) {
        String d = cartella.getPath() + "/";
        OfflineTtsConfig c = new OfflineTtsConfig();
        c.getModel().setSupertonic(new OfflineTtsSupertonicModelConfig(
            d + "duration_predictor.int8.onnx", d + "text_encoder.int8.onnx", d + "vector_estimator.int8.onnx",
            d + "vocoder.int8.onnx", d + "tts.json", d + "unicode_indexer.bin", d + "voice.bin"));
        c.getModel().setNumThreads(fili);
        c.getModel().setProvider("cpu");
        c.setMaxNumSentences(1);
        OfflineTts modello = new OfflineTts(null, c);
        return new Sintesi() {
            @Override public void carica() { } // già aperto
            @Override public int hertz() { return modello.sampleRate(); }
            @Override public void libera() { modello.release(); }

            @Override public float[] genera(String testo, int voce, int passi) {
                GenerationConfig g = new GenerationConfig();
                g.setSid(voce);
                g.setNumSteps(passi);
                g.setSpeed(1f);
                g.setExtra(Collections.singletonMap("lang", "it"));
                return modello.generateWithConfig(testo, g).getSamples();
            }
        };
    }
}
