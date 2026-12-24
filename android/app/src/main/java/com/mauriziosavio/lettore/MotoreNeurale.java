package com.mauriziosavio.lettore;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.concurrent.ThreadFactory;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * La voce del Lettore: un modello neurale dentro l'app, senza internet e senza il motore del
 * telefono. Come {@link MotoreSistema} esegue e riferisce; decide la {@link Regia}. Non c'è
 * una riga di Android: modello, uscita audio e thread principale arrivano da fuori.
 *
 * Due fili. Chi SINTETIZZA prepara i pezzi in ordine fino a mezzo minuto d'audio, poi riposa
 * finché non ne restano dodici secondi: il processore lavora a raffiche e dorme. Chi SCRIVE
 * tiene piena l'uscita, mette i silenzi al campione giusto e manda gli avvisi quando il punto
 * è USCITO davvero, non quando è stato scritto. La velocità la fa l'uscita, non il modello, che
 * di corsa si mangia le parole: così cambiarla non costa una nuova sintesi.
 *
 * Tutto lo stato sta sotto {@link #porta}, che non si tiene mai durante una sintesi: ferma()
 * dal thread principale è immediata. "gen" cresce a ogni ferma(): una sintesi cominciata
 * prima finisce per conto suo, ma il risultato va solo nella memoria dei pezzi già fatti
 * ("fatti"), che rende immediati ▶ dopo una pausa e ⏮.
 */
final class MotoreNeurale implements MotoreVoce {
    private static final int ERRORE_SINTESI = -3; // TextToSpeech.ERROR_SYNTHESIS
    private static final int PIENO = 30, VUOTO = 12;       // secondi d'audio pronti
    private static final int MEMORIA = 60;                 // secondi d'audio già fatto da tenere
    private static final int SCORTA_MS = 300;              // silenzio davanti quando non c'è altro da dire
    private static final int PEZZO = 140;                  // caratteri: circa 9 secondi
    private static final int PRIMO_MIN = 18, PRIMO_MAX = 90; // il primo pezzo, per partire subito
    private static final int ANTICIPO = 6;                 // frasi: di solito passano i 30 secondi
    static final long LIBERA = 3 * 60_000, LIBERA_MAI_USATO = 40_000; // ms senza lavoro
    private static final long CHIUDI_USCITA = 20_000;
    private static final short[] ZERI = new short[4096];

    private static final class Pezzo {
        final String testo, chiave;
        final int inizio;                // primo carattere nel brano
        final int pausaMs;               // silenzio che lo segue
        short[] pcm;
        int[][] parole;                  // {carattere, campione}, contati dall'inizio del pezzo
        Pezzo(String testo, String chiave, int inizio, int pausaMs) {
            this.testo = testo; this.chiave = chiave; this.inizio = inizio; this.pausaMs = pausaMs;
        }
    }

    private static final class Brano {
        final String id;
        final List<Pezzo> pezzi = new ArrayList<>();
        int voce;
        float velocita;
        boolean guasto = false, cominciato = false;
        int k = 0, fatti = 0;            // il pezzo che si sta scrivendo, e quanti suoi campioni
        Brano(String id) { this.id = id; }
    }

    private static final int INIZIO = 0, PAROLA = 1, FINE = 2;

    /** Un avviso da dare quando esce il campione "a". */
    private static final class Segno {
        final long a;
        final int tipo, car;
        final String id;
        Segno(long a, int tipo, String id, int car) { this.a = a; this.tipo = tipo; this.id = id; this.car = car; }
    }

    private static final class Fatto {
        final short[] pcm;
        final int[][] parole;
        Fatto(short[] pcm, int[][] parole) { this.pcm = pcm; this.parole = parole; }
    }

    private final Sintesi sintesi;
    private final Supplier<Uscita> uscite;
    private final Executor principale;
    private final ThreadFactory fili;
    private final Andatura andatura;
    private final LongSupplier orologio; // elapsedRealtime

    /* solo dal thread principale */
    private Ascolto ascolto;
    private float velocita = 1f;
    private volatile int voce;

    private final Object porta = new Object();
    private boolean creato = false;
    private int vita = 0;                // ogni chiudi() manda in pensione i fili
    private volatile int gen = 0;
    private boolean avviati = false;
    private Uscita uscita;
    private int hertz = 0;               // 0 = il modello non si è ancora caricato
    private final ArrayDeque<Brano> coda = new ArrayDeque<>();
    private final ArrayDeque<Segno> segni = new ArrayDeque<>();
    private long scritti = 0;            // campioni dati all'uscita dall'ultimo taglio
    private float ritmo = 1f;            // velocità di quello che si sta consegnando
    private float suonaA = 1f;           // velocità dell'uscita: quella che ha accettato
    private float chiesta = 1f;          // l'ultima chiesta: un rifiuto non si ripete a ogni brano
    private boolean riempie = true;
    private boolean scalda = false, stringe = false;
    private final LinkedHashMap<String, Fatto> fatti = new LinkedHashMap<>(16, 0.75f, true);
    private long memoria = 0;            // campioni dentro "fatti"
    private volatile String guasto = "";
    int sonno = 250;                     // ms: ogni quanto, al più, si guarda l'uscita (le prove lo accorciano)

    MotoreNeurale(Sintesi s, Supplier<Uscita> uscite, Executor principale, ThreadFactory fili, Andatura a,
                  LongSupplier orologio, int voce) {
        sintesi = s;
        this.uscite = uscite;
        this.principale = principale;
        this.fili = fili;
        andatura = a;
        this.orologio = orologio;
        this.voce = voce;
    }

    /* ---- MotoreVoce ---- */

    @Override public void ascolta(Ascolto a) { ascolto = a; }
    @Override public boolean italiano() { return true; }
    /** Al primo guasto si passa alla voce di sistema: insistere vorrebbe dire stare zitti. */
    @Override public boolean delicata() { return true; }
    @Override public int limite() { return Voci.LIMITE_CLASSICHE; } // i pezzi se li fa da sé
    @Override public int anticipo() { return ANTICIPO; }
    @Override public boolean ripiega() { return false; }  // le altre voci sono di un altro motore
    @Override public void applicaVoce() { }               // vedi voce(int)
    @Override public boolean creato() { synchronized (porta) { return creato; } }
    @Override public boolean pronto() { return creato(); }

    /** La voce dei brani consegnati da qui in poi. */
    void voce(int v) { voce = v; }
    int voce() { return voce; }

    /** L'ultimo guasto, per «Copia dettagli». */
    String guasto() { return guasto; }

    /** Risponde appena partiti i due fili. Il modello si carica intanto:
     *  se non va lo dirà il primo brano con un errore. */
    @Override
    public void prepara() {
        final int v;
        final boolean ok;
        synchronized (porta) {
            if (creato) return;
            ok = avvia();
            creato = scalda = ok;
            v = vita;
        }
        principale.execute(() -> {
            synchronized (porta) { if (v != vita || ok != creato) return; }
            if (ascolto != null) ascolto.suPronto(ok);
        });
    }

    @Override public void velocita(float r) { velocita = r; }

    @Override
    public boolean parla(String testo, String id, boolean svuota) {
        synchronized (porta) {
            if (!creato) return false;
            if (svuota) { azzera(); andatura.daCapo(); }
            Brano b = new Brano(id);
            b.voce = voce;
            b.velocita = ritmo = velocita;
            taglia(b, testo, coda.isEmpty());
            coda.add(b);
            porta.notifyAll();
            return true;
        }
    }

    @Override
    public boolean silenzio(long ms, String id) {
        synchronized (porta) {
            if (!creato) return false;
            Brano b = new Brano(id);
            b.velocita = velocita;
            /* anche il silenzio passa dall'uscita accelerata: se ne scrive di più, o di meno */
            Pezzo p = new Pezzo("", "", 0, Math.max(1, Math.round(ms * velocita)));
            p.pcm = new short[0];
            b.pezzi.add(p);
            coda.add(b);
            porta.notifyAll();
            return true;
        }
    }

    @Override
    public void ferma() {
        synchronized (porta) { azzera(); porta.notifyAll(); }
    }

    @Override
    public void chiudi() {
        synchronized (porta) {
            azzera();
            creato = false;
            avviati = false;
            scalda = false;
            vita++;
            uscita = null; // la chiude chi scrive, uscendo
            fatti.clear();
            memoria = 0;
            porta.notifyAll();
        }
    }

    /** Android chiede memoria: se non si sta leggendo si molla il modello subito. */
    void stringi() {
        synchronized (porta) { if (coda.isEmpty()) { stringe = true; porta.notifyAll(); } }
    }

    private void azzera() {
        gen++;
        coda.clear();
        segni.clear();
        scritti = 0;
        riempie = true;
        if (uscita != null) uscita.taglia();
    }

    /** Divide il brano in pezzi da sintetizzare. Il primo dopo un silenzio è corto, se c'è una
     *  virgola che lo permette: la voce parte prima. */
    private void taglia(Brano b, String t, boolean primo) {
        int da = Brani.prossimo(t, 0);
        while (da < t.length()) {
            int a = primo ? primaPausa(t, da) : -1;
            primo = false;
            if (a < 0) a = Brani.fine(t, da, PEZZO);
            int poi = Brani.prossimo(t, a);
            String s = t.substring(da, a);
            if (pronunciabile(s)) {
                Pezzo p = new Pezzo(s, b.voce + "|" + s, da,
                    poi < t.length() ? Suono.pausaMs(s) : 0);
                Fatto f = fatti.get(p.chiave);
                if (f != null) consegna(p, f);
                b.pezzi.add(p);
            }
            da = poi;
        }
    }

    private static int primaPausa(String t, int da) {
        if (t.length() - da <= PRIMO_MAX) return -1; // corta: intera viene meglio
        for (int k = da + PRIMO_MIN; k < Math.min(t.length() - PRIMO_MIN, da + PRIMO_MAX); k++)
            if (Character.isWhitespace(t.charAt(k)) && ",;:.!?…".indexOf(t.charAt(k - 1)) >= 0) return k;
        return -1;
    }

    private static boolean pronunciabile(String t) {
        for (int i = 0; i < t.length(); i++) if (Character.isLetterOrDigit(t.charAt(i))) return true;
        return false;
    }

    private void consegna(Pezzo p, Fatto f) {
        p.pcm = f.pcm;
        p.parole = f.parole;
    }

    /* ---- i fili ---- */

    /** Sotto porta: anche se parte un solo filo, non fa un passo prima di sapere
     *  se ci sono entrambi. Se manca memoria, quel filo trova già cambiata la vita. */
    private boolean avvia() {
        final int v = vita;
        boolean prenotato = false;
        try {
            if (!sintesi.prenota()) { guasto = "sintesi occupata o bloccata"; return false; }
            prenotato = true;
            Thread scrittore = fili.newThread(() -> scrive(v));
            Thread lettore = fili.newThread(() -> {
                try { sintetizza(v); } finally { sintesi.restituisci(); }
            });
            scrittore.start();
            lettore.start();
            avviati = true;
            return true;
        } catch (Throwable t) { // anche start() può lanciare OutOfMemoryError
            vita++;
            avviati = false;
            if (prenotato) sintesi.restituisci();
            guasto = String.valueOf(t);
            porta.notifyAll();
            return false;
        }
    }

    private void avvisa(int g, java.util.function.Consumer<Ascolto> notizia) {
        principale.execute(() -> { if (g == gen && ascolto != null) notizia.accept(ascolto); });
    }

    private static long adesso() { return System.nanoTime() / 1_000_000; }

    private void sintetizza(int v) {
        long ultimo = adesso();
        boolean carico = false, usato = false;
        try {
            while (true) {
                Pezzo p = null;
                Brano b = null;
                int g = 0;
                boolean molla = false;
                synchronized (porta) {
                    while (true) {
                        if (v != vita) return;
                        g = gen;
                        b = daFare();
                        if (b != null) { p = primoVuoto(b); break; }
                        if (scalda) break;
                        if (!carico) { stringe = false; porta.wait(); continue; }
                        long resta = stringe ? 0 : ultimo + (usato ? LIBERA : LIBERA_MAI_USATO) - adesso();
                        if (resta <= 0) { molla = true; stringe = false; break; }
                        porta.wait(resta);
                    }
                    scalda = false;
                }
                if (molla) { carico = false; sintesi.libera(); continue; }
                try {
                    carico = true;
                    sintesi.carica();
                    int hz = sintesi.hertz();
                    synchronized (porta) {
                        if (v != vita) return; // il modello può essersi aperto mentre lo si toglieva
                        if (hertz != hz) { hertz = hz; porta.notifyAll(); }
                        if (g != gen) continue;
                    }
                    ultimo = adesso();
                    if (p == null) continue;
                    if (andatura.basta()) throw new IllegalStateException("troppo lenta o telefono caldo");
                    usato = true;
                    Fatto f = fai(p, b, hz);
                    ultimo = adesso();
                    synchronized (porta) {
                        if (v != vita) return;
                        ricorda(p.chiave, f);
                        if (g != gen) continue;
                        consegna(p, f);
                        porta.notifyAll();
                    }
                } catch (Throwable t) { // anche OutOfMemoryError e UnsatisfiedLinkError
                    if (t instanceof InterruptedException) return;
                    guasto = String.valueOf(t);
                    if (t instanceof Error) { carico = false; sintesi.libera(); }
                    if (b == null) continue; // si stava solo scaldando: riproverà il primo brano
                    final String id = b.id;
                    synchronized (porta) {
                        if (v != vita) return;
                        if (g != gen || b.guasto) continue;
                        b.guasto = true;
                    }
                    avvisa(g, a -> a.suErrore(id, ERRORE_SINTESI));
                }
            }
        } catch (InterruptedException ignored) {
        } finally {
            boolean ultimoFilo;
            synchronized (porta) { ultimoFilo = !avviati || v == vita; }
            if (ultimoFilo) try { sintesi.libera(); } catch (Throwable ignored) { }
        }
    }

    /** Il primo brano con qualcosa da sintetizzare, se la scorta d'audio lo chiede. Dopo un
     *  brano guasto non si va: la Regia ripartirà da lì. */
    private Brano daFare() {
        /* Dopo un salto ci può essere mezzo minuto già in memoria DIETRO un buco.
           Conta solo quello che possiamo scrivere subito, fino al primo pezzo mancante. */
        long pronti = 0;
        for (Brano b : coda) {
            if (b.guasto) return null;
            for (int k = b.k; k < b.pezzi.size(); k++) {
                short[] pcm = b.pezzi.get(k).pcm;
                if (pcm == null) {
                    if (pronti == 0 || pronti < (long) (VUOTO * ritmo * hertz)) riempie = true;
                    return riempie ? b : null;
                }
                pronti += Math.max(0, pcm.length - (k == b.k ? b.fatti : 0));
                if (hertz > 0 && pronti >= (long) (PIENO * ritmo * hertz)) {
                    riempie = false;
                    return null;
                }
            }
        }
        return null;
    }

    private static Pezzo primoVuoto(Brano b) {
        for (Pezzo p : b.pezzi) if (p.pcm == null) return p;
        return null;
    }

    private Fatto fai(Pezzo p, Brano b, int hz) throws Exception {
        long t0 = adesso();
        float[] x = sintesi.genera(p.testo, b.voce, andatura.passi());
        long durata = adesso() - t0;
        short[] pcm = Suono.prepara(x, hz);
        /* "fatto" senza una voce dentro, o in un lampo: mai far finta di aver letto */
        if (pcm == null || pcm.length * 1000L / hz < p.testo.length() * 15L)
            throw new IllegalStateException("sintesi muta");
        /* L'anticipo si consuma alla velocità d'ascolto e senza i silenzi scartati. */
        andatura.misura(durata, (long) (pcm.length * 1000.0 / hz / b.velocita));
        return new Fatto(pcm, Parole.tempi(p.testo, pcm, hz));
    }

    private void ricorda(String chiave, Fatto f) {
        Fatto prima = fatti.put(chiave, f);
        memoria += f.pcm.length - (prima != null ? prima.pcm.length : 0);
        java.util.Iterator<Map.Entry<String, Fatto>> i = fatti.entrySet().iterator();
        while (memoria > (long) MEMORIA * hertz && i.hasNext()) {
            Map.Entry<String, Fatto> e = i.next();
            if (e.getValue() == f) break;
            memoria -= e.getValue().pcm.length;
            i.remove();
        }
    }

    private void scrive(int v) {
        Uscita u = null;
        boolean aperta = false;
        long fermaDa = adesso();
        try {
            while (true) {
                int hz;
                synchronized (porta) {
                    if (v != vita) return;
                    if (sintesi.bloccata()) throw new IllegalStateException("sintesi bloccata");
                    hz = hertz;
                    if (hz == 0 && !coda.isEmpty()) {
                        porta.wait(1000); // anche il primo caricamento può non tornare
                        continue;
                    }
                    if (hz == 0 || coda.isEmpty() && segni.isEmpty()) {
                        long resta = aperta ? fermaDa + CHIUDI_USCITA - adesso() : 0;
                        if (!aperta || resta > 0) { porta.wait(resta); continue; }
                        uscita = null;
                    }
                }
                if (hz == 0) continue;
                if (aperta && uscitaTolta()) { u.chiudi(); aperta = false; continue; }
                if (!aperta) { // fuori dal lucchetto: aprire una traccia costa decine di millisecondi
                    u = uscite.get();
                    aperta = u.apri(hz);
                    synchronized (porta) {
                        if (v != vita) return;
                        if (aperta) { uscita = u; scritti = 0; suonaA = chiesta = 1f; }
                        else { u.chiudi(); guastaTutti("uscita audio"); continue; }
                    }
                }
                synchronized (porta) {
                    if (v != vita) return;
                    annuncia(u);
                    boolean ok = scrivi(u, hz);
                    fermaDa = adesso();
                    if (!ok) { uscita = null; guastaTutti("uscita audio persa"); }
                    else if (coda.isEmpty() && segni.isEmpty()) { u.taglia(); scritti = 0; } // detto tutto: l'audio riposa
                    else porta.wait(attesa(u, hz));
                    if (ok) continue;
                }
                u.chiudi();
                aperta = false;
            }
        } catch (InterruptedException ignored) {
        } catch (Throwable t) { // mai far cadere l'app: chi legge avrà un errore, e questo motore rinasce
            synchronized (porta) {
                if (v == vita) {
                    guastaTutti(String.valueOf(t));
                    vita++;
                    creato = avviati = false;
                    uscita = null;
                    porta.notifyAll();
                }
            }
        } finally {
            if (u != null) try { u.chiudi(); } catch (Throwable ignored) { }
        }
    }

    private boolean uscitaTolta() { synchronized (porta) { return uscita == null; } }

    /** L'uscita audio non c'è: chi doveva farsi sentire non può. */
    private void guastaTutti(String perche) {
        guasto = perche;
        final int g = gen;
        /* Anche un brano già scritto per intero può essere rimasto nell'AudioTrack.
           Prima i suoi segni, poi la coda, una volta sola per id. */
        LinkedHashSet<String> ids = new LinkedHashSet<>();
        for (Segno s : segni) ids.add(s.id);
        segni.clear();
        for (Brano b : coda) {
            if (b.guasto) ids.remove(b.id);
            else { b.guasto = true; ids.add(b.id); }
        }
        for (String id : ids) avvisa(g, a -> a.suErrore(id, ERRORE_SINTESI));
        coda.clear();
    }

    private void annuncia(Uscita u) {
        if (segni.isEmpty()) return;
        long usciti = u.usciti();
        final int g = gen;
        final long ora = orologio.getAsLong();
        for (Segno s; (s = segni.peek()) != null && s.a <= usciti; ) {
            final Segno q = segni.poll();
            /* Un giro in ritardo può raccogliere insieme inizio e fine. Risaliamo
               all'ora di ciascun campione, prima di passare al thread principale. */
            final long quando = ora - Math.round((usciti - q.a) * 1000.0 / hertz / suonaA);
            avvisa(g, a -> {
                if (q.tipo == INIZIO) a.suInizio(q.id, quando);
                else if (q.tipo == FINE) a.suFine(q.id, quando);
                else a.suParola(q.id, q.car);
            });
        }
    }

    /** Dà all'uscita tutto quello che vuole. false = l'uscita è morta. */
    private boolean scrivi(Uscita u, int hz) {
        for (Brano b; (b = coda.peek()) != null && !b.guasto; ) {
            while (b.k < b.pezzi.size()) {
                Pezzo p = b.pezzi.get(b.k);
                if (p.pcm == null) return colma(u, hz);
                int n = p.pcm.length, zeri = (int) ((long) p.pausaMs * hz / 1000);
                if (b.fatti == n + zeri) { b.k++; b.fatti = 0; continue; }
                if (!b.cominciato && b.velocita != chiesta) { // cambia solo dopo una ferma(): qui è vuota
                    chiesta = b.velocita;
                    suonaA = u.velocita(chiesta);
                }
                int preso = b.fatti < n ? u.scrivi(p.pcm, b.fatti, n - b.fatti)
                    : u.scrivi(ZERI, 0, Math.min(ZERI.length, n + zeri - b.fatti));
                if (preso < 0) return false;
                if (preso == 0) return true; // piena
                if (b.fatti == 0) {
                    if (!b.cominciato) { b.cominciato = true; segni.add(new Segno(scritti + 1, INIZIO, b.id, 0)); }
                    if (p.parole != null) for (int[] w : p.parole)
                        segni.add(new Segno(scritti + 1 + w[1], PAROLA, b.id, p.inizio + w[0]));
                }
                b.fatti += preso;
                scritti += preso;
                if (daFare() != null) porta.notifyAll();
            }
            coda.poll();
            segni.add(new Segno(scritti, FINE, b.id, 0));
        }
        return colma(u, hz);
    }

    /** Non c'è niente di pronto, ma l'uscita deve restare viva: senza un po' di silenzio
     *  davanti l'ultima parola resterebbe in pancia, o l'audio farebbe un colpo. */
    private boolean colma(Uscita u, int hz) {
        if (scritti == 0) return true; // non è ancora partito niente
        long usciti = u.usciti();
        long manca = (usciti > 0 ? (long) SCORTA_MS * hz / 1000 : u.soglia()) - (scritti - usciti);
        while (manca > 0) {
            int preso = u.scrivi(ZERI, 0, (int) Math.min(ZERI.length, manca));
            if (preso < 0) return false;
            if (preso == 0) break;
            scritti += preso;
            manca -= preso;
        }
        return true;
    }

    /** Fin quando si può dormire: il prossimo avviso, o quando l'uscita avrà fame. */
    private long attesa(Uscita u, int hz) {
        long usciti = u.usciti();
        long ms = (long) ((scritti - usciti) * 1000 / hz / suonaA / 2);
        Segno s = segni.peek();
        if (s != null) ms = Math.min(ms, (long) ((s.a - usciti) * 1000 / hz / suonaA) + 2);
        return Math.max(Math.min(8, sonno), Math.min(sonno, ms));
    }
}
