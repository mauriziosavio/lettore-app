package com.mauriziosavio.lettore;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import androidx.activity.result.ActivityResult;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.ActivityCallback;
import com.getcapacitor.annotation.CapacitorPlugin;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * Ponte JS ⇄ motore di lettura nativo.
 * JS → nativo: play(coda completa), riprendi, pause, salta, getPos, stop, timer, voci, setVoce,
 * vociNaturali, scaricaVoce, annullaScaricamento, dettagliVoci, fileInArrivo, fileRicevuto,
 * salvaCopia, unisciStat.
 * Nativo → JS: evento "mediaAction" {azione: pos|stato|fine|parola|voceko|errore, i, playing, chiave, passo}
 * e {azione: "anteprima", stato: "fine"|"errore", nome} quando finisce l'assaggio di una voce;
 * {azione: "scaricamento", id, stato, …} per le voci da scaricare (vedi vociNaturali e voceLettore);
 * {azione: "timer", capitolo, i} quando il timer ferma la lettura; {azione: "file", id, stato, …}
 * per un libro mandato da un'altra app (vedi fileInArrivo).
 */
@CapacitorPlugin(name = "LetturaService")
public class LetturaServicePlugin extends Plugin {

    private static volatile LetturaServicePlugin instance;

    /* TTS di servizio del plugin: serve solo per elencare le voci e far sentire
       l'anteprima quando si cambia voce da fermi (il motore vero vive nel servizio).
       Tutto lo stato qui sotto è protetto dal lock di vttsAttesa. */
    private volatile android.speech.tts.TextToSpeech vtts;
    private volatile boolean vttsPronto = false;
    private boolean vttsAvvio = false;      // inizializzazione in corso
    private boolean pluginDistrutto = false;
    private final List<Runnable> vttsAttesa = new ArrayList<>();

    @Override
    public void load() {
        instance = this;
    }

    /** Esegue r quando il TTS di servizio è inizializzato (o subito, se fallisce). */
    private void conVoce(Runnable r) {
        main.removeCallbacks(riposo);
        main.postDelayed(riposo, VTTS_RIPOSO);
        boolean subito = false, crea = false;
        synchronized (vttsAttesa) {
            if (vtts != null && vttsPronto) {
                subito = true;
            } else {
                vttsAttesa.add(r);
                if (!vttsAvvio) { vttsAvvio = true; crea = true; }
            }
        }
        if (subito) { try { r.run(); } catch (Throwable ignored) { } return; }
        if (!crea) return;
        /* onInit può arrivare anche DENTRO il costruttore (motore non legabile), prima
           che il riferimento sia assegnato: chi dei due arriva per secondo conclude */
        final android.speech.tts.TextToSpeech[] creato = new android.speech.tts.TextToSpeech[1];
        final int[] esito = new int[]{0}; // 0 = in attesa, 1 = pronto, 2 = fallito
        try {
            android.speech.tts.TextToSpeech t = new android.speech.tts.TextToSpeech(
                getContext().getApplicationContext(), st -> {
                    android.speech.tts.TextToSpeech fatto = null;
                    boolean ok;
                    synchronized (vttsAttesa) {
                        esito[0] = st == android.speech.tts.TextToSpeech.SUCCESS ? 1 : 2;
                        ok = esito[0] == 1;
                        fatto = creato[0];
                    }
                    if (fatto != null) initVoceFinita(fatto, ok);
                });
            boolean giaConcluso;
            boolean riuscito;
            synchronized (vttsAttesa) {
                creato[0] = t;
                vtts = t;
                giaConcluso = esito[0] != 0;
                riuscito = esito[0] == 1;
            }
            if (giaConcluso) initVoceFinita(t, riuscito);
        } catch (Throwable e) {
            initVoceFinita(null, false);
        }
    }

    /** Fine dell'inizializzazione del TTS di servizio: se fallita lo chiude e lo
     *  dimentica (al prossimo uso si ritenta); poi esegue le richieste in attesa. */
    private void initVoceFinita(android.speech.tts.TextToSpeech t, boolean ok) {
        List<Runnable> coda;
        boolean chiudi;
        synchronized (vttsAttesa) {
            vttsAvvio = false;
            chiudi = !ok || t == null || pluginDistrutto;
            if (!chiudi) {
                vtts = t;
                vttsPronto = true;
            } else {
                if (vtts == t) vtts = null;
                vttsPronto = false;
            }
            coda = new ArrayList<>(vttsAttesa);
            vttsAttesa.clear();
        }
        if (chiudi && t != null) { try { t.shutdown(); } catch (Throwable ignored) { } }
        for (Runnable x : coda) { try { x.run(); } catch (Throwable ignored) { } }
    }

    private volatile boolean visibile = true;
    @Override protected void handleOnStart() { super.handleOnStart(); visibile = true; }
    @Override protected void handleOnStop() { visibile = false; super.handleOnStop(); }

