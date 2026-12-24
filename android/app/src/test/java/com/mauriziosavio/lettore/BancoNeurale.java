package com.mauriziosavio.lettore;

import org.junit.After;
import org.junit.Before;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/** MotoreNeurale vero, coi suoi due fili veri; finti il modello, l'uscita audio (che suona solo
 *  quando glielo si dice) e il thread principale (che è quello della prova). */
abstract class BancoNeurale {
    static final int HZ = 8000;

    static final class Modello implements Sintesi {
        final List<String> chiesti = Collections.synchronizedList(new ArrayList<>());
        final List<Integer> passi = Collections.synchronizedList(new ArrayList<>());
        final Map<String, Throwable> guasti = new ConcurrentHashMap<>();
        final Map<String, CountDownLatch> blocchi = new ConcurrentHashMap<>();
        volatile Throwable guastoCarico;
        volatile boolean muto = false;
        volatile int carichi = 0, liberi = 0, lentezzaMs = 0;
        volatile boolean inMemoria = false;
        private final Object fila = new Object();

        private void lancia(Throwable t) throws Exception {
            if (t instanceof Error) throw (Error) t;
            if (t != null) throw (Exception) t;
        }
        @Override public synchronized void carica() throws Exception {
            lancia(guastoCarico);
            if (!inMemoria) { inMemoria = true; carichi++; }
        }
        @Override public int hertz() { return HZ; }
        @Override public float[] genera(String t, int voce, int p) throws Exception {
            synchronized (fila) { // una per volta, come vuole Sintesi
                chiesti.add(t);
                passi.add(p);
                CountDownLatch b = blocchi.get(t);
                if (b != null && !b.await(5, TimeUnit.SECONDS)) throw new AssertionError("sintesi mai sbloccata");
                if (lentezzaMs > 0) Thread.sleep(lentezzaMs);
                lancia(guasti.get(t));
                float[] x = new float[HZ * 2 / 5 * 2 + (int) voce(t)]; // 0,4 s di silenzio per parte
                if (!muto) for (int i = 0; i < voce(t); i++) x[HZ * 2 / 5 + i] = (float) (0.2 * Math.sin(i * 0.3));
                return x;
            }
        }
        @Override public synchronized void libera() { if (inMemoria) { inMemoria = false; liberi++; } }
        static long voce(String t) { return (long) (t.length() * 0.07 * HZ); }
    }

    /** Un secondo di pancia; suona solo con avanza(). */
    static final class Altoparlante implements Uscita {
        volatile long scritti = 0, usciti = 0;
        float velocita = 1f;
        boolean rifiutaVelocita = false;
        int richieste = 0;
        @Override public synchronized float velocita(float r) {
            if (scritti != usciti) throw new AssertionError("velocità cambiata a metà");
            richieste++;
            if (!rifiutaVelocita) velocita = r;
            return velocita;
        }
        int tagli = 0, guardate = 0;
        volatile boolean chiuso = false, morto = false, scoppia = false, nonApre = false;
        final ArrayList<Short> sentito = new ArrayList<>(), dentro = new ArrayList<>();
        @Override public boolean apri(int h) { return !nonApre; }
        @Override public int soglia() { return HZ; }
        @Override public synchronized int scrivi(short[] pcm, int da, int n) {
            if (chiuso) throw new AssertionError("si scrive su un'uscita chiusa");
            if (morto) return -6;
            if (scoppia) throw new IllegalStateException("inatteso");
            int k = (int) Math.min(n, HZ - (scritti - usciti));
            for (int i = 0; i < k; i++) dentro.add(pcm[da + i]);
            scritti += k;
            return k;
        }
        @Override public synchronized long usciti() { guardate++; return usciti; }
        @Override public synchronized void taglia() { scritti = usciti = 0; dentro.clear(); tagli++; }
        @Override public synchronized void chiudi() { chiuso = true; }
        /** Come un AudioTrack: finché non è piena la prima volta, non parte. */
        synchronized void suona(long quanto) {
            long campioni = (long) (quanto * velocita);
            if (usciti == 0 && scritti < HZ) return;
            long k = Math.min(campioni, scritti - usciti);
            for (int i = 0; i < k; i++) sentito.add(dentro.get(i));
            dentro.subList(0, (int) k).clear();
            usciti += k;
        }
        synchronized int guardate() { return guardate; }
        synchronized boolean riposa() { return scritti == 0; }
        synchronized boolean silenzio() { return dentro.isEmpty(); }
    }

