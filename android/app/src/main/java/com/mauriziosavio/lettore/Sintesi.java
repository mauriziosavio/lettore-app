package com.mauriziosavio.lettore;

import java.io.File;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.LongSupplier;

/**
 * Il modello che trasforma un testo in campioni audio: in pratica Supertonic dentro
 * sherpa-onnx ({@link SintesiSherpa}), nelle prove uno finto. Ogni metodo blocca finché non ha
 * finito, e una sintesi cominciata non si può interrompere: mai dal thread principale. Se
 * chiamano in due (un motore che si chiude mentre un altro nasce) si mette in fila da sé.
 */
interface Sintesi {
    /** Mette il modello in memoria, se non c'è già: può volerci un secondo o due. */
    void carica() throws Exception;

    /** Campioni al secondo di quello che esce da {@link #genera}. */
    int hertz();

    /** Campioni tra -1 e 1, sempre alla velocità naturale: chiedere al modello di correre gli fa
     *  mangiare le parole (a 1,5× ne sbaglia una su dieci, a 1,75× quattro). Se qualcosa non va lancia: anche un Error (memoria, libreria). */
    float[] genera(String testo, int voce, int passi) throws Exception;

    /** Restituisce la memoria del modello; la prossima genera() lo ricarica. */
    void libera();

    /** Prima di avviare i fili, senza aspettare chi è dentro la libreria. */
    default boolean bloccata() { return false; }
    default boolean prenota() { return true; }
    default void restituisci() { }

    interface Casa {
        File cartella() throws Exception;
        int fili();
        void entro();
        /** La prima frase di questa apertura è uscita. */
        default void parlato() { }
        void uscito(boolean parlato);
    }

    /**
     * Il segno lasciato sul disco finché il modello è aperto, per accorgersi che la libreria
     * nativa chiude l'app. Al processo dopo bisogna capire se quella morte era colpa sua: uno
     * swipe tra le app, un aggiornamento, la memoria finita o un riavvio non lo sono, e due di
     * quelli bastavano a escludere una voce sana. Da Android 11 lo racconta il sistema, e
     * contano solo i crash nativi; prima non lo racconta nessuno, e il segno si toglie appena
     * esce la prima frase, così conta solo chi muore aprendo o alla prima.
     *
     * Sul disco il conteggio comprende già l'apertura in corso (se muore non c'è un dopo per
     * scriverla); in memoria stanno solo quelle dei processi precedenti, altrimenti al
     * secondo tentativo ci bloccheremmo da soli mentre il modello è sano.
     */
    final class Crash {
        /* gli stessi numeri di ApplicationExitInfo e dei segnali di Linux */
        static final int SEGNALE = 2, CRASH_NATIVO = 5;
        static final int SIGABRT = 6, SIGBUS = 7, SIGSEGV = 11;

        /** Una morte del nostro processo come la racconta Android. */
        static final class Morte {
            final long quando;           // ms dal 1970, come System.currentTimeMillis()
            final int motivo, stato;     // per un segnale, lo stato è il suo numero
            Morte(long quando, int motivo, int stato) { this.quando = quando; this.motivo = motivo; this.stato = stato; }

            boolean nativa() {
                return motivo == CRASH_NATIVO
                    || motivo == SEGNALE && (stato == SIGSEGV || stato == SIGABRT || stato == SIGBUS);
            }
        }

        interface Registro {
            /** Conteggio e ora del segno (0 = nessun segno) insieme, subito sul disco. */
            boolean salva(int aperture, long segno);
        }

        private final Registro registro;
        private final LongSupplier data;
        private final boolean raccontate;
        private volatile int precedenti;

        /** All'avvio del processo, con quello che c'è sul disco. morti = null sotto Android 11:
         *  un segno rimasto lì vuol dire morto aprendo o alla prima frase, e conta. */
        Crash(int aperture, long segno, List<Morte> morti, Registro registro, LongSupplier data) {
            this.registro = registro;
            this.data = data;
            raccontate = morti != null;
            if (segno > 0 && raccontate) {
                /* La prima morte dopo il segno è quella del processo che l'ha lasciato. */
                Morte sua = null;
                for (Morte m : morti)
                    if (m.quando >= segno && (sua == null || m.quando < sua.quando)) sua = m;
                if (sua == null || !sua.nativa()) aperture = Math.max(0, aperture - 1);
            }
            precedenti = aperture;
            if (segno > 0) registro.salva(aperture, 0); // giudicata una volta sola
        }

        boolean bloccata() { return precedenti >= 2; }
        boolean verifica() { return precedenti > 0; }

        void entro() {
            if (bloccata() || !registro.salva(precedenti + 1, data.getAsLong()))
                throw new IllegalStateException("apertura non sicura");
        }

        void parlato() {
            if (raccontate) return; // il segno resta: se muore più tardi si saprà perché
            precedenti = 0;
            registro.salva(0, 0);
        }

        void uscito(boolean parlato) {
            if (parlato) precedenti = 0;
            registro.salva(precedenti, 0);
        }
    }

    interface Fabbrica { Sintesi apri(File cartella, int fili) throws Exception; }

    /** Un modello per processo. Il lucchetto copre anche verifica, apertura e rimozione.
     *  Il controllo del tempo ha un monitor distinto: deve rispondere anche col JNI fermo.
     *  Non si prova a interrompere né a liberare sotto i piedi di un filo nativo. */
    final class Memoria {
        static final long LIMITE_MS = 120_000;
        private final LongSupplier ora;
        private final ReentrantLock porta = new ReentrantLock(true);
        private final Fabbrica fabbrica;
        private final Set<Condivisa> utenti = new HashSet<>();
        private Sintesi modello;
        private int hertz;
        private Casa casa;
        private boolean parlato;
        private long inizio;
        private boolean dentro, bloccata;
        private int fili;

