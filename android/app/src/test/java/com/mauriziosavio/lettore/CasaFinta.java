package com.mauriziosavio.lettore;

import java.util.ArrayList;
import java.util.List;

/** Il servizio nelle prove: annota quello che la regia gli chiede. */
final class CasaFinta implements Regia.Casa {
    final List<String> eventi = new ArrayList<>();
    Regia regia;
    int segnalibro = -1, libriFiniti = 0, vociDimenticate = 0;
    boolean statAperta = false;

    @Override public void salva() { if (regia != null) segnalibro = regia.pos(); }
    @Override public void evento(String azione, int i, boolean suona) { eventi.add(azione + ":" + i + ":" + suona); }
    @Override public void aggiorna() { }
    @Override public void frase(int pos) { }
    @Override public void parola(int pos, int da) { eventi.add("parola:" + pos + ":" + da); }
    @Override public void statParte() { statAperta = true; }
    @Override public void statFerma() { statAperta = false; }
    @Override public void libroFinito() { libriFiniti++; }
    @Override public void dimenticaVoce() { vociDimenticate++; }

    int quanti(String prefisso) {
        int n = 0;
        for (String e : eventi) if (e.startsWith(prefisso)) n++;
        return n;
    }
}
