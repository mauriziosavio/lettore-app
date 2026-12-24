package com.mauriziosavio.lettore;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Le voci generative di Google viste dall'utente: quali ci sono, a che punto sono, e lo
 * scaricamento dall'inizio alla fine. Senza una riga di Android, quindi si prova.
 *
 * Una voce è «pronta» solo quando il motore che LEGGE (TextToSpeech) la elenca come
 * installata: che lo dica ML Kit non basta. Ogni attesa ha un limite.
 */
final class VociNaturali {
    static final String PRONTA = "pronta", SCARICABILE = "scaricabile", INSCARICAMENTO = "inscaricamento", NO = "no";

    /** Una riga dell'elenco, e anche la notizia che la aggiorna. */
    static final class Riga {
        final String id, stato, motivo;
        final int percento;          // -1 = non si sa
        final long scaricati;
        final boolean scelta;        // solo a fine scaricamento: da ora si legge con questa
        Riga(String id, String stato, String motivo, int percento, long scaricati, boolean scelta) {
            this.id = id; this.stato = stato; this.motivo = motivo;
            this.percento = percento; this.scaricati = scaricati; this.scelta = scelta;
        }
        Riga(String id, String stato, String motivo) { this(id, stato, motivo, -1, 0, false); }
    }

    static final class Quadro {
        final String motivo;         // "" = ci sono
        final List<Riga> righe;
        Quadro(String motivo, List<Riga> righe) { this.motivo = motivo; this.righe = righe; }
    }

    /** Un unico lucchetto per i due scaricamenti e la scelta manuale. Le domande
     *  lente al motore restano fuori: si ricontrolla solo al momento di salvare. */
    interface Scelta {
        String scelta();
        void scegli(String nome);
        default Object lucchettoScelta() { return this; }

        default boolean scegliSeLibera(String nome) {
            synchronized (lucchettoScelta()) {
                if (!scelta().isEmpty()) return false;
                scegli(nome);
                return nome.equals(scelta());
            }
        }
    }

    /** Quello che serve dal telefono. */
    interface Casa extends Scelta {
        /** Le voci del motore, chieste a un'istanza NUOVA; aspetta. Vuoto = non risponde. */
        List<Voci.Voce> motore();
        /** Il motore vocale predefinito del telefono è quello di Google. */
        boolean motoreGoogle();
        long spazioLibero();
        void notizia(Riga r);
        long adesso();
        void dormi(long ms) throws InterruptedException;
    }

    /* tempi in millisecondi; le prove li accorciano */
    long rispostaMax = 20_000;       // una domanda a ML Kit
    long passo = 500;                // ogni quanto si guarda se è stato annullato
    long silenzioMax = 90_000;       // uno scaricamento che non avanza
    long attesaMax = 20 * 60_000;    // uno scaricamento rimandato dal sistema
    long rimandoMax = 2 * 60_000;    // ... che non risulta nemmeno cominciato
    static final long SPAZIO_MINIMO = 300L << 20;
    private static final long[] COMPARSA = {0, 1500, 2500, 4000, 6000, 8000}; // la voce nuova può tardare

    private final ServizioVoci servizio; // null = Android troppo vecchio
    private final Casa casa;
    private final ExecutorService fili;
    private final Map<String, Scarico> attivi = new ConcurrentHashMap<>();
    private volatile String guasto = "";

    private static final class Scarico {
        final String id;
        volatile boolean annullato = false;
        volatile Riga ultima;
        volatile long mosso;         // ultimo segno di vita
        Scarico(String id) { this.id = id; ultima = new Riga(id, INSCARICAMENTO, ""); }
    }
    private static final class Annullato extends Exception { }

    VociNaturali(ServizioVoci s, Casa c, ExecutorService fili) { servizio = s; casa = c; this.fili = fili; }

    /* ---- com'è adesso ---- */