    final ConcurrentLinkedQueue<Runnable> principale = new ConcurrentLinkedQueue<>();
    final List<Thread> fili = Collections.synchronizedList(new ArrayList<>());
    final List<String> eventi = new ArrayList<>();
    final Map<String, Long> tempi = new java.util.HashMap<>();
    final List<Altoparlante> uscite = Collections.synchronizedList(new ArrayList<>());
    volatile boolean uscitaRotta = false, velocitaRifiutata = false;
    volatile java.util.function.LongSupplier ora = () -> 0;
    Modello modello;
    Andatura andatura;
    MotoreNeurale motore;

    @Before public void montaNeurale() {
        modello = new Modello();
        andatura = new Andatura(Andatura.PASSI);
        motore = nuovo();
        registra();
    }

    void registra() {
        motore.ascolta(new MotoreVoce.Ascolto() {
            @Override public void suPronto(boolean ok) { eventi.add("pronto:" + ok); }
            @Override public void suInizio(String id) { eventi.add("inizio:" + id); }
            @Override public void suInizio(String id, long quando) { tempi.put("inizio:" + id, quando); suInizio(id); }
            @Override public void suFine(String id, long quando) { tempi.put("fine:" + id, quando); suFine(id); }
            @Override public void suParola(String id, int da) { eventi.add("parola:" + id + ":" + da); }
            @Override public void suFine(String id) { eventi.add("fine:" + id); }
            @Override public void suErrore(String id, int codice) { eventi.add("errore:" + id + ":" + codice); }
        });
    }

    MotoreNeurale nuovo() { return nuovo(modello); }

    MotoreNeurale nuovo(Sintesi sintesi) {
        MotoreNeurale m = new MotoreNeurale(sintesi, () -> {
            Altoparlante a = new Altoparlante();
            a.nonApre = uscitaRotta;
            a.rifiutaVelocita = velocitaRifiutata;
            uscite.add(a);
            return a;
        }, principale::add, r -> {
            Thread t = new Thread(r, "prova-neurale");
            t.setDaemon(true);
            fili.add(t);
            return t;
        }, andatura, () -> ora.getAsLong(), 4);
        m.sonno = 2;
        return m;
    }

    @After public void smonta() throws Exception {
        for (CountDownLatch b : modello.blocchi.values()) b.countDown();
        motore.chiudi();
        for (Thread t : new ArrayList<>(fili)) {
            t.join(5000);
            if (t.isAlive()) throw new AssertionError("un filo è rimasto vivo: " + java.util.Arrays.toString(t.getStackTrace()));
        }
        if (modello.inMemoria) throw new AssertionError("modello rimasto in memoria");
        for (Altoparlante a : uscite) if (!a.chiuso) throw new AssertionError("uscita rimasta aperta");
    }

    Altoparlante uscita() { return uscite.isEmpty() ? null : uscite.get(uscite.size() - 1); }

    /** Il thread principale smaltisce la sua coda. */
    void smaltisci() { for (Runnable r; (r = principale.poll()) != null; ) r.run(); }

    void finche(String cosa, BooleanSupplier c) {
        long fine = System.nanoTime() + 5_000_000_000L;
        while (true) {
            smaltisci();
            if (c.getAsBoolean()) return;
            if (System.nanoTime() > fine) throw new AssertionError("mai: " + cosa + "\n" + eventi + "\n" + modello.chiesti);
            try { Thread.sleep(1); } catch (InterruptedException e) { throw new AssertionError(e); }
        }
    }

    /** Aspetta che chi scrive abbia fatto due giri completi, o dorma perché non ha niente. */
    void assesta() {
        Altoparlante a = uscita();
        if (a == null) { smaltisci(); return; }
        int g = a.guardate();
        finche("un giro", () -> a.chiuso || a.guardate() >= g + 6
            || a.riposa() && fili.stream().allMatch(t -> !t.isAlive()
                || t.getState() == Thread.State.WAITING || t.getState() == Thread.State.TIMED_WAITING));
        smaltisci();
    }

    /** Passa del tempo per chi ascolta. */
    void ascolta(long ms) {
        for (long f = 0; f < ms; f += 50) {
            Altoparlante a = uscita();
            if (a != null) a.suona(HZ / 20);
            assesta();
        }
    }

    /** Ascolta finché arriva l'avviso. I due fili sono veri: su una macchina carica l'audio può
     *  arrivare dopo, e un tempo fisso farebbe fallire la prova senza che ci sia un difetto. */
    void ascoltaFino(String evento) {
        for (int k = 0; k < 400 && !eventi.contains(evento); k++) ascolta(50);
        if (!eventi.contains(evento)) throw new AssertionError("mai: " + evento + "\n" + eventi);
    }

    boolean ha(String e) { return eventi.contains(e); }

    static short ampiezza(List<Short> l, int da, int a) {
        int m = 0;
        for (int i = Math.max(0, da); i < Math.min(l.size(), a); i++) m = Math.max(m, Math.abs(l.get(i)));
        return (short) m;
    }
}
