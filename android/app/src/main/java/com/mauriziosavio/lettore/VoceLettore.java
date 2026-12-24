package com.mauriziosavio.lettore;

import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.LongSupplier;

/**
 * La voce del Lettore vista dall'utente: da scaricare, in arrivo, pronta. Stesse parole e
 * stesse notizie delle voci di Google ({@link VociNaturali.Riga}), così la pagina le mostra
 * allo stesso modo. Senza una riga di Android.
 */
final class VoceLettore {

    /** Quello che serve dal telefono. */
    interface Casa extends VociNaturali.Scelta {
        boolean adatto();                // 64 bit e memoria abbastanza
        /** Le ultime due volte che si è aperto il modello l'app è morta: non si riprova. */
        boolean bloccata();
        void sblocca();
        long spazioLibero();
        void ferma() throws Exception;   // aspetta che lettura e anteprima abbiano lasciato la voce
        void senzaModello(Runnable via) throws Exception;
        void riapplica();                // il modello adesso c'è: chi l'aveva scelto lo usi
        /** Le voci del motore di sistema; null = non ha risposto (non vuol dire «nessuna»). */
        List<Voci.Voce> vociDelMotore();
        /** Legge una frase di prova e prende le misure. false = funziona, ma troppo piano. */
        boolean collauda() throws Exception;
        void notizia(VociNaturali.Riga r);
    }

    private static final String ID = VociLettore.PACCHETTO;
    /** Oltre questo il collaudo è appeso: una chiamata nativa non si può interrompere. */
    static final long COLLAUDO_MS = 5 * 60_000;

    private final Magazzino magazzino;
    private final Casa casa;
    private final Executor fili;
    private VociNaturali.Riga inCorso;   // null = nessuno scaricamento
    private volatile boolean rimozione;
    private Magazzino.Annullo annullo;   // quello dello scaricamento in corso
    private volatile boolean appesa;     // il collaudo non è tornato: esclusa fino al riavvio
    private volatile String guasto = "";
    LongSupplier ora = () -> System.nanoTime() / 1_000_000;
    long passo = 500;                    // ogni quanto si guarda se il collaudo è appeso

    VoceLettore(Magazzino m, Casa c, Executor fili) { magazzino = m; casa = c; this.fili = fili; }

    boolean installata() { return !rimozione && magazzino.installato() && !bloccata(); }

    /** Guasta, ma i file sono ancora sul telefono: si possono togliere, e con loro il blocco. */
    synchronized boolean eliminabile() {
        return inCorso == null && casa.adatto() && bloccata()
            && (magazzino.installato() || magazzino.scaricati() > 0);
    }

    private boolean bloccata() { return appesa || casa.bloccata(); }

    String guasto() { return guasto; }

    /** Com'è adesso, del pacchetto intero. */
    synchronized VociNaturali.Riga adesso() {
        if (inCorso != null) return inCorso;
        if (!casa.adatto()) return riga(VociNaturali.NO, "telefono", 0);
        if (magazzino.installato()) return bloccata() ? riga(VociNaturali.NO, "guasta", 0) : riga(VociNaturali.PRONTA, "", 0);
        return riga(VociNaturali.SCARICABILE, "", magazzino.riprendibili());
    }

    private static VociNaturali.Riga riga(String stato, String motivo, long scaricati) {
        return new VociNaturali.Riga(ID, stato, motivo, -1, scaricati, false);
    }

    /** Comincia, o continua da dove si era rimasti; due tocchi valgono uno. true = è partito
     *  adesso. L'ultima notizia dice sempre com'è finita. */
    boolean scarica() {
        final Magazzino.Annullo suo = new Magazzino.Annullo();
        synchronized (this) {
            if (rimozione || inCorso != null) return false;
            if (!casa.adatto()) { casa.notizia(riga(VociNaturali.NO, "telefono", 0)); return false; }
            if (bloccata()) { casa.notizia(riga(VociNaturali.NO, "guasta", 0)); return false; }
            inCorso = riga(VociNaturali.INSCARICAMENTO, "", magazzino.riprendibili());
            annullo = suo;
        }
        casa.notizia(inCorso());
        fili.execute(() -> {
            VociNaturali.Riga fine;
            try {
                fine = porta(suo);
            } catch (Magazzino.Guasto g) {
                boolean voluto = g.motivo.equals("annullato");
                if (!voluto) guasto = String.valueOf(g.getMessage());
                fine = riga(VociNaturali.SCARICABILE, voluto ? "" : g.motivo, magazzino.riprendibili());
            } catch (Throwable t) {
                guasto = String.valueOf(t);
                fine = riga(VociNaturali.SCARICABILE, "scaricamento", magazzino.riprendibili());
            }
            synchronized (this) {
                /* «annulla» ha risposto sì: risulta annullato anche se intanto era caduta la linea */
                if (suo.chiesto() && !fine.stato.equals(VociNaturali.PRONTA))
                    fine = riga(VociNaturali.SCARICABILE, "", magazzino.riprendibili());
                inCorso = null;
            }
            casa.notizia(fine);
        });
        return true;
    }

    private synchronized VociNaturali.Riga inCorso() { return inCorso; }

    private void annuncia(VociNaturali.Riga r) {
        synchronized (this) { inCorso = r; }
        casa.notizia(r);
    }