    @Override
    protected void handleOnDestroy() {
        anteprima.ferma();
        main.removeCallbacksAndMessages(null);
        assaggioLettore.chiudi();
        android.speech.tts.TextToSpeech t;
        synchronized (vttsAttesa) {
            pluginDistrutto = true;
            t = vtts;
            vtts = null;
            vttsPronto = false;
        }
        try { if (t != null) { t.stop(); t.shutdown(); } } catch (Throwable ignored) { }
        if (instance == this) instance = null;
        super.handleOnDestroy();
    }

    /** L'evento conserva il passo di quando è nato, anche se la pagina lo vedrà dopo un salto. */
    private static void libro(JSObject o, String chiave) {
        o.put("chiave", chiave != null ? chiave : "");
        o.put("passo", ReadingService.passoCorrente());
    }

    private static long passo(PluginCall call) { return call.getData().optLong("passo", 0); }

    static void emit(String azione, int i, boolean playing) {
        emit(azione, i, playing, ReadingService.chiaveCorrente());
    }

    /** Ogni evento porta la chiave del libro caricato nel servizio: il JS ignora quelli di un altro libro. */
    static void emit(String azione, int i, boolean playing, String chiave) {
        try {
            LetturaServicePlugin p = instance;
            if (p != null) {
                JSObject o = new JSObject();
                o.put("azione", azione);
                if (i >= 0) o.put("i", i);
                o.put("playing", playing);
                libro(o, chiave);
                p.notifyListeners("mediaAction", o);
            }
        } catch (Throwable ignored) { }
    }

    /** La voce scelta non riesce a leggere: per questo play si va avanti con "voce" (una
     *  classica sul dispositivo). La scelta dell'utente resta salvata. */
    static void emitVoceKo(int i, boolean playing, String voce) {
        try {
            LetturaServicePlugin p = instance;
            if (p != null) {
                JSObject o = new JSObject();
                o.put("azione", "voceko");
                o.put("i", i);
                o.put("playing", playing);
                o.put("voce", voce);
                libro(o, ReadingService.chiaveCorrente());
                p.notifyListeners("mediaAction", o);
            }
        } catch (Throwable ignored) { }
    }

    /** Un guasto da mostrare: {azione:"errore", motivo, i, playing, chiave}. motivo: "motore" |
     *  "voce" | "muto" | "focus" (vedi {@link Regia}) | "libro" (niente da riprendere): lettura
     *  in pausa, senza i e senza chiave; "lingua" (il motore non ha l'italiano): playing=true, si
     *  legge lo stesso. */
    static void emitErrore(String motivo, int i, boolean playing) {
        /* "libro" = nel servizio non c'è nessun libro: niente chiave, o la pagina con un libro aperto
           lo prenderebbe per l'avviso di un altro e non direbbe nulla */
        emitErrore(motivo, i, playing, "libro".equals(motivo) ? null : ReadingService.chiaveCorrente());
    }

    static void emitErrore(String motivo, int i, boolean playing, String chiave) {
        try {
            LetturaServicePlugin p = instance;
            if (p != null) {
                JSObject o = new JSObject();
                o.put("azione", "errore");
                o.put("motivo", motivo);
                if (i >= 0) o.put("i", i);
                o.put("playing", playing);
                if (chiave != null) libro(o, chiave);
                p.notifyListeners("mediaAction", o);
            }
        } catch (Throwable ignored) { }
    }

    /** Il timer ha fermato la lettura, a fine frase (capitolo=false) o a fine capitolo:
     *  {azione:"timer", capitolo, i, playing:false, chiave}; i = la prima frase non ancora sentita.
     *  Subito dopo arriva il solito "stato". */
    static void emitTimer(int i, boolean capitolo) {
        try {
            LetturaServicePlugin p = instance;
            if (p != null) {
                JSObject o = new JSObject();
                o.put("azione", "timer");
                o.put("capitolo", capitolo);
                o.put("i", i);
                o.put("playing", false);
                libro(o, ReadingService.chiaveCorrente());
                p.notifyListeners("mediaAction", o);
            }
        } catch (Throwable ignored) { }
    }

    /** Uno stop (dalla pagina, o «Chiudi») ha disdetto il timer: {azione:"timer", annullato:true,
     *  chiave}. La pagina toglie il tempo rimasto senza proporre di rimetterlo. */
    static void emitTimerAnnullato(String chiave) {
        try {
            LetturaServicePlugin p = instance;
            if (p != null) {
                JSObject o = new JSObject();
                o.put("azione", "timer");
                o.put("annullato", true);
                libro(o, chiave);
                p.notifyListeners("mediaAction", o);
            }
        } catch (Throwable ignored) { }
    }

    /** Karaoke: la voce sta pronunciando la parola che inizia al carattere "da" della frase i. */
    static void emitParola(int i, int da) {
        try {
            LetturaServicePlugin p = instance;
            if (p != null && p.visibile) { // a schermo spento nessuno guarda la parola evidenziata
                JSObject o = new JSObject();
                o.put("azione", "parola");
                o.put("i", i);
                o.put("da", da);
                libro(o, ReadingService.chiaveCorrente());
                p.notifyListeners("mediaAction", o);
            }
        } catch (Throwable ignored) { }
    }

