package com.mauriziosavio.lettore;

import java.io.File;
import java.io.FileOutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;

/**
 * Il libro salvato per leggerlo ad app spenta (libro.json) e quello che lo annuncia (preferenze,
 * catalogo di Auto, copertina) si scrivono in momenti diversi: un disco pieno o un processo
 * ucciso in mezzo li facevano parlare di due libri, e Auto ne diceva uno leggendone un altro.
 */
final class LibroSuDisco {
    private LibroSuDisco() { }

    /** Scrive accanto, forza sul disco, poi scambia i nomi: o il file è tutto nuovo, o resta
     *  quello di prima. "poi" (annunciarlo) gira solo se lo scambio è riuscito. */
    static boolean sostituisci(File file, byte[] dati, Runnable poi) {
        File tmp = new File(file.getPath() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(dati);
            out.flush();
            out.getFD().sync();
        } catch (Throwable t) { // anche disco pieno
            tmp.delete();
            return false;
        }
        if (!tmp.renameTo(file)) { tmp.delete(); return false; }
        poi.run();
        return true;
    }

    /** A freddo si legge il file solo se è il libro, e il testo, di cui parlano le preferenze:
     *  le posizioni salvate valgono per quelle frasi. versionePrefs = null: scritte da una
     *  versione precedente dell'app, che non la salvava. */
    static boolean combacia(String chiaveFile, String versioneFile, String chiavePrefs, String versionePrefs) {
        return chiaveFile.equals(chiavePrefs) && (versionePrefs == null || versionePrefs.equals(versioneFile));
    }

    /* ---- il catalogo leggero di Android Auto ---- */

    /** Chiave, versione, titolo e pagine del libro che sta nel file. versione null = scritto
     *  dalla 18.07.33, che non la metteva. */
    static final class Testata {
        final String chiave, versione, titolo;
        final int numPages;
        Testata(String chiave, String versione, String titolo, int numPages) {
            this.chiave = chiave; this.versione = versione; this.titolo = titolo; this.numPages = numPages;
        }
    }

    private static final int CODA = 64 * 1024;

    /** Si legge solo la coda del file (le frasi sono megabyte): chi lo scrive mette in fondo, in
     *  quest'ordine, titolo, numPages, chiave, versione. Dentro una stringa JSON le virgolette sono
     *  sempre precedute da \, quindi ,"chiave": può essere solo un campo. null = non si legge. */
    static Testata testata(File file) {
        try (RandomAccessFile f = new RandomAccessFile(file, "r")) {
            long da = Math.max(0, f.length() - CODA);
            byte[] b = new byte[(int) (f.length() - da)];
            f.seek(da);
            f.readFully(b);
            return testata(new String(b, StandardCharsets.UTF_8));
        } catch (Throwable t) { return null; }
    }

    static Testata testata(String coda) {
        int t = coda.lastIndexOf(",\"titolo\":\"");
        if (t < 0 || !coda.endsWith("}")) return null;
        String fine = coda.substring(t);
        String pagine = "0";
        int p = fine.indexOf(",\"numPages\":");
        if (p >= 0) {
            int a = p + 12, z = a;
            while (z < fine.length() && Character.isDigit(fine.charAt(z))) z++;
            if (z > a) pagine = fine.substring(a, z);
        }
        String chiave = stringa(fine, "chiave");
        return new Testata(chiave != null ? chiave : "", stringa(fine, "versione"),
            stringa(fine, "titolo"), Integer.parseInt(pagine));
    }

    /** Il valore del campo stringa, senza le protezioni di JSON; null = il campo non c'è. */
    private static String stringa(String json, String campo) {
        String marca = ",\"" + campo + "\":\"";
        int i = json.indexOf(marca);
        if (i < 0) return null;
        StringBuilder s = new StringBuilder();
        for (i += marca.length(); i < json.length(); i++) {
            char c = json.charAt(i);
            if (c == '"') return s.toString();
            if (c == '\\') {
                c = json.charAt(++i);
                if (c == 'n') c = '\n';
                else if (c == 't') c = '\t';
                else if (c == 'r') c = '\r';
                else if (c == 'b') c = '\b';
                else if (c == 'f') c = '\f';
                else if (c == 'u') { c = (char) Integer.parseInt(json.substring(i + 1, i + 5), 16); i += 4; }
            }
            s.append(c);
        }
        return null;
    }

    /** Dove vivono quei dati (nel servizio, delle preferenze). */
    interface Deposito {
        String leggi(String campo);             // null = non c'è
        void scrivi(String... campiEValori);    // tutti insieme e subito; valore null = si toglie
    }

    /** Dopo aver sostituito libro.json: la copertina, poi in un colpo solo tutto il resto con
     *  chiave e versione del testo di cui parla. Il processo può morire dopo qualunque passo. */
    static void pubblica(Deposito catalogo, File copertina, Testata libro, String capitoli, byte[] immagine) {
        try {
            if (immagine != null) {
                catalogo.scrivi("copertina", null); // di chi è il file non si sa, finché non è scritto
                if (!sostituisci(copertina, immagine, () -> catalogo.scrivi("copertina", libro.chiave)))
                    copertina.delete(); // meglio senza che con quella di un altro libro
            } else if (!libro.chiave.equals(catalogo.leggi("copertina"))) {
                catalogo.scrivi("copertina", null);
                copertina.delete();
            }
        } catch (RuntimeException e) { copertina.delete(); }
        catalogo.scrivi("chiave", libro.chiave, "versione", libro.versione, "capitoli", capitoli);
    }

    /** Quello che si può annunciare ad app spenta. */
    static final class Annuncio {
        final String chiave, versione, titolo, capitoli; // capitoli null = non si sa
        final int numPages;
        final boolean copertina;                         // copertina.img è la sua
        Annuncio(Testata f, String capitoli, boolean copertina) {
            chiave = f.chiave; versione = f.versione != null ? f.versione : "";
            titolo = f.titolo != null ? f.titolo : ""; numPages = f.numPages;
            this.capitoli = capitoli; this.copertina = copertina;
        }
    }

    /** Titolo e pagine sono quelli scritti dentro il libro; capitoli e copertina solo se il
     *  catalogo parla proprio di quel testo. vecchio = le preferenze della 18.07.33 (chiave,
     *  titolo, numPages, capitoli), che valgono solo per un file scritto da lei. null = non c'è
     *  un libro leggibile. */
    static Annuncio annuncio(Testata libro, Deposito catalogo, Deposito vecchio) {
        if (libro == null) return null;
        String capitoli = null;
        boolean copertina = false;
        String chiave = catalogo.leggi("chiave");
        if (chiave != null) {
            if (chiave.equals(libro.chiave) && libro.versione != null && libro.versione.equals(catalogo.leggi("versione"))) {
                capitoli = catalogo.leggi("capitoli");
                copertina = chiave.equals(catalogo.leggi("copertina"));
            }
        } else if (libro.versione == null) {
            String c = vecchio.leggi("chiave");
            if (libro.chiave.equals(c != null ? c : "") && libro.titolo != null && libro.titolo.equals(vecchio.leggi("titolo"))
                    && String.valueOf(libro.numPages).equals(vecchio.leggi("numPages"))) {
                capitoli = vecchio.leggi("capitoli");
                copertina = true;
            }
        }
        return new Annuncio(libro, capitoli, copertina);
    }
}
