package com.mauriziosavio.lettore;

import java.util.ArrayDeque;
import java.util.List;

/**
 * LE DECISIONI della lettura, senza una riga di Android: quale frase si sente, cosa
 * fare quando il motore finisce, sbaglia, finge o tace, quante volte riprovare,
 * quando scade il timer. Il servizio fa il resto (notifica, focus audio, segnalibro,
 * catalogo, eventi al JS) dietro l'interfaccia {@link Casa}.
 *
 * Tutto gira sul thread principale. "gen" invalida i callback superati: ogni salto,
 * pausa, cambio di voce, velocità o libro lo aumenta, e un id con un gen vecchio non
 * ha più alcun effetto.
 *
 * La voce ha sempre in coda la frase che si sente e le due dopo, separate da silenzi
 * veri: la prossima è già pronta quando la pausa finisce, e il silenzio che si sente è
 * quello voluto. "pos" è la frase che si SENTE: avanza quando comincia l'audio, non
 * quando la si consegna. Un motore che non dice quando comincia, o che non sa stare in
 * silenzio, viene servito una frase per volta con le pause contate dall'orologio.
 *
 * Due regole non si toccano: "suona" significa che la voce esce o sta per uscire
 * (ogni ripetizione ha un limite, poi pausa con avviso: mai muti con scritto "in
 * lettura"), e una frase pronunciabile che non si è sentita non si salta MAI, che il
 * motore abbia dato errore o abbia finto di averla letta. Prima di arrendersi, sempre
 * lo stesso ripiego: una volta per play, la classica sul telefono, dalla stessa frase.
 */
final class Regia implements MotoreVoce.Ascolto {

    /** Il tempo, finto nelle prove. tra() ripetuto con lo stesso Runnable = due sveglie. */
    interface Orologio {
        long adesso();
        void tra(Runnable r, long ms);
        void togli(Runnable r);
    }

    /** Quello che la regia chiede al servizio. */
    interface Casa {
        int CONCESSO = 1, DOPO = 0, NEGATO = -1;         // esiti di chiediFocus()

        void salva();                                    // segnalibro
        void evento(String azione, int i, boolean suona); // verso il JS
        boolean aggiorna();                              // primo piano: notifica, sessione; false = Android l'ha negato
        void timerFinito(Regole.Timer quale);            // solo quando ha fermato la lettura
        void timerAnnullato();                           // disdetto da uno stop: la pagina lo tolga
        void rinnova();                                  // CPU sveglia anche nei libri senza pagine
        int chiediFocus();                               // il permesso di farsi sentire
        void presentati();                               // ad Android: siamo noi a suonare (vedi AudioNostro)
        void errore(String motivo);                      // un guasto da far sapere (di norma si è in pausa)
        void frase(int pos);                             // questa frase va alla voce
        void parola(int pos, int da);
        void statParte();
        void statFerma();
        void libroFinito();
    }

    static final String NIENTE_MOTORE = "motore"; // la sintesi vocale non si avvia o rifiuta tutto
    static final String NIENTE_VOCE = "voce";     // né la voce scelta né quella di riserva leggono
    static final String VOCE_MUTA = "muto";       // il motore dice "fatto" senza produrre audio
    static final String NIENTE_ITALIANO = "lingua"; // manca l'italiano: si legge, ma con un'altra lingua
    static final String NIENTE_FOCUS = "focus";   // l'audio è occupato (telefonata)

    private static final int ATTESA_MOTORE = 20_000; // per la preparazione
    private static final int ATTESA_INIZIO = 15_000; // da parla() alla prima notizia
    private static final int ERRORE_SERVIZIO = -4, ERRORE_RETE = -6, ERRORE_RETE_LENTA = -7; // TextToSpeech.ERROR_*

    /** Un pezzo consegnato al motore: una frase (o una sua parte), o un silenzio. */
    private static final class Brano {
        final String id, testo;    // testo null = silenzio
        final int pos, inizio;     // frase, e primo carattere di questa parte
        final boolean ultimo;      // con questa parte la frase è finita
        final long attesa;         // durata del silenzio
        final long consegnato;
        boolean cominciato = false;
        long comincia = 0;
        /* La sintesi corre avanti all'audio: un errore, o una fine senza suono, può
           arrivare mentre si sente ancora la frase PRIMA. Si annota e se ne riparla
           quando tocca a questo brano, senza tagliare chi sta parlando. */
        boolean guasto = false, muto = false;
        int codice = 0;

        Brano(String id, String testo, int pos, int inizio, boolean ultimo, long attesa, long ora) {
            this.id = id; this.testo = testo; this.pos = pos; this.inizio = inizio;
            this.ultimo = ultimo; this.attesa = attesa; this.consegnato = ora;
        }
        boolean silenzio() { return testo == null; }
    }

    private final MotoreVoce motore;
    private final Orologio orologio;
    private final Casa casa;

