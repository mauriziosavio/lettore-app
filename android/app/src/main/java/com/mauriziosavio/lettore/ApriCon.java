package com.mauriziosavio.lettore;

import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;

import androidx.core.content.IntentCompat;

import com.getcapacitor.JSObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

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

    interface Smetti { boolean subito(); }
    static final class TroppoGrande extends IOException {
        private static final long serialVersionUID = 1;
    }

    private static final class Arrivo {
        final int id;
        String stato = "copio", motivo = "", nome = "", tipo = "";
        long size = 0;
        File file;
        Arrivo(int id) { this.id = id; }
    }

    private static final ExecutorService COPISTA = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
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
        final Arrivo a;
        synchronized (ApriCon.class) { ora = a = new Arrivo(++ultimo); }
        /* un file sul telefono è pronto in un attimo: si dice «sto ricevendo» solo se tarda */
        MAIN.postDelayed(() -> { if (attuale(a) && "copio".equals(a.stato)) dillo(a); }, 600);
        COPISTA.execute(() -> {
            if (!attuale(a)) return;
            svuota(app);
            String motivo = prendi(app, da, tipo, a);
            if (!attuale(a)) { butta(a); return; }
            synchronized (ApriCon.class) {
                a.motivo = motivo;
                a.stato = motivo.isEmpty() ? "pronto" : "errore";
            }
            if (!motivo.isEmpty()) butta(a);
            dillo(a);
        });
    }

    /** Copia il file. "" = fatto, altrimenti il motivo da dire all'utente. */
    private static String prendi(Context c, Uri u, String tipo, Arrivo a) {
        if (u == null) return "niente";
        String schema = u.getScheme();
        boolean file = ContentResolver.SCHEME_FILE.equals(schema);
        if (!file && !ContentResolver.SCHEME_CONTENT.equals(schema)) return "niente";
        File dir = new File(c.getCacheDir(), CARTELLA);
        try {
            ContentResolver cr = c.getContentResolver();
            /* nessuno deve farci aprire i NOSTRI file privati spacciandoli per suoi */
            if (file ? nostro(c, u.getPath()) : (c.getPackageName() + ".fileprovider").equals(u.getAuthority()))
                return "permesso";
            String nome = u.getLastPathSegment(), mime = tipo;
            long size = -1;
            if (!file) {
                try (Cursor q = cr.query(u, new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE},
                        null, null, null)) {
                    if (q != null && q.moveToFirst()) {
                        int kn = q.getColumnIndex(OpenableColumns.DISPLAY_NAME), ks = q.getColumnIndex(OpenableColumns.SIZE);
                        if (kn >= 0 && !q.isNull(kn)) nome = q.getString(kn);
                        if (ks >= 0 && !q.isNull(ks)) size = q.getLong(ks);
                    }
                } catch (SecurityException e) { throw e;
                } catch (RuntimeException ignored) { } // c'è chi non risponde a questa domanda: il file si legge lo stesso
                String t = cr.getType(u);
                if (mime == null || mime.contains("*")) mime = t;
            }
            a.nome = NomeFile.pulito(nome);
            if (size > MASSIMO) return "grande";
            if (!dir.isDirectory() && !dir.mkdirs()) return "spazio";
            if (dir.getUsableSpace() < Math.max(0, size) + MARGINE) return "spazio";
            a.file = new File(dir, String.valueOf(a.id));
            try (InputStream in = file ? new FileInputStream(new File(String.valueOf(u.getPath()))) : cr.openInputStream(u);
                 OutputStream out = new FileOutputStream(a.file)) {
                if (in == null) return "lettura";
                a.size = copia(in, out, MASSIMO, () -> !attuale(a));
            }
            if (a.size == 0) return "vuoto";
            a.tipo = mime != null ? mime : "";
            a.nome = NomeFile.completo(nome, mime, a.file);
            return "";
        } catch (TroppoGrande e) {
            return "grande";
        } catch (SecurityException e) {
            return "permesso";
        } catch (FileNotFoundException e) {
            return String.valueOf(e.getMessage()).contains("EACCES") ? "permesso" : "sparito";
        } catch (Throwable t) { // IOException, e tutto quello che può combinare l'altra app
            return dir.getUsableSpace() < MARGINE / 2 ? "spazio" : "lettura";
        }
    }

    private static boolean nostro(Context c, String percorso) throws IOException {
        if (percorso == null) return true;
        String p = new File(percorso).getCanonicalPath();
        File casa = c.getFilesDir().getParentFile();
        return casa != null && p.startsWith(casa.getCanonicalPath() + File.separator);
    }

    /** Copia a pezzi; restituisce i byte copiati. Si ferma se diventano troppi (non tutti dicono
     *  prima quanto è grande un file) o se nel frattempo non serve più. */
    static long copia(InputStream in, OutputStream out, long massimo, Smetti smetti) throws IOException {
        byte[] b = new byte[64 * 1024];
        long tot = 0;
        for (int n; (n = in.read(b)) >= 0; ) {
            if (smetti.subito()) throw new IOException("non serve più");
            tot += n;
            if (tot > massimo) throw new TroppoGrande();
            out.write(b, 0, n);
        }
        return tot;
    }

    private static synchronized boolean attuale(Arrivo a) { return ora == a; }

    private static void butta(Arrivo a) {
        try { if (a.file != null) a.file.delete(); } catch (Throwable ignored) { }
    }

    private static void svuota(Context c) {
        try {
            File[] l = new File(c.getCacheDir(), CARTELLA).listFiles();
            if (l != null) for (File f : l) f.delete();
        } catch (Throwable ignored) { }
    }

    /** All'avvio: copie rimaste da un'altra volta (app chiusa sul più bello). */
    static void pulisci(Context c) {
        final Context app = c.getApplicationContext();
        COPISTA.execute(() -> {
            synchronized (ApriCon.class) { if (ora != null) return; }
            svuota(app);
        });
    }

    /** La pagina ha preso il file (o ha detto il motivo): non serve più. */
    static void ricevuto(int id) {
        final Arrivo a;
        synchronized (ApriCon.class) {
            if (ora == null || ora.id != id) return;
            a = ora;
            ora = null;
        }
        COPISTA.execute(() -> butta(a));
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

    private static void dillo(Arrivo a) {
        JSObject o;
        synchronized (ApriCon.class) { o = descrivi(a); }
        o.put("azione", "file");
        LetturaServicePlugin.emitVoce(o);
    }
}
