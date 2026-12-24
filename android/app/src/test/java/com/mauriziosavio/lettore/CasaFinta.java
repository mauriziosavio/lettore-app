package com.mauriziosavio.lettore;

import java.util.ArrayList;
import java.util.List;

/** Il servizio nelle prove: annota quello che la regia gli chiede. */
final class CasaFinta implements Regia.Casa {
    final List<String> eventi = new ArrayList<>();
    Regia regia;
    int segnalibro = -1, libriFiniti = 0;
    int focus = CONCESSO; // la risposta di Android
    /** L'ordine delle mosse che contano per Android: primo piano, focus, audio nostro, voce. */
    final List<String> mosse = new ArrayList<>();
    Regole.Timer finito;
    @Override public void timerFinito(Regole.Timer quale) { finito = quale; }
    int rinnovi;
    @Override public void rinnova() { rinnovi++; }
    boolean statAperta = false;

    @Override public void salva() { if (regia != null) segnalibro = regia.pos(); }
    @Override public void evento(String azione, int i, boolean suona) { eventi.add(azione + ":" + i + ":" + suona); }
    boolean primoPianoNegato = false; // Android rifiuta startForeground
    @Override public boolean aggiorna() {
        mosse.add(regia != null && regia.suona() ? "primo piano" : "a riposo");
        return !primoPianoNegato;
    }
    @Override public void timerAnnullato() { eventi.add("annullato"); }
    @Override public int chiediFocus() { mosse.add("focus"); return focus; }
    @Override public void presentati() { mosse.add("presenti"); }
    @Override public void errore(String motivo) { eventi.add("errore:" + motivo + ":" + regia.suona()); }
    @Override public void frase(int pos) { }
    @Override public void parola(int pos, int da) { eventi.add("parola:" + pos + ":" + da); }
    @Override public void statParte() { statAperta = true; }
    @Override public void statFerma() { statAperta = false; }
    @Override public void libroFinito() { libriFiniti++; }

    boolean ha(String evento) { return eventi.contains(evento); }

    int quanti(String prefisso) {
        int n = 0;
        for (String e : eventi) if (e.startsWith(prefisso)) n++;
        return n;
    }
}