    /* scritti solo sul thread principale; volatile perché il plugin e Auto li leggono
       dai loro thread */
    private volatile List<String> frasi;
    private volatile int[] pause;
    private volatile int pos = 0;
    private volatile float rate = 1f;
    private volatile boolean suona = false;
    private volatile boolean attesaFocus = false; // in pausa per focus rubato: riprende da sola
    private volatile Regole.Timer timer = Regole.Timer.SPENTO;
    private int[] capitoli = new int[0]; // prima frase di ogni capitolo, in ordine
    private int[] capitoliFine = null;   // e l'ultima, se la pagina la dice (null = non si sa)
    private int[] fermate = null;        // o direttamente le frasi dopo cui fermarsi: se c'è, vale solo questo
    private int[] confini = null;        // e, sopra tutto, quelle arrivate col timer: vedi confini()
    private int[] capoversi = null;       // prima frase di ogni capoverso (null = non si sa)
    private long fermoA = 0;             // quando ci si è fermati su pos (0 = non si sa, o ci si è spostati)
    private boolean daFermare = false;   // i minuti sono scaduti: si finisce il periodo e basta
    private int fermaEntro = 0;          // ma non oltre questa frase (periodi spezzati in tanti pezzi)
    private boolean chiusa = false;

    private volatile boolean finito = false; // letta l'ultima frase: il prossimo ▶ riparte dall'inizio

    private int gen = 0;
    private final ArrayDeque<Brano> coda = new ArrayDeque<>(); // consegnati al motore e non ancora finiti
    private int codaPos = 0, codaCar = 0; // da dove continua il prossimo brano da consegnare
    private int daCar = 0;         // parla() riparte da questo carattere della frase
    private int parolaCar = -1;    // ultima parola sentita della frase corrente (-1 = non si sa)
    private boolean detta = false; // la frase corrente si è già sentita tutta: siamo nella pausa
    private boolean avvisatoLingua = false;
    private boolean unaPerVolta = false; // motore senza avvisi d'inizio o senza silenzi
    private int silenziFinti = 0;  // silenzi finiti subito, di fila (2 = questo motore non li sa fare)
    private long ultimaNotizia = 0; // quando è finito l'ultimo brano
    private int errori = 0;        // errori di fila con questa voce (3 = non sa parlare)
    private int erroriRete = 0;    // di cui per la rete (ne bastano 2)
    private int blocchi = 0;       // volte di fila che il motore si è incantato
    private boolean ripiegata = false; // in questo play la voce scelta ha già ceduto il posto
    private boolean inizioVisto = false; // questo motore avvisa quando comincia a parlare
    private int paroleViste = 0;   // avvisi di parola ricevuti per il brano in corso
    private int tentativi = 0;     // preparazioni del motore fallite di fila (ogni 5 s, max 5)
    private int rifiuti = 0;       // parla() rifiutati di fila (a 5 il motore viene ricreato)
    private int ricreazioni = 0;   // motori ricreati in questo play (max 2)
    private int frasiLampo = 0;    // "finite" senza farsi sentire, di fila (voce in rete assente): a 3 si
                                   // cambia voce, a 2 se è una generativa. Mai per un caso solo
    private long guardiaScade = 0;
    private final Runnable rinnovo = this::rinnova;
    private final Runnable guardia = this::controllaGuardia;
    private final Runnable sveglia = this::controllaTimer;
    private final Runnable ritenta;
    private final Runnable troppoLento = this::motoreNonRisponde;

    Regia(MotoreVoce motore, Orologio orologio, Casa casa) {
        this.motore = motore;
        this.orologio = orologio;
        this.casa = casa;
        this.ritenta = () -> { if (!motore.creato()) prepara(); };
        motore.ascolta(this);
    }

    /* ---- stato, leggibile da ovunque ---- */

    List<String> frasi() { return frasi; }
    boolean haLibro() { return frasi != null; }
    int pos() { return pos; }
    float rate() { return rate; }
    boolean suona() { return suona; }
    boolean attesaFocus() { return attesaFocus; }
    boolean finito() { return finito; }

    /* ---- comandi ---- */

    void prepara() {
        if (chiusa) return;
        orologio.togli(ritenta);
        orologio.togli(troppoLento);
        orologio.tra(troppoLento, ATTESA_MOTORE); // un motore che non risponde affatto è come uno che fallisce
        motore.prepara();
    }

    /** Mette in mano alla regia un libro, senza farlo partire. */
    void carica(List<String> f, int[] p, int da, float r) {
        if (f == null || f.isEmpty()) {
            if (suona || attesaFocus) pausa();
            frasi = null;
            return;
        }
        gen++;
        frasi = f;
        pause = p;
        rate = r;
        pos = Math.max(0, Math.min(da, f.size() - 1));
        daCar = 0;
        detta = false;
        parolaCar = -1;
        coda.clear();
        finito = false;
        daFermare = false;
        capitoli = new int[0];
        capitoliFine = null;
        fermate = null;
        capoversi = null;
        fermoA = 0;
    }

    /** Il libro consegnato dalla pagina, sulla frase da. finitoLi = era finito proprio lì (vedi
     *  {@link Regole#finitoLi}): «da capo» vale solo per chi vuole ascoltare. Un libro consegnato
     *  in pausa resta sulla frase chiesta, e resta finito: lo ricomincia il prossimo ▶. */
    void consegna(List<String> f, int[] p, int da, float r, boolean finitoLi, boolean ascolto) {
        carica(f, p, finitoLi && ascolto ? 0 : da, r);
        if (finitoLi && !ascolto) finito = true;
    }

    /** Dove cominciano i capoversi del libro appena caricato, e da quanti ms era fermo lì
     *  (-1 = non si sa): servono alla ripresa morbida. */
    void capoversi(int[] inizi, long fermoDa) {
        capoversi = inizi;
        fermoA = fermoDa < 0 ? 0 : orologio.adesso() - fermoDa;
    }