    /** Consegna l'intero libro al motore nativo e avvia la lettura da "da". dolce:true = è un ▶
     *  dell'utente: se "da" è dove si era fermato da più di dieci minuti si riparte dalla frase
     *  prima, mai oltre l'inizio del capoverso (capoversi = prima frase di ognuno). fini = le frasi
     *  dopo cui si ferma il timer «Fine del capitolo»: se c'è, vale solo questo. → {ok}: false =
     *  non è partito (libro vuoto, servizio rifiutato); un rifiuto successivo arriva come "errore". */
    @PluginMethod
    public void play(PluginCall call) {
        fermaAnteprima();
        try {
            // Su Android 13+ la notifica del servizio è visibile solo col permesso: lo chiediamo al
            // primo avvio. La lettura va avanti anche se l'utente dice di no.
            if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(
                    getContext(), Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                ActivityCompat.requestPermissions(
                    getActivity(), new String[]{Manifest.permission.POST_NOTIFICATIONS}, 9001);
            }
        } catch (Throwable ignored) { }
        try {
            JSArray f = call.getArray("frasi");
            JSArray pg = call.getArray("pagine");
            JSArray pa = call.getArray("pause");
            List<String> frasi = new ArrayList<>();
            for (int i = 0; f != null && i < f.length(); i++) frasi.add(f.getString(i));
            int[] pagine = new int[pg != null ? pg.length() : 0];
            for (int i = 0; i < pagine.length; i++) pagine[i] = pg.getInt(i);
            int[] pause = new int[pa != null ? pa.length() : 0];
            for (int i = 0; i < pause.length; i++) pause[i] = pa.getInt(i);
            JSArray cv = call.getArray("capoversi"); // prima frase di ogni capoverso
            int[] capoversi = cv != null ? new int[cv.length()] : null;
            for (int i = 0; capoversi != null && i < capoversi.length; i++) capoversi[i] = cv.getInt(i);
            // capitoli per l'indice sfogliabile di Android Auto: [{i, t, p}]
            List<String> capT = new ArrayList<>();
            int[] capI = new int[0], capP = new int[0], capF = null;
            try {
                JSArray ca = call.getArray("capitoli");
                if (ca != null) {
                    capI = new int[ca.length()];
                    capP = new int[ca.length()];
                    capF = new int[ca.length()];
                    for (int i = 0; i < ca.length(); i++) {
                        org.json.JSONObject x = ca.getJSONObject(i);
                        capT.add(x.optString("t", "Capitolo " + (i + 1)));
                        capI[i] = x.optInt("i", 0);
                        capP[i] = x.optInt("p", 0);
                        capF[i] = x.optInt("f", -1); // ultima frase del capitolo, per il timer
                    }
                }
            } catch (Throwable ignored) { }
            JSArray fi = call.getArray("fini");
            int[] fini = fi != null ? new int[fi.length()] : null;
            for (int i = 0; fini != null && i < fini.length; i++) fini[i] = fi.getInt(i);
            // copertina (dataURL base64): diventa album art su Auto e notifica
            byte[] copertina = null;
            try {
                String cop = call.getString("copertina", "");
                if (cop != null && cop.startsWith("data:image")) {
                    int virgola = cop.indexOf(',');
                    if (virgola > 0) copertina = android.util.Base64.decode(
                        cop.substring(virgola + 1), android.util.Base64.DEFAULT);
                }
            } catch (Throwable ignored) { }
            ReadingService.caricaCoda(getContext(), frasi, pagine, pause,
                call.getInt("da", 0),
                call.getDouble("rate", 1.0).floatValue(),
                call.getString("titolo", "Lettore"),
                call.getInt("numPages", 0),
                call.getString("chiave", ""),
                call.getString("versione", ""),
                capT, capI, capP, copertina, capoversi,
                Boolean.TRUE.equals(call.getBoolean("dolce", false)), passo(call), capF, fini,
                ok -> rispondiPlay(call, ok));
        } catch (Throwable t) { rispondiPlay(call, false); }
    }

    private static void rispondiPlay(PluginCall call, boolean ok) {
        JSObject o = new JSObject();
        o.put("ok", ok);
        call.resolve(o);
    }

    /** ▶ leggero: {chiave, versione, a, rate, dolce} → {serve} (dolce: vedi play). Se il servizio ha già in mano quel
     *  libro in quella versione riparte subito dalla frase a, senza che tutto il testo
     *  ripassi dal ponte (serve=false); altrimenti serve=true e il JS manda play(), con lo
     *  stesso campo "versione". */
    @PluginMethod
    public void riprendi(PluginCall call) {
        try {
            ReadingService.riprendiStatica(getContext(), call.getString("chiave", ""), call.getString("versione", ""),
                call.getInt("a", -1), call.getDouble("rate", 0.0).floatValue(),
                Boolean.TRUE.equals(call.getBoolean("dolce", false)), passo(call), serve -> {
                    JSObject o = new JSObject();
                    o.put("serve", serve);
                    call.resolve(o);
                });
        } catch (Throwable t) {
            JSObject o = new JSObject();
            o.put("serve", true);
            call.resolve(o);
        }
    }

