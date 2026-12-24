package com.mauriziosavio.lettore;

/** Piccole decisioni del servizio che non hanno bisogno di Android (e quindi si provano). */
final class Regole {
    private Regole() { }

    enum Salto { APPLICA, SOLO_VELOCITA, SOLO_SEGNALIBRO, RIFIUTA }

    /**
     * Cosa fare di un salta() arrivato dal JS. Nel servizio può esserci un libro diverso
     * da quello aperto nell'app (fatto partire da Android Auto o dalla notifica): un
     * comando per un altro libro, o che non dice per quale, non deve spostarlo né
     * toccarne il segnalibro. Con RIFIUTA il JS riceve {ok:false} e manda play().
     * Fa eccezione la sola velocità (a < 0, niente leggi): è di chi ascolta, vale per
     * qualunque libro e non ne sposta nessuno.
     */
    static Salto salto(String richiesta, String nelServizio, boolean haLibro, boolean leggi,
                       int a, float rate) {
        String r = richiesta != null ? richiesta : "", s = nelServizio != null ? nelServizio : "";
        if (a < 0 && !leggi && rate > 0) return Salto.SOLO_VELOCITA;
        if (haLibro) return r.equals(s) ? Salto.APPLICA : Salto.RIFIUTA;
        /* senza libro in memoria non si può leggere (sarebbe un "in lettura" muto) */
        return leggi || r.isEmpty() ? Salto.RIFIUTA : Salto.SOLO_SEGNALIBRO;
    }

    /**
     * Prima frase della pagina pg (pagine cresce con le frasi: ricerca binaria), -1 se la
     * pagina non esiste: chi ha chiesto "pagina 900" di un libro di 300 è stato capito
     * male, e finire sull'ultima frase gli farebbe perdere il segno. Le pagine finali
     * senza testo portano all'inizio dell'ultima pagina che ne ha.
     */
    static int frasePerPagina(int[] pagine, int numPages, int pg) {
        if (pagine == null || pagine.length == 0 || pg <= 0) return -1;
        int ultima = pagine[pagine.length - 1];
        if (pg > Math.max(ultima, numPages)) return -1;
        pg = Math.min(pg, ultima);
        int lo = 0, hi = pagine.length - 1;
        while (lo < hi) {
            int m = (lo + hi) >>> 1;
            if (pagine[m] >= pg) hi = m; else lo = m + 1;
        }
        return lo;
    }

    /** A freddo comanda la velocità salvata a ogni cambio; quella scritta nel file del
     *  libro è solo quella dell'ultimo play. */
    static float velocita(float salvata, float nelLibro) {
        return salvata > 0 ? salvata : nelLibro > 0 ? nelLibro : 1f;
    }

    /**
     * Segnalibro di un libro ricaricato dal disco. Preferenze e file si scrivono in momenti
     * diversi: se il processo è caduto in mezzo possono parlare di due libri, e la posizione
     * dell'uno non vale per l'altro. Allora vale il segnalibro di quel libro (0 = mai letto).
     */
    static int posizioneAFreddo(String chiaveFile, String chiavePrefs, int posPrefs, int posDelLibro) {
        return Math.max(0, chiaveFile.equals(chiavePrefs) ? posPrefs : posDelLibro);
    }

    /** ▶ su un libro finito, fermo sull'ultima frase, vuol dire "da capo". */
    static int daDove(int richiesta, boolean stessoLibro, boolean finito, int pos) {
        return stessoLibro && finito && richiesta == pos ? 0 : richiesta;
    }

    /** Il libro appena consegnato è proprio quello finito, fermo dov'era finito, e la frase non
     *  l'ha scelta un salto arrivato dopo il play? Solo allora, e solo se lo si vuole ascoltare,
     *  si ricomincia (vedi {@link Regia#consegna}). */
    static boolean finitoLi(int richiesta, boolean stessoLibro, boolean finito, int pos, boolean sceltaApposta) {
        return !sceltaApposta && stessoLibro && finito && richiesta == pos;
    }

    /** Una voce già scelta o già in uso non fa ricominciare la frase: all'apertura l'app
     *  rimanda ogni volta la sua. */
    static boolean voceDaCambiare(String nuova, String salvata, String inUso) {
        return !nuova.equals(salvata) && !nuova.equals(inUso);
    }

    /** Il JS può mandare solo "riprendi" se il servizio ha già in mano proprio quel testo:
     *  stesso libro e stessa versione (pronunce personalizzate comprese). */
    static boolean giaInMano(String chiave, String versione, String chiaveQui, String versioneQui) {
        return chiave != null && versione != null && !chiave.isEmpty() && !versione.isEmpty()
            && chiave.equals(chiaveQui) && versione.equals(versioneQui);
    }

