package com.mauriziosavio.lettore;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.LongSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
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

    interface Rete { HttpURLConnection apri(URL dove) throws IOException; }
    interface Scrittura { FileOutputStream crea(File file) throws IOException; }
    interface Attesa { void dormi(long ms) throws InterruptedException; }

    private static final long MARGINE = 60L << 20;       // spazio da lasciare al telefono
    private static final long[] RIPROVE = {1000, 3000, 8000, 15000, 30000};
    static final int TENTATIVI = 12;
    static final long TEMPO_MS = 30 * 60_000L;
    private static final Pattern INTERVALLO = Pattern.compile("(?i)bytes ([0-9]+)-([0-9]+)/([0-9]+)");
    LongSupplier ora = () -> System.nanoTime() / 1_000_000;
    private volatile boolean guasta;
    int attesaRete = 20_000;                             // ms, le prove lo accorciano
    boolean soloSicuro = true;                           // https; le prove usano un server in casa
    Attesa attesa = Thread::sleep;
    Rete rete = url -> (HttpURLConnection) url.openConnection();
    Scrittura scrittura = FileOutputStream::new;

    /** L'annullamento di UNO scaricamento. Se fosse un campo del magazzino, un «annulla»
     *  arrivato a scaricamento appena finito resterebbe lì e ucciderebbe quello dopo. */
    static final class Annullo {
        private volatile boolean chiesto;
        private volatile HttpURLConnection linea;

        boolean chiesto() { return chiesto; }
        /** Solo il segno: non aspetta nessuno, si può fare sotto un lucchetto. */
        void segna() { chiesto = true; }
        /** Chiude la linea: può aspettare chi sta leggendo. */
        void stacca() {
            final HttpURLConnection l = linea;
            if (l != null) try { l.disconnect(); } catch (Throwable ignored) { }
        }
    }

    private final File radice;
    private final Pacchetto pacchetto;
    private volatile Annullo corrente = new Annullo(); // per chi non ne porta uno suo

    Magazzino(File radice, Pacchetto p) { this.radice = radice; pacchetto = p; }

    Pacchetto pacchetto() { return pacchetto; }

    File cartella() { return new File(radice, pacchetto.nome); }

    private File parte() { return new File(radice, pacchetto.nome + ".parte"); }

    /** C'è tutto e della misura giusta (le impronte si sono controllate all'arrivo). */
    boolean installato() {
        File d = cartella();
        if (guasta || !d.isDirectory()) return false;
        for (Map.Entry<String, Voce> e : pacchetto.file.entrySet())
            if (new File(d, e.getKey()).length() != e.getValue().peso) return false;
        return true;
    }

    /** La ricevuta viaggia nella cartella attivata. Comprende anche le impronte
     *  attese: se cambiano con un aggiornamento dell'app si ricontrolla tutto. */
    private byte[] ricevuta(File d) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(b)) {
            for (Map.Entry<String, Voce> e : pacchetto.file.entrySet()) {
                File f = new File(d, e.getKey());
                out.writeUTF(e.getKey());
                out.writeUTF(e.getValue().sha256);
                out.writeLong(f.length());
                out.writeLong(f.lastModified());
            }
        }
        return b.toByteArray();
    }

    private static void segna(File d, byte[] dati) throws IOException {
        try (FileOutputStream out = new FileOutputStream(new File(d, ".verifica"))) {
            out.write(dati);
            out.getFD().sync();
        }
    }

    /** Solo sul filo di lavoro, prima di aprire il modello. Una vecchia
     *  installazione senza ricevuta si controlla e si aggiorna sul posto. */
    boolean verificato(boolean dopoCrash) {
        if (!installato()) return false;
        File d = cartella(), marca = new File(d, ".verifica");
        try {
            byte[] prima = ricevuta(d);
            if (!dopoCrash && marca.length() == prima.length) {
                try (DataInputStream in = new DataInputStream(new FileInputStream(marca))) {
                    byte[] salvata = new byte[prima.length];
                    in.readFully(salvata);
                    if (Arrays.equals(prima, salvata)) return true;
                } catch (IOException ignored) { } // se c'è un dubbio, tutte le impronte
            }
            butta(marca);
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            byte[] b = new byte[1 << 16];
            for (Map.Entry<String, Voce> e : pacchetto.file.entrySet()) {
                try (InputStream in = new FileInputStream(new File(d, e.getKey()))) {
                    for (int n; (n = in.read(b)) > 0; ) sha.update(b, 0, n);
                }
                if (!esa(sha.digest()).equals(e.getValue().sha256)) {
                    guasta = true; // si può riscaricare
                    return false;
                }
            }
            if (!Arrays.equals(prima, ricevuta(d))) return false;
            segna(d, prima);
            return true;
        } catch (Exception e) { return false; }
    }

    /** Quanto c'è già di uno scaricamento interrotto. */
    long scaricati() { return parte().length(); }

    /** Quanto di quello si riprenderà davvero: senza un'identità forte del file il prossimo
     *  tentativo ricomincia da capo, e promettere «Riprendi» sarebbe falso. */
    long riprendibili() { return leggiRipresa() == null ? 0 : scaricati(); }

    void annulla() {
        Annullo a = corrente;
        a.segna();
        a.stacca();
    }

    void scarica(long spazioLibero, Avanzamento a) throws Guasto, InterruptedException {
        scarica(() -> spazioLibero, a);
    }

    /** Fino in fondo: scarica, controlla, attiva. Mai due insieme sullo stesso Magazzino. */
    void scarica(LongSupplier spazioLibero, Avanzamento a) throws Guasto, InterruptedException {
        try { scarica(spazioLibero, a, corrente); } // vale anche un annulla arrivato prima
        finally { corrente = new Annullo(); }
    }

    /** Con l'annullamento di chi chiama, che vale solo per questo scaricamento. */
    void scarica(LongSupplier spazioLibero, Avanzamento a, Annullo suo) throws Guasto, InterruptedException {
        tutto(spazioLibero, a, suo);
    }

    private File nuova() { return new File(radice, pacchetto.nome + ".nuova"); }
    private File ripresa() { return new File(radice, pacchetto.nome + ".ripresa"); }
    private void daCapo() { butta(ripresa()); butta(parte()); }
    private long massimo() { return pacchetto.peso + pacchetto.peso / 10; }

    private static void seAnnullato(Annullo suo) throws Guasto {
        if (suo.chiesto()) throw new Guasto("annullato", "");
    }

    private void tutto(LongSupplier spazioLibero, Avanzamento a, Annullo suo) throws Guasto, InterruptedException {
        butta(nuova()); // se Android ha interrotto l'apertura, prima di misurare lo spazio
        if (verificato(false)) { a.preparo(); seAnnullato(suo); return; }
        if (!radice.isDirectory() && !radice.mkdirs()) throw new Guasto("spazio", "cartella");
        if (scaricati() > 0 && leggiRipresa() == null) daCapo();
        long serve = Math.max(0, pacchetto.peso - scaricati()) + pacchetto.aperto() + MARGINE;
        long libero = spazioLibero.getAsLong();
        if (libero < serve) throw new Guasto("spazio", libero + " di " + serve);
        int vuote = 0;
        long inizio = ora.getAsLong();
        for (int k = 1; ; k++) {
            long prima = scaricati();
            try {
                tira(a, inizio, suo);
                break;
            } catch (IOException e) {
                seAnnullato(suo);
                if (pieno(e)) throw new Guasto("spazio", String.valueOf(e));
                if (scaricati() > prima) vuote = 0;
                /* Anche se si alternano una mezza risposta e una ripresa rifiutata. */
                if (k >= TENTATIVI || vuote >= RIPROVE.length || resta(inizio, suo) <= RIPROVE[vuote])
                    throw new Guasto("rete", String.valueOf(e));
                attesa.dormi(RIPROVE[vuote++]);
            }
        }
        a.preparo();
        seAnnullato(suo); // l'ultimo istante utile: da qui in poi non si accetta più
        installa(suo);
    }

    private long resta(long inizio, Annullo suo) throws Guasto {
        seAnnullato(suo);
        long ms = TEMPO_MS - (ora.getAsLong() - inizio);
        if (ms <= 0) throw new Guasto("rete", "tempo esaurito");
        return ms;
    }

    /** Senza un'identità forte e una misura nota non si cuciono due risposte. */
    private static final class Ripresa {
        final String etag;
        final long totale;
        Ripresa(String e, long t) { etag = e; totale = t; }
    }

    private static boolean forte(String e) {
        return e != null && e.length() <= 1024 && e.matches("\"[!#-~]*\"");
    }

    private Ripresa leggiRipresa() {
        try (DataInputStream in = new DataInputStream(new FileInputStream(ripresa()))) {
            String etag = in.readUTF();
            long totale = in.readLong();
            /* Un file GIÀ completo può aspettare spazio per l'estrazione anche
               se il server non sa riprendere. Mai inviare un If-Range vuoto. */
            if (totale > 0 && totale <= massimo() && scaricati() <= totale
                    && (forte(etag) || etag.isEmpty() && scaricati() == totale))
                return new Ripresa(etag, totale);
        } catch (IOException ignored) { }
        return null;
    }

    private void salvaRipresa(String etag, long totale) throws IOException {
        butta(ripresa());
        if (totale <= 0 || etag == null) return;
        try (DataOutputStream out = new DataOutputStream(new FileOutputStream(ripresa()))) {
            out.writeUTF(etag);
            out.writeLong(totale);
        }
    }

    private static boolean combacia(String intervallo, long da, long totale, long lungo) {
        if (intervallo == null) return false;
        Matcher m = INTERVALLO.matcher(intervallo);
        try {
            return m.matches() && Long.parseLong(m.group(1)) == da
                && Long.parseLong(m.group(2)) == totale - 1 && Long.parseLong(m.group(3)) == totale
                && (lungo < 0 || lungo == totale - da);
        } catch (NumberFormatException e) { return false; }
    }

    /** Un tentativo dalla posizione raggiunta. */
    private void tira(Avanzamento a, long inizio, Annullo suo) throws IOException, Guasto {
        int attesaMs = (int) Math.min(attesaRete, resta(inizio, suo));
        File parte = parte();
        Ripresa r = leggiRipresa();
        long da = r == null ? 0 : parte.length();
        if (r != null && da == r.totale) return; // già tutto, mancano le impronte
        URL url = new URL(pacchetto.url);
        if (soloSicuro && !"https".equals(url.getProtocol())) throw new Guasto("scaricamento", "non sicuro");
        HttpURLConnection c = rete.apri(url);
        suo.linea = c;
        try {
            resta(inizio, suo); // anche un annulla fra apertura e registrazione della linea
            c.setConnectTimeout(attesaMs);
            c.setReadTimeout(attesaMs);
            c.setRequestProperty("Accept-Encoding", "identity");
            if (da > 0) {
                c.setRequestProperty("Range", "bytes=" + da + "-");
                c.setRequestProperty("If-Range", r.etag);
            }
            int esito = c.getResponseCode();
            resta(inizio, suo);
            if (soloSicuro && !"https".equals(c.getURL().getProtocol())) throw new Guasto("scaricamento", "non sicuro");
            if (esito >= 500 || esito == 408 || esito == 429) throw new IOException("server " + esito);
            String etag = c.getHeaderField("ETag");
            long lungo = c.getContentLengthLong();
            if (esito == 416 || esito == 206 && (da == 0 || !r.etag.equals(etag)
                    || !combacia(c.getHeaderField("Content-Range"), da, r.totale, lungo))) {
                daCapo();
                throw new IOException("ripresa incoerente");
            }
            if (esito != 200 && esito != 206) throw new Guasto("scaricamento", "server " + esito);
            if (esito == 200) da = 0; // anche quando il server ha rifiutato If-Range
            long totale = esito == 206 ? r.totale : lungo;
            if (totale >= 0 && (totale > massimo() || totale < pacchetto.peso - pacchetto.peso / 10))
                throw new Guasto(esito == 200 && totale < Math.min(pacchetto.peso, 1 << 20)
                    ? "rete" : "scaricamento", "pesa " + totale);
            long limite = totale < 0 ? massimo() : totale;
            try (InputStream in = c.getInputStream(); FileOutputStream out = new FileOutputStream(parte, da > 0)) {
                if (da == 0) salvaRipresa(forte(etag) ? etag : null, totale); // dopo aver troncato la parte vecchia
                byte[] b = new byte[1 << 16];
                long fatti = da;
                long attesi = totale < 0 ? pacchetto.peso : totale;
                a.passo(fatti, attesi);
                while (true) {
                    resta(inizio, suo);
                    int n = in.read(b, 0, (int) Math.min(b.length, limite - fatti + 1));
                    resta(inizio, suo);
                    if (n < 0) break;
                    if (n > limite - fatti) {
                        daCapo();
                        throw new Guasto("scaricamento", "troppi byte");
                    }
                    out.write(b, 0, n);
                    fatti += n;
                    a.passo(fatti, attesi);
                }
                if (fatti < totale) throw new IOException("interrotto a " + fatti);
                out.getFD().sync();
                if (totale < 0 || !forte(etag)) salvaRipresa("", fatti);
            }
        } finally {
            suo.linea = null;
            try { c.disconnect(); } catch (Throwable ignored) { }
        }
    }

    private boolean pieno(Exception e) {
        return radice.getUsableSpace() < 1 << 20 || String.valueOf(e).contains("ENOSPC")
            || String.valueOf(e).contains("No space left on device");
    }

    /** Apre il pacchetto in una cartella provvisoria, controlla ogni file, e solo alla fine le
     *  dà il nome buono: o la voce c'è tutta, o non c'è. */
    void installa() throws Guasto { installa(new Annullo()); }

    private void installa(Annullo suo) throws Guasto {
        File nuova = nuova(), parte = parte();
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
                    try (FileOutputStream out = scrittura.crea(new File(nuova, e.getName()))) {
                        for (int n; (n = z.read(b)) > 0; ) {
                            seAnnullato(suo);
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
            segna(nuova, ricevuta(nuova));
            butta(cartella());
            if (!nuova.renameTo(cartella())) throw new Guasto("spazio", "attivazione");
            guasta = false;
            daCapo();
            pulisci();
        } catch (Guasto g) {
            butta(nuova);
            if (g.motivo.equals("scaricamento")) daCapo(); // è il file a non andare: da capo
            throw g;
        } catch (Exception e) {
            boolean pieno = pieno(e); // prima di liberare anche 145 MB
            butta(nuova);
            if (!pieno) daCapo(); // zip rotto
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
