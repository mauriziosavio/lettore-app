package com.mauriziosavio.lettore;

import java.io.File;
import java.io.FileInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.nio.charset.StandardCharsets;
import java.util.Enumeration;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Il nome di un libro arrivato da un'altra app. La pagina riconosce i formati
 * dall'estensione, e nome e dimensione sono la chiave del segnalibro: un nome che va già
 * bene non si tocca (deve essere lo stesso che si ha scegliendo il file a mano); se
 * l'estensione manca o non dice niente, si guarda dentro il file.
 */
final class NomeFile {
    private NomeFile() { }

    /** Il selettore può tornare in una nuova Activity. Nel pacchetto della richiesta
     *  viaggia solo il nome della SUA copia in cache, mai un percorso scelto dalla pagina. */
    static File nuovaCopia(File cache) throws IOException {
        buttaCopieVecchie(cache, System.currentTimeMillis());
        return File.createTempFile("copia-", ".json", cache);
    }

    /** Un selettore abbandonato (app chiusa, telefono riavviato) non torna più e la sua copia
     *  resterebbe lì per sempre. Dopo un giorno si butta; quelle recenti possono avere ancora
     *  una richiesta aperta. */
    private static void buttaCopieVecchie(File cache, long ora) {
        File[] l = cache.listFiles();
        if (l != null) for (File f : l)
            if (ritrovaCopia(cache, f.getName()) != null && ora - f.lastModified() > 24 * 60 * 60_000L) f.delete();
    }

    static File ritrovaCopia(File cache, String nome) {
        return nome != null && nome.matches("copia-[0-9-]+[.]json") ? new File(cache, nome) : null;
    }

    /** Se un fornitore non risponde neppure alla chiusura, il libro dopo ha un altro
     *  filo. Niente coda dietro chi è bloccato e un limite anche ai fili abbandonati. */
    static ExecutorService copisti(String nome) {
        return new ThreadPoolExecutor(0, 4, 30, TimeUnit.SECONDS, new SynchronousQueue<>(),
            r -> new Thread(r, nome));
    }

    static final class TroppoGrande extends IOException {
        private static final long serialVersionUID = 1;
    }

    /** La fine è arrivata prima dei byte dichiarati. */
    static final class Incompleto extends EOFException {
        private static final long serialVersionUID = 1;
    }

    /** Il motivo da dare alla pagina per una copia andata male. «incompleto» è diverso da
     *  «lettura»: chi ha il file sa di doverlo riscaricare. */
    static String motivo(IOException e) {
        return e instanceof TroppoGrande ? "grande" : e instanceof Incompleto ? "incompleto" : "lettura";
    }

    /** Un numero dichiarato troppo piccolo non limita la lettura: contano i byte veri.
     *  Se invece mancano byte, accettarli cambierebbe anche la chiave del segnalibro. */
    static long copia(InputStream in, OutputStream out, long massimo, long attesi,
                      BooleanSupplier annullata) throws IOException {
        byte[] b = new byte[64 * 1024];
        long tot = 0;
        while (!annullata.getAsBoolean()) {
            int n = in.read(b);
            if (n < 0) {
                if (tot < attesi) throw new Incompleto();
                return tot;
            }
            if (n == 0 || annullata.getAsBoolean()) break;
            if (n > massimo - tot) throw new TroppoGrande();
            out.write(b, 0, n);
            tot += n;
        }
        throw new IOException("copia interrotta");
    }

    /** Percorsi già risolti. La memoria esterna può avere più nomi per la stessa cartella. */
    static boolean privato(String percorso, String pacchetto, String... cartelle) {
        if (percorso == null || !percorso.startsWith("/") || percorso.startsWith("/proc/")
                || percorso.startsWith("/sys/") || percorso.startsWith("/dev/")
                || percorso.startsWith("/data/misc/")) return true;
        String p = percorso + "/";
        for (String dir : cartelle) if (dir != null && p.startsWith(dir + "/")) return true;
        String esterno = p.toLowerCase(Locale.ROOT), nome = pacchetto.toLowerCase(Locale.ROOT) + "/";
        return esterno.contains("/android/data/" + nome) || esterno.contains("/android/obb/" + nome)
            || p.startsWith("/data/data/" + pacchetto + "/")
            || p.startsWith("/data/user/") && p.contains("/" + pacchetto + "/")
            || p.startsWith("/data/user_de/") && p.contains("/" + pacchetto + "/");
    }

