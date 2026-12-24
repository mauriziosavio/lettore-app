package com.mauriziosavio.lettore;

import java.io.File;
import java.io.FileOutputStream;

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
}
