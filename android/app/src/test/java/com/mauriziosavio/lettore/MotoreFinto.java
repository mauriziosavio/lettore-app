package com.mauriziosavio.lettore;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.function.Function;
import java.util.function.ToLongFunction;

/**
 * Un motore vocale di fantasia che si comporta come TextToSpeech: coda propria,
 * callback asincroni, un brano alla volta, sintesi che corre avanti all'audio.
 * "copione" decide la sorte di ogni testo.
 */
final class MotoreFinto implements MotoreVoce {
    enum Sorte { NORMALE, MUTA, ERRORE, ERRORE_RETE, BLOCCATA, SENZA_NOTIZIE, SENZA_FINE, SALTATA }
    static final int MS_CARATTERE = 70;

    static final class Brano {
        String testo, id;       // testo null = silenzio
        long inizio, durata;
        float velocita;
        boolean silenzio() { return testo == null; }
    }

    final OrologioFinto orologio;
    Ascolto ascolto;
    CasaFinta casa;
    Function<String, Sorte> copione = t -> Sorte.NORMALE;
    boolean nascePronto = true;      // l'esito della preparazione
    boolean preparaRisponde = true;  // false = onInit non arriva mai
    boolean parlaAccetta = true;
    boolean rifiutaScelta = false;   // speak() rifiutato solo con la voce scelta
    boolean diceInizio = true;
    boolean diceParole = false;      // un avviso ogni parola
    boolean haRiserva = true;        // c'è un'altra voce italiana sul dispositivo
    boolean fineDoppia = false;      // onDone consegnato due volte
    boolean accettaSilenzi = true;   // playSilentUtterance risponde SUCCESS
    boolean silenziVeri = true;      // false = il silenzio finisce subito
    boolean silenziInErrore = false;
    boolean consegnaAncheDopoFerma = false; // callback di brani già annullati
    /** Quanto dura un carattere: le righe di numeri sono molto più lente. */
    ToLongFunction<String> msCarattere = t -> MS_CARATTERE;

    /** I brani che si sono SENTITI (audio uscito), in ordine, silenzi esclusi. */
    final List<Brano> sentiti = new ArrayList<>();
    /** I testi consegnati, sentiti o no. */
    final List<String> consegnati = new ArrayList<>();
    final List<Long> silenzi = new ArrayList<>();
    final Deque<Brano> coda = new ArrayDeque<>();
    int preparazioni = 0;
    float velocita = 1f;
    String voce = "scelta";

    private boolean creato = false, pronto = false;
    private Brano corrente;
    private int giro = 0; // ogni ferma() rende muti gli eventi già in viaggio

    MotoreFinto(OrologioFinto o) { orologio = o; }

    List<String> testiSentiti() {
        List<String> l = new ArrayList<>();
        for (Brano b : sentiti) l.add(b.testo);
        return l;
    }

    /** Il silenzio che si è sentito davvero tra il brano k e il successivo. */
    long silenzioDopo(int k) {
        Brano a = sentiti.get(k);
        return sentiti.get(k + 1).inizio - a.inizio - a.durata;
    }

    @Override public void ascolta(Ascolto a) { ascolto = a; }
    @Override public boolean pronto() { return pronto; }
    @Override public boolean creato() { return creato; }

    @Override public void prepara() {
        if (creato) return;
        creato = true;
        preparazioni++;
        final int n = preparazioni;
        orologio.tra(() -> {
            if (!creato || n != preparazioni || !preparaRisponde) return;
            if (!nascePronto) { creato = false; ascolto.suPronto(false); return; }
            pronto = true;
            ascolto.suPronto(true);
        }, 50);
    }

    /** Tetto del brano e carattere delle voci generative, finché si usa la voce scelta. */
    boolean generativa = false;
    boolean haItaliano = true;
    @Override public boolean italiano() { return haItaliano; }
    @Override public boolean delicata() { return generativa && voce.equals("scelta"); }
    @Override public int limite() { return delicata() ? 150 : 3900; }

    @Override public void velocita(float r) { velocita = r; }

