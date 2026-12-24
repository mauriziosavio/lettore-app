package com.mauriziosavio.lettore;

/**
 * Una voce che legge ad alta voce. Chi decide COSA leggere, quando ripetere e
 * quando fermarsi è la {@link Regia}; il motore esegue e riferisce, senza prendere
 * iniziative. Così si può cambiare motore senza toccare il servizio, e provare la
 * regia su un computer qualunque con un motore finto.
 */
interface MotoreVoce {

    /** Le notizie dal motore. SEMPRE sul thread principale, mai dentro parla(). */
    interface Ascolto {
        /** Preparazione conclusa: la voce c'è (true) o il motore non si è legato (false). */
        void suPronto(boolean ok);
        /** L'audio del brano ha cominciato a uscire. */
        void suInizio(String id);
        /** La voce è arrivata al carattere "da" del brano. */
        void suParola(String id, int da);
        /** L'audio del brano è finito davvero (non solo la sintesi). */
        void suFine(String id);
        /** Il brano non si è potuto leggere; codice = TextToSpeech.ERROR_*. */
        void suErrore(String id, int codice);

        /* Le stesse notizie con l'ora in cui sono ARRIVATE (elapsedRealtime, letta sul thread
           del motore): se il thread principale è occupato le elabora tardi e tutte insieme, e
           una frase detta per intero sembrerebbe finita in un lampo. Un motore che avvisa
           già dal thread principale può usare quelle senza ora. */
        default void suInizio(String id, long quando) { suInizio(id); }
        default void suFine(String id, long quando) { suFine(id); }
    }

    void ascolta(Ascolto a);

    /** Avvia la preparazione (asincrona); innocuo se è già pronto o in corso. */
    void prepara();

    /** true quando parla() ha senso. */
    boolean pronto();

    /** true se c'è un'istanza del motore, anche non ancora pronta. */
    boolean creato();

    /** Velocità dei brani consegnati DA QUI in poi. */
    void velocita(float r);

    /** Consegna un brano; svuota = butta via quello che c'è in coda. false = rifiutato. */
    boolean parla(String testo, String id, boolean svuota);

    /** Quanto può pesare al massimo un brano con la voce in uso (vedi {@link Brani}). */
    int limite();

    /** Quante frasi vuole in mano oltre a quella che si sente. */
    default int anticipo() { return 2; }

    /** true = voce generativa: bella ma capricciosa, al primo errore si passa a una classica. */
    boolean delicata();

    /** false = il motore ha detto di non avere l'italiano. */
    boolean italiano();

    /** Mette in coda un silenzio lungo ms, con gli stessi avvisi di un brano.
     *  false = questo motore non ne è capace. */
    boolean silenzio(long ms, String id);

    /** Silenzio subito e coda vuota. */
    void ferma();

    /** Butta via l'istanza del motore: la prossima prepara() ne crea una nuova. */
    void chiudi();

    /** Applica la voce scelta dall'utente (o la predefinita), dimenticando il ripiego. */
    void applicaVoce();

    /** Passa alla migliore voce italiana classica installata sul dispositivo, diversa da quella
     *  in uso. false = non ce n'è un'altra. La scelta dell'utente resta salvata. */
    boolean ripiega();

    /** Cede la voce neurale: va bene anche la classica già in uso sul motore di sistema.
     *  A motore freddo true significa che la richiesta sarà applicata in prepara(). */
    default boolean ripiegaClassica() { return ripiega(); }
}