    /** Quelle che la pagina sa trattare, anche solo per dire perché non le apre. */
    private static final String[] NOTE = {".pdf", ".epub", ".docx", ".txt", ".fb2", ".fb2.zip",
        ".doc", ".mobi", ".azw", ".azw3", ".json"};

    static String completo(String nome, String mime, File f) {
        String n = pulito(nome);
        if (nota(n)) return n;
        String e = daContenuto(f);
        if (e == null) e = daMime(mime);
        if (e == null) return n;
        if (n.toLowerCase(Locale.ROOT).endsWith(".zip")) n = n.substring(0, n.length() - 4);
        return nota(n) ? n : n + e; // "libro.epub.zip" → "libro.epub"
    }

    /** Senza cartelle né caratteri invisibili: arriva da un'altra app. */
    static String pulito(String nome) {
        String n = nome == null ? "" : nome.replaceAll("[\\p{Cntrl}]", " ");
        n = n.substring(Math.max(n.lastIndexOf('/'), n.lastIndexOf('\\')) + 1).trim();
        if (n.length() > 200) { // si accorcia il nome, non l'estensione
            int p = n.lastIndexOf('.');
            String coda = p > 0 && n.length() - p <= 10 ? n.substring(p) : "";
            n = n.substring(0, 200 - coda.length()) + coda;
        }
        return n.isEmpty() || n.equals(".") || n.equals("..") ? "Libro" : n;
    }

    private static boolean nota(String n) {
        String m = n.toLowerCase(Locale.ROOT);
        for (String e : NOTE) if (m.endsWith(e) && m.length() > e.length()) return true;
        return false;
    }

    static String daMime(String mime) {
        String m = mime == null ? "" : mime.toLowerCase(Locale.ROOT).split(";")[0].trim();
        switch (m) {
            case "application/pdf": return ".pdf";
            case "application/epub+zip": return ".epub";
            case "application/vnd.openxmlformats-officedocument.wordprocessingml.document": return ".docx";
            case "application/x-fictionbook+xml":
            case "application/x-fictionbook":
            case "text/fb2+xml": return ".fb2";
            case "application/msword": return ".doc";
            case "text/plain": return ".txt";
            default: return null;
        }
    }

    /** Il formato dai primi byte, o da quello che c'è nell'archivio; null = non si riconosce. */
    static String daContenuto(File f) {
        byte[] b = new byte[4096];
        int n = 0;
        try (InputStream in = new FileInputStream(f)) {
            for (int k; n < b.length && (k = in.read(b, n, b.length - n)) > 0; ) n += k;
        } catch (Exception e) { return null; }
        String t = new String(b, 0, n, StandardCharsets.ISO_8859_1);
        if (t.startsWith("PK")) return daZip(f);
        int pdf = t.indexOf("%PDF-");
        if (pdf >= 0 && pdf < 1024) return ".pdf"; // qualche programma ci mette qualcosa davanti
        if (t.contains("<FictionBook")) return ".fb2";
        if (t.startsWith("BOOKMOBI", 60)) return ".mobi";
        if (t.startsWith("\u00D0\u00CF\u0011\u00E0")) return ".doc";
        return null;
    }

    private static String daZip(File f) {
        try (ZipFile z = new ZipFile(f)) {
            if (z.getEntry("META-INF/container.xml") != null) return ".epub";
            if (z.getEntry("word/document.xml") != null) return ".docx";
            int visti = 0;
            for (Enumeration<? extends ZipEntry> e = z.entries(); e.hasMoreElements() && visti++ < 2000; )
                if (e.nextElement().getName().toLowerCase(Locale.ROOT).endsWith(".fb2")) return ".fb2.zip";
        } catch (Exception ignored) { } // archivio rovinato: lo dirà la pagina
        return null;
    }
}
