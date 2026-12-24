package com.mauriziosavio.lettore;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.function.Function;
import java.util.function.ToLongFunction;

/**
 * Un motore vocale di fantasia che si comporta come TextToSpeech: coda propria,
 * callback asincroni, un brano alla volta. "copione" decide la sorte di ogni testo.
 */
final class MotoreFinto implements MotoreVoce {
    enum Sorte { NORMALE, MUTA, ERRORE, ERRORE_RETE, BLOCCATA, SENZA_NOTIZIE }
    static final int MS_CARATTERE = 70;

    static final class Brano {
        String testo, id;
        long inizio, durata;
    }

    final OrologioFinto orologio;
    Ascolto ascolto;
    CasaFinta casa;
    Function<String, Sorte> copione = t -> Sorte.NORMALE;
    boolean nascePronto = true;      // l'esito della preparazione
    boolean parlaAccetta = true;
    boolean diceInizio = true;
    boolean diceParole = false;      // un avviso ogni parola
    boolean haRiserva = true;        // c'è un'altra voce italiana sul dispositivo
    boolean preparaRisponde = true;  // false = onInit non arriva mai
    boolean fineDoppia = false;      // onDone consegnato due volte
    /** Quanto dura un carattere: le righe di numeri sono molto più lente. */
    ToLongFunction<String> msCarattere = t -> MS_CARATTERE;

    /** I brani che si sono SENTITI (audio uscito), in ordine. */
    final List<Brano> sentiti = new ArrayList<>();
    /** I testi consegnati, sentiti o no. */
    final List<String> consegnati = new ArrayList<>();
    final Deque<Brano> coda = new ArrayDeque<>();
    int preparazioni = 0, ferme = 0;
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

    @Override public void velocita(float r) { velocita = r; }

    @Override public boolean parla(String testo, String id, boolean svuota) {
        if (!parlaAccetta || !pronto) return false;
        if (svuota) azzera();
        consegnati.add(testo);
        if (casa != null) casa.mosse.add("voce");
        Brano b = new Brano();
        b.testo = testo; b.id = id;
        b.durata = (long) (testo.length() * msCarattere.applyAsLong(testo) / velocita);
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
        Sorte s = copione.apply(b.testo);
        if (s == Sorte.SENZA_NOTIZIE) return;
        if (s == Sorte.MUTA) { poi(g, 5, () -> { concludi(); ascolto.suFine(b.id); }); return; }
        if (s == Sorte.ERRORE || s == Sorte.ERRORE_RETE) {
            poi(g, 5, () -> { concludi(); ascolto.suErrore(b.id, s == Sorte.ERRORE ? -3 : -6); });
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
            concludi();
            ascolto.suFine(b.id);
            if (fineDoppia) ascolto.suFine(b.id);
        });
    }

    private void concludi() { corrente = null; orologio.tra(this::prossimo, 1); }

    private void poi(int g, long ms, Runnable r) {
        orologio.tra(() -> { if (g == giro) r.run(); }, ms);
    }

    @Override public void ferma() { ferme++; azzera(); }
    @Override public void chiudi() { azzera(); creato = false; pronto = false; }
    @Override public void applicaVoce() { voce = "scelta"; }
    @Override public boolean ripiega() {
        if (!haRiserva || voce.equals("riserva")) return false;
        voce = "riserva";
        return true;
    }
}
