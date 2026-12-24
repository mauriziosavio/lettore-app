package com.mauriziosavio.lettore;

import java.util.concurrent.Executor;

/**
 * La voce del Lettore vista dall'utente: da scaricare, in arrivo, pronta. Stesse parole e
 * stesse notizie delle voci di Google ({@link VociNaturali.Riga}), così la pagina le mostra
 * allo stesso modo. Senza una riga di Android.
 */
final class VoceLettore {

    /** Quello che serve dal telefono. */
    interface Casa {
        boolean adatto();                // 64 bit e memoria abbastanza
        /** Le ultime due volte che si è aperto il modello l'app è morta: non si riprova. */
        boolean bloccata();
        void sblocca();
        long spazioLibero();
        String scelta();                 // "" = mai scelta
        void scegli(String nome);        // "" = torna quella di sistema
        void riapplica();                // il modello adesso c'è: chi l'aveva scelto lo usi
        boolean naturaleInstallata();    // c'è già una voce naturale di Google
        /** Legge una frase di prova e prende le misure. false = funziona, ma troppo piano. */
        boolean collauda() throws Exception;
        void notizia(VociNaturali.Riga r);
    }

    private static final String ID = VociLettore.PACCHETTO;

    private final Magazzino magazzino;
    private final Casa casa;
    private final Executor fili;
    private VociNaturali.Riga inCorso;   // null = nessuno scaricamento
    private volatile String guasto = "";

    VoceLettore(Magazzino m, Casa c, Executor fili) { magazzino = m; casa = c; this.fili = fili; }

    boolean installata() { return magazzino.installato() && !casa.bloccata(); }

    String guasto() { return guasto; }

    /** Com'è adesso, del pacchetto intero. */
    synchronized VociNaturali.Riga adesso() {
        if (inCorso != null) return inCorso;
        if (!casa.adatto()) return riga(VociNaturali.NO, "telefono", 0);
        if (magazzino.installato()) return casa.bloccata() ? riga(VociNaturali.NO, "guasta", 0) : riga(VociNaturali.PRONTA, "", 0);
        return riga(VociNaturali.SCARICABILE, "", magazzino.scaricati());
    }

    private static VociNaturali.Riga riga(String stato, String motivo, long scaricati) {
        return new VociNaturali.Riga(ID, stato, motivo, -1, scaricati, false);
    }

    /** Comincia, o continua da dove si era rimasti; due tocchi valgono uno. L'ultima notizia
     *  dice sempre com'è finita. */
    void scarica() {
        synchronized (this) {
            if (inCorso != null) return;
            if (!casa.adatto()) { casa.notizia(riga(VociNaturali.NO, "telefono", 0)); return; }
            inCorso = riga(VociNaturali.INSCARICAMENTO, "", magazzino.scaricati());
        }
        casa.notizia(inCorso());
        fili.execute(() -> {
            VociNaturali.Riga fine;
            try {
                fine = porta();
            } catch (Magazzino.Guasto g) {
                boolean voluto = g.motivo.equals("annullato");
                if (!voluto) guasto = String.valueOf(g.getMessage());
                fine = riga(VociNaturali.SCARICABILE, voluto ? "" : g.motivo, magazzino.scaricati());
            } catch (Throwable t) {
                guasto = String.valueOf(t);
                fine = riga(VociNaturali.SCARICABILE, "scaricamento", magazzino.scaricati());
            }
            synchronized (this) { inCorso = null; }
            casa.notizia(fine);
        });
    }

    private synchronized VociNaturali.Riga inCorso() { return inCorso; }

    private void annuncia(VociNaturali.Riga r) {
        synchronized (this) { inCorso = r; }
        casa.notizia(r);
    }

    private VociNaturali.Riga porta() throws Exception {
        magazzino.scarica(casa.spazioLibero(), new Magazzino.Avanzamento() {
            int prima = -1;
            @Override public void passo(long n, long totali) {
                int perc = (int) Math.max(0, Math.min(100, n * 100 / Math.max(1, totali)));
                if (perc == prima) return; // il ponte col JS non va intasato
                prima = perc;
                annuncia(new VociNaturali.Riga(ID, VociNaturali.INSCARICAMENTO, "", perc, n, false));
            }
            @Override public void preparo() {
                annuncia(new VociNaturali.Riga(ID, VociNaturali.INSCARICAMENTO, "preparo", 100, magazzino.scaricati(), false));
            }
        });
        casa.sblocca();
        boolean svelta;
        try {
            svelta = casa.collauda();
        } catch (Throwable t) { // scaricata bene, ma qui non parla: inutile tenerla
            guasto = String.valueOf(t);
            magazzino.elimina();
            return riga(VociNaturali.SCARICABILE, "guasta", 0);
        }
        String scelta = casa.scelta();
        if (VociLettore.numero(scelta) >= 0) {
            casa.riapplica();
        } else if (scelta.isEmpty() && svelta && !casa.naturaleInstallata()) {
            casa.scegli(VociLettore.nome(0));
            return new VociNaturali.Riga(ID, VociNaturali.PRONTA, "", 100, 0, true);
        }
        return new VociNaturali.Riga(ID, VociNaturali.PRONTA, svelta ? "" : "lenta", 100, 0, false);
    }

    /** Quello che è già arrivato resta: si riprenderà da lì. */
    void annulla() {
        synchronized (this) { if (inCorso == null || inCorso.motivo.equals("preparo")) return; }
        magazzino.annulla();
    }

    /** Toglie la voce dal telefono (o lo scaricamento a metà). Chi la usava torna a quella di
     *  sistema, senza perdere il segno. false = c'è uno scaricamento in corso. */
    boolean elimina() {
        synchronized (this) {
            if (inCorso != null) return false;
            if (VociLettore.numero(casa.scelta()) >= 0) casa.scegli("");
            magazzino.elimina();
            casa.sblocca();
        }
        return true;
    }
}
