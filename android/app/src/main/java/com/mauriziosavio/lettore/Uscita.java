package com.mauriziosavio.lettore;

/** Dove finiscono i campioni: un AudioTrack ({@link UscitaAudio}), nelle prove uno finto.
 *  Nessun metodo aspetta, a parte {@link #apri}. */
interface Uscita {
    /** Prepara l'uscita; innocuo se è già aperta. false = Android non la dà. */
    boolean apri(int hertz);

    /** Quanti campioni deve avere in pancia prima di cominciare a suonare. */
    int soglia();

    /** Mette in coda fino a n campioni e dice quanti ne ha presi (0 = piena, meno di 0 = guasta). */
    int scrivi(short[] pcm, int da, int n);

    /** Quanto in fretta suonare, senza cambiare il tono. Da chiamare a pancia vuota.
     *  Risponde la velocità che vale davvero: se Android rifiuta resta quella di prima, e
     *  i tempi degli avvisi vanno contati su quella. */
    float velocita(float r);

    /** Campioni usciti davvero dall'ultimo {@link #taglia}. */
    long usciti();

    /** Silenzio immediato: butta quello che era in coda e il conto riparte da zero. */
    void taglia();

    void chiudi();

    /** Su certe uscite non si ha mai un timestamp. Su quelle che lo danno, invece,
     *  perderlo per un attimo (es. cambio Bluetooth) non autorizza a saltare avanti
     *  fino alla testina. Servono due letture distinte e coerenti per ripartire. */
    final class Orologio {
        private long usciti, ritardo, perso = -1, prima = -1, istante;
        private long ultimaTestina, mossa;
        private boolean affidabile;

        long leggi(long testina, long stima, long data, long adesso, int hz) {
            if (testina != ultimaTestina) { ultimaTestina = testina; mossa = adesso; }
            if (stima >= 0 && stima <= testina && stima > testina - hz) {
                if (perso < 0 || prima >= 0 && data > istante && stima >= prima) {
                    affidabile = true;
                    perso = prima = -1;
                    ritardo = testina - stima;
                    return usciti = Math.max(usciti, stima);
                }
                prima = stima;
                istante = data;
            } else {
                prima = -1;
                if (!affidabile) return usciti = Math.max(usciti, testina);
                if (perso < 0) perso = adesso;
            }
            /* Se la nuova uscita non dà più tempi, dopo un secondo usiamo la
               testina tenendo conto dell'ultimo ritardo. Mai fermi per sempre. */
            if (adesso - perso >= 1_000_000_000L) {
                /* Anche la coda deve finire, se la testina si ferma dopo l'ultima parola. */
                if (adesso - mossa >= 1_000_000_000L) ritardo = 0;
                usciti = Math.max(usciti, testina - ritardo);
            }
            return usciti;
        }
    }
}
