package com.mauriziosavio.lettore;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Il modello della voce sul disco: scaricarlo (riprendendo da dove si era rimasti),
 * controllarlo, metterlo al suo posto in un colpo solo, toglierlo. Senza una riga di Android.
 *
 * Quello che conta è l'impronta SHA-256 di OGNI file, scritta qui dentro: un pacchetto
 * diverso, rotto o manomesso non diventa mai la voce. Le librerie native, davanti a un file
 * sbagliato, chiudono l'app senza appello.
 */
final class Magazzino {

    /** Un file del pacchetto. */
    static final class Voce {
        final long peso;
        final String sha256;
        Voce(long peso, String sha256) { this.peso = peso; this.sha256 = sha256; }
    }

    static final class Pacchetto {
        final String nome, url;          // nome = cartella: cambia quando cambia il contenuto
        final long peso;                 // circa, del file da scaricare
        final Map<String, Voce> file = new LinkedHashMap<>();
        Pacchetto(String nome, String url, long peso) { this.nome = nome; this.url = url; this.peso = peso; }
        Pacchetto con(String file, long peso, String sha256) { this.file.put(file, new Voce(peso, sha256)); return this; }
        long aperto() { long t = 0; for (Voce v : file.values()) t += v.peso; return t; }
    }

    /** Perché non è andata: "rete", "spazio", "scaricamento" (il server o il file), "annullato". */
    static final class Guasto extends Exception {
        final String motivo;
        Guasto(String motivo, String dettaglio) { super(motivo + ": " + dettaglio); this.motivo = motivo; }
    }

    interface Avanzamento {
        void passo(long scaricati, long totali);
        /** Scaricato tutto: si controlla e si apre. */
        void preparo();
    }

    interface Attesa { void dormi(long ms) throws InterruptedException; }

    private static final long MARGINE = 60L << 20;       // spazio da lasciare al telefono
    private static final long[] RIPROVE = {1000, 3000, 8000, 15000, 30000};
    int attesaRete = 20_000;                             // ms, le prove lo accorciano
    boolean soloSicuro = true;                           // https; le prove usano un server in casa
    Attesa attesa = Thread::sleep;

    private final File radice;
    private final Pacchetto pacchetto;
    private volatile boolean annullato = false;
    private volatile HttpURLConnection linea;

    Magazzino(File radice, Pacchetto p) { this.radice = radice; pacchetto = p; }

    Pacchetto pacchetto() { return pacchetto; }

    File cartella() { return new File(radice, pacchetto.nome); }

    private File parte() { return new File(radice, pacchetto.nome + ".parte"); }

    /** C'è tutto e della misura giusta (le impronte si sono controllate all'arrivo). */
    boolean installato() {
        File d = cartella();
        if (!d.isDirectory()) return false;
        for (Map.Entry<String, Voce> e : pacchetto.file.entrySet())
            if (new File(d, e.getKey()).length() != e.getValue().peso) return false;
        return true;
    }

    /** Quanto c'è già di uno scaricamento interrotto. */
    long scaricati() { return parte().length(); }

    void annulla() {
        annullato = true;
        final HttpURLConnection l = linea;
        if (l != null) try { l.disconnect(); } catch (Throwable ignored) { } // sveglia chi sta leggendo
    }

    /** Fino in fondo: scarica, controlla, attiva. Mai due insieme sullo stesso Magazzino. */
    void scarica(long spazioLibero, Avanzamento a) throws Guasto, InterruptedException {
        try { tutto(spazioLibero, a); }
        finally { annullato = false; } // alla fine, non all'inizio: vale anche un annulla arrivato prima
    }

    private void tutto(long spazioLibero, Avanzamento a) throws Guasto, InterruptedException {
        if (installato()) return;
        if (!radice.isDirectory() && !radice.mkdirs()) throw new Guasto("spazio", "cartella");
        long serve = Math.max(0, pacchetto.peso - scaricati()) + pacchetto.aperto() + MARGINE;
        if (spazioLibero < serve) throw new Guasto("spazio", spazioLibero + " di " + serve);
        int vuote = 0; // riprove di fila senza un byte in più
        while (true) {
            long prima = scaricati();
            try {
                if (tira(a)) break;
            } catch (IOException e) {
                if (annullato) throw new Guasto("annullato", "");
                if (radice.getUsableSpace() < 1 << 20) throw new Guasto("spazio", String.valueOf(e));
                if (scaricati() > prima) vuote = 0;
                if (vuote >= RIPROVE.length) throw new Guasto("rete", String.valueOf(e));
                attesa.dormi(RIPROVE[vuote++]);
                if (annullato) throw new Guasto("annullato", "");
            }
        }
        a.preparo();
        installa();
    }