    /** Da quanti ms la lettura è ferma su questa frase; 0 mentre legge, -1 se non si sa. */
    long fermoMs() { return suona ? 0 : fermoA == 0 ? -1 : Math.max(0, orologio.adesso() - fermoA); }

    /** Dove cominciano e dove finiscono i capitoli del libro appena caricato. */
    void capitoli(int[] inizi) { capitoli(inizi, null); }
    void capitoli(int[] inizi, int[] fini) {
        capitoli = inizi != null ? inizi : new int[0];
        capitoliFine = fini;
    }

    /** Le frasi dopo le quali si ferma il timer «Fine del capitolo», dette dalla pagina (anche la
     *  fine della prosa prima del capitolo 1). null = pagina vecchia: valgono i capitoli. */
    void fermate(int[] f) { fermate = f; }

    /** Le frasi dopo cui fermarsi arrivate col timer, negli indici della consegna che il servizio
     *  ha in mano: se ci sono, valgono loro. carica() non le tocca (è lo stesso libro riletto dal
     *  disco, anche uno salvato senza confini dalla 18.07.33); le toglie (null) un play nuovo. */
    void confini(int[] f) { confini = f; }
    int[] confini() { return confini; }

    /** Il libro caricato era già finito l'ultima volta (servizio rinato). */
    void segnaFinito() { finito = true; }

    /** Play con un libro appena consegnato: si riparte puliti. */
    void avviaNuovo() { avviaNuovo(false); }

    /** dolce = ▶ dell'utente: dopo una pausa lunga si riparte dalla frase prima. */
    void avviaNuovo(boolean dolce) {
        if (chiusa || !haLibro()) return;
        if (dolce) sposta(Regole.ripresa(pos, fermoMs(), capoversi));
        daCapo();
        casa.salva();
        parti();
    }

    /** ▶ dell'utente (app, notifica, cuffie, auto) sulla frase a, o dov'era con a<0: dopo una
     *  pausa lunga si riparte dalla frase prima. Non per la voce che ritorna dopo una telefonata. */
    void riprendi(int a, float r) {
        if (!suona && !finito && haLibro() && (a < 0 || a == pos)) a = Regole.ripresa(pos, fermoMs(), capoversi);
        salta(a, r, true);
    }

    /** a<0 = resta dov'è; r<=0 = invariata; leggi = avvia/continua la voce. */
    void salta(int a, float r, boolean leggi) {
        if (chiusa) return;
        if (r > 0) rate = r;
        if (frasi == null || frasi.isEmpty()) return; // senza libro non c'è niente da leggere
        if (leggi) {
            if (a < 0 && finito) a = 0; // ▶ a libro finito: si ricomincia
            daCapo();
        }
        sposta(a);
        if (leggi || suona) parti();
        else {
            casa.aggiorna();
            /* Anche per la sola velocità: il comando ha un «passo» nuovo, e la pagina scarta la
               pausa di prima che è ancora in viaggio. Senza risposta non saprebbe di essere ferma. */
            casa.evento("stato", pos, false);
        }
        casa.salva();
    }

    private void sposta(int a) {
        gen++;
        coda.clear();
        daCar = 0;
        detta = false;
        parolaCar = -1;
        int prima = pos;
        if (a >= 0) pos = a;
        if (pos >= frasi.size()) pos = frasi.size() - 1;
        if (pos != prima) { finito = false; fermoA = 0; }
    }

    /** Un play voluto dall'utente ridà fiducia a tutti: contatori da capo e, se era
     *  fermo, si riprova anche la voce scelta che la volta prima non parlava. */
    private void daCapo() {
        errori = 0; erroriRete = 0;
        blocchi = 0;
        rifiuti = 0;
        ricreazioni = 0;
        tentativi = 0;
        frasiLampo = 0;
        unaPerVolta = false;
        silenziFinti = 0;
        avvisatoLingua = false;
        if (timerScaduto()) azzeraTimer(); // vecchio di un'altra sera: questo play è voluto
        daFermare = false;
        if (ripiegata && !suona) {
            ripiegata = false;
            motore.applicaVoce();
        }
    }

    /** Silenzio e coda vuota: qualunque notizia ancora in viaggio non conta più. */
    private void zitto() {
        gen++;
        coda.clear();
        guardiaScade = 0;
        orologio.togli(guardia);
        motore.ferma();
    }

    /** L'unica porta da cui esce la voce: primo piano → focus audio → parola. Durante
     *  una telefonata il focus viene negato (o promesso per dopo) e non si legge sopra. */
    private void parti() {
        zitto();
        attesaFocus = false;
        finito = false;
        suona = true;
        casa.statParte();
        /* senza primo piano Android può zittire o congelare l'app: meglio fermi che muti «in lettura» */
        if (!casa.aggiorna()) { arrenditi(NIENTE_MOTORE); return; }
        orologio.togli(rinnovo);
        rinnova();
        int f = casa.chiediFocus();
        if (f != Casa.CONCESSO) {
            /* minuti già scaduti, si stava solo finendo il periodo (cambio di voce o di velocità):
               una promessa di focus non deve far ripartire la lettura fra un'ora, senza più timer */
            if (f == Casa.DOPO && daFermare) { spegni(false); return; }
            attesaFocus = f == Casa.DOPO;
            fermati();
            if (f == Casa.NEGATO) casa.errore(NIENTE_FOCUS);
            return;
        }
        casa.presentati();
        casa.evento("stato", pos, true); // conferma subito l'icona ⏸ nel JS
        parla();
    }

