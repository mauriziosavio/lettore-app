package com.mauriziosavio.lettore;

/**
 * Quanta fatica far fare al telefono. Il modello rifinisce la voce a passi: più passi, più
 * calcolo. Se la sintesi non corre abbastanza più dell'audio, o il telefono scotta, si
 * scende; se non basta nemmeno il minimo si dice «non ce la faccio», e sarà la
 * {@link Regia} a passare alla voce di sistema. Meglio un'altra voce che i buchi.
 */
class Andatura {
    /* scelti al banco (40 frasi, riconoscitore italiano): sotto i 4 le parole si rovinano,
       sopra i 6 non si guadagna niente */
    static final int PASSI = 5, PASSI_MINIMI = 4;
    static final float FATICA = 0.6f;    // tempo di sintesi / durata dell'audio
    static final float RESA = 0.95f;
    /* PowerManager.THERMAL_STATUS_* */
    static final int CALDO = 3, ROVENTE = 4;

    private int passi;
    private volatile int calore = 0;
    private float media = -1;
    private int lente = 0;               // di fila, già al minimo

    Andatura(int passi) { this.passi = limita(passi); }

    static int limita(int p) { return Math.max(PASSI_MINIMI, Math.min(PASSI, p)); }

    synchronized int passi() { return calore >= CALDO ? PASSI_MINIMI : passi; }

    /** Una frase di prova con tanti fili: tempo di sintesi / durata dell'audio. */
    interface Prova { float rapporto(int fili) throws Exception; }

    /** Quello che il collaudo ha deciso, da ricordare per le prossime volte. */
    static final class Collaudo {
        final int fili, passi;
        final float rapporto;
        final boolean svelta;
        Collaudo(int fili, int passi, float rapporto, boolean svelta) {
            this.fili = fili; this.passi = passi; this.rapporto = rapporto; this.svelta = svelta;
        }
    }

    /** Due fili o quattro? Dipende dal telefono: si prova. Quattro solo se guadagnano davvero,
     *  perché scaldano di più. I passi scelti valgono da subito. */
    Collaudo collauda(Prova prova, int processori) throws Exception {
        int fili = 2;
        float r = prova.rapporto(2);
        if (processori >= 6) {
            float q = prova.rapporto(4);
            if (q < r * 0.8f) { r = q; fili = 4; }
        }
        int scelti = collaudo(r);
        return new Collaudo(fili, scelti, r, r * scelti / PASSI < 0.85f);
    }

    /** Il collaudo vale anche per il motore già in mano al servizio. */
    synchronized int collaudo(float rapporto) {
        passi = rapporto > FATICA ? PASSI_MINIMI : PASSI;
        daCapo();
        return passi;
    }

    void calore(int stato) { calore = stato; }

    /** Una sintesi finita. I pezzetti cortissimi non dicono niente sulla velocità. */
    synchronized void misura(long sintesiMs, long audioMs) {
        if (audioMs < 1000) return;
        float r = (float) sintesiMs / audioMs;
        media = media < 0 ? r : media * 0.6f + r * 0.4f;
        if (passi() > PASSI_MINIMI) {
            if (media > FATICA) { passi--; media = -1; }
            lente = 0;
        } else {
            lente = r > RESA ? lente + 1 : 0;
        }
    }

    /** true = con questa voce non si può leggere adesso: troppo lenta, o telefono rovente. */
    synchronized boolean basta() { return calore >= ROVENTE || lente >= 3; }

    /** Il prossimo play riparte con fiducia. */
    synchronized void daCapo() { lente = 0; media = -1; }

    synchronized float media() { return media; }
}
