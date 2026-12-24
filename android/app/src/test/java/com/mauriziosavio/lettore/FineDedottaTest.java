package com.mauriziosavio.lettore;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.function.Predicate;

/** «Finita troppo in fretta» vale anche quando la fine non la dice il motore e la si deduce dal
 *  brano dopo; e le frasi vere cortissime, alle velocità alte, non si ripetono. */
public class FineDedottaTest extends BancoDiProva {

    /** Gli avvisi che il motore si perde per strada: "I"/"F" + id. */
    private void perdi(Predicate<String> quali) {
        final MotoreVoce.Ascolto vero = motore.ascolto;
        motore.ascolto = new MotoreVoce.Ascolto() {
            @Override public void suPronto(boolean ok) { vero.suPronto(ok); }
            @Override public void suInizio(String id) { if (!quali.test("I" + id)) vero.suInizio(id); }
            @Override public void suParola(String id, int da) { vero.suParola(id, da); }
            @Override public void suFine(String id) { if (!quali.test("F" + id)) vero.suFine(id); }
            @Override public void suErrore(String id, int c) { vero.suErrore(id, c); }
        };
    }

    private void leggi(List<String> f, float rate) {
        int[] p = new int[f.size()];
        Arrays.fill(p, PAUSA);
        regia.carica(f, p, 0, rate);
        regia.avviaNuovo();
    }

    /** La prima consegna di «No.» dura 3 ms e la sua fine si perde: il silenzio parte subito. */
    private void primoNoPerso() {
        int[] volte = {0};
        motore.msCarattere = t -> t.equals("No.") && volte[0] == 0 ? 1 : MotoreFinto.MS_CARATTERE;
        motore.copione = t -> t.equals("No.") && volte[0]++ == 0
            ? MotoreFinto.Sorte.SENZA_FINE : MotoreFinto.Sorte.NORMALE;
    }

    @Test public void finePersaESilenzioDopo4ms_laFraseSiRipete() {
        primoNoPerso();
        leggi(Arrays.asList("No.", "Sì!"), 1f);
        orologio.avanza(60_000);
        assertEquals(Arrays.asList("No.", "No.", "Sì!"), motore.testiSentiti());
        assertEquals(1, casa.libriFiniti);
    }

    @Test public void seIlSilenzioNonDiceQuandoCominciaLoSiSottrae() {
        primoNoPerso();
        perdi(e -> e.startsWith("Is"));
        leggi(Arrays.asList("No.", "Sì!"), 1f);
        orologio.avanza(60_000);
        assertEquals(2, Collections.frequency(motore.testiSentiti(), "No."));
        assertEquals(1, casa.libriFiniti);
    }

    @Test public void unMotoreCheFaSempreCosiSiFermaSullaFraseSenzaFinireIlLibro() {
        motore.msCarattere = t -> 1;
        motore.copione = t -> MotoreFinto.Sorte.SENZA_FINE;
        leggi(Arrays.asList("No.", "Sì!"), 1f);
        orologio.avanza(5 * 60_000);
        assertFalse(regia.suona());
        assertEquals(0, regia.pos());
        assertEquals(0, casa.libriFiniti);
        assertEquals(1, casa.quanti("errore:muto"));
    }

    @Test public void valeAnchePerUnPezzoDiFraseSpezzata() {
        String lunga = String.join(" ", Collections.nCopies(40, "parola")) + ".";
        String primo = lunga.substring(0, Brani.fine(lunga, 0, 150));
        motore.generativa = true; // pezzi da 150 caratteri
        int[] volte = {0};
        motore.msCarattere = t -> t.equals(primo) && volte[0] == 0 ? 0 : MotoreFinto.MS_CARATTERE;
        motore.copione = t -> t.equals(primo) && volte[0]++ == 0
            ? MotoreFinto.Sorte.SENZA_FINE : MotoreFinto.Sorte.NORMALE;
        leggi(Arrays.asList(lunga, "Fine."), 1f);
        orologio.avanza(5 * 60_000);
        assertEquals(2, Collections.frequency(motore.testiSentiti(), primo));
        assertEquals(1, casa.libriFiniti);
    }