    enum Attesa { NORMALE, TIENI, BASTA }

    /**
     * In attesa che l'audio torni libero (telefonata) da ms millisecondi: che fare. Android 16
     * toglie dal primo piano un lettore fermo da 10 minuti (MediaSessionRecord
     * USER_TEMPORARILY_ENGAGED, poi ActiveServices.notifyInactiveMediaForegroundService): il
     * processo si può congelare, e a telefonata finita la lettura non ripartirebbe. Conta solo
     * lo stato della sessione: da un po' prima dei 10 minuti si dichiara "in caricamento", che
     * vale come attivo ed è vero, si riparte da soli. Dopo due ore non si aspetta più.
     */
    static Attesa attesa(long ms) {
        return ms >= 2 * 60 * 60_000L ? Attesa.BASTA : ms >= ATTESA_PASSO ? Attesa.TIENI : Attesa.NORMALE;
    }
    static final long ATTESA_PASSO = 5 * 60_000L;

    /** Lo stesso timer prima e dopo la nascita del servizio. La scadenza è sull'orologio
     *  monotono: il tempo di avvio si scala dal resto, mai dalla durata da riproporre. */
    static final class Timer {
        static final Timer SPENTO = new Timer(0, 0, false);
        static final Timer CAPITOLO = new Timer(0, 0, true);
        final long fine, durata;
        final boolean capitolo;

        private Timer(long fine, long durata, boolean capitolo) {
            this.fine = fine;
            this.durata = durata;
            this.capitolo = capitolo;
        }

        static Timer fra(long ms, long ora) {
            return ms > 0 && ms <= Long.MAX_VALUE - ora ? new Timer(ora + ms, ms, false) : SPENTO;
        }

        /** di > 0: la pagina rimette in pari un timer che sta già andando: ms = quello che
         *  resta, di = i minuti scelti allora, che restano la proposta. Senza di è una scelta
         *  nuova. Non lo si indovina dai numeri: 35 minuti possono essere il resto di 45 o
         *  una scelta appena fatta. */
        static Timer richiesta(long ms, long di, long ora) {
            Timer t = fra(ms, ora);
            return di > 0 && t != SPENTO ? new Timer(t.fine, di, false) : t;
        }

        /** Cosa resta da conservare se il servizio muore senza che nessuno l'abbia disdetto
         *  (Android Auto che sfoglia e si scollega): tutto, tranne un tempo già passato. */
        Timer daTenere(long ora) { return scaduto(ora) ? SPENTO : this; }

        long resto(long ora) { return Math.max(0, fine - ora); }
        boolean scaduto(long ora) { return fine > 0 && fine <= ora; }
        double minuti() { return durata / 60_000.0; }

        /** Dopo una ricreazione vale solo uno spegnimento recente, anche se è cambiata l'ora. */
        static boolean recente(long quando, long ora) {
            return quando > 0 && ora >= quando && ora - quando < 15 * 60_000L;
        }
    }

    private static final long PAUSA_LUNGA = 10 * 60_000;

    /** Ripresa morbida: dopo più di dieci minuti fermi su pos si riparte dalla frase prima, per
     *  ritrovare il filo; mai oltre l'inizio del capoverso (e un titolo è un capoverso a sé).
     *  capoversi = prima frase di ognuno, in ordine; null = non si sa, non si torna indietro. */
    static int ripresa(int pos, long fermoMs, int[] capoversi) {
        return fermoMs > PAUSA_LUNGA && pos > 0 && capoversi != null
            && java.util.Arrays.binarySearch(capoversi, pos) < 0 ? pos - 1 : pos;
    }

    /** Con la frase i finisce un capitolo? inizi = prima frase di ogni capitolo, in ordine.
     *  Due titoli di fila («Parte prima», «Capitolo 1») si leggono insieme. Dopo il titolo
     *  basta una frase di testo perché sia un capitolo, anche brevissimo. */
    static boolean fineCapitolo(int[] inizi, int i) {
        int k = java.util.Arrays.binarySearch(inizi, i + 1);
        return k >= 0 && i + 1 - (k > 0 ? inizi[k - 1] : 0) >= 2;
    }

    /** fini = ultima frase di ogni capitolo, calcolata dalla pagina, che sa quali sono titoli,
     *  sottotitoli e frontespizio (-1 = non è un capitolo). Se c'è, comanda lei; le pagine
     *  vecchie non la mandano e vale la regola qui sopra. */
    static boolean fineCapitolo(int[] inizi, int[] fini, int i) {
        boolean dette = false;
        if (fini != null) for (int f : fini) {
            if (f == i) return true;
            dette |= f >= 0;
        }
        return !dette && fineCapitolo(inizi, i);
    }

