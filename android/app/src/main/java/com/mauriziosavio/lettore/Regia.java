package com.mauriziosavio.lettore;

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
        void salva();                                    // segnalibro
        void evento(String azione, int i, boolean suona); // verso il JS
        void aggiorna();                                 // notifica, sessione, wake lock, focus
        void frase(int pos);                             // questa frase va alla voce
        void parola(int pos, int da);
        void statParte();
        void statFerma();
        void libroFinito();
        void dimenticaVoce();                            // la voce scelta non funziona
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
    private volatile long fineTimer = 0;
    private boolean chiusa = false;

    private int gen = 0;
    private int errori = 0;
    private int tentativi = 0;     // preparazioni del motore fallite di fila (ogni 5 s, max 5)
    private int rifiuti = 0;       // parla() rifiutati di fila (a 5 il motore viene ricreato)
    private int ricreazioni = 0;   // motori ricreati in questo play (max 2)
    private long parlaInizio = 0;  // quando è partita la frase (smaschera le fini senza audio)
    private int frasiLampo = 0;    // frasi "finite" troppo in fretta di fila (voce in rete assente)
    private int lampoPos = -1;     // la frase che sta risultando "lampo"...
    private int lampoStessa = 0;   // ...e quante volte di fila (alla 4ª è davvero vuota: si va avanti)
    private int muteSaltate = 0;   // frasi saltate di fila perché mute: a 3 è muto il motore, NON il testo
    private int primaMuta = -1;    // la prima di quelle frasi: lì torna il segnalibro
    private long guardiaScade = 0;
    private final Runnable guardia = this::controllaGuardia;
    private final Runnable sveglia = this::controllaTimer;
    private final Runnable ritenta;

    Regia(MotoreVoce motore, Orologio orologio, Casa casa) {
        this.motore = motore;
        this.orologio = orologio;
        this.casa = casa;
        this.ritenta = () -> { if (!chiusa && !motore.creato()) motore.prepara(); };
        motore.ascolta(this);
    }

    /* ---- stato, leggibile da ovunque ---- */

    List<String> frasi() { return frasi; }
    boolean haLibro() { return frasi != null; }
    int pos() { return pos; }
    float rate() { return rate; }
    boolean suona() { return suona; }
    boolean attesaFocus() { return attesaFocus; }

    /* ---- comandi ---- */

    void prepara() {
        if (chiusa) return;
        orologio.togli(ritenta);
        motore.prepara();
    }

    /** Mette in mano alla regia un libro, senza farlo partire. */
    void carica(List<String> f, int[] p, int da, float r) {
        gen++;
        frasi = f;
        pause = p;
        rate = r;
        pos = Math.max(0, da);
    }

    /** Play con un libro appena consegnato: si riparte puliti. */
    void avviaNuovo() {
        if (chiusa) return;
        gen++;
        errori = 0;
        frasiLampo = 0; lampoPos = -1; lampoStessa = 0;
        rifiuti = 0;
        ricreazioni = 0;
        muteSaltate = 0; primaMuta = -1;
        tentativi = 0;
        attesaFocus = false;
        suona = true;
        casa.statParte();
        casa.salva();
        if (motore.pronto()) parla();
        else prepara();
        casa.evento("stato", pos, true); // conferma subito l'icona ⏸ nel JS
    }

    /** a<0 = resta dov'è; r<=0 = invariata; leggi = avvia/continua la voce. */
    void salta(int a, float r, boolean leggi) {
        if (chiusa) return;
        if (leggi) { ricreazioni = 0; muteSaltate = 0; primaMuta = -1; } // nuovo play voluto: contatori da capo
        gen++;
        if (a >= 0) pos = a;
        if (r > 0) rate = r;
        if (frasi != null && pos >= frasi.size()) pos = frasi.size() - 1;
        if (leggi || suona) {
            attesaFocus = false; // riparte per volontà dell'utente: dimentica l'attesa
            suona = true;
            casa.statParte();
            motore.ferma();
            parla();
            casa.evento("stato", pos, true);
        }
        casa.salva();
        casa.aggiorna();
    }

    void spostati(int delta) {
        if (frasi == null) return;
        salta(Math.max(0, Math.min(frasi.size() - 1, pos + delta)), 0, suona);
        casa.evento("pos", pos, suona);
    }

    /** Pausa voluta (utente, timer, scollegamento): niente ripresa automatica. */
    void pausa() {
        attesaFocus = false;
        pausaInterna();
    }

    private void pausaInterna() {
        gen++;
        suona = false;
        casa.statFerma();
        guardiaScade = 0;
        orologio.togli(guardia);
        motore.ferma();
        casa.salva();
        casa.aggiorna();
        casa.evento("stato", pos, false);
    }

    /** Cambio voce a caldo: la frase corrente riparte con la nuova voce. */
    void voceCambiata() {
        frasiLampo = 0; // nuova voce, nuova fiducia
        lampoPos = -1;
        lampoStessa = 0;
        motore.applicaVoce();
        if (suona && motore.pronto()) salta(-1, 0, true);
    }

    /** Il servizio muore: da qui in poi non succede più niente. true = stava leggendo. */
    boolean chiudi() {
        boolean leggeva = suona || attesaFocus;
        chiusa = true;
        gen++;
        suona = false;
        attesaFocus = false;
        guardiaScade = 0;
        fineTimer = 0;
        orologio.togli(guardia);
        orologio.togli(sveglia);
        orologio.togli(ritenta);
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
        if (suona) { attesaFocus = true; pausaInterna(); }
    }

    void focusTornato() {
        if (attesaFocus) { attesaFocus = false; salta(-1, 0, true); }
    }

    /* ---- timer di spegnimento ---- */

    void timer(long ms) { timerFinoA(ms > 0 ? orologio.adesso() + ms : 0); }

    /** fine = istante assoluto di {@link Orologio#adesso()}; 0 = nessun timer. */
    void timerFinoA(long fine) {
        orologio.togli(sveglia);
        fineTimer = fine;
        if (fine > 0) orologio.tra(sveglia, Math.max(0, fine - orologio.adesso()));
    }

    /** Millisecondi che mancano allo spegnimento (0 = nessun timer). */
    long timerResto() {
        long f = fineTimer;
        return f > 0 ? Math.max(0, f - orologio.adesso()) : 0;
    }

    private void controllaTimer() {
        if (fineTimer == 0) return;
        long resto = fineTimer - orologio.adesso();
        if (resto > 1000) { orologio.tra(sveglia, resto); return; } // sveglia arrivata in anticipo
        fineTimer = 0;
        /* anche in attesa del focus (telefonata/navigatore): pausa() azzera
           attesaFocus, così al ritorno la lettura non riparte */
        if (suona || attesaFocus) pausa();
    }

    /* ---- lettura ---- */

    private void parla() {
        if (chiusa || !suona || frasi == null || pos < 0 || pos >= frasi.size()) return;
        if (!motore.creato()) { prepara(); return; } // motore perso: ricrealo, suPronto riparte
        if (!motore.pronto()) return;
        motore.velocita(rate);
        String frase = frasi.get(pos);
        if (!motore.parla(frase, "u" + gen + "-" + pos, true)) {
            rifiuti++;
            if (rifiuti >= 5 && ricreazioni < 2) { // stesso oggetto rotto: ricrealo (max 2 volte per play)
                rifiuti = 0;
                ricreazioni++;
                gen++;
                motore.chiudi();
                prepara();
                return;
            }
            /* motore occupato o non ancora legato (tipico a freddo): senza questo
               retry non arriverebbe MAI un callback e la lettura resterebbe muta */
            riprovaTra(800);
            return;
        }
        rifiuti = 0;
        parlaInizio = orologio.adesso();
        armaGuardia(frase.length());
        casa.frase(pos);
    }

    private void riprovaTra(long ms) {
        final int g = gen;
        orologio.tra(() -> { if (suona && g == gen) parla(); }, ms);
    }

    @Override
    public void suPronto(boolean ok) {
        if (chiusa) return;
        if (!ok) { // motore non legato: ritenta fra 5 s (max 5 volte di fila)
            tentativi++;
            if (tentativi <= 5) orologio.tra(ritenta, 5000);
            return;
        }
        tentativi = 0;
        rifiuti = 0;
        if (suona) parla();
    }

    private boolean mio(String id) {
        return suona && frasi != null && id != null && id.equals("u" + gen + "-" + pos);
    }

    @Override public void suInizio(String id) { }

    @Override
    public void suParola(String id, int da) {
        if (mio(id)) casa.parola(pos, da);
    }

    @Override
    public void suErrore(String id, int codice) {
        if (!mio(id)) return;
        guardiaScade = 0;
        orologio.togli(guardia);
        errori++;
        riprovaTra(errori < 3 ? 700 : 5000); // mai arrendersi: il motore può tornare
    }

    @Override
    public void suFine(String id) {
        if (!mio(id)) return;
        guardiaScade = 0;
        orologio.togli(guardia); // il callback è arrivato: guardia a riposo
        if (troppoInFretta()) {
            if (lampoPos == pos) lampoStessa++;
            else { lampoPos = pos; lampoStessa = 1; }
            /* alla 4ª volta di fila della STESSA frase (anche con la voce di sistema)
               è davvero vuota per il motore: si prosegue col normale avanzamento */
            if (lampoStessa < 4) {
                frasiLampo++;
                if (frasiLampo >= 3) {
                    /* la voce scelta non produce audio (tipico: voce in rete senza
                       connessione): torna alla voce di sistema e avvisa il JS */
                    frasiLampo = 0;
                    casa.dimenticaVoce();
                    motore.voceDiSistema();
                    casa.evento("voceko", pos, suona);
                }
                riprovaTra(900);
                return;
            }
            /* frase saltata perché muta. Se ne capitano 3 DI FILA non è il testo
               a essere vuoto ma il motore a non produrre audio: invece di sfogliare
               il libro in silenzio (a schermo spento, in auto) si torna alla prima
               frase muta e ci si ferma, col segnalibro al suo posto. */
            if (muteSaltate == 0) primaMuta = pos;
            muteSaltate++;
            if (muteSaltate >= 3) {
                if (primaMuta >= 0 && primaMuta < frasi.size()) pos = primaMuta;
                muteSaltate = 0; primaMuta = -1;
                frasiLampo = 0; lampoPos = -1; lampoStessa = 0;
                pausa();
                casa.evento("pos", pos, false);
                return;
            }
        } else {
            muteSaltate = 0; primaMuta = -1; // una frase vera, con audio: tutto in ordine
        }
        frasiLampo = 0;
        lampoPos = -1;
        lampoStessa = 0;
        errori = 0;
        if (pos + 1 >= frasi.size()) {
            suona = false;
            casa.statFerma();
            casa.libroFinito();
            casa.salva();
            casa.aggiorna();
            casa.evento("fine", -1, false);
            return;
        }
        final int g = gen;
        orologio.tra(() -> {
            if (suona && g == gen) {
                pos++;
                casa.salva();
                casa.evento("pos", pos, suona);
                parla();
            }
        }, pausaDopo(pos));
    }

    private int pausaDopo(int i) {
        int[] p = pause;
        return p != null && i >= 0 && i < p.length ? Math.max(0, p[i]) : 200;
    }

    /** Le voci "in rete" senza connessione dicono subito "finito" SENZA audio:
     *  se la frase finisce più in fretta di quanto qualunque voce potrebbe
     *  pronunciarla, è un finto successo. */
    private boolean troppoInFretta() {
        int len = frasi.get(pos).length();
        if (len <= 15) return false; // le frasi cortissime possono finire davvero in fretta
        long durata = orologio.adesso() - parlaInizio;
        return durata < Math.max(350, (long) (len * 25 / Math.max(0.5f, rate)));
    }

    /* Cane da guardia: se la fine non arriva entro il tempo stimato (motore
       incantato), la frase corrente riparte da sola. */
    private void armaGuardia(int lunghezza) {
        long stima = 7000 + (long) (lunghezza * 100 / Math.max(0.5f, rate));
        guardiaScade = orologio.adesso() + stima;
        orologio.togli(guardia);
        orologio.tra(guardia, stima);
    }

    private void controllaGuardia() {
        if (!suona || guardiaScade == 0) return;
        long resto = guardiaScade - orologio.adesso();
        if (resto > 1000) { orologio.tra(guardia, resto); return; } // sveglia in anticipo
        guardiaScade = 0;
        gen++; // l'eventuale callback in ritardo della frase persa non conta più
        motore.ferma();
        parla(); // riprova la stessa frase
    }
}