    /** La notifica cambia pagina di rado, o mai. Il rinnovo segue soltanto la lettura. */
    private void rinnova() {
        if (chiusa || !suona) return;
        casa.rinnova();
        orologio.tra(rinnovo, 60 * 60_000L); // molto prima del limite di sei ore
    }

    void spostati(int delta) {
        if (frasi == null) return;
        salta(Math.max(0, Math.min(frasi.size() - 1, pos + delta)), 0, suona);
        casa.evento("pos", pos, suona);
    }

    /** Pausa voluta (utente, timer, scollegamento): niente ripresa automatica. */
    void pausa() {
        attesaFocus = false;
        fermati();
    }

    private void fermati() {
        zitto();
        if (suona) fermoA = orologio.adesso(); // una seconda pausa non fa ripartire il conto
        suona = false;
        orologio.togli(rinnovo);
        if (daFermare) azzeraTimer();
        casa.statFerma();
        casa.salva();
        casa.aggiorna();
        casa.evento("stato", pos, false);
    }

    /** Un guasto a cui non c'è rimedio: pausa col segnalibro al suo posto, e l'utente lo sa. */
    private void arrenditi(String motivo) {
        pausa();
        casa.errore(motivo);
    }

    /** Cambio voce a caldo: la frase corrente riparte con la nuova voce. */
    void voceCambiata() {
        frasiLampo = 0; // nuova voce, nuova fiducia: non eredita i tentativi finiti di quella di prima
        errori = 0; erroriRete = 0; blocchi = 0;
        tentativi = 0; rifiuti = 0; ricreazioni = 0;
        ripiegata = false;
        unaPerVolta = false;
        silenziFinti = 0;
        motore.applicaVoce();
        /* anche se il motore nuovo non è pronto: quello di prima si è già zittito, e parla()
           prepara il nuovo e aspetta */
        // Non è un nuovo ▶: se i minuti sono finiti resta da chiudere solo il periodo.
        if (suona) salta(-1, 0, false);
    }

    /** Il servizio muore: da qui in poi non succede più niente. true = stava leggendo. */
    boolean chiudi() {
        boolean leggeva = suona || attesaFocus;
        chiusa = true;
        gen++;
        suona = false;
        orologio.togli(rinnovo);
        attesaFocus = false;
        guardiaScade = 0;
        timer = Regole.Timer.SPENTO;
        orologio.togli(guardia);
        orologio.togli(sveglia);
        orologio.togli(ritenta);
        orologio.togli(troppoLento);
        return leggeva;
    }

    /* ---- focus audio ---- */

    /** Un'altra app ha preso l'audio per sempre: pausa e basta. */
    void focusPerso() {
        if (suona) pausa();
        else attesaFocus = false;
    }

    /** Telefonata o navigatore: la voce che legge non va "abbassata" (non si capirebbe),
     *  si ferma tenendo il focus prenotato e riparte da sola. */
    void focusSospeso() {
        if (!suona) return;
        if (daFermare) { spegni(false); return; } // stava per spegnersi: dopo la telefonata non riparte
        /* un avviso del navigatore dura due secondi: si riprende dall'ultima virgola,
           non dall'inizio della frase (né si ripete una frase già detta tutta) */
        if (detta) daCar = Integer.MAX_VALUE;
        else if (parolaCar > daCar) daCar = Brani.ripresa(frasi.get(pos), parolaCar);
        attesaFocus = true;
        fermati();
    }

    void focusTornato() {
        if (!attesaFocus) return;
        if (timerScaduto()) { spegni(false); return; } // scaduto durante la telefonata
        attesaFocus = false;
        parti();
    }

    /* ---- timer di spegnimento ---- */

    void timer(long ms) { impostaTimer(Regole.Timer.fra(ms, orologio.adesso())); }
    void timerCapitolo() { impostaTimer(Regole.Timer.CAPITOLO); }

    Regole.Timer timer() { return timer; }
    boolean fineCapitolo() { return timer.capitolo; }
    long timerResto() { return timer.resto(orologio.adesso()); }

    /** Uno stop voluto disdice anche il timer, e la pagina deve saperlo (ne mostra il conto). */
    void disdiciTimer() {
        if (timer == Regole.Timer.SPENTO) return;
        azzeraTimer();
        casa.timerAnnullato();
    }

    private void azzeraTimer() {
        orologio.togli(sveglia);
        timer = Regole.Timer.SPENTO;
        daFermare = false;
    }

    void impostaTimer(Regole.Timer nuovo) {
        azzeraTimer();
        long ora = orologio.adesso();
        if (nuovo.scaduto(ora)) return; // esaurito mentre il servizio era spento
        timer = nuovo;
        if (nuovo.capitolo) {
            // La fine della frase può essere già passata, col silenzio ancora in coda.
            if ((suona || attesaFocus) && detta && finisceCapitolo(pos)) spegni(true);
        } else {
            if (nuovo.fine > 0) orologio.tra(sveglia, nuovo.resto(ora));
            if (suona && !coda.isEmpty()) riempi(); // tolto il capitolo, si può preparare il seguito
        }
    }