    /** Un tentativo dalla posizione raggiunta. true = il file è tutto qui. */
    private boolean tira(Avanzamento a) throws IOException, Guasto {
        File parte = parte();
        long da = parte.length();
        URL url = new URL(pacchetto.url);
        if (soloSicuro && !"https".equals(url.getProtocol())) throw new Guasto("scaricamento", "non sicuro");
        HttpURLConnection c = (HttpURLConnection) url.openConnection();
        linea = c;
        try {
            c.setConnectTimeout(attesaRete);
            c.setReadTimeout(attesaRete);
            c.setRequestProperty("Accept-Encoding", "identity"); // i pesi sono quelli del file
            if (da > 0) c.setRequestProperty("Range", "bytes=" + da + "-");
            if (annullato) throw new Guasto("annullato", "");
            int esito = c.getResponseCode();
            if (soloSicuro && !"https".equals(c.getURL().getProtocol())) throw new Guasto("scaricamento", "non sicuro");
            if (esito == 416) { // oltre la fine: o c'è già tutto, o quello che c'è non vale
                long totale = totale(c.getHeaderField("Content-Range"));
                if (totale > 0 && totale == da) return true;
                butta(parte);
                throw new IOException("ripresa rifiutata");
            }
            if (esito == 206 && inizio(c.getHeaderField("Content-Range")) != da) {
                butta(parte);
                throw new IOException("ripresa sbagliata");
            }
            if (esito >= 500 || esito == 408 || esito == 429) throw new IOException("server " + esito);
            if (esito != 200 && esito != 206) throw new Guasto("scaricamento", "server " + esito);
            if (esito == 200) da = 0; // il server riparte da capo: anche noi
            long lungo = c.getContentLengthLong();
            long totale = lungo > 0 ? da + lungo : pacchetto.peso;
            /* la pagina «accedi al Wi-Fi» di un albergo risponde 200 anche lei */
            if (lungo > 0 && Math.abs(totale - pacchetto.peso) > pacchetto.peso / 10)
                throw new Guasto(esito == 200 && lungo < 1 << 20 ? "rete" : "scaricamento", "pesa " + totale);
            try (InputStream in = c.getInputStream(); FileOutputStream out = new FileOutputStream(parte, da > 0)) {
                byte[] b = new byte[1 << 16];
                long fatti = da;
                a.passo(fatti, totale);
                for (int n; (n = in.read(b)) >= 0; ) {
                    if (annullato) throw new Guasto("annullato", "");
                    out.write(b, 0, n);
                    fatti += n;
                    a.passo(fatti, totale);
                }
                if (annullato) throw new Guasto("annullato", "");
                if (fatti < totale && lungo > 0) throw new IOException("interrotto a " + fatti);
                out.getFD().sync();
            }
            return true;
        } finally {
            linea = null;
            try { c.disconnect(); } catch (Throwable ignored) { }
        }
    }

    /** "bytes 100-199/200" → 100; -1 se non si capisce. */
    static long inizio(String r) {
        try { return Long.parseLong(r.replaceFirst("(?i)^bytes\\s+(\\d+)-.*$", "$1")); }
        catch (RuntimeException e) { return -1; }
    }

    private static long totale(String r) {
        try { return Long.parseLong(r.substring(r.lastIndexOf('/') + 1).trim()); }
        catch (RuntimeException e) { return -1; }
    }

    /** Apre il pacchetto in una cartella provvisoria, controlla ogni file, e solo alla fine le
     *  dà il nome buono: o la voce c'è tutta, o non c'è. */
    void installa() throws Guasto {
        File nuova = new File(radice, pacchetto.nome + ".nuova"), parte = parte();
        butta(nuova);
        try {
            if (!nuova.mkdirs()) throw new Guasto("spazio", "cartella");
            Map<String, Voce> mancano = new LinkedHashMap<>(pacchetto.file);
            try (ZipInputStream z = new ZipInputStream(new BufferedInputStream(new FileInputStream(parte), 1 << 16))) {
                byte[] b = new byte[1 << 16];
                for (ZipEntry e; (e = z.getNextEntry()) != null; ) {
                    Voce v = mancano.remove(e.getName()); // solo i nomi attesi: niente "../"
                    if (v == null) throw new Guasto("scaricamento", "file in più: " + e.getName());
                    MessageDigest sha = MessageDigest.getInstance("SHA-256");
                    long peso = 0;
                    try (FileOutputStream out = new FileOutputStream(new File(nuova, e.getName()))) {
                        for (int n; (n = z.read(b)) > 0; ) {
                            if (annullato) throw new Guasto("annullato", "");
                            peso += n;
                            if (peso > v.peso) throw new Guasto("scaricamento", "troppo grande: " + e.getName());
                            sha.update(b, 0, n);
                            out.write(b, 0, n);
                        }
                        out.getFD().sync();
                    }
                    if (peso != v.peso || !esa(sha.digest()).equals(v.sha256))
                        throw new Guasto("scaricamento", "impronta: " + e.getName());
                }
            }
            if (!mancano.isEmpty()) throw new Guasto("scaricamento", "mancano " + mancano.keySet());
            butta(cartella());
            if (!nuova.renameTo(cartella())) throw new Guasto("spazio", "attivazione");
            butta(parte);
            pulisci();
        } catch (Guasto g) {
            butta(nuova);
            if (g.motivo.equals("scaricamento")) butta(parte); // è il file a non andare: da capo
            throw g;
        } catch (Exception e) {
            butta(nuova);
            boolean pieno = radice.getUsableSpace() < 1 << 20;
            if (!pieno) butta(parte); // zip rotto
            throw new Guasto(pieno ? "spazio" : "scaricamento", String.valueOf(e));
        }
    }

    /** Via le versioni vecchie e i resti di altre prove. */
    private void pulisci() {
        File[] altri = radice.listFiles();
        if (altri != null) for (File f : altri) if (!f.getName().equals(pacchetto.nome)) butta(f);
    }

    /** Toglie tutto, anche uno scaricamento a metà. */
    void elimina() {
        File via = new File(radice, "via");
        butta(via);
        if (cartella().renameTo(via)) butta(via); // sparisce in un colpo, poi si cancella con calma
        butta(cartella());
        File[] altri = radice.listFiles();
        if (altri != null) for (File f : altri) butta(f);
    }

    private static void butta(File f) {
        File[] dentro = f.listFiles();
        if (dentro != null) for (File x : dentro) butta(x);
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }

    private static String esa(byte[] b) {
        StringBuilder s = new StringBuilder();
        for (byte x : b) s.append(Character.forDigit((x >> 4) & 15, 16)).append(Character.forDigit(x & 15, 16));
        return s.toString();
    }
}