    @PluginMethod
    public void pause(PluginCall call) {
        try { ReadingService.pausaStatica(); } catch (Throwable ignored) { }
        call.resolve();
    }

    /** {a: indice (-1 = invariato), rate: opzionale, leggi: true = avvia la voce,
     *   chiave: il libro a cui si riferisce} → {ok, chiave}. ok=false: il servizio non ha in mano
     *   quel libro (chiave dice quale ha, "" = nessuno) e non è stato toccato nulla; per leggere
     *   ci vuole play(). Un salto senza chiave, con un libro nel servizio, è sempre rifiutato.
     *   La sola velocità, {a:-1, rate, chiave}, vale invece per qualunque libro il servizio
     *   stia leggendo, senza spostarlo: ok=true, e "chiave" dice quale. */
    @PluginMethod
    public void salta(PluginCall call) {
        try {
            if (Boolean.TRUE.equals(call.getBoolean("leggi", false))) fermaAnteprima();
            String chiave = call.getString("chiave", "");
            ReadingService.saltaStatica(getContext(),
                call.getInt("a", -1),
                call.getDouble("rate", 0.0).floatValue(),
                Boolean.TRUE.equals(call.getBoolean("leggi", false)),
                chiave != null ? chiave : "", passo(call),
                (ok, quale) -> {
                    JSObject o = new JSObject();
                    o.put("ok", ok);
                    o.put("chiave", quale);
                    call.resolve(o);
                });
        } catch (Throwable t) { call.resolve(); }
    }

    /** Posizione e passo si leggono insieme, dopo i comandi già inviati. timerDi è la
     *  durata scelta, anche quando il servizio deve ancora nascere. */
    @PluginMethod
    public void getPos(PluginCall call) {
        main.post(() -> {
            JSObject o = new JSObject();
            try {
                String[] chiave = new String[]{""};
                int[] r = ReadingService.posizione(getContext(), chiave);
                o.put("i", r[0]);
                o.put("playing", r[1] == 1);
                libro(o, chiave[0]);
                o.put("timer", r[2]);
                Regole.Timer t = ReadingService.timerCorrente();
                o.put("timerCapitolo", t.capitolo);
                o.put("timerDi", t.scaduto(android.os.SystemClock.elapsedRealtime()) ? 0 : t.minuti());
            } catch (Throwable ignored) {
                o.put("i", -1); o.put("playing", false); libro(o, "");
                o.put("timer", 0); o.put("timerCapitolo", false); o.put("timerDi", 0);
            }
            try {
                android.content.SharedPreferences p =
                    getContext().getSharedPreferences("lettura", android.content.Context.MODE_PRIVATE);
                long ora = System.currentTimeMillis(), quando = p.getLong("timerQuando", 0);
                if (Regole.Timer.recente(quando, ora)) {
                    JSObject fine = new JSObject();
                    fine.put("di", p.getLong("timerDurata", 0) / 60_000.0);
                    fine.put("capitolo", p.getBoolean("timerCapitolo", false));
                    fine.put("fa", ora - quando);
                    o.put("timerFinito", fine);
                }
            } catch (Throwable ignored) { }
            call.resolve(o);
        });
    }

    @PluginMethod
    public void stop(PluginCall call) {
        // fermaTutto() del servizio fa già pausa + stopForeground + stopSelf sul suo thread;
        // uno stopService da qui poteva far cadere l'app ("did not then call startForeground")
        try { ReadingService.fermaStatica(); } catch (Throwable ignored) { }
        call.resolve();
    }

    /** Statistiche di ascolto: {oggi, totale} in secondi e {libri} finiti. */
    @PluginMethod
    public void stats(PluginCall call) {
        main.post(() -> {
            JSObject o = new JSObject();
            try {
                android.content.SharedPreferences p =
                    getContext().getSharedPreferences("lettura", android.content.Context.MODE_PRIVATE);
                String oggi = new java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
                    .format(new java.util.Date());
                long extra = ReadingService.statSessioneCorrente(); // sessione in corso, non ancora salvata
                long og = oggi.equals(p.getString("statGiorno", "")) ? p.getLong("statOggi", 0) : 0;
                o.put("oggi", og + extra);
                o.put("totale", p.getLong("statTot", 0) + extra);
                o.put("libri", p.getInt("statLibri", 0));
            } catch (Throwable ignored) {
                o.put("oggi", 0); o.put("totale", 0); o.put("libri", 0);
            }
            call.resolve(o);
        });
    }

