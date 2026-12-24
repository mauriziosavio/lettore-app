package com.mauriziosavio.lettore;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.support.v4.media.MediaBrowserCompat;
import android.support.v4.media.MediaDescriptionCompat;
import android.support.v4.media.MediaMetadataCompat;
import android.support.v4.media.session.MediaSessionCompat;
import android.support.v4.media.session.PlaybackStateCompat;

import androidx.core.app.NotificationCompat;
import androidx.core.content.ContextCompat;
import androidx.media.MediaBrowserServiceCompat;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * MOTORE DI LETTURA NATIVO. Il WebView consegna l'intero libro al play; da lì
 * in poi legge questo servizio con il TTS di Android, frase per frase. Così la
 * lettura continua anche quando il sistema congela il WebView in background
 * (succedeva dopo ~1 minuto). Il WebView si risincronizza con gli eventi "pos"
 * e con getPos() quando torna visibile. Tutto è difensivo: mai far cadere l'app.
 *
 * È anche un MediaBrowserService: Android Auto vi si collega, mostra il libro
 * corrente ("Riprendi …") e comanda la lettura via MediaSession. Perché funzioni
 * anche ad app spenta, il libro consegnato dal JS viene persistito in libro.json
 * e ricaricato da riprendi() al primo play a freddo.
 *
 * Le decisioni sulla lettura (cosa dire, quando ripetere o fermarsi) stanno in
 * {@link Regia}, la voce in {@link MotoreSistema}: qui restano sessione, notifica,
 * focus audio, segnalibro, catalogo per Auto ed eventi verso il JS.
 */
public class ReadingService extends MediaBrowserServiceCompat {
    private static final String CHANNEL_ID = "lettura";
    private static final int NOTIFICATION_ID = 1;
    private static final String RADICE = "radice";
    private static final String RADICE_CARTELLE = "radice:cartelle"; // per chi alla radice vuole solo cartelle (Auto)
    private static final String RADICE_RECENTE = "radice:recente";   // per il "riprendi" del sistema dopo un riavvio
    private static final String LIBRO_ID = "libro";
    private static final String CAPITOLI_ID = "capitoli";
    private static final String PAGINE_ID = "pagine";
    private static final int GRUPPO = 50; // pagine o capitoli per cartella nell'elenco di Auto
    private static final String LIBRO_FILE = "libro.json";
    static final String AZ_PLAY = "com.mauriziosavio.lettore.PLAY";
    static final String AZ_PAUSE = "com.mauriziosavio.lettore.PAUSE";
    static final String AZ_NEXT = "com.mauriziosavio.lettore.NEXT";
    static final String AZ_PREV = "com.mauriziosavio.lettore.PREV";
    static final String AZ_STOP = "com.mauriziosavio.lettore.STOP";
    static final String AZ_CERCA = "com.mauriziosavio.lettore.CERCA";
    private static final String ANDROID_AUTO = "com.google.android.projection.gearhead";

    private static volatile ReadingService instance;

    /* coda consegnata dal plugin (stesso processo: niente limiti degli Intent) */
    private static List<String> qFrasi;
    private static int[] qPagine;
    private static int[] qPause;
    private static int qDa;
    private static float qRate = 1f;
    private static String qTitolo = "Lettore";
    private static int qNumPages;
    private static String qChiave = "";
    private static String qVersione = "";
    private static boolean qFermo = false; // pausa premuta prima che il servizio nascesse
    private static List<String> qCapT;
    private static int[] qCapI;
    private static int[] qCapP;
    private static int[] qCapF;            // ultima frase di ogni capitolo (null = pagina vecchia)
    private static int[] qFini;            // frasi dopo cui si ferma il timer «Fine del capitolo» (null = idem)
    private static boolean qSaltato = false; // un salto ha scelto la frase del play non ancora preso in carico
    private static int[] qCapoversi;
    private static boolean qDolce = false; // il play è un ▶ dell'utente: vale la ripresa morbida
    private static byte[] qCopertina;
    private static boolean qNuova = false;
    /* Un solo ordine per i comandi e le loro risposte. Il passo cambia quando il comando
       viene eseguito: una pausa ancora in coda non deve ricevere il numero del salto dopo.
       Cambia solo se il comando è accettato (subito prima di eseguirlo: i suoi eventi lo
       portano già): uno rifiutato lascia tutto com'era. Sopravvive al servizio e ai cambi
       di voce, come il processo. */
    private static final Handler COMANDI = new Handler(Looper.getMainLooper());
    private static long passo = 0;
    private static volatile Regole.Timer pendente = Regole.Timer.SPENTO;
    /* i confini arrivati col timer «Fine del capitolo»: finché c'è il servizio li ha la regia,
       fra un servizio e l'altro stanno qui, come il timer. Valgono fino al prossimo play */
    private static int[] confiniPendenti;

    private static void nuoviConfini(int[] f) {
        ReadingService s = instance;
        if (s != null) s.regia.confini(f);
        else confiniPendenti = f;
    }

    /** La chiave del libro che si leggerà senza un play nuovo: in coda, in mano, o quello su disco. */
    private static String libroAtteso(Context c) {
        synchronized (ReadingService.class) { if (qNuova) return qChiave; }
        ReadingService s = instance;
        if (s != null && s.regia.haLibro()) return s.chiave;
        return c.getSharedPreferences("lettura", MODE_PRIVATE).getString("chiave", "");
    }

    static int[] confiniCorrenti() {
        ReadingService s = instance;
        return s != null ? s.regia.confini() : confiniPendenti;
    }

    static long passoCorrente() { return passo; }
    private static void segnaPasso(long n) { if (n > 0) passo = n; } // pagina vecchia: manca

    /* scritture di libro.json/copertina: un solo thread, in ordine; un salvataggio
       superato da uno più nuovo prima di cominciare viene saltato */
    private static final java.util.concurrent.ExecutorService SCRITTORE =
        java.util.concurrent.Executors.newSingleThreadExecutor();
    private static final java.util.concurrent.atomic.AtomicInteger GEN_SALVA =
        new java.util.concurrent.atomic.AtomicInteger(0);

    private static volatile long suDisco = 0; // impronta del libro già scritto in libro.json

    private final Handler main = new Handler(Looper.getMainLooper());
    private MotoreNeurale neurale; // la voce del Lettore, se scaricata e scelta
    private MotoreDoppio motori;   // quella e motore insieme, uno alla volta
    private PowerManager.WakeLock wakeLock;
    private MediaSessionCompat session;
    private AudioFocusRequest afr;
    private volatile boolean distrutto = false; // onDestroy avvenuto: niente più lavoro
    private MotoreSistema motore;
    private final AudioNostro audioNostro = new AudioNostro(); // per i tasti di cuffie e Bluetooth
    private Regia regia;

    private int[] pagine;
    private int[] pause;
    private int[] capoversi;
    private int[] fermate;
    private int numPages = 0;
    private volatile String chiave = "";
    private volatile String versione = "";
    private int posFredda = 0, paginaFredda = 0; // segnalibro, finché non c'è un libro in memoria
    private boolean inRipresa = false;
    private long attesaDa = 0;       // da quando si aspetta che finisca la telefonata (0 = non si aspetta)
    private int caricamento = 0;     // ogni pausa, stop o libro nuovo annulla la ripresa in corso dal disco
    private int posPrima = -1;       // dov'era la lettura prima dell'ultimo salto da Auto
    private CollegamentoAuto auto;
    private String metaMostrati = ""; // per non ripubblicare metadati uguali
    private String title = "Lettore";
    private int ultimaPagina = -1;
    private String ultimoCapitolo; // quello scritto nella notifica
    private final Statistiche stat = new Statistiche(); // la sessione di ascolto aperta
    private List<String> capTitoli; // capitoli per il catalogo di Android Auto
    private int[] capFrasi;
    private int[] capPagine;
    private int[] capFine;
    /* lo schermo di Auto mostra ~2 righe di titolo e tronca il resto coi puntini:
       la frase corrente viene spezzata in "schermate" e sfogliata insieme alla voce */
    private String[] fraseSegm;
    private int[] fraseSegmDa;   // primo carattere di ogni schermata
    private int segmCorrente = 0;
    private int segmPos = -1;    // a quale frase appartengono le schermate preparate
    /* la copertina del libro: album art su Auto/orologio, icona grande in notifica */
    private android.graphics.Bitmap copertina;
    private byte[] copertinaBytes;
    private String copertinaDi;    // la chiave del libro a cui appartiene copertina
    private static final String COPERTINA_FILE = "copertina.img";

