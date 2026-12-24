package com.mauriziosavio.lettore;

import android.content.Context;
import android.os.Handler;

/** L'anteprima di una voce del Lettore: stesse regole di quella di sistema ({@link Anteprima}),
 *  con un motore suo. Solo dal thread principale. */
final class AssaggioLettore {
    private static final int RIPOSO = 60_000;

    private final Handler main;
    private final Anteprima anteprima;
    private MotoreNeurale motore;
    private final Runnable riposo = this::chiudi;

    AssaggioLettore(Handler main, Anteprima a) { this.main = main; anteprima = a; }

    void suona(Context c, int g, int voce, String testo, float velocita) {
        main.removeCallbacks(riposo);
        if (motore == null) {
            motore = PonteLettore.di(c).motore(main);
            motore.ascolta(new MotoreVoce.Ascolto() {
                @Override public void suPronto(boolean ok) { }
                @Override public void suInizio(String id) { }
                @Override public void suParola(String id, int da) { }
                @Override public void suFine(String id) { anteprima.suFine(id); }
                @Override public void suErrore(String id, int codice) { anteprima.suErrore(id); }
            });
        }
        motore.prepara();
        motore.voce(voce);
        motore.velocita(velocita);
        anteprima.ultimaParte(g, 0);
        if (!motore.parla(testo, Anteprima.id(g, 0), true)) anteprima.fallita(g);
        main.postDelayed(riposo, RIPOSO + testo.length() * 120L);
    }

    void zitto() { if (motore != null) motore.ferma(); }

    /** Libera il modello, se non sta leggendo anche il libro. */
    void chiudi() {
        main.removeCallbacks(riposo);
        if (motore != null) motore.chiudi();
        motore = null;
    }
}
