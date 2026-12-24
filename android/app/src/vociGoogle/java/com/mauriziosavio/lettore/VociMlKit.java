package com.mauriziosavio.lettore;

import android.content.Context;

import androidx.annotation.RequiresApi;

import com.google.mlkit.common.MlKit;
import com.google.mlkit.genai.common.DownloadStatus;
import com.google.mlkit.genai.common.FeatureStatusResult;
import com.google.mlkit.genai.common.GenAiException;
import com.google.mlkit.genai.texttospeech.SpeechSynthesis;
import com.google.mlkit.genai.texttospeech.SpeechSynthesizer;
import com.google.mlkit.genai.texttospeech.SpeechSynthesizerOptions;
import com.google.mlkit.genai.texttospeech.VoiceInfo;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import kotlin.Unit;
import kotlin.coroutines.Continuation;
import kotlin.coroutines.EmptyCoroutineContext;
import kotlin.jvm.functions.Function2;
import kotlinx.coroutines.BuildersKt;
import kotlinx.coroutines.CoroutineScope;

/**
 * L'UNICA classe che tocca ML Kit (genai-text-to-speech, alpha). Entra nell'APK solo con
 * -PvociGoogle; {@link PonteVoci} la cerca per nome e la crea solo da Android 11 in su. Le funzioni "suspend" di Kotlin si chiamano da Java con
 * runBlocking: niente Kotlin nel progetto, e interrompere il thread annulla la richiesta.
 *
 * Cose verificate nella libreria 1.0.0-alpha2:
 *  - le opzioni si costruiscono col builder: i valori predefiniti di Kotlin sono stati tolti;
 *  - il nome di una voce è quello di TextToSpeech senza "-local";
 *  - l'elenco vuoto non dice perché: lo dice checkStatus su una voce qualunque;
 *  - un client ricorda per sempre l'esito del controllo sulla versione dell'app di Google e
 *    l'elenco delle voci: se ne apre uno nuovo ogni volta, così dopo un aggiornamento si vede.
 */
@RequiresApi(30)
final class VociMlKit implements ServizioVoci {
    private static final Locale ITALIANO = Locale.forLanguageTag("it-IT");
    private static final String CODA = "-local";
    private static boolean avviato = false;

    private final Context contesto;
    private volatile String ultimeVoci = "mai chieste", ultimoScarico = "nessuno";

    VociMlKit(Context c) { contesto = c.getApplicationContext(); }

    private SpeechSynthesizer apri() {
        synchronized (VociMlKit.class) {
            if (!avviato) { // il manifesto toglie l'avvio automatico: su chi non può averle non parte niente
                try { MlKit.initialize(contesto); } catch (IllegalStateException giaFatto) { }
                avviato = true;
            }
        }
        return SpeechSynthesis.getClient(
            SpeechSynthesizerOptions.builder(ITALIANO).setVoiceFallbackEnabled(false).build());
    }

    private static <T> T aspetta(Function2<CoroutineScope, Continuation<? super T>, Object> f) throws InterruptedException {
        return BuildersKt.runBlocking(EmptyCoroutineContext.INSTANCE, f);
    }

    private static List<VoiceInfo> elenco(SpeechSynthesizer s) throws InterruptedException {
        List<VoiceInfo> l = aspetta((scope, c) -> s.getSupportedVoices(ITALIANO, c));
        return l != null ? l : new ArrayList<>();
    }

    private static FeatureStatusResult controlla(SpeechSynthesizer s, VoiceInfo v) throws InterruptedException {
        return aspetta((scope, c) -> s.checkStatus(v, c));
    }

    private static String nome(VoiceInfo v) {
        String n = v.getName().toLowerCase(Locale.ROOT);
        return n.endsWith(CODA) ? n : n + CODA;
    }

    private static VoiceInfo trova(SpeechSynthesizer s, String nome) throws InterruptedException {
        for (VoiceInfo v : elenco(s)) if (nome(v).equals(nome)) return v;
        return null;
    }

    @Override
    public List<Voce> voci() throws Exception {
        List<Voce> l = new ArrayList<>();
        StringBuilder g = new StringBuilder();
        try (SpeechSynthesizer s = apri()) {
            for (VoiceInfo v : elenco(s)) {
                FeatureStatusResult r = controlla(s, v);
                l.add(new Voce(nome(v), r.getStatus(), r.getUnavailableReason()));
                g.append("\n  ").append(v.getName()).append(" stato=").append(r.getStatus())
                    .append(" motivo=").append(r.getUnavailableReason());
            }
        }
        ultimeVoci = (l.size() == 1 ? "1 voce disponibile" : l.size() + " voci disponibili") + g;
        return l;
    }

    @Override
    public int perche() throws Exception {
        try (SpeechSynthesizer s = apri()) {
            FeatureStatusResult r = controlla(s, new VoiceInfo("it-it-x-star02", ITALIANO, VoiceInfo.Gender.FEMALE, ""));
            ultimeVoci = "nessuna offerta, stato=" + r.getStatus() + " motivo=" + r.getUnavailableReason();
            return r.getUnavailableReason();
        }
    }

    @Override
    public int stato(String nome) throws Exception {
        try (SpeechSynthesizer s = apri()) {
            VoiceInfo v = trova(s, nome);
            return v == null ? NO : controlla(s, v).getStatus();
        }
    }

    @Override
    public String scarica(String nome, Avanzamento a) throws Exception {
        ultimoScarico = nome + ": chiesto";
        try (SpeechSynthesizer s = apri()) {
            VoiceInfo v = trova(s, nome);
            if (v == null) return ultimoScarico = nome + ": voce non più offerta";
            long[] totali = {0};
            String[] esito = {"download terminato senza conferma"};
            VociMlKit.<Unit>aspetta((scope, c) -> s.download(v).collect((passo, k) -> {
                if (passo instanceof DownloadStatus.DownloadStarted) {
                    totali[0] = ((DownloadStatus.DownloadStarted) passo).getBytesToDownload();
                    a.passo(0, totali[0]);
                } else if (passo instanceof DownloadStatus.DownloadProgress) {
                    a.passo(((DownloadStatus.DownloadProgress) passo).getTotalBytesDownloaded(), totali[0]);
                } else if (passo instanceof DownloadStatus.DownloadCompleted) {
                    esito[0] = null;
                } else if (passo instanceof DownloadStatus.DownloadFailed) {
                    GenAiException e = ((DownloadStatus.DownloadFailed) passo).getE();
                    esito[0] = "codice " + e.getErrorCode() + ": " + e.getMessage();
                }
                return Unit.INSTANCE;
            }, c));
            ultimoScarico = nome + ": " + (esito[0] == null ? "completato" : esito[0]);
            return esito[0];
        }
    }

    @Override
    public String grezzo() { return "Voci: " + ultimeVoci + "\nUltimo scaricamento: " + ultimoScarico; }
}