    @Override public boolean parla(String testo, String id, boolean svuota) {
        if (!parlaAccetta || !pronto) return false;
        if (rifiutaScelta && voce.equals("scelta")) return false;
        if (svuota) azzera();
        consegnati.add(testo);
        if (casa != null) casa.mosse.add("voce");
        final Brano b = new Brano();
        b.testo = testo; b.id = id;
        b.velocita = velocita;
        b.durata = (long) (testo.length() * msCarattere.applyAsLong(testo) / velocita);
        /* la sintesi corre avanti: se un brano in coda fallisce lo si sa subito,
           mentre si sente ancora quello prima */
        final Sorte s = copione.apply(testo);
        if (corrente != null || !coda.isEmpty()) {
            if (s == Sorte.MUTA) { poi(giro, 5, () -> ascolto.suFine(id)); return true; }
            if (s == Sorte.ERRORE || s == Sorte.ERRORE_RETE) {
                poi(giro, 5, () -> ascolto.suErrore(id, codice(s)));
                return true;
            }
        }
        coda.add(b);
        sorti.put(id, s);
        orologio.tra(this::prossimo, 1);
        return true;
    }

    private final java.util.Map<String, Sorte> sorti = new java.util.HashMap<>();

    private static int codice(Sorte s) { return s == Sorte.ERRORE ? -3 : -6; }

    @Override public boolean silenzio(long ms, String id) {
        if (!accettaSilenzi) return false;
        silenzi.add(ms);
        Brano b = new Brano();
        b.id = id;
        b.durata = silenziVeri ? ms : 0;
        coda.add(b);
        orologio.tra(this::prossimo, 1);
        return true;
    }

    private void azzera() { giro++; coda.clear(); corrente = null; }

    private void prossimo() {
        if (corrente != null || coda.isEmpty()) return;
        final Brano b = coda.poll();
        corrente = b;
        final int g = giro;
        if (b.silenzio()) {
            if (silenziInErrore) { poi(g, 1, () -> { concludi(g); ascolto.suErrore(b.id, -1); }); return; }
            if (diceInizio) ascolto.suInizio(b.id);
            poi(g, b.durata, () -> { concludi(g); ascolto.suFine(b.id); });
            return;
        }
        Sorte s = sorti.get(b.id);
        if (s == Sorte.SENZA_NOTIZIE) return;
        if (s == Sorte.SALTATA) { concludi(g); return; } // buttata via senza dire niente
        if (s == Sorte.MUTA) { poi(g, 5, () -> { concludi(g); ascolto.suFine(b.id); }); return; }
        if (s == Sorte.ERRORE || s == Sorte.ERRORE_RETE) {
            poi(g, 5, () -> { concludi(g); ascolto.suErrore(b.id, codice(s)); });
            return;
        }
        b.inizio = orologio.adesso();
        sentiti.add(b);
        if (diceInizio) ascolto.suInizio(b.id);
        if (g != giro || s == Sorte.BLOCCATA) return;
        if (diceParole) for (int k = 0; k < b.testo.length(); k++) {
            final int da = k;
            if (k == 0 || b.testo.charAt(k - 1) == ' ')
                poi(g, b.durata * k / b.testo.length(), () -> ascolto.suParola(b.id, da));
        }
        poi(g, b.durata, () -> {
            concludi(g);
            if (s == Sorte.SENZA_FINE) return;
            ascolto.suFine(b.id);
            if (fineDoppia) ascolto.suFine(b.id);
        });
    }

    private void concludi(int g) {
        if (g != giro) return; // avviso in ritardo di un brano annullato
        corrente = null;
        orologio.tra(this::prossimo, 0);
    }

    private void poi(int g, long ms, Runnable r) {
        orologio.tra(() -> { if (g == giro || consegnaAncheDopoFerma) r.run(); }, ms);
    }

    @Override public void ferma() { azzera(); }
    @Override public void chiudi() { azzera(); creato = false; pronto = false; }
    @Override public void applicaVoce() { voce = "scelta"; }
    /** Come MotoreSistema: senza un'istanza non c'è un elenco di voci da cui scegliere... */
    @Override public boolean ripiega() {
        if (!creato || !haRiserva || voce.equals("riserva")) return false;
        voce = "riserva";
        return true;
    }
    /** ...ma la classica si può chiedere anche prima: varrà in prepara() (è il caso del Lettore che cede). */
    @Override public boolean ripiegaClassica() {
        if (creato) return ripiega();
        if (!haRiserva) return false;
        voce = "riserva";
        return true;
    }
}