    /** Aspetta le risposte: mai sul thread principale. */
    Quadro quadro() {
        if (servizio == null) return new Quadro("android", new ArrayList<>()); // non si disturba nemmeno il motore
        List<Voci.Voce> motore = casa.motore();
        Map<String, Riga> righe = new TreeMap<>();
        String motivo = "";
        try {
            List<ServizioVoci.Voce> offerte = entro(servizio::voci);
            if (offerte.isEmpty()) motivo = perche(entro(servizio::perche));
            for (ServizioVoci.Voce o : offerte) righe.put(o.nome, riga(o, motore));
        } catch (Throwable t) {
            annota(t);
            motivo = "riprova";
        }
        /* il motore ha l'ultima parola: se le elenca installate si usano, qualunque cosa dica ML Kit */
        for (Voci.Voce v : motore)
            if (v.generativa && v.italiana() && v.sulDispositivo()) righe.put(v.nome, new Riga(v.nome, PRONTA, ""));
        boolean mostra = false;
        for (Riga r : righe.values()) {
            if (r.stato.equals(NO) && !r.motivo.equals("nonvisibile") && !r.motivo.equals("altromotore")) {
                if (motivo.isEmpty()) motivo = r.motivo;
            } else mostra = true;
        }
        return new Quadro(mostra ? "" : motivo.isEmpty() ? "riprova" : motivo, new ArrayList<>(righe.values()));
    }

    private Riga riga(ServizioVoci.Voce o, List<Voci.Voce> motore) {
        Scarico s = attivi.get(o.nome);
        if (s != null) return s.ultima;
        switch (o.stato) {
            case ServizioVoci.PRONTA: return new Riga(o.nome, NO, motore.isEmpty() ? "riprova" : invisibile());
            case ServizioVoci.INSCARICAMENTO: return new Riga(o.nome, INSCARICAMENTO, "");
            case ServizioVoci.SCARICABILE: return new Riga(o.nome, SCARICABILE, "");
            default: return new Riga(o.nome, NO, perche(o.perche));
        }
    }

    private String invisibile() { return casa.motoreGoogle() ? "nonvisibile" : "altromotore"; }

    static String perche(int codice) {
        switch (codice) {
            case ServizioVoci.ANDROID_VECCHIO: return "android";
            case ServizioVoci.TELEFONO: return "telefono";
            case ServizioVoci.LINGUA: return "lingua";
            case ServizioVoci.GOOGLE_MANCA:
            case ServizioVoci.GOOGLE_VECCHIO: return "aggiorna";
            case ServizioVoci.VOCE_RITIRATA: return "ritirata";
            default: return "riprova";
        }
    }

    private static boolean installata(String id, List<Voci.Voce> motore) {
        for (Voci.Voce v : motore) if (v.nome.equalsIgnoreCase(id) && v.sulDispositivo()) return true;
        return false;
    }

    /* ---- scaricamento ---- */

    /** Comincia (o continua: due tocchi valgono uno); le notizie arrivano a {@link Casa#notizia}
     *  e l'ultima dice sempre com'è finita. */
    void scarica(String id) {
        if (servizio == null) { casa.notizia(new Riga(id, NO, "android")); return; }
        Scarico s = new Scarico(id);
        if (attivi.putIfAbsent(id, s) != null) return;
        casa.notizia(s.ultima);
        fili.execute(() -> {
            Riga fine;
            try {
                fine = porta(s);
            } catch (Annullato a) {
                fine = dopoAnnullo(id);
            } catch (Throwable t) {
                annota(t);
                fine = new Riga(id, SCARICABILE, "scaricamento");
            }
            attivi.remove(id);
            casa.notizia(fine);
        });
    }

    void annulla(String id) {
        Scarico s = attivi.get(id);
        if (s != null) s.annullato = true;
    }

    private Riga porta(Scarico s) throws Exception {
        String[] detto = new String[1];
        boolean fermo = !finito(s, detto);
        String e = fermo ? "fermo" : esito(detto[0]);
        switch (e) {
            case "": return verifica(s);
            case "fermo":
            case "programmato": return aspetta(s, fermo ? "rete" : "programmato");
            case "ritirata": return new Riga(s.id, NO, "ritirata");
            case "rete": return new Riga(s.id, SCARICABILE, "rete");
            default: // Google non dice mai «spazio finito»: si guarda qui
                return new Riga(s.id, SCARICABILE,
                    e.equals("spazio") || casa.spazioLibero() < SPAZIO_MINIMO ? "spazio" : "scaricamento");
        }
    }

    /** Dalle parole di ML Kit (null = completato). «Scheduled» arriva come un errore ma non lo
     *  è: il sistema l'ha messo in coda e lo farà quando vuole. */
    static String esito(String detto) {
        if (detto == null) return "";
        String d = detto.toLowerCase(java.util.Locale.ROOT);
        if (d.contains("scheduled")) return "programmato";
        if (d.contains("no_internet")) return "rete";
        if (d.contains("codice 501") || d.contains("disk")) return "spazio";
        if (d.contains("non più offerta") || d.contains("model_unavailable")) return "ritirata";
        return "altro";
    }