        Memoria(Fabbrica f, LongSupplier orologio) { fabbrica = f; ora = orologio; }

        synchronized boolean bloccata() {
            if (dentro && ora.getAsLong() - inizio >= LIMITE_MS) bloccata = true;
            return bloccata;
        }

        /* Lettura, assaggio e un cambio ancora in corso. Anche PRIMA della scadenza
           una raffica di play/stop non può accodare un filo per tocco. */
        synchronized boolean prenota() {
            if (bloccata() || fili >= 3) return false;
            fili++;
            return true;
        }

        synchronized void restituisci() { fili--; }

        private void controlla() {
            if (bloccata()) throw new IllegalStateException("sintesi bloccata fino al riavvio");
        }

        private <T> T esegui(Callable<T> azione) throws Exception {
            controlla();
            while (!porta.tryLock(1, TimeUnit.SECONDS)) controlla();
            try {
                controlla();
                synchronized (this) { inizio = ora.getAsLong(); dentro = true; }
                T risultato = azione.call();
                controlla();
                return risultato;
            } finally {
                boolean scaduta;
                synchronized (this) { scaduta = bloccata(); dentro = false; }
                try {
                    /* Se il JNI torna tardi, soltanto ora è sicuro mollare la
                       memoria. La voce resta comunque esclusa per il processo. */
                    if (scaduta) { utenti.clear(); chiudi(); }
                } finally { porta.unlock(); }
            }
        }

        private void apri(Condivisa utente, int fili) throws Exception {
            if (modello == null) {
                Casa c = utente.casa;
                File cartella = c.cartella();
                c.entro();
                try {
                    modello = fabbrica.apri(cartella, fili > 0 ? fili : c.fili());
                    casa = c;
                    parlato = false;
                } finally {
                    if (modello == null) c.uscito(false); // eccezione Java, non morte del processo
                }
                /* Anche sampleRate entra nel JNI: una volta sola per apertura. */
                boolean ok = false;
                try {
                    hertz = modello.hertz();
                    if (hertz < 100) throw new IllegalStateException("frequenza non valida");
                    ok = true;
                } finally { if (!ok) chiudi(); }
            }
            utenti.add(utente);
        }

        private float[] genera(String testo, int voce, int passi) throws Exception {
            float[] x = modello.genera(testo, voce, passi);
            if (x != null && x.length > 0 && !parlato) {
                parlato = true;
                casa.parlato();
            }
            return x;
        }

        private void chiudi() {
            Sintesi vecchio = modello;
            modello = null;
            if (vecchio == null) return;
            try { vecchio.libera(); }
            finally {
                /* Una scrittura all'apertura e una all'uscita pulita, anche dopo
                   migliaia di frasi. Se non ha parlato, non assolviamo i crash passati. */
                casa.uscito(parlato);
                casa = null;
            }
        }

        /** Togliere i file. La quarantena esclude la voce, non la pulizia: se il nativo è
         *  tornato il lucchetto è libero e cancellare è sicuro; se è ancora dentro, si
         *  rinuncia appena scade il suo limite. */
        void elimina(Runnable elimina) throws Exception {
            while (!porta.tryLock(1, TimeUnit.SECONDS)) controlla();
            try {
                synchronized (this) { inizio = ora.getAsLong(); dentro = true; }
                utenti.clear();
                chiudi();
                elimina.run();
            } finally {
                synchronized (this) { bloccata(); dentro = false; }
                porta.unlock();
            }
        }
    }

    /** La parte comune a chi legge, a chi fa sentire un assaggio e al collaudo.
     *  Tutti gli accessi al modello, anche quelli del collaudo, passano da esegui. */
    class Condivisa implements Sintesi {
        private final Memoria m;
        private final Casa casa;
        private int hz;

        Condivisa(Memoria memoria, Casa casa) { m = memoria; this.casa = casa; }

        @Override public boolean bloccata() { return m.bloccata(); }
        @Override public boolean prenota() { return m.prenota(); }
        @Override public void restituisci() { m.restituisci(); }

        @Override public void carica() throws Exception {
            hz = m.esegui(() -> {
                m.apri(this, 0);
                return m.hertz;
            });
        }

        @Override public int hertz() { return hz; }

        @Override public float[] genera(String testo, int voce, int passi) throws Exception {
            return m.esegui(() -> {
                m.apri(this, 0); // il collaudo può averlo chiuso
                return m.genera(testo, voce, passi);
            });
        }

        @Override public void libera() {
            try {
                m.esegui(() -> {
                    m.utenti.remove(this);
                    if (m.utenti.isEmpty()) m.chiudi();
                    return null;
                });
            } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            catch (Exception ignored) { } // se il JNI non risponde non si insiste
        }

        /** Rapporto fra tempo di sintesi e durata della voce, scartati i silenzi.
         *  La prima frase scalda. Un lettore già registrato riaprirà coi fili giusti. */
        float prova(int fili, String testo, int voce, int passi) throws Exception {
            return m.esegui(() -> {
                m.chiudi();
                try {
                    m.apri(this, fili);
                    m.genera("Prova.", voce, passi);
                    long t0 = System.nanoTime();
                    float[] x = m.genera(testo, voce, passi);
                    float secondi = (System.nanoTime() - t0) / 1e9f;
                    int hz = m.hertz;
                    short[] pcm = Suono.prepara(x, hz);
                    if (pcm == null || pcm.length < hz) throw new IllegalStateException("prova muta");
                    return secondi * hz / pcm.length;
                } finally {
                    m.utenti.remove(this);
                    m.chiudi();
                }
            });
        }
    }
}