    /** Il libro arrivato con «Apri con» o «Condividi», per la pagina che si apre adesso:
     *  {id, stato:"copio"|"pronto"|"errore"|"nessuno", nome, tipo, size, percorso, motivo}. percorso
     *  si legge con fetch(Capacitor.convertFileSrc(percorso)). motivo: "grande" | "spazio" | "permesso" |
     *  "vuoto" | "sparito" | "lettura" | "incompleto" (arrivato solo in parte) | "niente". A pagina aperta lo stesso oggetto arriva con
     *  l'evento {azione:"file", …} (copio: solo se la copia dura più di mezzo secondo). */
    @PluginMethod
    public void fileInArrivo(PluginCall call) {
        call.resolve(ApriCon.stato());
    }

    /** {id}: la pagina l'ha preso, o ha mostrato il motivo; la copia provvisoria si butta. */
    @PluginMethod
    public void fileRicevuto(PluginCall call) {
        try { ApriCon.ricevuto(call.getInt("id", 0)); } catch (Throwable ignored) { }
        call.resolve();
    }

    /** Statistiche da una copia di sicurezza: {totale, libri, oggi}. Resta il numero più alto,
     *  così ripristinare due volte non raddoppia nulla. */
    @PluginMethod
    public void unisciStat(PluginCall call) {
        // non sulla coda di questa Activity: chiusa lei, il ripristino si perderebbe
        ReadingService.unisciStat(getContext(), call.getDouble("totale", 0.0).longValue(),
            call.getInt("libri", 0), call.getDouble("oggi", 0.0).longValue(), call::resolve);
    }

    /* ---- copia di sicurezza: Android chiede dove metterla ---- */

    // Capacitor ricorda una sola chiamata in attesa del selettore per plugin.
    private final java.util.concurrent.atomic.AtomicBoolean esportando = new java.util.concurrent.atomic.AtomicBoolean();