    /** Le sveglie non suonano col telefono in sonno profondo: chi sta per leggere guarda l'ora. */
    private boolean timerScaduto() { return timer.scaduto(orologio.adesso()); }

    private void controllaTimer() {
        if (timer.fine == 0 || daFermare) return;
        long resto = timerResto();
        if (resto > 1000) { orologio.tra(sveglia, resto); return; } // sveglia arrivata in anticipo
        /* mai una parola tagliata: la frase cominciata si finisce, e se è solo un pezzo di un
           periodo lungo si arriva al punto */
        if (suona && (detta ? !chiudePeriodo(pos) : siSente())) {
            daFermare = true;
            fermaEntro = pos + 3;
        } else if (suona || attesaFocus) { // anche in attesa del focus: al ritorno non riparte
            spegni(false);
        } else azzeraTimer(); // in pausa non è il timer ad aver fermato la lettura
    }

    /** La frase corrente sta uscendo dalla voce (per i motori che non lo dicono: è stata consegnata). */
    private boolean siSente() {
        Brano b = coda.peek();
        return b != null && !b.silenzio() && b.pos == pos && (b.cominciato || !inizioVisto);
    }

    private boolean chiudePeriodo(int i) {
        int[] p = pause;
        return Regole.chiudePeriodo(frasi.get(i), p != null && i < p.length ? p[i] : 0);
    }

    /** Con la frase i, finita, si deve smettere: sono scaduti i minuti, o è finito il capitolo. */
    private boolean finisceCapitolo(int i) {
        return Regole.fineCapitolo(capitoli, capitoliFine, confini != null ? confini : fermate, i);
    }
    private boolean ultima(int i) { return ultimaDeiMinuti(i) || timer.capitolo && finisceCapitolo(i); }
    private boolean ultimaDeiMinuti(int i) { return daFermare && (i >= fermaEntro || chiudePeriodo(i)); }

    /** La frase i si è sentita tutta. true = il timer ha chiuso la serata: non si va avanti. */
    private boolean basta(int i) {
        if (timerScaduto()) controllaTimer(); // la sveglia può tardare
        if (!suona) return true;
        if (!ultima(i)) return false;
        spegni(!ultimaDeiMinuti(i));
        return true;
    }

    /** Il timer ferma la lettura. Il segnalibro va sulla prima frase non ancora sentita. */
    private void spegni(boolean perCapitolo) {
        casa.timerFinito(timer);
        azzeraTimer();
        // La pausa salva il segno: nessun evento «pos» per una frase che non si sentirà.
        if (detta && pos + 1 < frasi.size()) sposta(pos + 1);
        casa.evento(perCapitolo ? "timercapitolo" : "timer", pos, false);
        pausa();
    }

    /* ---- preparazione del motore ---- */

    @Override
    public void suPronto(boolean ok) {
        if (chiusa) return;
        orologio.togli(troppoLento);
        if (!ok) { // motore non legato: ritenta fra 5 s (max 5 volte di fila)
            /* la voce capricciosa (generativa, o del Lettore) non si aspetta: cede subito */
            if (suona && motore.delicata() && ripiega()) { tentativi = 0; riprovaTra(300); return; }
            tentativi++;
            if (tentativi <= 5) { orologio.tra(ritenta, 5000); return; }
            tentativi = 0; // il prossimo play riparte da zero
            if (suona) cambiaVoce(NIENTE_MOTORE);
            return;
        }
        tentativi = 0;
        if (suona) parla();
    }

    private void motoreNonRisponde() {
        if (chiusa || motore.pronto()) return;
        motore.chiudi();
        suPronto(false);
    }

    /** Stesso oggetto rotto: se ne fa uno nuovo, al massimo due volte per play. */
    private boolean ricrea() {
        if (ricreazioni >= 2) return false;
        ricreazioni++;
        zitto();
        inizioVisto = false;
        motore.chiudi();
        prepara();
        return true;
    }

    /* ---- la coda ---- */

    /** Fa ripartire la voce dalla frase corrente (dal carattere daCar). */
    private void parla() {
        if (chiusa || !suona || frasi == null || pos < 0 || pos >= frasi.size()) return;
        if (!motore.creato()) { prepara(); return; } // motore perso: ricrealo, suPronto riparte
        if (!motore.pronto()) return; // in preparazione: suPronto riparte
        coda.clear();
        if (daCar >= frasi.get(pos).length()) {
            if (detta && pos + 1 < frasi.size()) vaiA(pos + 1, 0);
            else daCar = 0;
        }
        detta = false;
        parolaCar = -1;
        codaPos = pos;
        codaCar = daCar;
        motore.velocita(rate);
        if (!accoda(true)) {
            /* motore occupato o non ancora legato (tipico a freddo): senza riprovare
               non arriverebbe MAI un callback e la lettura resterebbe muta */
            rifiuti++;
            if (rifiuti < 5) { riprovaTra(800); return; }
            rifiuti = 0;
            if (!ricrea()) cambiaVoce(NIENTE_MOTORE);
            return;
        }
        rifiuti = 0;
        ultimaNotizia = orologio.adesso();
        aspettaInizio();
        riempi();
        casa.frase(pos);
        if (!avvisatoLingua && !motore.italiano()) {
            avvisatoLingua = true;
            casa.errore(NIENTE_ITALIANO);
        }
    }

