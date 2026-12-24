package com.mauriziosavio.lettore;

import android.content.Context;
import android.media.AudioAttributes;
import android.os.Handler;
import android.os.SystemClock;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.speech.tts.Voice;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Il motore di sintesi vocale di Android (android.speech.tts) dietro {@link MotoreVoce}.
 * Qui c'è SOLO il dialogo con Android, difensivo: nessuna decisione su ripetizioni,
 * avanzamento o ripieghi, che stanno nella {@link Regia} e hanno le loro prove.
 */
final class MotoreSistema implements MotoreVoce {
    private final Context contesto;
    private final Handler main;
    private Ascolto ascolto;
    private TextToSpeech tts;
    private boolean pronto = false;
    private volatile String inUso = "";
    private boolean italiano = true;
    private boolean generativa = false; // la voce in uso è una delle nuove di Google
    private boolean soloClassica = false; // vale anche mentre il TTS si sta ancora legando
    private String ripiego = ""; // voce di riserva in uso perché la scelta non parla
    private boolean finito = false; // servizio distrutto: non si crea più nulla
    private boolean mancata = false; // la voce scelta non si è potuta impostare: si riprova alla prossima partenza
    private float rate = 1f;
    private final Marcatori marcatori = new Marcatori();

    MotoreSistema(Context c, Handler main) {
        this.contesto = c;
        this.main = main;
    }

    @Override public void ascolta(Ascolto a) { ascolto = a; }
    @Override public boolean pronto() { return tts != null && pronto; }
    @Override public boolean creato() { return tts != null; }

