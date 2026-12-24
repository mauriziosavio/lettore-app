package com.mauriziosavio.lettore;

import java.util.function.IntConsumer;
import java.util.function.IntSupplier;

/**
 * Due motori, uno alla volta: la voce di sistema e quella del Lettore. Per la {@link Regia} è
 * un motore solo. Quale si usa lo dice la scelta dell'utente, guardata quando la Regia chiede
 * di applicare la voce; se quella del Lettore cede, {@link #ripiega} passa a quella di sistema
 * finché la Regia non ridà fiducia (applicaVoce al prossimo play).
 *
 * Chi è a riposo non ha un ascoltatore: le sue notizie in ritardo si perdono, come devono.
 */
final class MotoreDoppio implements MotoreVoce {
    static final int RISERVA = -2; // Lettore scelto ma già escluso (es. dopo due crash)
    private final MotoreVoce sistema, neurale;
    private final IntSupplier scelta;    // voce del Lettore da usare; meno di 0 = quella di sistema
    private final IntConsumer cambia;    // dice al motore neurale quale voce
    private Ascolto ascolto;
    private boolean ripiegata;
    private volatile boolean usaNeurale = false;

    MotoreDoppio(MotoreVoce sistema, MotoreVoce neurale, IntSupplier scelta, IntConsumer cambia) {
        this.sistema = sistema;
        this.neurale = neurale;
        this.scelta = scelta;
        this.cambia = cambia;
        decidi();
    }

    /** Sta leggendo (o leggerebbe) la voce del Lettore. */
    boolean neurale() { return usaNeurale; }

    private MotoreVoce attivo() { return usaNeurale ? neurale : sistema; }

    private void decidi() {
        int v = scelta.getAsInt();
        ripiegata = v == RISERVA;
        if (v >= 0) cambia.accept(v);
        passaA(v >= 0);
    }

    private void passaA(boolean n) {
        if (n == usaNeurale) return;
        attivo().ascolta(null);
        attivo().ferma();
        attivo().chiudi();               // la memoria di un modello, o il legame col motore di Google
        usaNeurale = n;
        attivo().ascolta(ascolto);
    }

    @Override public void ascolta(Ascolto a) { ascolto = a; attivo().ascolta(a); }

    @Override
    public void applicaVoce() {
        decidi();
        attivo().applicaVoce();
    }

    @Override
    public boolean ripiega() {
        if (!usaNeurale) return sistema.ripiega();
        ripiegata = true;
        passaA(false);
        /* una classica del telefono, non una voce generativa di Google: qui serve certezza */
        return sistema.ripiegaClassica();
    }

    @Override public void prepara() { attivo().prepara(); }
    @Override public boolean pronto() { return attivo().pronto(); }
    @Override public boolean creato() { return attivo().creato(); }
    @Override public void velocita(float r) {
        attivo().velocita(r);
        /* Solo adesso il TTS è legato e ha riprovato la scelta mancante. Prima
           di tagliare il primo brano, preferiamo la classica italiana offline.
           Se è già classica, ripiega() la escluderebbe senza motivo. */
        if (ripiegata && sistema.delicata()) sistema.ripiega();
    }
    @Override public boolean parla(String testo, String id, boolean svuota) { return attivo().parla(testo, id, svuota); }
    @Override public int limite() { return attivo().limite(); }
    @Override public int anticipo() { return attivo().anticipo(); }
    @Override public boolean delicata() { return attivo().delicata(); }
    @Override public boolean italiano() { return attivo().italiano(); }
    @Override public boolean silenzio(long ms, String id) { return attivo().silenzio(ms, id); }
    @Override public void ferma() { attivo().ferma(); }
    @Override public void chiudi() { attivo().chiudi(); }
}