    /** false = non dà segni di vita da troppo tempo. */
    private boolean finito(Scarico s, String[] detto) throws Exception {
        s.mosso = casa.adesso();
        Future<String> f = fili.submit(() -> servizio.scarica(s.id, (n, totali) -> avanza(s, n, totali)));
        try {
            while (true) {
                try {
                    detto[0] = f.get(passo, TimeUnit.MILLISECONDS);
                    return true;
                } catch (TimeoutException ancora) {
                    if (s.annullato) throw new Annullato();
                    if (casa.adesso() - s.mosso > silenzioMax) return false;
                } catch (ExecutionException e) {
                    annota(e.getCause());
                    detto[0] = String.valueOf(e.getCause());
                    return true;
                }
            }
        } finally {
            f.cancel(true);
        }
    }

    private void avanza(Scarico s, long n, long totali) {
        if (s.annullato || attivi.get(s.id) != s) return;
        Riga p = s.ultima;
        if (n > p.scaricati) s.mosso = casa.adesso();
        int perc = totali > 0 ? (int) Math.max(0, Math.min(100, n * 100 / totali)) : -1;
        if (perc == p.percento && (perc >= 0 || n - p.scaricati < 1 << 20)) return; // il ponte non va intasato
        annuncia(s, new Riga(s.id, INSCARICAMENTO, "", perc, n, false));
    }

    private void annuncia(Scarico s, Riga r) { s.ultima = r; casa.notizia(r); }

    private void dormi(Scarico s, long ms) throws Exception {
        for (long fatto = 0; fatto < ms; fatto += 500) {
            if (s.annullato) throw new Annullato();
            casa.dormi(Math.min(500, ms - fatto));
        }
        if (s.annullato) throw new Annullato();
    }

    /** Il sistema scarica quando vuole lui (Wi-Fi, ricarica): si controlla ogni tanto. */
    private Riga aspetta(Scarico s, String resa) throws Exception {
        annuncia(s, new Riga(s.id, INSCARICAMENTO, "programmato", s.ultima.percento, s.ultima.scaricati, false));
        long inizio = casa.adesso(), vivo = inizio;
        while (casa.adesso() - inizio < attesaMax && casa.adesso() - vivo < rimandoMax) {
            dormi(s, 5000);
            int st;
            try { st = entro(() -> servizio.stato(s.id)); } catch (Exception e) { annota(e); continue; }
            if (st == ServizioVoci.PRONTA) return verifica(s);
            if (st == ServizioVoci.INSCARICAMENTO) vivo = casa.adesso();
        }
        return new Riga(s.id, SCARICABILE, resa);
    }

    /** I file ci sono: si aspetta che anche il motore se ne accorga, poi si sceglie la voce,
     *  ma solo per chi non ne aveva mai scelta una. */
    private Riga verifica(Scarico s) throws Exception {
        annuncia(s, new Riga(s.id, INSCARICAMENTO, "preparo", 100, s.ultima.scaricati, false));
        for (long attesa : COMPARSA) {
            dormi(s, attesa);
            if (!installata(s.id, casa.motore())) continue;
            boolean scelta = casa.scegliSeLibera(s.id);
            return new Riga(s.id, PRONTA, "", 100, s.ultima.scaricati, scelta);
        }
        return new Riga(s.id, NO, invisibile());
    }

    /** Annullare può non bastare: se l'ha già preso in mano il sistema, lo si dice. */
    private Riga dopoAnnullo(String id) {
        try {
            if (entro(() -> servizio.stato(id)) == ServizioVoci.INSCARICAMENTO) return new Riga(id, INSCARICAMENTO, "sistema");
            if (installata(id, casa.motore())) return new Riga(id, PRONTA, "");
        } catch (Throwable t) { annota(t); }
        return new Riga(id, SCARICABILE, "");
    }

    /* ---- attrezzi ---- */

    private <T> T entro(Callable<T> c) throws Exception {
        Future<T> f = fili.submit(c);
        try {
            return f.get(rispostaMax, TimeUnit.MILLISECONDS);
        } catch (ExecutionException e) {
            Throwable t = e.getCause();
            throw t instanceof Exception ? (Exception) t : new Exception(t); // anche LinkageError: libreria alpha
        } catch (CancellationException e) {
            throw new Exception(e);
        } finally {
            f.cancel(true);
        }
    }

    private void annota(Throwable t) { guasto = String.valueOf(t); }

    /** L'ultimo guasto, per «Copia dettagli» ("" = nessuno). */
    String guasto() { return guasto; }
}