    @Override
    public void prepara() {
        if (tts != null || finito) return;
        try {
            /* il riferimento all'istanza creata da QUESTA chiamata: il Runnable sotto
               esce se nel frattempo il TTS è stato ricreato o il servizio distrutto */
            final TextToSpeech[] creato = new TextToSpeech[1];
            creato[0] = new TextToSpeech(contesto, status -> main.post(() -> {
                final TextToSpeech mio = creato[0];
                if (finito || mio == null || tts != mio) return;
                if (status != TextToSpeech.SUCCESS) {
                    chiudi();
                    if (ascolto != null) ascolto.suPronto(false);
                    return;
                }
                usaVoce();
                if (soloClassica && inUso.isEmpty()) {
                    // In mancanza di una classica non lasciar parlare la generativa predefinita.
                    chiudi();
                    if (ascolto != null) ascolto.suPronto(false);
                    return;
                }
                try {
                    mio.setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build());
                } catch (Throwable ignored) { }
                try { mio.setOnUtteranceProgressListener(orecchio(mio)); } catch (Throwable ignored) { }
                pronto = true;
                if (ascolto != null) ascolto.suPronto(true);
            }));
            tts = creato[0];
        } catch (Throwable ignored) { }
    }

    /** I callback di Android arrivano su thread Binder: qui si passa al thread principale,
     *  scartando quelli di un'istanza già sostituita. */
    private UtteranceProgressListener orecchio(final TextToSpeech mio) {
        return new UtteranceProgressListener() {
            private void porta(java.util.function.Consumer<Ascolto> notizia) {
                main.post(() -> { if (!finito && tts == mio && ascolto != null) notizia.accept(ascolto); });
            }
            @Override public void onStart(String id) {
                long ora = SystemClock.elapsedRealtime();
                marcatori.inizio(id, ora);
                porta(a -> a.suInizio(id, ora));
            }
            @Override public void onDone(String id) {
                long ora = SystemClock.elapsedRealtime();
                marcatori.fine(id, ora);
                porta(a -> a.suFine(id, ora));
            }
            @Override public void onError(String id) { porta(a -> a.suErrore(id, TextToSpeech.ERROR)); }
            @Override public void onError(String id, int code) { porta(a -> a.suErrore(id, code)); }
            @Override public void onRangeStart(String id, int start, int end, int frame) {
                int k = marcatori.parola(id, start, end, SystemClock.elapsedRealtime());
                if (k >= 0) porta(a -> a.suParola(id, k));
            }
        };
    }

    @Override
    public void velocita(float r) {
        rate = r;
        /* una voce appena scaricata può non essere ancora nell'elenco di QUESTA istanza */
        if (mancata && ripiego.isEmpty()) usaVoce();
        try { if (tts != null) tts.setSpeechRate(r); } catch (Throwable ignored) { }
    }

    @Override
    public boolean parla(String testo, String id, boolean svuota) {
        try {
            if (svuota) marcatori.svuota();
            if (generativa) marcatori.consegna(id, testo, rate);
            return tts != null && tts.speak(testo,
                svuota ? TextToSpeech.QUEUE_FLUSH : TextToSpeech.QUEUE_ADD, parametri(generativa), id) == TextToSpeech.SUCCESS;
        } catch (Throwable t) { return false; }
    }

    @Override
    public boolean silenzio(long ms, String id) {
        try {
            return tts != null
                && tts.playSilentUtterance(ms, TextToSpeech.QUEUE_ADD, id) == TextToSpeech.SUCCESS;
        } catch (Throwable t) { return false; }
    }

    @Override
    public void ferma() {
        marcatori.svuota();
        try { if (tts != null) tts.stop(); } catch (Throwable ignored) { }
    }

    @Override
    public void chiudi() {
        TextToSpeech vecchio = tts;
        tts = null;
        pronto = false;
        if (vecchio == null) return;
        try { vecchio.stop(); } catch (Throwable ignored) { }
        try { vecchio.shutdown(); } catch (Throwable ignored) { }
    }

    /** Il servizio muore: chiude e non riapre più. */
    void distruggi() {
        finito = true;
        chiudi();
    }

    @Override
    public void applicaVoce() {
        soloClassica = false;
        ripiego = "";
        usaVoce();
    }

    /** La voce di riserva se si è ripiegato, se no quella scelta dall'utente, se no la
     *  predefinita ({@link Voci#predefinita}). */
    private void usaVoce() {
        inUso = "";
        generativa = false;
        mancata = false;
        try {
            if (tts == null) return;
            int l = tts.setLanguage(Locale.ITALIAN);
            italiano = l != TextToSpeech.LANG_MISSING_DATA && l != TextToSpeech.LANG_NOT_SUPPORTED; // base di partenza, anche se l'elenco delle voci è vuoto
            if (soloClassica) {
                scegliClassica(null); // l'elenco può essere cambiato mentre il motore era chiuso
                return;
            }
            if (!ripiego.isEmpty() && imposta(ripiego)) return;
            String scelta = scelta(contesto);
            if (!scelta.isEmpty() && imposta(scelta)) return;
            mancata = !scelta.isEmpty();
            Voci.Voce v = Voci.predefinita(elenco(tts), nomePredefinita(tts));
            if (v != null) imposta(v.nome);
        } catch (Throwable ignored) { }
    }

    /** La voce scelta dall'utente ("" = mai scelta). */
    static String scelta(Context c) {
        String n = c.getSharedPreferences("lettura", Context.MODE_PRIVATE).getString("voce", "");
        return n != null ? n : "";
    }

    private boolean imposta(String nome) {
        if (!imposta(tts, nome)) return false;
        inUso = nome;
        italiano = true; // si scelgono solo voci italiane
        generativa = generativa(tts, nome);
        return true;
    }

    /** Applica una voce per nome; false = non c'è, o il motore non la vuole. */
    static boolean imposta(TextToSpeech t, String nome) {
        try {
            java.util.Set<Voice> tutte = t.getVoices();
            if (tutte != null) for (Voice v : tutte)
                if (nome.equals(v.getName())) return t.setVoice(v) == TextToSpeech.SUCCESS;
        } catch (Throwable ignored) { }
        return false;
    }

    static boolean generativa(TextToSpeech t, String nome) {
        return new Voci.Voce(nome, "it", 0, 0, false, false, motore(t)).generativa;
    }

    /** I parametri di un brano: alle voci generative si chiede di non farsi sostituire di nascosto. */
    static android.os.Bundle parametri(boolean generativa) {
        if (!generativa) return null;
        android.os.Bundle b = new android.os.Bundle();
        b.putString(Voci.SENZA_RIPIEGO_NASCOSTO, "true");
        return b;
    }

    private static String motore(TextToSpeech t) {
        try { return t.getDefaultEngine(); } catch (Throwable e) { return ""; }
    }

    static String nomePredefinita(TextToSpeech t) {
        try {
            Voice v = t.getDefaultVoice();
            return v != null ? v.getName() : "";
        } catch (Throwable e) { return ""; }
    }

    /** Nome della voce con cui si sta leggendo ("" = quella che decide il motore). */
    String inUso() { return inUso; }

    @Override public boolean italiano() { return italiano; }
    @Override public boolean delicata() { return generativa; }
    @Override public int limite() { return generativa ? Voci.limiteGenerative(rate) : Voci.LIMITE_CLASSICHE; }

    @Override
    public boolean ripiega() {
        try {
            if (tts == null) return false;
            String muta = inUso;
            if (muta.isEmpty()) { // la sceglie il motore: chiediamogli quale
                Voice v = tts.getVoice();
                if (v != null) muta = v.getName();
            }
            return scegliClassica(muta);
        } catch (Throwable t) { return false; }
    }

    @Override
    public boolean ripiegaClassica() {
        if (finito) return false;
        // Il doppio chiude il TTS quando passa alla neurale: spesso qui non esiste ancora.
        if (pronto() && !scegliClassica(null)) return false;
        soloClassica = true;
        return true;
    }

    private boolean scegliClassica(String esclusa) {
        try {
            Voci.Voce altra = Voci.ripiego(elenco(tts), esclusa, v -> imposta(v.nome));
            if (altra == null) return false; // nessuna classica si lascia impostare
            ripiego = altra.nome; // vale anche se il motore viene ricreato
            return true;
        } catch (Throwable t) { return false; }
    }

    /** Le voci del motore nella forma che serve a {@link Voci}. */
    static List<Voci.Voce> elenco(TextToSpeech t) {
        List<Voci.Voce> l = new ArrayList<>();
        java.util.Set<Voice> tutte = null;
        String motore = motore(t);
        try { tutte = t.getVoices(); } catch (Throwable ignored) { }
        if (tutte != null) for (Voice v : tutte) {
            try {
                l.add(new Voci.Voce(v.getName(), v.getLocale() != null ? v.getLocale().getLanguage() : "",
                    v.getQuality(), v.getLatency(), v.isNetworkConnectionRequired(),
                    v.getFeatures() != null
                        && v.getFeatures().contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED), motore));
            } catch (Throwable ignored) { }
        }
        return l;
    }
}