    /* Scollegare Android Auto, il Bluetooth o le cuffie dirotta l'audio
       sull'altoparlante del telefono: qualunque app multimediale deve fermarsi. */
    private final BroadcastReceiver noisy = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            try {
                if (AudioManager.ACTION_AUDIO_BECOMING_NOISY.equals(i.getAction())
                        && (regia.suona() || regia.attesaFocus() || inRipresa)) main.post(ReadingService.this::pausa);
            } catch (Throwable ignored) { }
        }
    };

    /* ============ API statiche usate dal plugin (stesso processo) ============ */

    static void caricaCoda(Context c, List<String> frasi, int[] pagine, int[] pause,
                           int da, float rate, String titolo, int numPages, String chiave,
                           String versione, List<String> capT, int[] capI, int[] capP, byte[] copertina,
                           int[] capoversi, boolean dolce) {
        caricaCoda(c, frasi, pagine, pause, da, rate, titolo, numPages, chiave, versione,
            capT, capI, capP, copertina, capoversi, dolce, 0, null, null, null);
    }

    /** ok = il play è stato accettato e sta partendo; false = non parte, e non resta in attesa. */
    interface EsitoPlay { void dico(boolean ok); }

    static void caricaCoda(Context c, List<String> frasi, int[] pagine, int[] pause,
                           int da, float rate, String titolo, int numPages, String chiave,
                           String versione, List<String> capT, int[] capI, int[] capP, byte[] copertina,
                           int[] capoversi, boolean dolce, long numero, int[] capF, int[] fini, EsitoPlay esito) {
        COMANDI.post(() -> {
            boolean ok = false;
            try {
                if (frasi == null || frasi.isEmpty()) {
                    LetturaServicePlugin.emitErrore("libro", -1, staSuonando());
                /* prima il primo piano: se Android lo nega non si comincia affatto, e non si
                   tocca niente. Il servizio parte dopo, su questo stesso thread */
                } else if (ok = avvia(c)) {
                    segnaPasso(numero);
                    salvaVelocita(c, rate);
                    nuoviConfini(null); // quelli arrivati col timer valevano fino a qui
                    synchronized (ReadingService.class) {
                        qFrasi = frasi; qPagine = pagine; qPause = pause; qDa = da;
                        qRate = rate; qTitolo = titolo; qNumPages = numPages; qChiave = chiave;
                        qCapT = capT; qCapI = capI; qCapP = capP; qCopertina = copertina;
                        qVersione = versione != null ? versione : "";
                        qCapoversi = capoversi; qDolce = dolce;
                        qCapF = capF;
                        qFini = fini;
                        qSaltato = false;
                        qFermo = false;
                        qNuova = true;
                    }
                    ReadingService s = instance;
                    if (s != null) s.sincronizza();
                } else rifiutato(chiave);
            } catch (Throwable t) { if (!ok) rifiutato(chiave); }
            if (esito != null) esito.dico(ok);
        });
    }

    /** Il play non è potuto partire: niente in coda, chi leggeva continua col suo passo, e la
     *  pagina lo sa. */
    private static void rifiutato(String chiave) {
        LetturaServicePlugin.emitErrore(Regia.NIENTE_MOTORE, -1, staSuonando(), chiave);
    }

    private static boolean staSuonando() {
        ReadingService s = instance;
        return s != null && s.regia.suona();
    }

    /** false = Android non lascia avviare il servizio in primo piano. */
    private static boolean avvia(Context c) {
        try {
            /* anche col servizio vivo: se è vivo solo perché "bound" da Android Auto
               diventa "started" e non muore allo scollegamento. onStartCommand senza
               azione passa da sincronizza() → refresh() → startForeground. */
            ContextCompat.startForegroundService(c, new Intent(c, ReadingService.class));
            return true;
        } catch (Throwable t) { return false; }
    }

    interface EsitoRiprendi { void dico(boolean serve); }

    /** ▶ senza riconsegnare il libro, se è già in mano al servizio nella stessa versione. */
    static void riprendiStatica(Context c, String chiave, String versione, int a, float rate, boolean dolce,
                                long numero, EsitoRiprendi esito) {
        COMANDI.post(() -> {
            boolean serve = true;
            try {
                ReadingService s = instance;
                if (s != null && !s.distrutto && s.regia.haLibro()
                        && Regole.giaInMano(chiave, versione, s.chiave, s.versione)) {
                    segnaPasso(numero);
                    salvaVelocita(c, rate); // se serve il play, la velocità la porta lui
                    avvia(c);
                    int da = Regole.daDove(a, true, s.regia.finito(), s.regia.pos());
                    if (dolce) s.regia.riprendi(da, rate);
                    else s.regia.salta(da, rate, true);
                    serve = false;
                }
            } catch (Throwable ignored) { }
            esito.dico(serve);
        });
    }

    /** Pausa dal JS, qualunque libro si stia leggendo: ⏸ ferma la voce che si sente. A
     *  servizio spento è un no-op, salvo un play appena mandato. */
    static void pausaStatica() {
        COMANDI.post(() -> {
            ReadingService s = instance;
            qFermo = qNuova; // anche fra onCreate e il primo onStartCommand
            if (s == null) return;
            s.caricamento++; // anche un libro che si sta ricaricando dal disco
            s.inRipresa = false;
            /* servizio vivo ma senza libro e fermo (nato a freddo da Auto/SystemUI):
               niente da mettere in pausa, e un evento "stato" con i=0 sposterebbe il JS */
            if (!s.regia.haLibro() && !s.regia.suona() && !s.regia.attesaFocus()) return;
            s.pausa();
        });
    }

    /** Chiave del libro caricato nel servizio (vuota se nessuno): accompagna ogni evento verso il JS. */
    static String chiaveCorrente() {
        try {
            ReadingService s = instance;
            String c = s != null ? s.chiave : null;
            return c != null ? c : "";
        } catch (Throwable ignored) { return ""; }
    }

    /** Segnalibro persistente a servizio senza libro: quello del libro indicato, e quello
     *  della ripresa solo se il libro salvato è lo stesso. */
    private static void scriviSegnalibro(Context c, int a, String chiaveReq) {
        if (a < 0) return;
        try {
            SharedPreferences p = c.getSharedPreferences("lettura", MODE_PRIVATE);
            c.getSharedPreferences("segnalibri", MODE_PRIVATE).edit().putInt(chiaveReq, a).apply();
            if (!chiaveReq.equals(p.getString("chiave", ""))) return; // libro diverso
            SharedPreferences.Editor e = p.edit().putInt("pos", a).putBoolean("playing", false);
            if (a != p.getInt("pos", -1)) e.putBoolean("finito", false).putLong("fermo", 0);
            e.apply();
        } catch (Throwable ignored) { }
    }

    /** Risposta a saltaStatica, sul thread principale: ok = il salto riguarda il libro
     *  che il servizio ha in mano; altrimenti chiave dice quale ha. */
    interface EsitoSalto { void dico(boolean ok, String chiave); }

    static void saltaStatica(Context c, int a, float nuovoRate, boolean leggi, String chiaveReq, long numero, EsitoSalto esito) {
        final String ch = chiaveReq != null ? chiaveReq : "";
        final Context app = c.getApplicationContext() != null ? c.getApplicationContext() : c;
        COMANDI.post(() -> {
            boolean ok = false;
            boolean risposto = false; // lo «stato» di conferma lo manda già la regia, o il play in arrivo
            try {
                /* un play appena consegnato e non ancora preso in carico: il salto lo ritocca */
                synchronized (ReadingService.class) {
                    if (qNuova && !ch.isEmpty() && ch.equals(qChiave)) {
                        segnaPasso(numero);
                        if (a >= 0) { qDa = a; qSaltato = true; }
                        if (leggi) qFermo = false;
                        if (nuovoRate > 0) qRate = nuovoRate;
                        ok = risposto = true;
                    }
                }
                ReadingService s = instance;
                boolean vivo = s != null && !s.distrutto;
                Regole.Salto come = ok ? null : Regole.salto(ch, vivo ? s.chiave : "", vivo && s.regia.haLibro(),
                    leggi, a, nuovoRate);
                if (come != null && come != Regole.Salto.RIFIUTA) segnaPasso(numero);
                if (come != null) switch (come) {
                    case APPLICA: s.regia.salta(a, nuovoRate, leggi); ok = risposto = true; break;
                    case SOLO_VELOCITA:
                        if (vivo) s.regia.salta(-1, nuovoRate, false);
                        ok = true;
                        risposto = vivo && (s.regia.haLibro() || s.inRipresa);
                        break;
                    case SOLO_SEGNALIBRO: scriviSegnalibro(app, a, ch); ok = true; break;
                    default: break; // un altro libro: il suo segnalibro non si tocca
                }
            } catch (Throwable ignored) { }
            if (ok) { // la velocità è di chi ascolta, non del libro; ma un comando rifiutato non cambia nulla
                salvaVelocita(app, nuovoRate);
                // senza un libro in memoria risponde il servizio: ogni comando accettato ha il suo «stato»
                if (!risposto) LetturaServicePlugin.emit("stato", a, false, ch);
            }
            esito.dico(ok, chiaveCorrente());
        });
    }

    /** L'ultima velocità voluta, anche cambiata da fermo o a servizio spento: è quella
     *  con cui si riparte da Auto o dalla notifica. */
    private static void salvaVelocita(Context c, float r) {
        if (!(r > 0)) return;
        try {
            c.getSharedPreferences("lettura", MODE_PRIVATE).edit().putFloat("rate", r).apply();
        } catch (Throwable ignored) { }
    }

    /** {i, playing, secondi di timer rimasti} — dal servizio vivo con un libro o,
     *  altrimenti (spento o nato a freddo senza libro), dal segnalibro salvato. */
    static int[] posizione(Context c, String[] chiaveOut) {
        ReadingService s = instance;
        int t = (int) (timerCorrente().resto(SystemClock.elapsedRealtime()) / 1000);
        synchronized (ReadingService.class) {
            if (qNuova) {
                // Il passo è già quello del play. Non associargli il segno del libro precedente.
                chiaveOut[0] = qChiave != null ? qChiave : "";
                return new int[]{ Math.max(0, Math.min(qDa, qFrasi.size() - 1)), 0, t };
            }
        }
        if (s != null && s.regia.haLibro()) {
            chiaveOut[0] = s.chiave != null ? s.chiave : "";
            return new int[]{ s.regia.pos(), s.regia.suona() ? 1 : 0, t };
        }
        try {
            SharedPreferences p = c.getSharedPreferences("lettura", MODE_PRIVATE);
            chiaveOut[0] = p.getString("chiave", "");
            return new int[]{ p.getInt("pos", -1), 0, t };
        } catch (Throwable ignored) {
            chiaveOut[0] = "";
            return new int[]{ -1, 0, t };
        }
    }

    /** Anche senza servizio getPos vede il timer. Sul thread principale il passaggio
     *  alla Regia in onCreate è indivisibile, anche se il primo play arriva da Auto. */
    static Regole.Timer timerCorrente() {
        ReadingService s = instance;
        return s != null ? s.regia.timer() : pendente;
    }

    /** di > 0: la pagina rimette in pari un timer già in corso (vedi {@link Regole.Timer#richiesta}).
     *  Passa dalla coda dei comandi, non da quella dell'Activity: se Android la chiude un
     *  istante dopo, la scelta del timer non si perde. */
    static void timerStatico(Context c, double minuti, boolean capitolo, double di, int[] fini, String finiDi, Runnable fatto) {
        final Context app = c.getApplicationContext();
        COMANDI.post(() -> {
            try {
                Regole.Timer t = capitolo ? Regole.Timer.CAPITOLO
                    : Regole.Timer.richiesta(Math.round(minuti * 60_000L), Math.round(di * 60_000L),
                        SystemClock.elapsedRealtime());
                // Un timer scelto o disdetto esplicitamente sostituisce la proposta precedente.
                if (!(di > 0)) app.getSharedPreferences("lettura", MODE_PRIVATE).edit().remove("timerQuando").apply();
                ReadingService s = instance;
                /* prima del timer, che li usa subito. Quelli di un altro libro (a schermo c'è B, ma cuffie
                   e Auto riprenderanno A) si scartano: il timer vale lo stesso, coi confini che si sanno */
                if (capitolo && fini != null && fini.length > 0 && Regole.confiniSuoi(finiDi, libroAtteso(app)))
                    nuoviConfini(fini);
                if (s == null) pendente = t;
                else s.regia.impostaTimer(t);
            } catch (Throwable ignored) { }
            fatto.run();
        });
    }

    /** Salva la voce scelta e, se il servizio è vivo, la applica subito. */
    static synchronized void impostaVoce(Context c, String nome) {
        try {
            String n = nome == null ? "" : nome;
            SharedPreferences p = c.getSharedPreferences("lettura", MODE_PRIVATE);
            boolean cambia = Regole.voceDaCambiare(n, MotoreSistema.scelta(c), voceInUso());
            p.edit().putString("voce", n).apply();
            ReadingService s = instance;
            if (cambia && s != null) s.main.post(s.regia::voceCambiata);
        } catch (Throwable ignored) { }
    }

    /** La voce con cui il servizio sta leggendo ("" = servizio spento o motore senza elenco). */
    static String voceInUso() {
        try {
            ReadingService s = instance;
            return s != null && s.motori != null ? s.inUso() : "";
        } catch (Throwable ignored) { return ""; }
    }

    private String inUso() { return motori.neurale() ? VociLettore.nomeDi(neurale.voce()) : motore.inUso(); }

    /** La voce del Lettore scelta tempo fa è (di nuovo) sul telefono: si riparte con quella. */
    static void riapplicaVoce() {
        ReadingService s = instance;
        if (s != null) s.main.post(s.regia::voceCambiata);
    }

    /** Android è a corto di memoria: il modello della voce, se non sta leggendo, si ricarica in un secondo. */
    @Override
    public void onTrimMemory(int livello) {
        super.onTrimMemory(livello);
        try { if (!regia.suona()) neurale.stringi(); } catch (Throwable ignored) { }
    }

    /** Stop dal mini-lettore o dal JS: pausa, segnalibro salvato, servizio e notifica chiusi. */
    static void fermaStatica() {
        COMANDI.post(() -> {
            ReadingService s = instance;
            qFermo = qNuova;
            if (s != null) { s.fermaTutto(); return; }
            boolean cera = pendente != Regole.Timer.SPENTO && !pendente.scaduto(SystemClock.elapsedRealtime());
            pendente = Regole.Timer.SPENTO;
            if (cera) LetturaServicePlugin.emitTimerAnnullato("");
        });
    }

    /** Secondi di ascolto della sessione in corso (0 se fermo): per stats() del plugin. */
    static long statSessioneCorrente() {
        ReadingService s = instance;
        return s == null ? 0 : s.stat.sessione(SystemClock.elapsedRealtime());
    }

    /** Statistiche da una copia di sicurezza: stessa coda dei comandi, vedi timerStatico. */
    static void unisciStat(Context c, long totale, int libri, long oggi, Runnable fatto) {
        final Context app = c.getApplicationContext();
        COMANDI.post(() -> {
            try {
                ReadingService s = instance;
                (s != null ? s.stat : new Statistiche())
                    .unisci(disco(app), SystemClock.elapsedRealtime(), oggi(), totale, libri, oggi);
            } catch (Throwable ignored) { }
            fatto.run();
        });
    }

    private static String oggi() {
        return new java.text.SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new java.util.Date());
    }

    private static Statistiche.Disco disco(Context c) {
        final SharedPreferences p = c.getSharedPreferences("lettura", MODE_PRIVATE);
        return new Statistiche.Disco() {
            @Override public long totale() { return p.getLong("statTot", 0); }
            @Override public String giorno() { return p.getString("statGiorno", ""); }
            @Override public long oggi() { return p.getLong("statOggi", 0); }
            @Override public int libri() { return p.getInt("statLibri", 0); }
            @Override public void scrivi(long totale, String giorno, long oggi, int libri) {
                p.edit().putLong("statTot", totale).putString("statGiorno", giorno)
                    .putLong("statOggi", oggi).putInt("statLibri", libri).apply();
            }
        };
    }

    /** C'è un servizio in piedi? (Per le prove sull'Android vero.) */
    static boolean vivo() { return instance != null; }

    /* ============ ciclo di vita ============ */

    @Override
    public void onCreate() {
        super.onCreate();
        motore = new MotoreSistema(this, main);
        neurale = PonteLettore.di(this).motore(main);
        motori = new MotoreDoppio(motore, neurale, PonteLettore.di(this)::vocePerLeggere, neurale::voce);
        regia = new Regia(motori, new Regia.Orologio() {
            @Override public long adesso() { return SystemClock.elapsedRealtime(); }
            @Override public void tra(Runnable r, long ms) { main.postDelayed(r, ms); }
            @Override public void togli(Runnable r) { main.removeCallbacks(r); }
        }, casa);
        regia.confini(confiniPendenti);
        regia.impostaTimer(pendente);
        instance = this; // solo ora: il plugin può usare regia appena vede instance
        pendente = Regole.Timer.SPENTO;
        confiniPendenti = null;
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                NotificationChannel ch = new NotificationChannel(
                    CHANNEL_ID, "Lettura in corso", NotificationManager.IMPORTANCE_LOW);
                ch.setDescription("Minilettore e lettura in sottofondo");
                ch.setShowBadge(false);
                getSystemService(NotificationManager.class).createNotificationChannel(ch);
            }
        } catch (Throwable ignored) { }
        leggiCatalogo(); // prima ancora di avere un libro in memoria si sa già quale si riprenderebbe
        auto = new CollegamentoAuto(this, () -> main.post(this::aggiornaMetadata));
        try {
            session = new MediaSessionCompat(this, "lettore");
            session.setCallback(new MediaSessionCompat.Callback() {
                @Override public void onPlay() { main.post(ReadingService.this::riprendi); }
                @Override public void onPause() { main.post(ReadingService.this::pausa); }
                @Override public void onStop() { main.post(ReadingService.this::fermaTutto); }
                @Override public void onSkipToNext() { main.post(() -> regia.spostati(1)); }
                @Override public void onSkipToPrevious() { main.post(() -> regia.spostati(-1)); }
                @Override public void onPlayFromMediaId(String mediaId, android.os.Bundle extras) {
                    // "riprendi" = segnalibro; "cap:N" = dalla frase N; "pag:N" = dalla pagina N
                    if ("torna".equals(mediaId)) {
                        main.post(() -> riprendi(posPrima, 0));
                        return;
                    }
                    Regole.Scelta s = Regole.Scelta.di(mediaId);
                    main.post(() -> riprendi(s.frase, s.pagina, s.firma != null ? s : null));
                }
                @Override public void onPlayFromSearch(String query, android.os.Bundle extras) {
                    main.post(() -> cerca(query));
                }
                @Override public void onCustomAction(String action, android.os.Bundle extras) {
                    if ("CHIUDI".equals(action)) main.post(ReadingService.this::fermaTutto);
                }
            });
            try { // toccando il lettore (impostazioni rapide, schermata di blocco) si apre l'app
                Intent apri = new Intent(this, MainActivity.class);
                session.setSessionActivity(PendingIntent.getActivity(this, 10, apri,
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT));
            } catch (Throwable ignored) { }
            pubblicaStato(); // con uno stato nullo Android scarta i tasti ▶ di cuffie e volante
            aggiornaMetadata();
            session.setActive(true);
            setSessionToken(session.getSessionToken()); // Android Auto trova i comandi da qui
        } catch (Throwable t) {
            session = null; // senza sessione niente mini-lettore, ma l'app vive
        }
        try {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "lettore:lettura");
            wakeLock.setReferenceCounted(false);
        } catch (Throwable ignored) { }
        try {
            ContextCompat.registerReceiver(this, noisy,
                new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
                ContextCompat.RECEIVER_NOT_EXPORTED);
        } catch (Throwable ignored) { }
        regia.prepara();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        try {
            String az = intent != null ? intent.getAction() : null;
            if (AZ_PLAY.equals(az)) { riprendi(); return START_NOT_STICKY; }
            if (Intent.ACTION_MEDIA_BUTTON.equals(az)) { // ▶ da cuffie o Bluetooth, anche ad app spenta
                refresh(); // startForeground entro 5 secondi, qualunque tasto sia
                androidx.media.session.MediaButtonReceiver.handleIntent(session, intent);
                main.postDelayed(this::chiudiSeInutile, 4000);
                return START_NOT_STICKY;
            }
            if (AZ_CERCA.equals(az)) {
                refresh();
                cerca(intent.getStringExtra(android.app.SearchManager.QUERY));
                return START_NOT_STICKY;
            }
            if (AZ_PAUSE.equals(az)) { pausa(); return START_NOT_STICKY; }
            if (AZ_NEXT.equals(az)) { regia.spostati(1); return START_NOT_STICKY; }
            if (AZ_PREV.equals(az)) { regia.spostati(-1); return START_NOT_STICKY; }
            if (AZ_STOP.equals(az)) { fermaTutto(); return START_NOT_STICKY; }
        } catch (Throwable ignored) { }
        sincronizza();
        return START_NOT_STICKY;
    }

    /** "Ehi Google, riprendi la lettura" — o "leggi pagina 120", o un titolo di capitolo. */
    private void cerca(String query) {
        int a = -1, pg = 0;
        Regole.Scelta dove = null; // un capitolo trovato per nome vale per il libro di quell'elenco
        try {
            if (query != null && !query.trim().isEmpty()) {
                java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("pagina\\s*(\\d{1,5})", java.util.regex.Pattern.CASE_INSENSITIVE)
                    .matcher(query);
                if (m.find()) {
                    pg = Integer.parseInt(m.group(1));
                } else {
                    leggiCatalogo();
                    if (capTitoli != null) {
                        String q = query.toLowerCase(Locale.ITALIAN).trim();
                        for (int k = 0; k < capTitoli.size(); k++) {
                            if (capTitoli.get(k).toLowerCase(Locale.ITALIAN).contains(q)) {
                                a = capFrasi != null && k < capFrasi.length ? capFrasi[k] : -1;
                                dove = new Regole.Scelta(a, 0, firmaElenco());
                                break;
                            }
                        }
                    }
                }
            }
        } catch (Throwable ignored) { }
        riprendi(a, pg, dove); // senza indicazioni: dal segnalibro
    }

    /** Un tasto che non ha fatto partire nulla non deve lasciare servizio e notifica accesi. */
    private void chiudiSeInutile() {
        if (distrutto || regia.haLibro() || inRipresa) return;
        chiudiServizio(); // nessuno ha detto «basta»: il timer scelto resta
    }

    /** Pausa voluta: annulla anche un libro che si sta ancora ricaricando dal disco. */
    private void pausa() {
        caricamento++;
        inRipresa = false;
        regia.pausa();
    }

    /* ============ la casa della regia: quello che lei decide, qui succede ============ */

    private final Regia.Casa casa = new Regia.Casa() {
        @Override public void salva() { ReadingService.this.salva(); }
        @Override public void evento(String azione, int i, boolean suona) {
            if ("voceko".equals(azione)) LetturaServicePlugin.emitVoceKo(i, suona, inUso());
            else if (azione.startsWith("timer")) LetturaServicePlugin.emitTimer(i, "timercapitolo".equals(azione));
            else LetturaServicePlugin.emit(azione, i, suona);
        }
        @Override public boolean aggiorna() { return refresh(); }
        @Override public void timerAnnullato() { LetturaServicePlugin.emitTimerAnnullato(chiaveCorrente()); }
        @Override public void timerFinito(Regole.Timer quale) {
            try {
                // L'evento può perdersi con la pagina. Conta la vera pausa, non la sveglia.
                getSharedPreferences("lettura", MODE_PRIVATE).edit()
                    .putLong("timerQuando", System.currentTimeMillis())
                    .putLong("timerDurata", quale.durata)
                    .putBoolean("timerCapitolo", quale.capitolo).apply();
            } catch (Throwable ignored) { }
        }
        @Override public void rinnova() {
            try { // senza conteggio dei riferimenti: una sola release basta anche dopo i rinnovi
                if (!distrutto && wakeLock != null) wakeLock.acquire(6 * 60 * 60_000L);
            } catch (Throwable ignored) { }
        }
        @Override public void frase(int pos) {
            try {
                versaStat();
                preparaSegmenti(regia.frasi().get(pos)); // Auto sfoglia la frase a schermate, insieme alla voce
                aggiornaMetadata(); // su Auto/orologio si vede la frase che sta leggendo
                if (pagineCorrente() != ultimaPagina || !java.util.Objects.equals(capitoloCorrente(), ultimoCapitolo)) refresh();
            } catch (Throwable ignored) { }
        }
        @Override public void parola(int pos, int da) {
            // karaoke: il WebView (se visibile) evidenzia la parola pronunciata
            LetturaServicePlugin.emitParola(pos, da);
            avanzaSegmento(da); // Auto: la voce è entrata nella schermata successiva della frase?
        }
        @Override public void statParte() { ReadingService.this.statParte(); }
        @Override public void statFerma() { ReadingService.this.statFerma(); }
        @Override public int chiediFocus() { return ReadingService.this.chiediFocus(); }
        @Override public void presentati() { audioNostro.suona(); }
        @Override public void errore(String motivo) {
            LetturaServicePlugin.emitErrore(motivo, regia.pos(), regia.suona());
        }
        @Override public void libroFinito() { // conta per le statistiche, una volta per libro
            try {
                SharedPreferences p = getSharedPreferences("lettura", MODE_PRIVATE);
                java.util.Set<String> gia = new java.util.HashSet<>(
                    p.getStringSet("finiti", java.util.Collections.emptySet()));
                if (!gia.add(chiave)) return;
                p.edit().putStringSet("finiti", gia)
                    .putInt("statLibri", p.getInt("statLibri", 0) + 1).apply();
            } catch (Throwable ignored) { }
        }
    };

    private void sincronizza() {
        if (distrutto) return;
        try {
            boolean nuova;
            String chiavePrima = chiave;
            boolean eraFinito = regia.finito();
            int posEra = regia.pos();
            long fermoEra = regia.fermoMs();
            if (!regia.haLibro()) { // servizio nato a freddo: copertina, segnalibro e "finito" sono quelli salvati
                try {
                    SharedPreferences p = getSharedPreferences("lettura", MODE_PRIVATE);
                    chiavePrima = p.getString("chiave", "");
                    eraFinito = p.getBoolean("finito", false);
                    posEra = p.getInt("pos", -1);
                    fermoEra = fermoSalvato(p);
                } catch (Throwable ignored) { }
            }
            boolean senzaCopertina = false, fermo = false, dolce = false;
            synchronized (ReadingService.class) {
                nuova = qNuova;
                if (nuova) {
                    fermo = qFermo;
                    qFermo = false;
                    boolean stesso = qChiave != null && !qChiave.isEmpty() && qChiave.equals(chiavePrima);
                    boolean stessoTesto = stesso && qVersione.equals(versione);
                    regia.consegna(qFrasi, qPause, qDa, qRate,
                        Regole.finitoLi(qDa, stesso, eraFinito, posEra, qSaltato), !fermo);
                    versione = qVersione;
                    if (!stessoTesto) posPrima = -1;
                    pagine = qPagine; pause = qPause;
                    title = qTitolo; numPages = qNumPages;
                    chiave = qChiave != null ? qChiave : "";
                    capTitoli = qCapT; capFrasi = qCapI; capPagine = qCapP; capFine = qCapF;
                    regia.capitoli(capFrasi, capFine);
                    fermate = qFini;
                    regia.fermate(fermate);
                    capoversi = qCapoversi;
                    dolce = qDolce;
                    regia.capoversi(capoversi, stesso && qDa == posEra ? fermoEra : -1);
                    if (qCopertina != null) copertinaBytes = qCopertina;
                    else senzaCopertina = true;
                    qNuova = false;
                }
            }
            if (nuova && senzaCopertina && !chiave.equals(copertinaDi)) {
                /* libro nuovo senza copertina: via quella del libro precedente (in memoria;
                   il file la cancella salvaLibroSuDisco). Niente rilettura dal disco. */
                copertinaBytes = null;
                copertina = null;
                copertinaDi = null;
            }
            if (nuova) {
                caricamento++;
                inRipresa = false;
                try { // la copertina consegnata dal JS diventa l'album art
                    if (copertinaBytes != null) {
                        copertina = android.graphics.BitmapFactory.decodeByteArray(copertinaBytes, 0, copertinaBytes.length);
                        copertinaDi = chiave;
                    }
                } catch (Throwable ignored) { }
                salvaLibroSuDisco(regia.frasi(), pagine, pause, regia.rate(), title, numPages, chiave,
                    versione, capTitoli, capFrasi, capPagine, capFine, copertinaBytes, capoversi,
                    fermate);
                if (fermo) {
                    salva();
                    casa.evento("stato", regia.pos(), false);
                } else regia.avviaNuovo(dolce);
            }
        } catch (Throwable ignored) { }
        refresh();
    }

    /** Il focus audio è la voce di Android che dice "ora parla un altro":
     *  telefonata o navigatore (perdita transitoria) → pausa e riprendi da solo
     *  quando finisce; un'altra app multimediale (perdita definitiva) → pausa
     *  e basta. Prima questo listener era vuoto e il Lettore parlava sopra a tutto. */
    private void focusCambiato(int f) {
        main.post(() -> {
            try {
                if (f == AudioManager.AUDIOFOCUS_LOSS) {
                    regia.focusPerso();
                    if (attesaDa != 0) refresh(); // non si aspetta più: lo dicano anche sessione e notifica
                }
                else if (f == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT
                        || f == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK) regia.focusSospeso();
                else if (f == AudioManager.AUDIOFOCUS_GAIN) regia.focusTornato();
            } catch (Throwable ignored) { }
        });
    }

    /** Stop vero e proprio: come pausa, ma la notifica sparisce e il servizio muore. */
    private void fermaTutto() {
        /* uno stop voluto disdice anche il timer. Prima della pausa, che se si stava solo
           finendo la frase lo spegnerebbe senza dirlo alla pagina */
        try { regia.disdiciTimer(); } catch (Throwable ignored) { }
        chiudiServizio();
    }

    private void chiudiServizio() {
        try { pausa(); } catch (Throwable ignored) { }
        try { stopForeground(true); } catch (Throwable ignored) { }
        try { stopSelf(); } catch (Throwable ignored) { }
    }

    /* ---- ripresa a freddo (Android Auto / notifica con app spenta) ---- */

    private void riprendi() { riprendi(-1, 0); }
    private void riprendi(int a, int pg) { riprendi(a, pg, null); }

    /** Salto che accetta anche una pagina come destinazione (pg>0 vince su a). Una pagina
     *  che non esiste non sposta nulla: si riprende dal segnalibro. */
    private void saltaA(int a, int pg, Regole.Scelta scelta) {
        /* un elenco di Auto rimasto sullo schermo dopo che il libro è cambiato: la sua
           destinazione non vale, si riprende dal segnalibro */
        if (scelta != null && !scelta.vale(chiave, versione)) { a = -1; pg = 0; }
        if (pg > 0) a = Regole.frasePerPagina(pagine, numPages, pg);
        ricordaDovEro(a, regia.pos());
        if (a < 0) regia.riprendi(-1, 0); // ▶ e basta, da notifica, cuffie o auto
        else regia.salta(a, 0, true);
    }

    /** Prima di un salto da Auto (capitolo, pagina, voce capita male): il catalogo offre
     *  «Torna dov'eri». */
    private void ricordaDovEro(int a, int ora) {
        if (a < 0 || a == ora) return;
        posPrima = ora;
        try { notifyChildrenChanged(LIBRO_ID); notifyChildrenChanged(RADICE); } catch (Throwable ignored) { }
    }

    /** Non c'è niente da riprendere: lo si dice e si chiude, invece di restare lì muti. */
    private void nienteDaRiprendere(int mia) {
        if (distrutto || mia != caricamento || regia.haLibro()) return;
        inRipresa = false;
        refresh(); // startForeground dovuto dopo startForegroundService, anche per chiudere subito
        try {
            if (session != null) session.setPlaybackState(new PlaybackStateCompat.Builder()
                .setState(PlaybackStateCompat.STATE_ERROR, PlaybackStateCompat.PLAYBACK_POSITION_UNKNOWN, 0f)
                .setErrorMessage(PlaybackStateCompat.ERROR_CODE_APP_ERROR,
                    "Apri prima un libro in Lettore").build());
        } catch (Throwable ignored) { }
        LetturaServicePlugin.emitErrore("libro", -1, false);
        try { stopForeground(true); } catch (Throwable ignored) { }
        stopSelf();
    }

    /** Play senza libro in memoria: se il JS non l'ha ancora consegnato,
     *  lo ricarica da libro.json e riparte dal segnalibro salvato.
     *  a>=0 = riparti dalla frase a (indice di Auto); pg>0 = dalla pagina pg; scelta = l'elenco da
     *  cui vengono (null = da nessuno). */
    private void riprendi(int a, int pg, Regole.Scelta scelta) {
        if (distrutto) return;
        try { // da bound (Auto) a servizio avviato: sopravvive quando Auto si scollega
            Intent i = new Intent(this, ReadingService.class);
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(i);
            else startService(i);
        } catch (Throwable ignored) { }
        if (regia.haLibro()) { saltaA(a, pg, scelta); return; }
        final int mia = ++caricamento;
        inRipresa = true;
        /* ▶ dalle cuffie a schermo spento: Android tiene sveglia la CPU solo finché consegna il
           tasto, non mentre qui si legge il libro dal disco. Poi ci pensa refresh() */
        try { if (wakeLock != null) wakeLock.acquire(30_000); } catch (Throwable ignored) { }
        /* in coda alle scritture: un libro che si sta sostituendo si legge dopo, non a metà */
        SCRITTORE.execute(() -> {
            try {
                java.io.File f = new java.io.File(getFilesDir(), LIBRO_FILE);
                if (!f.exists()) { main.post(() -> nienteDaRiprendere(mia)); return; }
                byte[] b = new byte[(int) f.length()];
                try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {
                    int off = 0, n;
                    while (off < b.length && (n = in.read(b, off, b.length - off)) > 0) off += n;
                }
                org.json.JSONObject o = new org.json.JSONObject(
                    new String(b, java.nio.charset.StandardCharsets.UTF_8));
                org.json.JSONArray fr = o.getJSONArray("frasi");
                final List<String> nf = new ArrayList<>(fr.length());
                for (int i = 0; i < fr.length(); i++) nf.add(fr.getString(i));
                if (nf.isEmpty()) { main.post(() -> nienteDaRiprendere(mia)); return; }
                org.json.JSONArray jpg = o.optJSONArray("pagine");
                final int[] np = new int[jpg != null ? jpg.length() : 0];
                for (int i = 0; i < np.length; i++) np[i] = jpg.getInt(i);
                org.json.JSONArray jpa = o.optJSONArray("pause");
                final int[] nu = new int[jpa != null ? jpa.length() : 0];
                for (int i = 0; i < nu.length; i++) nu[i] = jpa.getInt(i);
                org.json.JSONArray jcv = o.optJSONArray("capoversi"); // manca nei libri salvati prima
                final int[] ncv = jcv != null ? new int[jcv.length()] : null;
                for (int i = 0; ncv != null && i < ncv.length; i++) ncv[i] = jcv.getInt(i);
                org.json.JSONArray jfi = o.optJSONArray("fini");
                final int[] nfi = jfi != null ? new int[jfi.length()] : null;
                for (int i = 0; nfi != null && i < nfi.length; i++) nfi[i] = jfi.getInt(i);
                final float r = (float) o.optDouble("rate", 1.0);
                final String t = o.optString("titolo", "Lettore");
                final int npg = o.optInt("numPages", 0);
                final String ch = o.optString("chiave", "");
                final String ve = o.optString("versione", "");
                org.json.JSONArray jc = o.optJSONArray("capitoli");
                final List<String> ct = new ArrayList<>();
                final int[] ci = new int[jc != null ? jc.length() : 0];
                final int[] cpg = new int[ci.length];
                final int[] cfi = new int[ci.length];
                for (int i = 0; i < ci.length; i++) {
                    org.json.JSONObject x = jc.getJSONObject(i);
                    ct.add(x.optString("t", "Capitolo " + (i + 1)));
                    ci[i] = x.optInt("i", 0);
                    cpg[i] = x.optInt("p", 0);
                    cfi[i] = x.optInt("f", -1);
                }
                main.post(() -> {
                    if (distrutto || mia != caricamento) return; // intanto è arrivata una pausa o un altro comando
                    inRipresa = false;
                    if (regia.haLibro()) { saltaA(a, pg, scelta); return; } // nel frattempo è arrivato dal JS
                    SharedPreferences pr = getSharedPreferences("lettura", MODE_PRIVATE);
                    /* il file parla di un altro libro, o di un altro testo, rispetto a quello che si
                       annuncia (una scrittura fallita o interrotta): non lo si legge al suo posto */
                    if (!LibroSuDisco.combacia(ch, ve, pr.getString("chiave", ""), pr.getString("versione", null))) {
                        nienteDaRiprendere(mia);
                        return;
                    }
                    leggiCatalogo(); // la copertina, se è di questo libro
                    pagine = np; pause = nu;
                    title = t; numPages = npg; chiave = ch; versione = ve;
                    capTitoli = ct; capFrasi = ci; capPagine = cpg; capFine = cfi; // anche nessuno
                    boolean vale = scelta == null || scelta.vale(ch, ve);
                    int p = !vale ? -1 : pg > 0 ? Regole.frasePerPagina(np, npg, pg) : a;
                    boolean daSegno = p < 0;
                    String chPrefs = pr.getString("chiave", "");
                    int segno = Regole.posizioneAFreddo(ch, chPrefs, pr.getInt("pos", 0),
                        getSharedPreferences("segnalibri", MODE_PRIVATE).getInt(ch, 0));
                    if (daSegno) p = segno;
                    else ricordaDovEro(p, segno);
                    regia.carica(nf, nu, Math.max(0, Math.min(nf.size() - 1, p)),
                        Regole.velocita(pr.getFloat("rate", 0), r));
                    if (!ct.isEmpty()) regia.capitoli(ci, cfi);
                    fermate = nfi;
                    regia.fermate(nfi);
                    capoversi = ncv;
                    regia.capoversi(ncv, daSegno && ch.equals(chPrefs) ? fermoSalvato(pr) : -1);
                    if (daSegno && ch.equals(chPrefs) && pr.getBoolean("finito", false)) regia.segnaFinito();
                    regia.riprendi(-1, 0);
                });
            } catch (Throwable t) { main.post(() -> nienteDaRiprendere(mia)); } // file rovinato
        });
    }

    /** Persiste l'intero libro (in un thread, sono anche megabyte) così la
     *  lettura può ripartire da Auto o dalla notifica ad app spenta. */
    private void salvaLibroSuDisco(final List<String> f, final int[] pg, final int[] pa,
                                   final float r, final String t, final int np, final String ch,
                                   final String ve,
                                   final List<String> ct, final int[] ci, final int[] cp, final int[] fin,
                                   final byte[] cop, final int[] cv, final int[] stop) {
        final java.io.File dir = getFilesDir();
        final Context app = getApplicationContext();
        final int mia = GEN_SALVA.incrementAndGet();
        final long imp = Regole.impronta(f, pg, pa, ct, ci, cp, cop, ch, ve, t, String.valueOf(np),
            String.valueOf(java.util.Arrays.hashCode(cv)), String.valueOf(java.util.Arrays.hashCode(fin)),
            String.valueOf(java.util.Arrays.hashCode(stop)));
        if (imp == suDisco) return; // pausa e ripresa: sul disco c'è già (la velocità sta nelle prefs)
        try { SCRITTORE.execute(() -> {
            suDisco = 0; // se non riesce, si riproverà al prossimo ▶
            if (mia != GEN_SALVA.get()) return; // superato da un salvataggio più nuovo
            try {
                org.json.JSONObject o = new org.json.JSONObject();
                org.json.JSONArray af = new org.json.JSONArray();
                if (f != null) for (String s : f) af.put(s);
                org.json.JSONArray apg = new org.json.JSONArray();
                if (pg != null) for (int x : pg) apg.put(x);
                org.json.JSONArray apa = new org.json.JSONArray();
                if (pa != null) for (int x : pa) apa.put(x);
                org.json.JSONArray ac = new org.json.JSONArray();
                if (ct != null) for (int k = 0; k < ct.size(); k++) {
                    org.json.JSONObject x = new org.json.JSONObject();
                    x.put("t", ct.get(k));
                    x.put("i", ci != null && k < ci.length ? ci[k] : 0);
                    x.put("p", cp != null && k < cp.length ? cp[k] : 0);
                    if (fin != null && k < fin.length && fin[k] >= 0) x.put("f", fin[k]);
                    ac.put(x);
                }
                o.put("frasi", af); o.put("pagine", apg); o.put("pause", apa);
                if (cv != null) {
                    org.json.JSONArray acv = new org.json.JSONArray();
                    for (int x : cv) acv.put(x);
                    o.put("capoversi", acv);
                }
                o.put("capitoli", ac);
                if (stop != null) {
                    org.json.JSONArray afi = new org.json.JSONArray();
                    for (int x : stop) afi.put(x);
                    o.put("fini", afi);
                }
                /* in fondo e in quest'ordine: di lì si rileggono senza il resto (LibroSuDisco.testata) */
                o.put("rate", r); o.put("titolo", t); o.put("numPages", np); o.put("chiave", ch); o.put("versione", ve);
                /* Copertina, titolo e catalogo annunciano il libro: cambiano solo quando il
                   file è davvero lui. */
                if (!LibroSuDisco.sostituisci(new java.io.File(dir, LIBRO_FILE),
                        o.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8),
                        () -> annuncia(app, dir, new LibroSuDisco.Testata(ch, ve, t, np), ac.toString(), cop))) return;
                suDisco = imp;
                if (!distrutto) {
                    try { notifyChildrenChanged(RADICE); } catch (Throwable ignored) { }
                    try { notifyChildrenChanged(RADICE_CARTELLE); } catch (Throwable ignored) { }
                    try { notifyChildrenChanged(LIBRO_ID); } catch (Throwable ignored) { }
                    try { notifyChildrenChanged(CAPITOLI_ID); } catch (Throwable ignored) { }
                    try { notifyChildrenChanged(PAGINE_ID); } catch (Throwable ignored) { }
                }
            } catch (Throwable ignored) { }
        }); } catch (Throwable ignored) { }
    }

    /** Dal thread di scrittura, appena libro.json è quello nuovo. */
    private static void annuncia(Context app, java.io.File dir, LibroSuDisco.Testata libro,
                                 String capitoli, byte[] cop) {
        try { // copia leggera per il catalogo di Auto a servizio freddo
            /* preferenze a parte: quelle del segnalibro si riscrivono intere a ogni frase */
            LibroSuDisco.pubblica(deposito(app, "catalogo"), new java.io.File(dir, COPERTINA_FILE),
                libro, capitoli, cop);
            app.getSharedPreferences("lettura", MODE_PRIVATE).edit()
                .putString("titolo", libro.titolo).putInt("numPages", libro.numPages).remove("capitoli").apply();
        } catch (Throwable ignored) { }
    }

    private static LibroSuDisco.Deposito deposito(Context c, String nome) {
        final SharedPreferences p = c.getSharedPreferences(nome, MODE_PRIVATE);
        return new LibroSuDisco.Deposito() {
            @Override public String leggi(String campo) {
                Object v = p.getAll().get(campo);
                return v != null ? v.toString() : null;
            }
            @Override public void scrivi(String... cv) {
                SharedPreferences.Editor e = p.edit();
                for (int i = 0; i + 1 < cv.length; i += 2) e.putString(cv[i], cv[i + 1]); // null = remove
                e.commit();
            }
        };
    }

    /* ---- catalogo per Android Auto (MediaBrowserService) ---- */

    @Override
    public BrowserRoot onGetRoot(String clientPackageName, int clientUid, android.os.Bundle rootHints) {
        boolean mio = clientUid == android.os.Process.myUid() || clientUid == android.os.Process.SYSTEM_UID;
        if (!mio && !Regole.clienteAmmesso(clientPackageName)) return null;
        if (ANDROID_AUTO.equals(clientPackageName)) auto.catalogoAperto();
        try {
            if (rootHints != null) {
                if (rootHints.getBoolean(BrowserRoot.EXTRA_RECENT)) {
                    android.os.Bundle b = new android.os.Bundle();
                    b.putBoolean(BrowserRoot.EXTRA_RECENT, true);
                    return new BrowserRoot(RADICE_RECENTE, b);
                }
                int tipi = rootHints.getInt(
                    androidx.media.utils.MediaConstants.BROWSER_ROOT_HINTS_KEY_ROOT_CHILDREN_SUPPORTED_FLAGS, 0);
                if (tipi == MediaBrowserCompat.MediaItem.FLAG_BROWSABLE) return new BrowserRoot(RADICE_CARTELLE, null);
            }
        } catch (Throwable ignored) { }
        return new BrowserRoot(RADICE, null);
    }

    private String firmaFredda = ""; // di quale testo parla il catalogo letto dal disco

    private String firmaElenco() { return regia.haLibro() ? Regole.firma(chiave, versione) : firmaFredda; }

    /** Senza un libro in memoria si annuncia solo ciò che parla di quello che sta in libro.json:
     *  titolo e pagine sono i suoi, capitoli, copertina e segnalibro solo se combaciano. Si
     *  rilegge ogni volta, perché si scrive su un altro thread. false = niente da annunciare. */
    private boolean leggiCatalogo() {
        if (regia.haLibro()) return true;
        title = "Lettore"; numPages = 0; posFredda = 0; paginaFredda = 0; firmaFredda = "";
        capTitoli = null; capFrasi = null; capPagine = null;
        LibroSuDisco.Annuncio a = null;
        try {
            a = LibroSuDisco.annuncio(LibroSuDisco.testata(new java.io.File(getFilesDir(), LIBRO_FILE)),
                deposito(this, "catalogo"), deposito(this, "lettura"));
        } catch (Throwable ignored) { }
        if (a == null || !a.copertina || !a.chiave.equals(copertinaDi)) { copertina = null; copertinaDi = null; }
        if (a == null) return false;
        try {
            if (!a.titolo.isEmpty()) title = a.titolo;
            numPages = a.numPages;
            firmaFredda = Regole.firma(a.chiave, a.versione);
            if (a.copertina && copertina == null) {
                java.io.File f = new java.io.File(getFilesDir(), COPERTINA_FILE);
                if (f.exists()) copertina = android.graphics.BitmapFactory.decodeFile(f.getAbsolutePath());
                if (copertina != null) copertinaDi = a.chiave;
            }
            SharedPreferences p = getSharedPreferences("lettura", MODE_PRIVATE);
            if (LibroSuDisco.combacia(a.chiave, a.versione, p.getString("chiave", ""), p.getString("versione", null))) {
                posFredda = p.getInt("pos", 0);
                paginaFredda = p.getInt("pagina", 0);
            }
            if (a.capitoli == null || a.capitoli.isEmpty()) return true;
            org.json.JSONArray jc = new org.json.JSONArray(a.capitoli);
            if (jc.length() == 0) return true;
            List<String> ct = new ArrayList<>(jc.length());
            int[] ci = new int[jc.length()];
            int[] cp = new int[jc.length()];
            for (int i = 0; i < jc.length(); i++) {
                org.json.JSONObject x = jc.getJSONObject(i);
                ct.add(x.optString("t", "Capitolo " + (i + 1)));
                ci[i] = x.optInt("i", 0);
                cp[i] = x.optInt("p", 0);
            }
            capTitoli = ct; capFrasi = ci; capPagine = cp;
        } catch (Throwable ignored) { }
        return true;
    }

    private static MediaBrowserCompat.MediaItem voce(String id, String titolo, String sotto, boolean siLegge) {
        return new MediaBrowserCompat.MediaItem(new MediaDescriptionCompat.Builder()
            .setMediaId(id).setTitle(titolo).setSubtitle(sotto).build(),
            siLegge ? MediaBrowserCompat.MediaItem.FLAG_PLAYABLE : MediaBrowserCompat.MediaItem.FLAG_BROWSABLE);
    }

    @Override
    public void onLoadChildren(String parentId, Result<List<MediaBrowserCompat.MediaItem>> result) {
        List<MediaBrowserCompat.MediaItem> items = new ArrayList<>();
        try {
            boolean annunciabile = leggiCatalogo();
            String firma = firmaElenco();
            if (CAPITOLI_ID.equals(parentId) || parentId.startsWith("cgrp:")) {
                // l'indice del libro, sfogliabile dallo schermo dell'auto: a gruppi, se è lungo
                int n = capTitoli != null ? capTitoli.size() : 0;
                if (CAPITOLI_ID.equals(parentId) && n > GRUPPO) {
                    for (int da = 0; da < n; da += GRUPPO)
                        items.add(voce("cgrp:" + da, "Capitoli " + (da + 1) + " – " + Math.min(n, da + GRUPPO),
                            capTitoli.get(da), false));
                } else {
                    int da = parentId.startsWith("cgrp:") ? Integer.parseInt(parentId.substring(5)) : 0;
                    for (int k = da; k < Math.min(n, da + GRUPPO); k++) {
                        int fi = capFrasi != null && k < capFrasi.length ? capFrasi[k] : 0;
                        int pg = capPagine != null && k < capPagine.length ? capPagine[k] : 0;
                        items.add(voce("cap:" + firma + ":" + fi, capTitoli.get(k), pg > 0 ? "Pagina " + pg : null, true));
                    }
                }
                result.sendResult(items);
                return;
            }
            if (PAGINE_ID.equals(parentId) || parentId.startsWith("pgrp:")) {
                // l'elenco delle pagine: diretto se poche, a gruppi da 50 se tante
                int np = numPages, cur = pagineCorrente();
                if (PAGINE_ID.equals(parentId) && np > GRUPPO) {
                    for (int da = 1; da <= np; da += GRUPPO) {
                        int fine = Math.min(np, da + GRUPPO - 1);
                        items.add(voce("pgrp:" + da, "Pagine " + da + " – " + fine,
                            cur >= da && cur <= fine ? "Sei qui" : null, false));
                    }
                } else {
                    int da = parentId.startsWith("pgrp:") ? Integer.parseInt(parentId.substring(5)) : 1;
                    for (int k = da; k <= Math.min(np, da + GRUPPO - 1); k++)
                        items.add(voce("pag:" + firma + ":" + k, "Pagina " + k, k == cur ? "Sei qui" : null, true));
                }
                result.sendResult(items);
                return;
            }
            if (!annunciabile || title.isEmpty()) { result.sendResult(items); return; }
            int pg = pagineCorrente(), np = numPages;
            if (RADICE_CARTELLE.equals(parentId)) {
                items.add(voce(LIBRO_ID, "Libro", title, false));
            } else { // "Riprendi", con la copertina accanto
                String sotto = pg > 0
                    ? "Riprendi dalla pagina " + pg + (np > 0 ? " di " + np : "")
                    : "Riprendi la lettura";
                String cap = capitoloCorrente();
                if (cap != null) sotto += " · " + cap;
                MediaDescriptionCompat.Builder db = new MediaDescriptionCompat.Builder()
                    .setMediaId("riprendi").setTitle(title).setSubtitle(sotto);
                if (copertina != null) db.setIconBitmap(copertina);
                items.add(new MediaBrowserCompat.MediaItem(db.build(), MediaBrowserCompat.MediaItem.FLAG_PLAYABLE));
                int prima = posPrima;
                if (!RADICE_RECENTE.equals(parentId) && prima >= 0 && regia.haLibro()) {
                    int[] p = pagine;
                    items.add(voce("torna", "Torna dov'eri", p != null && prima < p.length && p[prima] > 0
                        ? "Pagina " + p[prima] : "Prima dell'ultimo salto", true));
                }
            }
            if (RADICE.equals(parentId) || RADICE_CARTELLE.equals(parentId)) {
                int n = capTitoli != null ? capTitoli.size() : 0;
                if (n > 0) items.add(voce(CAPITOLI_ID, "Capitoli", n + (n == 1 ? " capitolo" : " capitoli"), false));
                if (np > 1) // salto diretto a una pagina, sfogliando l'elenco
                    items.add(voce(PAGINE_ID, "Pagine",
                        pg > 0 ? "Sei a pagina " + pg + " di " + np : np + " pagine", false));
            }
        } catch (Throwable ignored) { }
        result.sendResult(items);
    }

    /** Da quanti ms la lettura salvata è ferma (-1 = non si sa): a servizio morto vale
     *  l'orologio del calendario. */
    private static long fermoSalvato(SharedPreferences p) {
        long q = p.getLong("fermo", 0);
        return q > 0 ? Math.max(0, System.currentTimeMillis() - q) : -1;
    }

    private void salva() {
        /* senza libro in memoria (servizio nato a freddo da Auto) scriverebbe pos 0
           e chiave vuota sopra il segnalibro buono: lascia stare */
        if (!regia.haLibro()) return;
        try {
            long fermo = regia.fermoMs();
            getSharedPreferences("lettura", MODE_PRIVATE).edit()
                .putInt("pos", regia.pos())
                .putLong("fermo", fermo < 0 ? 0 : System.currentTimeMillis() - fermo)
                .putString("chiave", chiave)
                .putString("versione", versione) // le posizioni valgono per questo testo
                .putBoolean("playing", regia.suona())
                .putBoolean("finito", regia.finito())
                /* per il catalogo di Android Auto quando il servizio è spento; titolo e pagine
                   totali li scrive chi ha finito di salvare il libro (vedi annuncia) */
                .putInt("pagina", pagineCorrente())
                .apply();
            if (!chiave.isEmpty()) // un segnalibro per libro: vedi Regole.posizioneAFreddo
                getSharedPreferences("segnalibri", MODE_PRIVATE).edit().putInt(chiave, regia.pos()).apply();
        } catch (Throwable ignored) { }
    }

    /* ---- statistiche di ascolto (contate qui: valgono anche a schermo spento) ---- */

    private void statParte() { stat.parte(SystemClock.elapsedRealtime()); }

    private void versaStat() {
        try { stat.versa(disco(this), SystemClock.elapsedRealtime(), oggi()); } catch (Throwable ignored) { }
    }

    private void statFerma() {
        try { stat.ferma(disco(this), SystemClock.elapsedRealtime(), oggi()); } catch (Throwable ignored) { }
    }

    private int pagineCorrente() {
        if (!regia.haLibro()) return paginaFredda;
        int pos = regia.pos();
        return (pagine != null && pos >= 0 && pos < pagine.length) ? pagine[pos] : 0;
    }

    /** Titolo del capitolo in cui cade la frase p (null se il libro non ne ha). */
    private String capitoloPer(int p) {
        try {
            if (capTitoli == null || capFrasi == null || capTitoli.isEmpty()) return null;
            int k = -1;
            for (int i = 0; i < capFrasi.length && i < capTitoli.size(); i++) {
                if (capFrasi[i] <= p) k = i; else break;
            }
            if (k < 0) return null;
            String t = capTitoli.get(k);
            if (t == null || t.trim().isEmpty()) return null;
            return t.length() > 60 ? t.substring(0, 57) + "…" : t;
        } catch (Throwable ignored) { return null; }
    }

    private String capitoloCorrente() { return capitoloPer(regia.haLibro() ? regia.pos() : posFredda); }

    /* ============ notifica / mini-lettore ============ */

    private PendingIntent azione(String az, int rc) {
        Intent i = new Intent(this, ReadingService.class).setAction(az);
        return PendingIntent.getService(this, rc, i, PendingIntent.FLAG_IMMUTABLE);
    }

    /** Lo schermo di Auto mostra ~2 righe di titolo e tronca il resto: la frase
     *  viene spezzata in schermate da ~60 caratteri (a confine di parola) e
     *  avanzaSegmento le sfoglia man mano che la voce le pronuncia. */
    private static final int SEGM_MAX = 60;

    private void preparaSegmenti(String frase) {
        try {
            if (frase == null) frase = "";
            if (frase.length() <= SEGM_MAX + 12) { // corta: una schermata sola
                fraseSegm = new String[]{ frase };
                fraseSegmDa = new int[]{ 0 };
            } else {
                List<String> parti = new ArrayList<>();
                List<Integer> inizi = new ArrayList<>();
                int da = 0, n = frase.length();
                while (da < n) {
                    int fine = Math.min(n, da + SEGM_MAX);
                    if (fine < n) {
                        int sp = frase.lastIndexOf(' ', fine);
                        if (sp > da + 20) fine = sp; // spezza all'ultimo spazio, mai troppo corto
                    }
                    inizi.add(da);
                    parti.add(frase.substring(da, fine).trim());
                    da = fine;
                    while (da < n && frase.charAt(da) == ' ') da++;
                }
                fraseSegm = parti.toArray(new String[0]);
                fraseSegmDa = new int[inizi.size()];
                for (int k = 0; k < inizi.size(); k++) fraseSegmDa[k] = inizi.get(k);
            }
        } catch (Throwable t) {
            fraseSegm = new String[]{ frase == null ? "" : frase };
            fraseSegmDa = new int[]{ 0 };
        }
        segmCorrente = 0;
        segmPos = regia.pos();
    }

    /** onRangeStart dice a che carattere è arrivata la voce: se ha superato
     *  l'inizio di una schermata successiva, lo schermo di Auto va voltato. */
    private void avanzaSegmento(int start) {
        try {
            if (fraseSegm == null || segmPos != regia.pos()) return;
            int s = segmCorrente;
            while (s + 1 < fraseSegm.length && start >= fraseSegmDa[s + 1]) s++;
            if (s != segmCorrente) { segmCorrente = s; aggiornaMetadata(); }
        } catch (Throwable ignored) { }
    }

    /** Sullo schermo di Android Auto (e sull'orologio) la riga grande è il titolo
     *  della sessione: mentre legge ci mettiamo la FRASE pronunciata — il "testo
     *  che scorre" più vicino al telefono che i template di Auto permettano.
     *  Solo quando un'auto è collegata: il mini-lettore del telefono prende il titolo da
     *  qui, ma lo rilegge solo al cambio pagina, e mostrerebbe una frase vecchia. */
    private void aggiornaMetadata() {
        try {
            if (session == null) return;
            final boolean playing = regia.suona();
            final int pos = regia.pos();
            final List<String> frasi = regia.frasi();
            int pg = pagineCorrente();
            String dove = pg > 0 ? "Pagina " + pg + (numPages > 0 ? " di " + numPages : "") : "";
            String cap = capitoloCorrente(); // il capitolo accanto alla pagina, su Auto e orologio
            if (cap != null) dove = dove.isEmpty() ? cap : dove + " · " + cap;
            String riga1 = title;
            String riga2 = dove.isEmpty() ? (playing ? "Lettura in corso" : "In pausa") : dove;
            if (auto.collegata() && playing && frasi != null && pos >= 0 && pos < frasi.size()) {
                String fr = frasi.get(pos);
                if (fraseSegm != null && segmPos == pos && segmCorrente < fraseSegm.length) {
                    // la schermata corrente della frase, con i puntini di continuazione
                    fr = (segmCorrente > 0 ? "… " : "") + fraseSegm[segmCorrente]
                       + (segmCorrente + 1 < fraseSegm.length ? " …" : "");
                } else if (fr.length() > 160) {
                    fr = fr.substring(0, 157) + "…";
                }
                riga1 = fr;
                riga2 = title + (dove.isEmpty() ? "" : " · " + dove);
            }
            /* certe autoradio trattano ogni pubblicazione come un brano nuovo */
            String nuovi = riga1 + "\n" + riga2 + "\n" + title + "\n" + System.identityHashCode(copertina);
            if (nuovi.equals(metaMostrati)) return;
            metaMostrati = nuovi;
            MediaMetadataCompat.Builder mb = new MediaMetadataCompat.Builder()
                .putString(MediaMetadataCompat.METADATA_KEY_TITLE, riga1)
                .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, riga2)
                .putString(MediaMetadataCompat.METADATA_KEY_ALBUM, title);
            if (copertina != null) mb.putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, copertina);
            session.setMetadata(mb.build());
        } catch (Throwable ignored) { }
    }

    /** Dice ad Android (cuffie, volante, blocco schermo, Auto) se si sta leggendo e quali
     *  comandi valgono. */
    private void pubblicaStato() {
        final boolean playing = regia.suona();
        final boolean tieni = attesaDa != 0
            && Regole.attesa(SystemClock.elapsedRealtime() - attesaDa) == Regole.Attesa.TIENI;
        try {
            if (session == null) return;
            session.setPlaybackState(new PlaybackStateCompat.Builder()
                .setActions(PlaybackStateCompat.ACTION_PLAY | PlaybackStateCompat.ACTION_PAUSE
                    | PlaybackStateCompat.ACTION_PLAY_PAUSE | PlaybackStateCompat.ACTION_STOP
                    | PlaybackStateCompat.ACTION_SKIP_TO_NEXT | PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS
                    | PlaybackStateCompat.ACTION_PLAY_FROM_MEDIA_ID
                    | PlaybackStateCompat.ACTION_PLAY_FROM_SEARCH)
                /* su Android 13+ il mini-lettore mostra SOLO le azioni della sessione:
                   "Chiudi" deve stare qui, quello della notifica viene ignorato */
                .addCustomAction(new PlaybackStateCompat.CustomAction.Builder(
                    "CHIUDI", "Chiudi", R.drawable.ic_chiudi).build())
                .setState(playing ? PlaybackStateCompat.STATE_PLAYING
                        : tieni ? PlaybackStateCompat.STATE_BUFFERING : PlaybackStateCompat.STATE_PAUSED,
                    PlaybackStateCompat.PLAYBACK_POSITION_UNKNOWN, playing ? 1f : 0f)
                .build());
        } catch (Throwable ignored) { }
    }

    /** Ogni 5 minuti di attesa del focus: vedi {@link Regole#attesa}. */
    private final Runnable passoAttesa = this::controllaAttesa;

    private void controllaAttesa() {
        if (distrutto || attesaDa == 0) return;
        if (Regole.attesa(SystemClock.elapsedRealtime() - attesaDa) == Regole.Attesa.BASTA) { pausa(); return; }
        pubblicaStato();
        main.postDelayed(passoAttesa, Regole.ATTESA_PASSO);
    }

    /** false = Android ha negato il primo piano: non si deve leggere. */
    private boolean refresh() {
        if (distrutto) return true; // mai riacquisire notifica/wake lock/focus dopo onDestroy
        final boolean playing = regia.suona();
        if (!regia.attesaFocus()) {
            attesaDa = 0;
            main.removeCallbacks(passoAttesa);
        } else if (attesaDa == 0) {
            attesaDa = SystemClock.elapsedRealtime();
            main.postDelayed(passoAttesa, Regole.ATTESA_PASSO);
        }
        String sub;
        int pg = pagineCorrente();
        ultimaPagina = pg;
        if (pg > 0) sub = "Pagina " + pg + (numPages > 0 ? " di " + numPages : "");
        else sub = playing ? "Lettura in corso" : "In pausa";
        String capNot = capitoloCorrente(); // anche la notifica dice in che capitolo siamo
        ultimoCapitolo = capNot;
        if (capNot != null) sub = sub + " · " + capNot;
        aggiornaMetadata();
        pubblicaStato();

        Notification n = null;
        try {
            Intent open = new Intent(this, MainActivity.class);
            PendingIntent pi = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE);
            NotificationCompat.Builder nb = new NotificationCompat.Builder(this, CHANNEL_ID)
                .setContentTitle(title)
                .setContentText(sub)
                .setSmallIcon(R.drawable.ic_notifica)
                .setContentIntent(pi)
                .setOngoing(playing)
                .setOnlyAlertOnce(true)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .addAction(new NotificationCompat.Action(
                    android.R.drawable.ic_media_previous, "Frase precedente", azione(AZ_PREV, 1)))
                .addAction(playing
                    ? new NotificationCompat.Action(android.R.drawable.ic_media_pause, "Pausa", azione(AZ_PAUSE, 2))
                    : new NotificationCompat.Action(android.R.drawable.ic_media_play, "Leggi", azione(AZ_PLAY, 3)))
                .addAction(new NotificationCompat.Action(
                    android.R.drawable.ic_media_next, "Frase successiva", azione(AZ_NEXT, 4)))
                .addAction(new NotificationCompat.Action(
                    android.R.drawable.ic_menu_close_clear_cancel, "Chiudi", azione(AZ_STOP, 5)))
                .setDeleteIntent(azione(AZ_STOP, 6)); // notifica scacciata via = stop
            if (copertina != null) nb.setLargeIcon(copertina); // la copertina nel mini-lettore
            if (session != null) {
                nb.setStyle(new androidx.media.app.NotificationCompat.MediaStyle()
                    .setMediaSession(session.getSessionToken())
                    .setShowActionsInCompactView(0, 1, 2));
            }
            n = nb.build();
        } catch (Throwable t) {
            n = null;
        }
        if (n == null) {
            try { // ripiego: notifica minima
                Notification.Builder b = Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(this, CHANNEL_ID)
                    : new Notification.Builder(this);
                n = b.setContentTitle("Lettore")
                    .setContentText("Lettura ad alta voce")
                    .setSmallIcon(R.drawable.ic_notifica)
                    .setOngoing(true)
                    .build();
            } catch (Throwable ignored) { }
        }
        boolean primoPiano = true;
        try {
            if (n != null) {
                if (Build.VERSION.SDK_INT >= 29) {
                    startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
                } else {
                    startForeground(NOTIFICATION_ID, n);
                }
            }
        } catch (Throwable t) {
            /* Android non dà (più) il primo piano: almeno la notifica dica il vero, "in pausa"
               col segno al suo posto e il ▶ per riprendere */
            primoPiano = false;
            try { getSystemService(NotificationManager.class).notify(NOTIFICATION_ID, n); } catch (Throwable ignored) { }
        }
        try { // CPU sveglia solo mentre legge davvero, o mentre ricarica il libro per leggerlo
            if (!playing && !inRipresa && wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        } catch (Throwable ignored) { }
        if (!playing && !regia.attesaFocus()) lasciaFocus(); // in attesa resta prenotato: è il GAIN a risvegliarci
        return primoPiano;
    }

    /* ---- focus audio: si chiede PRIMA di parlare e si rispetta la risposta ---- */

    private final AudioManager.OnAudioFocusChangeListener ascoltaFocus = this::focusCambiato;
    private boolean focusPreso = false;

    private int chiediFocus() {
        LetturaServicePlugin.fermaAnteprima(); // il libro e l'assaggio di una voce non parlano insieme
        try {
            AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
            if (am == null) return Regia.Casa.CONCESSO;
            int r;
            if (Build.VERSION.SDK_INT >= 26) {
                if (afr == null) {
                    afr = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                        .setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                        /* il parlato non si "abbassa": meglio la pausa vera */
                        .setWillPauseWhenDucked(true)
                        /* ▶ durante una telefonata: Android ci richiama quando finisce */
                        .setAcceptsDelayedFocusGain(true)
                        .setOnAudioFocusChangeListener(ascoltaFocus, main).build();
                }
                r = am.requestAudioFocus(afr);
            } else {
                r = focusVecchio(am);
            }
            focusPreso = r != AudioManager.AUDIOFOCUS_REQUEST_FAILED;
            return r == AudioManager.AUDIOFOCUS_REQUEST_GRANTED ? Regia.Casa.CONCESSO
                : r == AudioManager.AUDIOFOCUS_REQUEST_DELAYED ? Regia.Casa.DOPO : Regia.Casa.NEGATO;
        } catch (Throwable t) {
            return Regia.Casa.CONCESSO; // un telefono strano non deve impedire di leggere
        }
    }

    @SuppressWarnings("deprecation") // Android 7: l'unico modo
    private int focusVecchio(AudioManager am) {
        return am.requestAudioFocus(ascoltaFocus, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN);
    }

    @SuppressWarnings("deprecation")
    private void lasciaFocus() {
        if (!focusPreso) return;
        focusPreso = false;
        try {
            AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
            if (Build.VERSION.SDK_INT >= 26) am.abandonAudioFocusRequest(afr);
            else am.abandonAudioFocus(ascoltaFocus);
        } catch (Throwable ignored) { }
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        // app chiusa dalle recenti: fermati e salva il segnalibro
        try { pausa(); } catch (Throwable ignored) { }
        stopSelf();
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public void onDestroy() {
        distrutto = true;
        /* un timer non scaduto e non disdetto torna in attesa: Android Auto che sfoglia e si
           scollega non deve mangiarsi i minuti scelti dalla pagina */
        if (instance == this) {
            pendente = regia.timer().daTenere(SystemClock.elapsedRealtime());
            confiniPendenti = regia.confini();
        }
        try {
            if (regia.chiudi()) { // stava leggendo: segnalibro salvato e JS avvisato
                try { statFerma(); } catch (Throwable ignored) { }
                salva();
                LetturaServicePlugin.emit("stato", regia.pos(), false, chiave);
            }
        } catch (Throwable ignored) { }
        if (instance == this) instance = null;
        try { unregisterReceiver(noisy); } catch (Throwable ignored) { }
        try { auto.chiudi(); } catch (Throwable ignored) { }
        try { statFerma(); } catch (Throwable ignored) { }
        // dopo il salvataggio: via tutte le lambda in coda (parla, avanzamenti, timer, guardia)
        try { main.removeCallbacksAndMessages(null); } catch (Throwable ignored) { }
        try { motore.distruggi(); } catch (Throwable ignored) { }
        try { neurale.chiudi(); } catch (Throwable ignored) { }
        lasciaFocus();
        try { if (wakeLock != null && wakeLock.isHeld()) wakeLock.release(); } catch (Throwable ignored) { }
        try { if (session != null) { session.setActive(false); session.release(); } } catch (Throwable ignored) { }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        // Android Auto si collega da qui (MediaBrowserServiceCompat gestisce tutto)
        return super.onBind(intent);
    }
}
