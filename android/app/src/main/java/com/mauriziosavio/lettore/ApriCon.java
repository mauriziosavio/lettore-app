package com.mauriziosavio.lettore;

import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.res.AssetFileDescriptor;
import android.database.Cursor;
import android.net.Uri;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.provider.OpenableColumns;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;

import androidx.core.content.IntentCompat;

import com.getcapacitor.JSObject;

import java.io.Closeable;
import java.io.EOFException;
import java.io.File;
import java.io.FileDescriptor;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.concurrent.ExecutorService;

/**
 * «Apri con» e «Condividi»: un libro che arriva da File, Gmail, WhatsApp, Drive.
 * Il permesso di leggerlo dura poco, e un libro intero non può passare dal ponte col
 * WebView: si copia subito nella memoria provvisoria e alla pagina si dice solo dove sta
 * (se lo legge da sé con fetch). Quando l'ha preso, la copia si butta.
 *
 * Uno alla volta: ne arriva un altro, il primo si lascia perdere. La pagina lo sa con
 * l'evento {azione:"file"}, o chiedendolo quando si apre (fileInArrivo).
 */
final class ApriCon {
    private ApriCon() { }

    static final long MASSIMO = 200L * 1024 * 1024;
    private static final long MARGINE = 30L * 1024 * 1024; // spazio da lasciare al telefono
    private static final String CARTELLA = "aperti";

    private static final long ATTESA = 90_000; // senza nemmeno un byte nuovo
    private static final ExecutorService COPISTI = NomeFile.copisti("apri-libro");
    private static final ExecutorService CHIUSURE = NomeFile.copisti("chiudi-libro");
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private static final class Arrivo {
        final int id;
        final File file;
        final CancellationSignal segnale = new CancellationSignal();
        volatile Closeable fonte;
        volatile long progresso = SystemClock.elapsedRealtime();
        volatile String nome = "", tipo = "";
        volatile long size = 0;
        String stato = "copio", motivo = "";

        Arrivo(int id, File dir) {
            this.id = id;
            file = new File(dir, String.valueOf(id));
        }

        void annulla() {
            MAIN.removeCallbacksAndMessages(this);
            // Né close né cancel (una chiamata all'altra app) sul thread dell'interfaccia.
            try {
                CHIUSURE.execute(() -> {
                    butta(this);
                    try { Closeable in = fonte; if (in != null) in.close(); } catch (Throwable ignored) { }
                    try { segnale.cancel(); } catch (Throwable ignored) { }
                });
            } catch (Throwable ignored) { butta(this); }
        }
    }

    private static Arrivo ora;      // protetto dal lock della classe, come ultimo
    private static int ultimo = 0;

