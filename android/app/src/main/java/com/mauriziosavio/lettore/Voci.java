package com.mauriziosavio.lettore;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

/** Quale voce usare e come chiamarla: regole senza Android, sulle caratteristiche
 *  dichiarate dal motore. */
final class Voci {
    private Voci() { }

    static final String MOTORE_GOOGLE = "com.google.android.tts";
    /** Senza questo parametro il motore di Google, se la voce generativa non è disponibile,
     *  ne usa un'altra senza dirlo: noi vogliamo l'errore, per ripiegare a modo nostro. */
    static final String SENZA_RIPIEGO_NASCOSTO = "com.google.android.tts:DisableVoiceSelectionFallback";
    static final int LIMITE_GENERATIVE = 150;  // circa 11 secondi di parlato per brano
    static final int LIMITE_CLASSICHE = 3900;  // Android ne accetta 4000

    /** Quanto può pesare un brano generativo alla velocità chiesta. Il tetto di 11,8 secondi è del
     *  modello, che parla sempre a 1× (la velocità si applica dopo, all'audio già fatto): più
     *  veloci non se ne guadagna. Più lenti si accorcia lo stesso, così il brano sta sotto il
     *  tetto anche se un giorno contasse l'audio che esce. */
    static int limiteGenerative(float velocita) {
        return Math.round(LIMITE_GENERATIVE * Math.min(1f, Marcatori.ritmo(velocita)));
    }

    /** Quello che ci serve sapere di android.speech.tts.Voice. */
    static final class Voce {
        final String nome, lingua;
        final int qualita, latenza;      // scale di android.speech.tts.Voice (100-500)
        final boolean rete, daScaricare, generativa;

        Voce(String nome, String lingua, int qualita, int latenza, boolean rete, boolean daScaricare,
             String motore) {
            this.nome = nome;
            this.lingua = lingua;
            this.qualita = qualita;
            this.latenza = latenza;
            this.rete = rete;
            this.daScaricare = daScaricare;
            this.generativa = MOTORE_GOOGLE.equals(motore) && !stella(nome).isEmpty();
        }

        boolean italiana() { return "it".equals(lingua) || "ita".equals(lingua); }
        /** Legge anche in galleria: installata e senza bisogno di internet. */
        boolean sulDispositivo() { return !rete && !daScaricare; }
    }

    /** "05" per "it-it-x-star05-local", "" se non è una voce generativa di Google. */
    private static String stella(String nome) {
        return nome != null && nome.matches("[a-zA-Z]{2,3}-[a-zA-Z]{2,3}-x-star\\d\\d-local")
            ? nome.substring(nome.length() - 8, nome.length() - 6) : "";
    }

    /** La voce per chi non ha mai scelto: una generativa installata, se no la migliore sul
     *  dispositivo. Mai una voce in rete: manderebbe il libro a un server, e in galleria
     *  tace. A pari merito resta quella del motore: nessuno si trova la voce cambiata. */
    static Voce predefinita(List<Voce> tutte, String delMotore) {
        Voce m = null;
        for (Voce v : tutte)
            if (v.italiana() && v.sulDispositivo() && (m == null || migliore(v, m, delMotore))) m = v;
        return m;
    }

    private static boolean migliore(Voce a, Voce b, String delMotore) {
        if (a.generativa != b.generativa) return a.generativa;
        if (!a.generativa && a.qualita != b.qualita) return a.qualita > b.qualita;
        if (a.nome.equals(delMotore) || b.nome.equals(delMotore)) return a.nome.equals(delMotore);
        if (!a.generativa && a.latenza != b.latenza) return a.latenza < b.latenza;
        return a.nome.compareTo(b.nome) < 0;
    }

    /** La riserva quando la voce in uso non parla: la migliore CLASSICA sul dispositivo,
     *  diversa da quella (null = nessuna). */
    static Voce ripiego(List<Voce> tutte, String esclusa) {
        return ripiego(tutte, esclusa, v -> true);
    }

    /** La prima che il motore accetta, provandole dalla migliore: che sia in elenco non vuol
     *  dire che si lasci impostare, e fermarsi al primo rifiuto lasciava la voce generativa
     *  appena ceduta. null = finite. */
    static Voce ripiego(List<Voce> tutte, String esclusa, Predicate<Voce> accetta) {
        List<Voce> altre = new ArrayList<>();
        for (Voce v : tutte) if (!v.generativa && !v.nome.equals(esclusa)) altre.add(v);
        while (true) {
            Voce v = predefinita(altre, null);
            if (v == null || accetta.test(v)) return v;
            altre.remove(v);
        }
    }

    /** Una riga dell'elenco che vede l'utente. */
    static final class Riga {
        final Voce voce;
        final String etichetta;
        final boolean predefinita;
        Riga(Voce v, String e, boolean p) { voce = v; etichetta = e; predefinita = p; }
    }

    /** Le voci italiane da mostrare: generative, sul dispositivo, in rete. Quelle da
     *  scaricare solo se richieste: sceglierne una oggi darebbe un errore. */
    static List<Riga> elenco(List<Voce> tutte, String delMotore, boolean ancheDaScaricare) {
        List<Voce> it = new ArrayList<>();
        for (Voce v : tutte) if (v.italiana() && (ancheDaScaricare || !v.daScaricare)) it.add(v);
        it.sort((a, b) -> {
            if (gruppo(a) != gruppo(b)) return gruppo(a) - gruppo(b);
            return a.nome.compareTo(b.nome);
        });
        Voce pre = predefinita(tutte, delMotore);
        List<Riga> righe = new ArrayList<>();
        int n = 0;
        for (Voce v : it) {
            String e = v.generativa ? descrizione(stella(v.nome)) : "Voce " + (++n);
            if (v.rete) e += " (con internet)";
            if (v.daScaricare) e += " (da scaricare)";
            if (v == pre) e += " — predefinita"; // il JS cerca questa parola
            righe.add(new Riga(v, e, v == pre));
        }
        return righe;
    }

    private static int gruppo(Voce v) {
        return (v.daScaricare ? 3 : 0) + (v.generativa ? 0 : v.rete ? 2 : 1);
    }

    /** "Donna, tono medio" per "it-it-x-star02-local". */
    static String descrizioneDi(String nome) { return descrizione(stella(nome)); }

    static boolean nomeGenerativa(String nome) { return !stella(nome).isEmpty(); }

    /** Dalla documentazione di Google (ML Kit GenAI Text to Speech). */
    private static String descrizione(String stella) {
        switch (stella) {
            case "02": return "Donna, tono medio";
            case "04": return "Uomo, tono medio-alto";
            case "05": return "Uomo, tono basso";
            case "08": return "Donna, tono basso";
            case "11": return "Uomo, voce giovane";
            case "12": return "Donna, tono medio-alto";
            case "13": return "Uomo, tono medio";
            case "16": return "Donna, tono medio-basso";
            default: return "Voce generativa " + stella;
        }
    }
}