    private VociNaturali.Riga porta(Magazzino.Annullo suo) throws Exception {
        magazzino.scarica(casa::spazioLibero, new Magazzino.Avanzamento() {
            int prima = -1;
            @Override public void passo(long n, long totali) {
                int perc = (int) Math.max(0, Math.min(100, n * 100 / Math.max(1, totali)));
                if (perc == prima) return; // il ponte col JS non va intasato
                prima = perc;
                annuncia(new VociNaturali.Riga(ID, VociNaturali.INSCARICAMENTO, "", perc, n, false));
            }
            @Override public void preparo() {
                VociNaturali.Riga r = new VociNaturali.Riga(ID, VociNaturali.INSCARICAMENTO, "preparo",
                    100, magazzino.scaricati(), false);
                /* Stesso lucchetto di annulla(): o è arrivato prima, e il magazzino si ferma
                   qui, o non viene più accettato. */
                synchronized (VoceLettore.this) {
                    if (suo.chiesto()) return;
                    inCorso = r;
                }
                casa.notizia(r);
            }
        }, suo);
        boolean svelta;
        try {
            svelta = collauda();
        } catch (Appesa a) {
            /* I file restano: il nativo può starli ancora leggendo. Si toglieranno quando
               (e se) torna. */
            guasto = "il collaudo non risponde";
            return riga(VociNaturali.NO, "guasta", 0);
        } catch (Throwable t) { // scaricata bene, ma qui non parla: inutile tenerla
            guasto = String.valueOf(t);
            /* Pulizia nostra, non dell'utente: la voce che aveva scelto resta scritta. */
            if (!rimuovi(false)) return riga(VociNaturali.NO, "guasta", 0);
            return riga(VociNaturali.SCARICABILE, "guasta", 0);
        }
        String scelta = casa.scelta();
        if (VociLettore.numero(scelta) >= 0) {
            casa.riapplica();
        } else if (scelta.isEmpty() && svelta && nessunaNaturale()
                && casa.scegliSeLibera(VociLettore.nome(0))) {
            return new VociNaturali.Riga(ID, VociNaturali.PRONTA, "", 100, 0, true);
        }
        return new VociNaturali.Riga(ID, VociNaturali.PRONTA, svelta ? "" : "lenta", 100, 0, false);
    }

    /** true solo se di sicuro non c'è già una voce naturale di Google: se il motore non ha
     *  risposto in tempo non si sceglie al posto dell'utente. */
    private boolean nessunaNaturale() {
        List<Voci.Voce> motore = casa.vociDelMotore();
        if (motore == null) return false;
        for (Voci.Voce v : motore)
            if (v.generativa && v.italiana() && v.sulDispositivo()) return false;
        return true;
    }

    private static final class Appesa extends Exception { }

    /** Il collaudo su un filo suo: dentro c'è il nativo, che può non tornare mai, e lo
     *  scaricamento resterebbe in «preparo» per sempre, con annulla, elimina e scarica fermi. */
    private boolean collauda() throws Exception {
        FutureTask<Boolean> prova = new FutureTask<>(casa::collauda);
        long inizio = ora.getAsLong();
        fili.execute(prova);
        while (true) {
            try {
                return prova.get(passo, TimeUnit.MILLISECONDS);
            } catch (TimeoutException ancora) {
                if (!casa.bloccata() && ora.getAsLong() - inizio < COLLAUDO_MS) continue;
                appesa = true;
                throw new Appesa();
            } catch (ExecutionException e) {
                if (e.getCause() instanceof Exception) throw (Exception) e.getCause();
                throw (Error) e.getCause();
            }
        }
    }

    /** Quello che è già arrivato resta: si riprenderà da lì. true = lo scaricamento in corso
     *  finirà annullato. */
    boolean annulla() {
        final Magazzino.Annullo a;
        synchronized (this) {
            if (inCorso == null || inCorso.motivo.equals("preparo") || annullo.chiesto()) return false;
            a = annullo;
            a.segna();
        }
        a.stacca(); // fuori dal lucchetto: può aspettare chi sta leggendo dalla rete
        return true;
    }

    /** Dal filo di lavoro. Si chiude prima l'ingresso anche alle nuove anteprime.
     *  Mai tenere il monitor mentre si aspetta il thread principale o la sintesi. */
    private synchronized boolean riserva() {
        if (rimozione || inCorso != null) return false;
        rimozione = true;
        return true;
    }

    boolean elimina() { return riserva() && rimuovi(true); }

    /** dallUtente: solo allora, e solo se i file se ne sono andati davvero, si dimentica la
     *  scelta. Durante la rimozione la voce risulta assente e chi legge passa a quella di
     *  sistema senza bisogno di toccarla. */
    private boolean rimuovi(boolean dallUtente) {
        rimozione = true; // anche dopo un collaudo fallito, con inCorso ancora occupato
        boolean tolta = false;
        try {
            casa.ferma();
            casa.senzaModello(() -> {
                magazzino.elimina();
                casa.sblocca();
            });
            tolta = !magazzino.installato() && magazzino.scaricati() == 0;
            /* i file se ne sono andati, quindi il nativo è tornato: un collaudo appeso non conta più */
            if (tolta) appesa = false;
            if (tolta && dallUtente) synchronized (casa.lucchettoScelta()) {
                if (VociLettore.numero(casa.scelta()) >= 0) casa.scegli("");
            }
        } catch (Throwable t) {
            guasto = String.valueOf(t);
        } finally { rimozione = false; }
        if (!tolta && dallUtente && installata()) casa.riapplica(); // c'è ancora: si torna a lei
        return tolta;
    }
}