    /** Consegna il prossimo brano (e il silenzio che lo segue). false = rifiutato: chi è
     *  già in coda si sentirà lo stesso, il resto si riproverà quando la coda è vuota. */
    private boolean accoda(boolean svuota) {
        String frase = frasi.get(codaPos);
        int i = codaPos, da = codaCar;
        int a = Brani.fine(frase, da, motore.limite());
        int poi = Brani.prossimo(frase, a);
        boolean ultimo = poi >= frase.length();
        long ora = orologio.adesso();
        Brano b = new Brano("u" + gen + "-" + i + "-" + da, frase.substring(da, a), i, da, ultimo, 0, ora);
        if (!motore.parla(b.testo, b.id, svuota)) return false;
        coda.add(b);
        if (!ultimo) { codaCar = poi; return true; } // tra le parti di una frase nessuna pausa
        codaPos = i + 1;
        codaCar = 0;
        long attesa = pausaDopo(i);
        if (unaPerVolta || codaPos >= frasi.size() || attesa == 0) return true;
        Brano s = new Brano("s" + gen + "-" + i, null, i, 0, true, attesa, ora);
        if (motore.silenzio(attesa, s.id)) coda.add(s);
        else unaPerVolta = true; // non sa stare in silenzio: le pause le conta l'orologio
        return true;
    }

    private void riempi() {
        while (codaPos < frasi.size() && (unaPerVolta ? codaCar > 0 : codaPos <= pos + motore.anticipo())) {
            if (codaCar == 0 && codaPos > pos && ultima(codaPos - 1)) return; // lì ci si ferma: il seguito non si prepara
            if (!accoda(false)) return;
        }
    }

    private Brano cerca(String id) {
        if (!suona || id == null) return null;
        for (Brano b : coda) if (id.equals(b.id)) return b;
        return null; // superato, già finito o mai visto: non ha effetto
    }

    /** Butta la coda e riprova la frase corrente fra un momento. */
    private void riprovaTra(long ms) {
        zitto();
        poi(ms, this::parla);
    }

    /** Una pausa contata dall'orologio, poi la frase i. */
    private void dopoPausa(int i, long ms) {
        zitto();
        poi(ms, () -> { vaiA(i, 0); parla(); });
    }

    private void poi(long ms, Runnable r) {
        final int g = gen;
        orologio.tra(() -> { if (suona && g == gen) r.run(); }, ms);
    }

    /** La frase che si sente (o che si sta provando a far sentire) è la i. */
    private void vaiA(int i, int car) {
        daCar = car;
        if (i == pos) return;
        pos = i;
        parolaCar = -1; // anche nel ripiego prima di suInizio: la parola era di un'altra frase
        detta = false;
        casa.salva();
        casa.evento("pos", pos, suona);
    }

    /* ---- notizie dal motore ---- */

    @Override
    public void suInizio(String id) { suInizio(id, orologio.adesso()); }

    @Override
    public void suInizio(String id, long quando) {
        Brano b = cerca(id);
        if (b == null || b.cominciato) return;
        inizioVisto = true;
        comincia(b, quando, quando);
        if (timerScaduto()) controllaTimer(); // la sveglia può tardare
    }

    /** b ha cominciato a quando; visto = l'istante in cui lo si è saputo dal motore. */
    private void comincia(Brano b, long quando, long visto) {
        /* se questo si sente, quelli prima sono finiti, anche se nessuno l'ha detto */
        while (coda.peek() != b) {
            Brano p = coda.poll();
            if (p.guasto || p.muto) { nonDetto(p); return; }
            /* né inizio né fine: di lei non è uscito niente che si sappia, e non si dà per letta */
            if (!p.silenzio() && !p.cominciato && pronunciabile(p.testo)) { nonDetto(p); return; }
            /* la sua fine la si deduce da qui: vale lo stesso giudizio di una fine detta. Fra
               lei e questo ci sono stati per intero i silenzi che non hanno dato notizia */
            if (!p.silenzio()) {
                long fine = visto;
                for (Brano s : coda) {
                    if (s == b) break;
                    if (s.silenzio()) fine -= s.attesa;
                }
                if (troppoInFretta(p.testo, fine - p.comincia)) { nonDetto(p); return; }
            }
            if (p.ultimo && !p.silenzio()) {
                if (p.pos != pos) vaiA(p.pos, 0);
                fraseDetta(p);
                if (basta(p.pos)) return;
            }
        }
        b.cominciato = true;
        b.comincia = quando;
        paroleViste = 0;
        if (b.silenzio()) { armaGuardia(b.attesa + ATTESA_INIZIO); return; }
        boolean nuova = b.pos != pos;
        vaiA(b.pos, b.inizio);
        detta = false;
        parolaCar = b.inizio;
        avanza(b, 0);
        if (nuova) casa.frase(pos);
        riempi();
    }

    @Override
    public void suParola(String id, int da) {
        Brano b = cerca(id);
        if (b == null || b.silenzio()) return;
        if (!b.cominciato) // l'inizio si è perso: era prima
            comincia(b, Math.max(ultimaNotizia, b.consegnato), orologio.adesso());
        if (coda.peek() != b) return;
        paroleViste++;
        int k = Math.max(0, Math.min(b.testo.length(), da));
        avanza(b, k);
        parolaCar = b.inizio + k;
        casa.parola(b.pos, parolaCar);
    }