    /** {nome, testo} → {esito:"salvata"|"annullata"|"errore"}. Si apre il selettore di sistema
     *  (telefono, Drive…) col nome già scritto. */
    @PluginMethod
    public void salvaCopia(PluginCall call) {
        if (!esportando.compareAndSet(false, true)) {
            rispondiCopia(call, "errore");
            return;
        }
        try {
            call.getData().remove("_copia");
            String testo = call.getString("testo", "");
            /* il testo aspetta in un file: se Android chiude l'app mentre si sceglie la cartella,
               i dati della chiamata viaggiano in un pacchetto che ha un limite di grandezza */
            File f = NomeFile.nuovaCopia(getContext().getCacheDir());
            call.getData().put("_copia", f.getName());
            try (java.io.FileOutputStream out = new java.io.FileOutputStream(f)) {
                out.write((testo != null ? testo : "").getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
            call.getData().remove("testo");
            Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("application/json")
                .putExtra(Intent.EXTRA_TITLE, call.getString("nome", "Lettore copia.json"));
            startActivityForResult(call, i, "copiaScelta");
        } catch (Throwable t) { esitoCopia(call, "errore"); }
    }

    @ActivityCallback
    private void copiaScelta(PluginCall call, ActivityResult r) {
        if (call == null) { esportando.set(false); return; }
        try {
            final android.net.Uri dove = r.getResultCode() == android.app.Activity.RESULT_OK && r.getData() != null
                ? r.getData().getData() : null;
            if (dove == null) { esitoCopia(call, "annullata"); return; }
            File f = NomeFile.ritrovaCopia(getContext().getCacheDir(), call.getString("_copia"));
            if (f == null) { esitoCopia(call, "errore"); return; }
            android.content.ContentResolver cr = getContext().getContentResolver();
            new Thread(() -> { // su Drive può metterci un po'
                String esito = "errore";
                try (java.io.InputStream in = new java.io.FileInputStream(f);
                     java.io.OutputStream out = cr.openOutputStream(dove, "wt")) {
                    if (out != null && NomeFile.copia(in, out, Long.MAX_VALUE, -1, () -> false) > 0) {
                        out.flush();
                        esito = "salvata";
                    }
                } catch (Throwable ignored) { esito = "errore"; }
                if (!"salvata".equals(esito)) // meglio nessun file che uno a metà
                    try { android.provider.DocumentsContract.deleteDocument(cr, dove); } catch (Throwable ignored) { }
                esitoCopia(call, esito);
            }).start();
        } catch (Throwable t) { esitoCopia(call, "errore"); }
    }

    private void esitoCopia(PluginCall call, String esito) {
        try {
            File f = NomeFile.ritrovaCopia(getContext().getCacheDir(), call.getString("_copia"));
            if (f != null) f.delete();
        } catch (Throwable ignored) { }
        esportando.set(false);
        rispondiCopia(call, esito);
    }

    private static void rispondiCopia(PluginCall call, String esito) {
        JSObject o = new JSObject();
        o.put("esito", esito);
        call.resolve(o);
    }

    /** Timer di spegnimento: {minuti} (anche frazionari); 0 = annulla. {minuti, di} = la pagina
     *  rimette in pari un timer già in corso: di = i minuti scelti allora (senza, è una scelta
     *  nuova). {fineCapitolo:true} = alla fine del capitolo in cui si è (minuti non conta; i
     *  capitoli di play() possono dire la loro ultima frase in "f"). In tutti e due i casi la
     *  frase cominciata si finisce. {fini:[…]} con fineCapitolo: le frasi dopo cui fermarsi, negli
     *  indici della consegna che il servizio ha in mano; valgono fino al prossimo play(), e solo
     *  se chiave è il libro che il servizio leggerà. */
    @PluginMethod
    public void timer(PluginCall call) {
        int[] fini = null;
        try {
            JSArray fi = call.getArray("fini");
            if (fi != null) {
                fini = new int[fi.length()];
                for (int i = 0; i < fini.length; i++) fini[i] = fi.getInt(i);
            }
        } catch (Throwable t) { fini = null; } // il timer vale lo stesso
        // non sulla coda di questa Activity (vedi unisciStat)
        ReadingService.timerStatico(getContext(), call.getDouble("minuti", 0.0),
            Boolean.TRUE.equals(call.getBoolean("fineCapitolo", false)),
            call.getDouble("di", 0.0), fini, call.getString("chiave"), call::resolve);
    }

    /** Elenco delle voci italiane: {voci:[{nome, etichetta, predefinita, quality, latency,
     *  needsNetwork, notInstalled, generativa}], scelta, inUso}. "predefinita" è quella che si
     *  usa finché l'utente non sceglie; scelta = quella salvata ("" = mai scelta); inUso =
     *  quella con cui il servizio sta leggendo ("" = spento). Le voci ancora da scaricare
     *  compaiono solo con {tutte:true}. Quelle dentro l'app, se scaricate, hanno lettore:true. */
    @PluginMethod
    public void voci(PluginCall call) {
        boolean tutte = Boolean.TRUE.equals(call.getBoolean("tutte", false));
        conVoce(() -> {
            JSObject o = new JSObject();
            JSArray arr = new JSArray();
            try {
                android.speech.tts.TextToSpeech t = vtts;
                if (vttsPronto && t != null) for (Voci.Riga r : Voci.elenco(
                        MotoreSistema.elenco(t), MotoreSistema.nomePredefinita(t), tutte)) {
                    JSObject j = new JSObject();
                    j.put("nome", r.voce.nome);
                    j.put("etichetta", r.etichetta);
                    j.put("predefinita", r.predefinita);
                    j.put("quality", r.voce.qualita);
                    j.put("latency", r.voce.latenza);
                    j.put("needsNetwork", r.voce.rete);
                    j.put("notInstalled", r.voce.daScaricare);
                    j.put("generativa", r.voce.generativa);
                    arr.put(j);
                }
            } catch (Throwable ignored) { }
            try { PonteLettore.di(getContext()).aggiungi(arr); } catch (Throwable ignored) { }
            o.put("voci", arr);
            o.put("scelta", MotoreSistema.scelta(getContext()));
            o.put("inUso", ReadingService.voceInUso());
            call.resolve(o);
        });
    }

    /** Le voci generative di Google: {stato:"ok"|"nondisponibile", motivo, atteso, voci:[{id, nome,
     *  etichetta, stato:"pronta"|"scaricabile"|"inscaricamento"|"no", motivo, percento, scaricati}]}.
     *  I motivi: "android" | "telefono" | "lingua" | "aggiorna" (l'app di Google) | "riprova", e per
     *  una voce anche "ritirata" | "nonvisibile" | "altromotore" (scaricata, ma il motore che legge
     *  non la elenca). atteso = Google dice che questo telefono le ha. */
    @PluginMethod
    public void vociNaturali(PluginCall call) {
        PonteVoci.di(getContext()).quadro(call::resolve);
    }

    /** {id}: risponde subito; il resto arriva con gli eventi {azione:"scaricamento", id, stato, motivo,
     *  percento, scaricati, scelta}. In corso il motivo può essere "programmato" (il sistema lo farà
     *  quando vuole), "preparo" (scaricata, si aspetta il motore) o "sistema" (annullato qui, ma Google
     *  prosegue); fallito = stato "scaricabile" con motivo "rete" | "spazio" | "scaricamento" |
     *  "programmato". scelta:true = non c'era una voce scelta: adesso è questa. */
    @PluginMethod
    public void scaricaVoce(PluginCall call) {
        PonteVoci.di(getContext()).scarica(call.getString("id", ""));
        call.resolve();
    }

    @PluginMethod
    public void annullaScaricamento(PluginCall call) {
        PonteVoci.di(getContext()).annulla(call.getString("id", ""));
        call.resolve();
    }

    /** La voce dentro l'app (un modello solo, quattro voci), per i telefoni senza quelle naturali di
     *  Google o per chi la vuole: {stato:"ok"|"nondisponibile", motivo, peso, occupa (byte da scaricare
     *  e sul telefono), pacchetto:{id:"lettore-it", etichetta, stato, motivo, percento, scaricati},
     *  voci:[{id, nome, etichetta, stato, motivo}]}. Gli stati sono quelli di vociNaturali. Motivi per
     *  cui non c'è: "telefono" (vecchio o con poca memoria), "guasta" (l'app è morta due volte aprendola).
     *  "scaricabile" con scaricati>0 = era a metà, riprende da lì.
     *  "avviso" va mostrato PRIMA di scaricare (lo chiede la licenza del modello); con {licenze:true}
     *  c'è anche "licenze", il testo completo. */
    @PluginMethod
    public void voceLettore(PluginCall call) {
        PonteLettore.di(getContext()).quadro(Boolean.TRUE.equals(call.getBoolean("licenze", false)), call::resolve);
    }

    /** Risponde subito; il resto con gli eventi {azione:"scaricamento", id:"lettore-it", stato, motivo,
     *  percento, scaricati}. In corso, motivo "preparo" = controllo e prova sul telefono (non si annulla).
     *  Fallito = stato "scaricabile" con motivo "rete" | "spazio" | "scaricamento" | "guasta" (qui non
     *  parla: tolta). Finito = "pronta", con voce = la voce consigliata, motivo "lenta" se il telefono
     *  fatica, e scelta:true se non ce n'era una e adesso si legge con quella. */
    @PluginMethod
    public void scaricaVoceLettore(PluginCall call) {
        comandoLettore(call, false);
    }

    @PluginMethod
    public void annullaVoceLettore(PluginCall call) {
        comandoLettore(call, true);
    }

    /** {ok} è quello che la voce ha deciso nel momento stesso del comando: niente copia dello
     *  stato tenuta qui, che fra un evento e l'altro direbbe il falso. */
    private void comandoLettore(PluginCall call, boolean annulla) {
        boolean ok = false;
        try {
            PonteLettore p = PonteLettore.di(getContext());
            ok = annulla ? p.annulla() : p.scarica();
        } catch (Throwable ignored) { }
        JSObject o = new JSObject();
        o.put("ok", ok);
        call.resolve(o);
    }

    /** → {ok}. Libera lo spazio; se si leggeva con lei la lettura continua con la voce di sistema. */
    @PluginMethod
    public void eliminaVoceLettore(PluginCall call) {
        PonteLettore.di(getContext()).elimina(call::resolve);
    }

    /** {copia} → {testo, copiato}: versioni e stati grezzi, per chi deve capire cosa non va. */
    @PluginMethod
    public void dettagliVoci(PluginCall call) {
        PonteVoci.di(getContext()).dettagli(Boolean.TRUE.equals(call.getBoolean("copia", false)), call::resolve);
    }

    static void emitVoce(JSObject o) {
        try {
            LetturaServicePlugin p = instance;
            if (p != null) p.main.post(() -> {
                // Il file può essere stato superato o già preso tramite fileInArrivo.
                if ("file".equals(o.optString("azione")) && !ApriCon.vale(o.optInt("id"), o.optString("stato"))) return;
                p.notifyListeners("mediaAction", o);
            });
        } catch (Throwable ignored) { }
    }

    /** Salva e applica la voce scelta: {nome, anteprima, testo, rate}. Con anteprima la fa
     *  sentire subito: testo (al massimo 300 caratteri) e rate sono facoltativi. Con prova:true
     *  la fa solo sentire: la scelta e la lettura non cambiano.
     *  {ferma:true} zittisce l'anteprima e non fa altro. */
    @PluginMethod
    public void setVoce(PluginCall call) {
        if (Boolean.TRUE.equals(call.getBoolean("ferma", false))) {
            fermaAnteprima();
            call.resolve();
            return;
        }
        String nome = call.getString("nome", "");
        if (!Boolean.TRUE.equals(call.getBoolean("prova", false)))
            try { ReadingService.impostaVoce(getContext(), nome); } catch (Throwable ignored) { }
        if (Boolean.TRUE.equals(call.getBoolean("anteprima", false)) && nome != null && !nome.isEmpty()) {
            String testo = call.getString("testo", "");
            testo = testo != null ? testo.trim() : "";
            if (testo.isEmpty()) testo = "Ciao! Leggerò io il tuo libro.";
            if (testo.length() > 300) testo = testo.substring(0, 300);
            float rate = call.getDouble("rate", 1.0).floatValue();
            assaggia(nome, testo, rate > 0 ? rate : 1f);
        }
        call.resolve();
    }

    /* ---- anteprima di una voce ---- */

    private static final int ANTEPRIMA_MAX = 90_000; // oltre, il motore si è perso
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Anteprima anteprima = new Anteprima((stato, nome) -> {
        JSObject o = new JSObject();
        o.put("azione", "anteprima");
        o.put("stato", stato);
        o.put("nome", nome);
        notifyListeners("mediaAction", o);
    });

    private final AssaggioLettore assaggioLettore = new AssaggioLettore(main, anteprima);

    private void assaggia(String nome, String testo, float rate) {
        final int g = anteprima.nuova(nome);
        final int lettore = VociLettore.numero(nome);
        main.post(() -> {
            if (lettore < 0) assaggioLettore.zitto();
            else if (anteprima.vale(g)) assaggioLettore.suona(getContext(), g, lettore, testo, rate);
        });
        main.postDelayed(() -> { if (anteprima.vale(g)) { anteprima.fallita(g); zittisci(); } }, ANTEPRIMA_MAX);
        if (lettore >= 0) { zittisciSistema(); return; }
        conVoce(() -> {
            if (!anteprima.vale(g)) return; // fermata, o superata, mentre il motore si preparava
            try {
                android.speech.tts.TextToSpeech t = vtts;
                if (!vttsPronto || t == null || !MotoreSistema.imposta(t, nome)) { anteprima.fallita(g); return; }
                boolean generativa = MotoreSistema.generativa(t, nome);
                t.setSpeechRate(rate);
                t.setOnUtteranceProgressListener(new android.speech.tts.UtteranceProgressListener() {
                    @Override public void onStart(String id) { }
                    @Override public void onDone(String id) { anteprima.suFine(id); }
                    @Override public void onError(String id) { anteprima.suErrore(id); }
                    @Override public void onError(String id, int code) { anteprima.suErrore(id); }
                });
                int limite = generativa ? Voci.limiteGenerative(rate) : Voci.LIMITE_CLASSICHE;
                for (int da = 0, k = 0; da < testo.length(); k++) {
                    int a = Brani.fine(testo, da, limite);
                    String parte = testo.substring(da, a);
                    da = Brani.prossimo(testo, a);
                    if (da >= testo.length()) anteprima.ultimaParte(g, k); // prima di consegnarla
                    if (t.speak(parte, k == 0 ? android.speech.tts.TextToSpeech.QUEUE_FLUSH
                            : android.speech.tts.TextToSpeech.QUEUE_ADD,
                            MotoreSistema.parametri(generativa), Anteprima.id(g, k))
                            != android.speech.tts.TextToSpeech.SUCCESS) {
                        anteprima.fallita(g);
                        return;
                    }
                }
                if (!anteprima.vale(g)) zittisci(); // fermata mentre si consegnava
            } catch (Throwable e) { anteprima.fallita(g); }
        });
    }

    private void zittisci() {
        main.post(assaggioLettore::zitto);
        zittisciSistema();
    }

    private void zittisciSistema() {
        try {
            android.speech.tts.TextToSpeech t = vtts;
            if (t != null) t.stop();
        } catch (Throwable ignored) { }
    }

    /** Zittisce subito l'assaggio in corso, se c'è: comincia il libro, o lo chiede il JS. */
    static void fermaAnteprima() {
        try {
            LetturaServicePlugin p = instance;
            if (p != null && p.anteprima.ferma()) p.zittisci();
        } catch (Throwable ignored) { }
    }

    /* Il TTS di servizio tiene legato il motore vocale: dopo un po' che non serve si chiude
       (al prossimo uso conVoce ne apre un altro). */
    private static final int VTTS_RIPOSO = 60_000;
    private final Runnable riposo = this::riposaVoce;

    private void riposaVoce() {
        android.speech.tts.TextToSpeech t;
        synchronized (vttsAttesa) {
            if (vtts == null || vttsAvvio || !vttsAttesa.isEmpty()) return;
            if (anteprima.viva()) { main.postDelayed(riposo, VTTS_RIPOSO); return; }
            t = vtts;
            vtts = null;
            vttsPronto = false;
        }
        try { t.shutdown(); } catch (Throwable ignored) { }
    }

    /** Restituisce (e cancella) l'eventuale traccia dell'ultimo crash. */
    @PluginMethod
    public void crash(PluginCall call) {
        JSObject o = new JSObject();
        String trace = "";
        try {
            java.io.File f = new java.io.File(getContext().getFilesDir(), "crash.txt");
            if (f.exists()) {
                byte[] b = new byte[(int) Math.min(f.length(), 6000)];
                try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {
                    int n = in.read(b);
                    if (n > 0) trace = new String(b, 0, n, java.nio.charset.StandardCharsets.UTF_8);
                }
                f.delete();
            }
        } catch (Throwable ignored) { }
        o.put("trace", trace);
        call.resolve(o);
    }

    /** Rientri di sistema in px CSS (dp): {top, bottom} per non finire sotto la barra di stato. */
    @PluginMethod
    public void insets(PluginCall call) {
        int top = 0, bottom = 0;
        try {
            android.view.View v = getBridge().getWebView();
            androidx.core.view.WindowInsetsCompat w = androidx.core.view.ViewCompat.getRootWindowInsets(v);
            if (w != null) {
                androidx.core.graphics.Insets si = w.getInsets(
                    androidx.core.view.WindowInsetsCompat.Type.systemBars()
                    | androidx.core.view.WindowInsetsCompat.Type.displayCutout());
                float dens = getContext().getResources().getDisplayMetrics().density;
                top = Math.round(si.top / dens);
                bottom = Math.round(si.bottom / dens);
            }
        } catch (Throwable ignored) { }
        JSObject o = new JSObject();
        o.put("top", top);
        o.put("bottom", bottom);
        call.resolve(o);
    }
}