    /** L'intent con cui l'app è stata aperta o richiamata. Riguarda un file? Allora se ne occupa,
     *  e lo svuota: l'Activity lo ritrova tale e quale ogni volta che viene ricreata. */
    static void accogli(Context c, Intent i) {
        if (i == null) return;
        String az = i.getAction();
        boolean vedi = Intent.ACTION_VIEW.equals(az);
        if (!vedi && !Intent.ACTION_SEND.equals(az)) return;
        if ((i.getFlags() & Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) return; // riaperta dalle recenti
        Uri u = vedi ? i.getData() : IntentCompat.getParcelableExtra(i, Intent.EXTRA_STREAM, Uri.class);
        if (u == null && i.getClipData() != null && i.getClipData().getItemCount() > 0)
            u = i.getClipData().getItemAt(0).getUri();
        final String tipo = i.getType();
        i.setAction(Intent.ACTION_MAIN);
        i.setDataAndType(null, null);
        i.setClipData(null);
        i.removeExtra(Intent.EXTRA_STREAM);

        final Context app = c.getApplicationContext();
        final Uri da = u;
        final Arrivo a, prima;
        synchronized (ApriCon.class) {
            prima = ora;
            ora = a = new Arrivo(++ultimo, new File(app.getCacheDir(), CARTELLA));
        }
        if (prima != null) prima.annulla();
        // L'arrivo come gettone permette di togliere entrambe le sveglie anche su Android 7.
        long adesso = SystemClock.uptimeMillis();
        MAIN.postAtTime(() -> dillo(a, true), a, adesso + 600);
        MAIN.postAtTime(() -> controlla(a), a, adesso + ATTESA);
        try {
            COPISTI.execute(() -> {
                if (!attuale(a)) return;
                String motivo = prendi(app, da, tipo, a);
                if (!concludi(a, motivo)) butta(a);
            });
        } catch (Throwable t) { concludi(a, "lettura"); } // tutti i fili occupati: mai in attesa infinita
    }

    private static void controlla(Arrivo a) {
        if (!attuale(a)) return;
        long resto = ATTESA - (SystemClock.elapsedRealtime() - a.progresso);
        if (resto > 0) MAIN.postAtTime(() -> controlla(a), a, SystemClock.uptimeMillis() + resto);
        else if (concludi(a, "lettura")) a.annulla();
    }

    private static boolean concludi(Arrivo a, String motivo) {
        synchronized (ApriCon.class) {
            if (!attuale(a)) return false;
            a.motivo = motivo;
            a.stato = motivo.isEmpty() ? "pronto" : "errore";
        }
        MAIN.removeCallbacksAndMessages(a);
        if (!motivo.isEmpty()) butta(a);
        dillo(a, false);
        return true;
    }

    /** Copia il file. "" = fatto, altrimenti il motivo da dire all'utente. */
    private static String prendi(Context c, Uri u, String tipo, Arrivo a) {
        if (u == null) return "niente";
        String schema = u.getScheme();
        boolean file = ContentResolver.SCHEME_FILE.equals(schema);
        if (!file && !ContentResolver.SCHEME_CONTENT.equals(schema)) return "niente";
        File dir = a.file.getParentFile();
        try {
            ContentResolver cr = c.getContentResolver();
            String autorita = u.getAuthority();
            if (file) {
                if (autorita != null && !autorita.isEmpty() || !u.toString().startsWith("file:///")) return "permesso";
            } else {
                if (autorita == null || autorita.isEmpty()) return "niente";
                // Android può anteporre l'utente, ad esempio 0@nome.del.provider.
                if ((c.getPackageName() + ".fileprovider").equals(autorita.substring(autorita.lastIndexOf('@') + 1)))
                    return "permesso";
            }
            String nome = u.getLastPathSegment(), mime = tipo;
            long size = -1;
            if (!file) {
                try (Cursor q = cr.query(u, new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE},
                        null, null, null, a.segnale)) {
                    if (q != null && q.moveToFirst()) {
                        int kn = q.getColumnIndex(OpenableColumns.DISPLAY_NAME), ks = q.getColumnIndex(OpenableColumns.SIZE);
                        if (kn >= 0 && !q.isNull(kn)) nome = q.getString(kn);
                        if (ks >= 0 && !q.isNull(ks)) size = q.getLong(ks);
                    }
                } catch (SecurityException e) { throw e;
                } catch (RuntimeException ignored) { } // c'è chi non risponde a questa domanda: il file si legge lo stesso
                if (!attuale(a)) return "lettura";
                if (mime == null || mime.contains("*")) mime = cr.getType(u);
            }
            a.nome = NomeFile.pulito(nome);
            if (size > MASSIMO) return "grande";
            if (!attuale(a)) return "lettura";
            if (!dir.isDirectory() && !dir.mkdirs() && !dir.isDirectory()) return "spazio";
            try (AssetFileDescriptor fd = file ? apriFile(c, u.getPath())
                    : cr.openAssetFileDescriptor(u, "r", a.segnale)) {
                if (fd == null) return "lettura";
                a.fonte = fd; // anche creare lo stream può attendere l'altra app
                if (!attuale(a)) return "lettura";
                long attesi = Math.max(size, fd.getLength());
                if (attesi > MASSIMO) return "grande";
                if (dir.getUsableSpace() < Math.max(0, attesi) + MARGINE) return "spazio";
                try (InputStream in = fd.createInputStream(); OutputStream out = new FileOutputStream(a.file)) {
                    a.fonte = in;
                    a.size = NomeFile.copia(in, out, MASSIMO, attesi, () -> {
                        a.progresso = SystemClock.elapsedRealtime();
                        return !attuale(a);
                    });
                }
            } finally { a.fonte = null; }
            if (a.size == 0) return "vuoto";
            a.tipo = mime != null ? mime : "";
            a.nome = NomeFile.completo(nome, mime, a.file);
            return "";
        } catch (NomeFile.TroppoGrande e) {
            return "grande";
        } catch (EOFException e) {
            return "lettura";
        } catch (ErrnoException e) {
            return e.errno == OsConstants.ENOENT ? "sparito" : "permesso";
        } catch (SecurityException e) {
            return "permesso";
        } catch (FileNotFoundException e) {
            return String.valueOf(e.getMessage()).contains("EACCES") ? "permesso" : "sparito";
        } catch (Throwable t) { // IOException, e tutto quello che può combinare l'altra app
            return dir.getUsableSpace() < MARGINE / 2 ? "spazio" : "lettura";
        }
    }