    @Override
    public void suFine(String id) { suFine(id, orologio.adesso()); }

    @Override
    public void suFine(String id, long quando) {
        Brano b = cerca(id);
        if (b == null) return;
        if (coda.peek() != b) { b.muto = true; return; } // finito prima del suo turno: non è uscito audio
        coda.poll();
        long da = b.cominciato ? b.comincia : Math.max(ultimaNotizia, b.consegnato);
        long durata = quando - da;
        ultimaNotizia = quando;
        if (b.silenzio()) {
            /* silenzi finti: d'ora in poi li conto io. Ma si perde l'anticipo per tutto il play:
               ci vogliono due casi di fila, e su silenzi abbastanza lunghi da misurarli */
            if (b.attesa >= 200) silenziFinti = durata < b.attesa / 2 ? silenziFinti + 1 : 0;
            if (silenziFinti >= 2) unaPerVolta = true;
            prosegui(b.pos, 0);
            return;
        }
        if (troppoInFretta(b.testo, durata)) { nonDetto(b); return; }
        boolean cieco = !b.cominciato && pronunciabile(b.testo); // "* * *" non comincia mai
        if (b.pos != pos) vaiA(b.pos, 0);
        if (b.ultimo) {
            fraseDetta(b);
            if (b.pos + 1 >= frasi.size()) { libroFinito(); return; }
            if (basta(b.pos)) return;
        }
        if (cieco) {
            /* senza avviso d'inizio non si sa quale frase si sente: niente più anticipo */
            unaPerVolta = true;
            if (b.ultimo) { dopoPausa(b.pos + 1, pausaDopo(b.pos)); return; }
        }
        prosegui(b.pos, b.ultimo ? pausaDopo(b.pos) : 0);
    }

    /** Il brano davanti è finito: avanti il prossimo. attesa = la pausa dovuta se il
     *  motore non ha più niente in coda. */
    private void prosegui(int i, long attesa) {
        riempi();
        Brano p = coda.peek();
        if (p == null) {
            if (codaPos == i) { vaiA(i, codaCar); riprovaTra(0); } // resto della frase rifiutato
            else dopoPausa(codaPos, attesa);
        } else if (p.guasto || p.muto) {
            coda.poll();
            nonDetto(p);
        } else {
            aspettaInizio();
        }
    }

    private void fraseDetta(Brano b) {
        detta = b.pos == pos;
        frasiLampo = 0;
        errori = 0; erroriRete = 0;
        blocchi = 0;
    }

    private void libroFinito() {
        zitto();
        suona = false;
        orologio.togli(rinnovo);
        finito = true;
        if (timer.capitolo || daFermare) azzeraTimer();
        daCar = 0;
        detta = false;
        casa.statFerma();
        casa.libroFinito();
        casa.salva();
        casa.aggiorna();
        casa.evento("fine", -1, false);
    }

    @Override
    public void suErrore(String id, int codice) {
        Brano b = cerca(id);
        if (b == null) return;
        b.guasto = true;
        b.codice = codice;
        if (coda.peek() != b) return; // si sente ancora chi viene prima: a suo tempo
        coda.poll();
        nonDetto(b);
    }

    /* ---- quando la voce non esce ---- */

    /** È il turno di b, ma b non si è sentito: errore, o fine senza audio. Si resta
     *  (o si arriva) sulla sua frase e si riprova da lì. */
    private void nonDetto(Brano b) {
        if (b.silenzio()) { // il testo non c'entra
            unaPerVolta = true;
            dopoPausa(b.pos + 1, b.attesa);
            return;
        }
        if (!pronunciabile(b.testo)) { // "* * *": è giusto che taccia, errore o no
            vaiA(b.pos, 0);
            detta = true;
            if (b.pos + 1 >= frasi.size()) libroFinito();
            else if (!basta(b.pos)) prosegui(b.pos, pausaDopo(b.pos));
            return;
        }
        vaiA(b.pos, b.inizio);
        if (b.guasto) errore(b.codice);
        else fineSenzaAudio();
    }

    private void errore(int codice) {
        if (motore.delicata() && ripiega()) { riprovaTra(300); return; }
        errori++;
        if (codice == ERRORE_RETE || codice == ERRORE_RETE_LENTA) erroriRete++;
        if (errori >= 3 || erroriRete >= 2) { cambiaVoce(NIENTE_VOCE); return; }
        if (codice == ERRORE_SERVIZIO && ricrea()) return;
        riprovaTra(700);
    }

    /** La voce in uso non ce la fa (non legge, rifiuta, non si prepara): una volta sola per play
     *  si passa alla migliore italiana sul dispositivo, dalla stessa frase; se cede anche
     *  quella, basta. È l'unica strada verso la resa. */
    private void cambiaVoce(String motivo) {
        if (ripiega()) riprovaTra(300);
        else arrenditi(motivo);
    }

    private boolean ripiega() {
        if (ripiegata || !motore.ripiega()) return false;
        ripiegata = true;
        errori = 0; erroriRete = 0;
        blocchi = 0;
        rifiuti = 0;
        frasiLampo = 0;
        zitto();
        casa.evento("voceko", pos, suona);
        return true;
    }