    @Test public void unaCortissimaVeraConLaFinePersaNonSiRipete() {
        motore.msCarattere = t -> t.length() <= 3 ? 25 : MotoreFinto.MS_CARATTERE; // 75 ms
        perdi(e -> e.matches("Fu\\d+-0-0"));
        leggi(Arrays.asList("No.", "Sì!"), 1f);
        orologio.avanza(60_000);
        assertEquals(Arrays.asList("No.", "Sì!"), motore.testiSentiti());
    }

    @Test public void persoAncheLInizioDopo_laParolaNonLaFaSembrareIstantanea() {
        motore.diceParole = true;
        perdi(e -> e.matches("Fu\\d+-0-0") || e.matches("Iu\\d+-1-0"));
        regia.carica(Arrays.asList("Una frase di lunghezza normale.", "E quella dopo."), new int[2], 0, 1f);
        regia.avviaNuovo(); // senza silenzi: l'unico segno che la prima è finita è la parola dopo
        orologio.avanza(60_000);
        assertEquals(Arrays.asList("Una frase di lunghezza normale.", "E quella dopo."), motore.testiSentiti());
    }

    /* ---- le soglie, dalle due parti ---- */

    private static final List<String> CORTE =
        Arrays.asList("No.", "Sì!", "Oh.", "«No!»", "Va bene.", "No.", "Sì!", "Oh.", "E…", "— No. —");

    /** Un motore sano che a questa velocità dice le cortissime in circa ms millisecondi. */
    private void vere(float rate, long ms, boolean conInizio) {
        monta();
        motore.diceInizio = conInizio;
        motore.msCarattere = t -> (long) Math.ceil(ms * rate / Math.min(3, t.length()));
        leggi(CORTE, rate);
        orologio.avanza(120_000);
        String dove = rate + "×, " + ms + " ms, inizio " + conInizio;
        assertEquals(dove, CORTE, motore.testiSentiti());
        assertEquals(dove, 0, casa.quanti("errore"));
        assertEquals(dove, 0, casa.quanti("voceko"));
        assertEquals(dove, 1, casa.libriFiniti);
    }

    @Test public void cortissimeVereAUnoESettantacinqueMaiRipetute() {
        for (boolean inizio : new boolean[]{true, false}) {
            vere(1.75f, 75, inizio);
            vere(1.75f, 45, inizio);
            vere(1.75f, 32, inizio);
            vere(1f, 75, inizio);
            vere(0.8f, 90, inizio);
        }
    }

    /** true = «No.» durata ms è stata presa per un finto successo e ridetta. */
    private boolean ridetta(float rate, long ms) {
        monta();
        int[] volte = {0};
        motore.msCarattere = t -> t.equals("No.") && volte[0]++ == 0
            ? (long) Math.ceil(ms * rate / 3) : MotoreFinto.MS_CARATTERE;
        leggi(Arrays.asList("No.", "Fine."), rate);
        orologio.avanza(60_000);
        assertEquals(1, casa.libriFiniti);
        List<String> sentiti = new ArrayList<>(motore.testiSentiti());
        return Collections.frequency(sentiti, "No.") == 2;
    }

    @Test public void sottoLaSogliaSiRidiceSopraNo() {
        assertTrue(ridetta(1f, 40));      // soglia 50 ms
        assertFalse(ridetta(1f, 55));
        assertTrue(ridetta(1.75f, 24));   // soglia 29 ms
        assertFalse(ridetta(1.75f, 33));
        assertTrue(ridetta(3f, 12));      // pavimento 20 ms
        assertFalse(ridetta(3f, 24));
    }

    @Test public void unaVoceMutaSulleCortissimeSiFermaComunque() {
        motore.copione = t -> MotoreFinto.Sorte.MUTA; // "fatto" dopo 5 ms
        leggi(CORTE, 1.75f);
        orologio.avanza(5 * 60_000);
        assertFalse(regia.suona());
        assertEquals(0, regia.pos());
        assertEquals(1, casa.quanti("errore:muto"));
    }
}
