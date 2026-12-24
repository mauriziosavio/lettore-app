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

    /** stats() somma la sessione ancora aperta: la copia può già comprenderla. */
    static long unisciSecondi(long salvati, long copia, long inCorso) {
        return Math.max(salvati, Math.max(0, copia) - inCorso);
    }

    /** Solo per il ponte che restituisce ancora void. L'avvio accettato manda subito la
     *  prima notizia (senza percentuale), anche se la pagina si è chiusa. Un progresso
     *  non è un nuovo avvio e non riapre un annullamento già chiesto. */
    static final class Scaricamento {
        private int avvii;
        private boolean annullabile;

        synchronized void notizia(String stato, String motivo, boolean progresso) {
            if (!"inscaricamento".equals(stato) || "preparo".equals(motivo)) annullabile = false;
            else if (!progresso) { avvii++; annullabile = true; }
        }

        // Con il ponte aggiornato i riferimenti ai metodi boolean usano direttamente l'esito.
        boolean esegui(boolean annulla, java.util.function.BooleanSupplier comando) {
            return comando.getAsBoolean();
        }

        boolean esegui(boolean annulla, Runnable comando) {
            synchronized (this) {
                if (!annulla) {
                    int prima = avvii;
                    comando.run();
                    return avvii != prima;
                }
                if (!annullabile) return false;
                annullabile = false;
            }
            comando.run(); // chiudere la connessione può aspettare chi sta leggendo
            return true;
        }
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

        /** Al play la pagina può rimandare i minuti rimasti, anche con una frazione
         *  di secondo persa da getPos. Se la scadenza coincide, conserva la scelta
         *  originale. I minuti interi del selettore sono sempre una nuova scelta. */
        Timer richiesta(long ms, long ora) {
            if (ms > 0 && ms < durata && ms % 60_000 != 0 && fine > ora
                    && Math.abs(resto(ora) - ms) <= 1_000) return this;
            return fra(ms, ora);
        }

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