    /** fermate = le frasi dopo cui fermarsi, calcolate dalla pagina (compresa la prosa prima del
     *  capitolo 1, che qui sotto non si riconoscerebbe): se ci sono, non conta altro. */
    static boolean fineCapitolo(int[] inizi, int[] fini, int[] fermate, int i) {
        if (fermate == null) return fineCapitolo(inizi, fini, i);
        for (int f : fermate) if (f == i) return true;
        return false;
    }

    /** La frase finisce con un segno che chiude, o con una pausa lunga (un titolo): non è un
     *  pezzo di un periodo spezzato perché troppo lungo. */
    static boolean chiudePeriodo(String frase, int pausa) {
        if (pausa >= 500) return true;
        int k = frase.length() - 1;
        while (k >= 0 && (Character.isWhitespace(frase.charAt(k)) || "»”\"’')]—–-".indexOf(frase.charAt(k)) >= 0)) k--;
        return k >= 0 && ".!?…;:".indexOf(frase.charAt(k)) >= 0;
    }

    /** Impronta del contenuto: un libro già sul disco non si riscrive a ogni ▶. */
    static long impronta(java.util.List<String> frasi, int[] pagine, int[] pause, java.util.List<String> capT,
                         int[] capI, int[] capP, byte[] copertina, String... altro) {
        long h = 17;
        if (frasi != null) for (String f : frasi) h = h * 1_000_003 + f.hashCode();
        for (int[] v : new int[][]{pagine, pause, capI, capP}) h = h * 1_000_003 + java.util.Arrays.hashCode(v);
        h = h * 1_000_003 + (capT != null ? capT.hashCode() : 0);
        h = h * 1_000_003 + java.util.Arrays.hashCode(copertina);
        for (String a : altro) h = h * 1_000_003 + (a != null ? a.hashCode() : 0);
        return h == 0 ? 1 : h; // 0 = niente di scritto
    }

    /** I confini arrivati col timer valgono solo per il libro a cui appartengono. Senza sapere di
     *  chi sono non si usano: fermarsi nel punto sbagliato è peggio che fidarsi di quelli in mano. */
    static boolean confiniSuoi(String di, String atteso) {
        return di != null && !di.isEmpty() && di.equals(atteso);
    }

    /* ---- le voci dell'elenco di Android Auto ---- */

    /** Di quale libro, e di quale testo, parla un elenco: le sue frasi e pagine valgono solo lì. */
    static String firma(String chiave, String versione) {
        return Integer.toHexString((chiave + '\0' + versione).hashCode());
    }

    /** La scelta fatta in un elenco: {tipo ("cap"|"pag"), firma, numero} dell'id "tipo:firma:numero". */
    static final class Scelta {
        final int frase, pagina;  // -1 e 0 = nessuna destinazione
        final String firma;       // null = non viene da un elenco
        Scelta(int frase, int pagina, String firma) { this.frase = frase; this.pagina = pagina; this.firma = firma; }

        static Scelta di(String mediaId) {
            try {
                String[] p = mediaId.split(":");
                if (p.length == 3 && (p[0].equals("cap") || p[0].equals("pag"))) {
                    int n = Integer.parseInt(p[2]);
                    boolean cap = p[0].equals("cap");
                    return new Scelta(cap ? n : -1, cap ? 0 : n, p[1]);
                }
            } catch (Throwable ignored) { }
            return new Scelta(-1, 0, null); // "riprendi", o l'id senza firma di un elenco di prima
        }

        /** La destinazione vale per il libro che si leggerà? Se no, si riprende dal segnalibro. */
        boolean vale(String chiave, String versione) { return firma == null || firma.equals(Regole.firma(chiave, versione)); }
    }

    /** Chi può sfogliare il catalogo e comandare la lettura: auto, sistema, assistente,
     *  orologio e Bluetooth. Titolo, capitoli e posizione non sono affari delle altre app. */
    static boolean clienteAmmesso(String pacchetto) {
        if (pacchetto == null) return false;
        switch (pacchetto) {
            case "com.mauriziosavio.lettore":
            case "android":
            case "com.android.systemui":
            case "com.android.bluetooth":
            case "com.google.android.bluetooth":
            case "com.google.android.projection.gearhead":       // Android Auto (e il simulatore DHU)
            case "com.google.android.googlequicksearchbox":      // Assistente
            case "com.google.android.carassistant":
            case "com.google.android.apps.bard":                 // Gemini
            case "com.google.android.wearable.app":
            case "com.google.android.apps.wear.companion":
                return true;
            default:
                return false;
        }
    }
}