    /** Si legge dallo stesso descrittore che si controlla. Un collegamento sostituito
     *  dopo l'apertura non può far leggere un altro file. O_NONBLOCK evita l'attesa
     *  di uno scrittore prima ancora di scoprire che il file è una FIFO. */
    private static AssetFileDescriptor apriFile(Context c, String percorso) throws IOException, ErrnoException {
        if (percorso == null || !percorso.startsWith("/") || percorso.indexOf(0) >= 0)
            throw new SecurityException();
        FileDescriptor fd = Os.open(percorso, OsConstants.O_RDONLY | OsConstants.O_NONBLOCK, 0);
        try {
            StructStat aperto = Os.fstat(fd);
            if (!OsConstants.S_ISREG(aperto.st_mode)) throw new SecurityException();
            String canonico = new File(percorso).getCanonicalPath();
            StructStat nome = Os.lstat(canonico);
            if (!OsConstants.S_ISREG(nome.st_mode) || nome.st_dev != aperto.st_dev || nome.st_ino != aperto.st_ino)
                throw new SecurityException();
            String casa = c.getDataDir().getCanonicalPath();
            String dispositivo = c.createDeviceProtectedStorageContext().getDataDir().getCanonicalPath();
            try (ParcelFileDescriptor p = ParcelFileDescriptor.dup(fd)) {
                String reale = Os.readlink("/proc/self/fd/" + p.getFd());
                if (NomeFile.privato(reale, c.getPackageName(), casa, dispositivo)
                        || NomeFile.privato(canonico, c.getPackageName(), casa, dispositivo))
                    throw new SecurityException();
                return new AssetFileDescriptor(p.dup(), 0, AssetFileDescriptor.UNKNOWN_LENGTH);
            }
        } finally { Os.close(fd); }
    }

    private static synchronized boolean attuale(Arrivo a) { return ora == a && "copio".equals(a.stato); }

    static synchronized boolean vale(int id, String stato) {
        return ora != null && ora.id == id && ora.stato.equals(stato);
    }

    private static void butta(Arrivo a) {
        try { a.file.delete(); } catch (Throwable ignored) { }
    }

    /** All'avvio: copie rimaste da un'altra volta (app chiusa sul più bello). Non
     *  cancellare la copia nuova se nel frattempo è già arrivato un altro intent. */
    static void pulisci(Context c) {
        final File dir = new File(c.getCacheDir(), CARTELLA);
        try {
            CHIUSURE.execute(() -> {
                try {
                    File[] l = dir.listFiles();
                    if (l != null) for (File f : l) synchronized (ApriCon.class) {
                        if (ora == null || !f.equals(ora.file)) f.delete();
                    }
                } catch (Throwable ignored) { }
            });
        } catch (Throwable ignored) { }
    }

    /** La pagina ha preso il file (o ha detto il motivo): non serve più. */
    static void ricevuto(int id) {
        final Arrivo a;
        synchronized (ApriCon.class) {
            if (ora == null || ora.id != id) return;
            a = ora;
            ora = null;
        }
        a.annulla();
    }

    /** {id, stato:"copio"|"pronto"|"errore", nome, tipo, size, percorso, motivo}; id 0 = niente. */
    static synchronized JSObject stato() { return descrivi(ora); }

    private static JSObject descrivi(Arrivo a) {
        JSObject o = new JSObject();
        o.put("id", a != null ? a.id : 0);
        o.put("stato", a != null ? a.stato : "nessuno");
        if (a == null) return o;
        o.put("nome", a.nome);
        o.put("tipo", a.tipo);
        o.put("size", a.size);
        if (!a.motivo.isEmpty()) o.put("motivo", a.motivo);
        if ("pronto".equals(a.stato)) o.put("percorso", a.file.getAbsolutePath());
        return o;
    }

    private static void dillo(Arrivo a, boolean inCorso) {
        JSObject o;
        synchronized (ApriCon.class) {
            if (ora != a || inCorso != "copio".equals(a.stato)) return;
            o = descrivi(a);
        }
        o.put("azione", "file");
        LetturaServicePlugin.emitVoce(o);
    }
}