    /** "Fatto" senza che si sia sentito niente: si riprova la stessa frase, poi la si prova con
     *  la classica, poi ci si ferma LÌ. Saltarla, a schermo spento, vorrebbe dire perderla senza
     *  accorgersene; e se è l'ultima, dichiarare finito un libro che non lo è. Chi ascolta può
     *  sempre passare oltre col tasto avanti. */
    private void fineSenzaAudio() {
        frasiLampo++;
        if (frasiLampo < (motore.delicata() ? 2 : 3)) { riprovaTra(900); return; }
        frasiLampo = 0;
        cambiaVoce(VOCE_MUTA);
    }

    private int pausaDopo(int i) {
        int[] p = pause;
        /* il JS le consegna per la velocità 1×: più svelta la voce, più corte le pause, ma mai
           meno del 45% (stessa regola di pauseAfter sul web). Contate qui, valgono anche per
           la velocità cambiata a libro fermo e ripresa dalla notifica o in auto. */
        return p != null && i >= 0 && i < p.length
            ? Math.round(Math.max(0, p[i]) * Math.max(0.45f, 1f / Math.max(0.1f, rate))) : 200;
    }

    /** Le voci "in rete" senza connessione dicono subito "finito" SENZA audio: se la frase
     *  finisce più in fretta di quanto qualunque voce potrebbe pronunciarla, è un finto
     *  successo. Una voce svelta dice circa 15 caratteri al secondo a 1× (65 ms l'uno): la soglia
     *  ne conta 25 ms, divisi per la velocità, meno della metà. Per le cortissime contano solo
     *  lettere e cifre, con un tetto di 80 ms e un pavimento di 20: «No.», «Sì!», «Oh.» chiedono
     *  50 ms a 1× e 29 a 1,75× (una vera ne dura almeno 75), una finta dura pochi millisecondi.
     *  Le altre: 25 ms a carattere, mai meno di 350 ms. */
    private boolean troppoInFretta(String testo, long durata) {
        int dette = 0;
        for (int i = 0; i < testo.length(); i++) if (Character.isLetterOrDigit(testo.charAt(i))) dette++;
        if (dette == 0) return false; // "* * *": è giusto che taccia
        float v = Math.max(0.5f, rate);
        return durata < (testo.length() <= 15 || dette <= 4
            ? Math.max(20, Math.min(80, Math.round(dette * 25 / v)))
            : Math.max(350, (long) (testo.length() * 25 / v)));
    }

    /** Una riga di soli segni ("* * *") è giustamente muta. */
    private static boolean pronunciabile(String t) {
        for (int i = 0; i < t.length(); i++) if (Character.isLetterOrDigit(t.charAt(i))) return true;
        return false;
    }

    /* ---- cane da guardia: misura il SILENZIO del motore, non la durata della frase.
       Si riarma a ogni segno di vita; se scade, il motore si è incantato. ---- */

    /** Il prossimo brano deve cominciare a momenti. A chi non dice mai quando comincia
     *  serve invece tutto il tempo della frase. */
    private void aspettaInizio() {
        Brano b = coda.peek();
        armaGuardia(ATTESA_INIZIO + (inizioVisto || b == null ? 0
            : b.silenzio() ? b.attesa : 2 * stima(b.testo, 0, Integer.MAX_VALUE)));
    }

    /** La voce è viva ed è arrivata al carattere k del brano. Se il motore racconta le
     *  parole basta il tempo delle prossime; altrimenti serve quello di tutto il brano,
     *  con abbondanza (una riga di cifre dura oltre un minuto). */
    private void avanza(Brano b, int k) {
        armaGuardia(paroleViste >= 2 ? 10_000 + stima(b.testo, k, k + 40)
                                     : 7_000 + 2 * stima(b.testo, k, Integer.MAX_VALUE));
    }

    /** Millisecondi per pronunciare t[da, a): le cifre costano molto più delle lettere
     *  ("1.234.567" è una frase intera). */
    private long stima(String t, int da, int a) {
        long ms = 0;
        for (int i = Math.max(0, da), n = Math.min(t.length(), a); i < n; i++)
            ms += Character.isDigit(t.charAt(i)) ? 450 : 100;
        return (long) (ms / Math.max(0.5f, rate));
    }

    private void armaGuardia(long ms) {
        guardiaScade = orologio.adesso() + ms;
        orologio.togli(guardia);
        orologio.tra(guardia, ms);
    }

    private void controllaGuardia() {
        if (!suona || guardiaScade == 0) return;
        long resto = guardiaScade - orologio.adesso();
        if (resto > 1000) { orologio.tra(guardia, resto); return; } // sveglia in anticipo
        if (daFermare) { spegni(false); return; } // era ora di smettere, e la voce si è incantata
        Brano b = coda.peek();
        if (b != null) { // si riparte da chi doveva farsi sentire
            if (!b.silenzio()) vaiA(b.pos, b.inizio);
            else if (b.pos + 1 < frasi.size()) vaiA(b.pos + 1, 0);
        }
        blocchi++;
        if (blocchi >= 2) unaPerVolta = true; // motore inaffidabile: niente anticipo
        if (blocchi >= 2 && motore.delicata() && ripiega()) riprovaTra(300);
        else if (blocchi >= 3) cambiaVoce(NIENTE_VOCE); // la frase NON si salta: è la voce che non va
        else if (blocchi == 1 || !ricrea()) riprovaTra(100);
    }
}
