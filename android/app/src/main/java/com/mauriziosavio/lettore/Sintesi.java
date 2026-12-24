package com.mauriziosavio.lettore;

import java.io.File;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.IntPredicate;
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
        void uscito(boolean parlato);
    }

    /** Sul disco si conta anche l'apertura in corso, in memoria solo quelle
     *  interrotte nei processi precedenti. Altrimenti al secondo tentativo
     *  finiremmo per bloccare noi stessi mentre il modello è sano. */
    final class Crash {
        private final IntPredicate salva;
        private volatile int precedenti;

        Crash(int precedenti, IntPredicate salva) { this.precedenti = precedenti; this.salva = salva; }
        boolean bloccata() { return precedenti >= 2; }
        boolean verifica() { return precedenti > 0; }

        void entro() {
            if (bloccata() || !salva.test(precedenti + 1))
                throw new IllegalStateException("apertura non sicura");
        }

        void uscito(boolean parlato) {
            if (parlato) precedenti = 0;
            salva.test(precedenti);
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
            if (x != null && x.length > 0) parlato = true;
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

        void elimina(Runnable elimina) throws Exception {
            esegui(() -> {
                utenti.clear();
                chiudi();
                elimina.run();
                return null;
            });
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
