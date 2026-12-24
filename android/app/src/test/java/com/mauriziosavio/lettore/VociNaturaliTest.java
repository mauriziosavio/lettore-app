package com.mauriziosavio.lettore;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/** Elenco e scaricamento con un ML Kit finto; i fili sono veri, il tempo delle attese no. */
public class VociNaturaliTest {
    private static final String S02 = "it-it-x-star02-local", S05 = "it-it-x-star05-local", ITB = "it-it-x-itb-local";

    private interface Copione { String scarica(ServizioVoci.Avanzamento a) throws Exception; }

    private static final class MlKit implements ServizioVoci {
        final List<Voce> offerte = Collections.synchronizedList(new ArrayList<>());
        volatile RuntimeException guasto;
        volatile Error guastoGrave;
        volatile int perche = TELEFONO;
        volatile Copione copione = a -> null;
        final List<Integer> stati = Collections.synchronizedList(new ArrayList<>()); // l'ultimo resta
        volatile int scarichi = 0;
        @Override public List<Voce> voci() {
            if (guasto != null) throw guasto;
            if (guastoGrave != null) throw guastoGrave;
            return new ArrayList<>(offerte);
        }
        @Override public int perche() { return perche; }
        @Override public int stato(String n) { return stati.size() > 1 ? stati.remove(0) : stati.get(0); }
        @Override public String scarica(String n, Avanzamento a) throws Exception { scarichi++; return copione.scarica(a); }
        @Override public String grezzo() { return ""; }
    }

    private static final class Telefono implements VociNaturali.Casa {
        final List<Voci.Voce> voci = new ArrayList<>();
        int compareDopo = 0;               // quante volte il motore non vede ancora la voce nuova
        String nuova = null;
        boolean google = true, tempoFinto = true;
        volatile String scelta = "";
        long libero = 10L << 30, ora = 0;
        final List<VociNaturali.Riga> notizie = new ArrayList<>();
        CountDownLatch finita = new CountDownLatch(1);
        @Override public synchronized List<Voci.Voce> motore() {
            List<Voci.Voce> l = new ArrayList<>(voci);
            if (nuova != null && compareDopo-- <= 0) l.add(voce(nuova, false));
            return l;
        }
        @Override public boolean motoreGoogle() { return google; }
        @Override public String scelta() { return scelta; }
        @Override public void scegli(String n) {
            assertTrue("anche Google salva sotto il lucchetto comune", Thread.holdsLock(lucchettoScelta()));
            scelta = n;
        }
        @Override public long spazioLibero() { return libero; }
        @Override public synchronized void notizia(VociNaturali.Riga r) {
            notizie.add(r);
            if (!r.stato.equals("inscaricamento") || r.motivo.equals("sistema")) finita.countDown();
        }
        @Override public synchronized long adesso() { return tempoFinto ? ora : System.nanoTime() / 1_000_000; }
        @Override public synchronized void dormi(long ms) { ora += ms; }
        synchronized String storia() {
            StringBuilder b = new StringBuilder();
            for (VociNaturali.Riga r : notizie) b.append(r.stato.charAt(0)).append(r.percento).append(r.motivo).append(' ');
            return b.toString().trim();
        }
        synchronized VociNaturali.Riga ultima() { return notizie.get(notizie.size() - 1); }
    }

    private static Voci.Voce voce(String nome, boolean manca) {
        return new Voci.Voce(nome, "it", 400, 200, false, manca, Voci.MOTORE_GOOGLE);
    }

    private ExecutorService fili;
    private MlKit kit;
    private Telefono tel;
    private VociNaturali v;

    @Before public void monta() {
        fili = Executors.newCachedThreadPool();
        kit = new MlKit();
        tel = new Telefono();
        tel.voci.add(voce(ITB, false));
        v = new VociNaturali(kit, tel, fili);
        v.passo = 5;
    }
    @After public void smonta() { fili.shutdownNow(); }

    private void offri(String nome, int stato) { kit.offerte.add(new ServizioVoci.Voce(nome, stato, 0)); }

    private VociNaturali.Riga scarica(String id) throws Exception {
        v.scarica(id);
        assertTrue("deve finire: " + tel.storia(), tel.finita.await(10, TimeUnit.SECONDS));
        return tel.ultima();
    }

    private String righe(VociNaturali.Quadro q) {
        StringBuilder b = new StringBuilder(q.motivo + "|");
        for (VociNaturali.Riga r : q.righe) b.append(r.id.substring(12, 14)).append(r.stato).append(r.motivo).append(' ');
        return b.toString().trim();
    }

    @Test public void ogniStatoDiMlKitDiventaUnaRiga() {
        offri(S05, ServizioVoci.SCARICABILE);
        offri(S02, ServizioVoci.PRONTA);
        offri("it-it-x-star08-local", ServizioVoci.INSCARICAMENTO);
        kit.offerte.add(new ServizioVoci.Voce("it-it-x-star11-local", ServizioVoci.NO, ServizioVoci.VOCE_RITIRATA));
        tel.voci.add(voce(S02, false));
        assertEquals("|02pronta 05scaricabile 08inscaricamento 11noritirata", righe(v.quadro()));
    }

    @Test public void prontaPerMlKitMaNonPerIlMotoreSiDice() {
        offri(S02, ServizioVoci.PRONTA);
        assertEquals("|02nononvisibile", righe(v.quadro()));
        tel.voci.add(voce(S02, true)); // elencata, ma da scaricare
        assertEquals("|02nononvisibile", righe(v.quadro()));
        tel.google = false;
        assertEquals("|02noaltromotore", righe(v.quadro()));
        tel.voci.clear();
        assertEquals("il motore non risponde affatto", "riprova|02noriprova", righe(v.quadro()));
    }

    @Test public void iMotiviDiChiNonLeHa() {
        String[] attesi = {"riprova", "riprova", "riprova", "android", "telefono", "lingua", "aggiorna", "aggiorna", "ritirata", "riprova"};
        for (int k = 0; k < attesi.length; k++) {
            kit.perche = k;
            assertEquals(attesi[k] + "|", righe(v.quadro()));
        }
        kit.offerte.add(new ServizioVoci.Voce(S02, ServizioVoci.NO, ServizioVoci.GOOGLE_VECCHIO));
        assertEquals("aggiorna|02noaggiorna", righe(v.quadro()));
    }

    @Test public void seMlKitSiRompeRestaQuelloCheIlMotoreHa() {
        kit.guasto = new IllegalStateException("alpha");
        assertEquals("riprova|", righe(v.quadro()));
        kit.guasto = null;
        kit.guastoGrave = new NoSuchMethodError("$default");
        tel.voci.add(voce(S05, false));
        assertEquals("|05pronta", righe(v.quadro()));
        assertTrue(v.guasto().contains("$default"));
    }

    @Test public void senzaAndroid11NonSiTocca() {
        VociNaturali vecchio = new VociNaturali(null, tel, fili);
        assertEquals("android|", righe(vecchio.quadro()));
        vecchio.scarica(S02);
        assertEquals("n-1android", tel.storia());
    }

    @Test public void scaricaESceglieChiNonAvevaScelto() throws Exception {
        tel.nuova = S02;
        kit.copione = a -> { a.passo(0, 200); a.passo(1, 200); a.passo(100, 200); a.passo(100, 200); a.passo(200, 200); return null; };
        VociNaturali.Riga r = scarica(S02);
        assertEquals("i-1 i0 i50 i100 i100preparo p100", tel.storia());
        assertTrue(r.scelta);
        assertEquals(S02, tel.scelta);
    }

    @Test public void laVoceSceltaDallUtenteNonSiCambia() throws Exception {
        tel.nuova = S02;
        tel.scelta = ITB;
        assertFalse(scarica(S02).scelta);
        assertEquals(ITB, tel.scelta);
    }

    @Test public void ilMotoreSeNeAccorgeDopo() throws Exception {
        tel.nuova = S02;
        tel.compareDopo = 4;
        assertEquals("pronta", scarica(S02).stato);
        assertTrue(tel.ora >= 8000);
    }

    @Test public void seNonCompareMaiSiDiceENonSiSceglie() throws Exception {
        VociNaturali.Riga r = scarica(S02);
        assertEquals("nononvisibile", r.stato + r.motivo);
        assertEquals("", tel.scelta);
        assertTrue("attesa limitata", tel.ora <= 25_000);
    }

    @Test public void gliErroriDiGoogle() throws Exception {
        String[][] casi = {
            {"codice 8: Model download failed with reason: END_REASON_NO_INTERNET_CONNECTION", "scaricabilerete"},
            {"codice 8: Model download failed with reason: END_REASON_DOWNLOAD_ERROR", "scaricabilescaricamento"},
            {"codice 8: Model download failed with reason: END_REASON_MODEL_UNAVAILABLE", "noritirata"},
            {"codice 501: null", "scaricabilespazio"},
            {"finito senza dire com'è andata", "scaricabilescaricamento"}};
        for (String[] c : casi) {
            tel.finita = new CountDownLatch(1);
            kit.copione = a -> c[0];
            VociNaturali.Riga r = scarica(S02);
            assertEquals(c[1], r.stato + r.motivo);
        }
        tel.finita = new CountDownLatch(1);
        tel.libero = 10 << 20;
        kit.copione = a -> { throw new java.io.IOException("rotto"); };
        assertEquals("spazio", scarica(S02).motivo);
        assertEquals("", tel.scelta);
    }

    /** "Scheduled" arriva come errore: è solo rimandato. */
    @Test public void rimandatoDalSistemaPoiArriva() throws Exception {
        kit.copione = a -> "codice 8: Model download is scheduled";
        Collections.addAll(kit.stati, 1, 1, 2, 2, 3);
        tel.nuova = S02;
        assertEquals("pronta", scarica(S02).stato);
        assertEquals("i-1 i-1programmato i100preparo p100", tel.storia());
    }

    @Test public void rimandatoPerSempreSiLasciaPerdere() throws Exception {
        kit.copione = a -> "codice 8: Model download is scheduled";
        kit.stati.add(ServizioVoci.SCARICABILE);
        VociNaturali.Riga r = scarica(S02);
        assertEquals("scaricabileprogrammato", r.stato + r.motivo);
        assertTrue(tel.ora < 3 * 60_000);
        tel.finita = new CountDownLatch(1);
        kit.stati.set(0, ServizioVoci.INSCARICAMENTO);
        assertEquals("programmato", scarica(S02).motivo);
        assertTrue("anche uno che dice sempre «in corso» finisce", tel.ora < 25 * 60_000);
    }

    @Test public void fermoSenzaNotizieDiventaRete() throws Exception {
        tel.tempoFinto = false;
        v.silenzioMax = 40;
        v.rimandoMax = 30;
        CountDownLatch interrotto = new CountDownLatch(1);
        kit.copione = a -> { a.passo(5, 100); try { Thread.sleep(20_000); } catch (InterruptedException e) { interrotto.countDown(); throw e; } return null; };
        kit.stati.add(ServizioVoci.SCARICABILE);
        VociNaturali.Riga r = scarica(S02);
        assertEquals("scaricabilerete", r.stato + r.motivo);
        assertTrue("la richiesta a Google si chiude", interrotto.await(5, TimeUnit.SECONDS));
    }

    @Test public void annullare() throws Exception {
        for (int stato : new int[]{ServizioVoci.SCARICABILE, ServizioVoci.INSCARICAMENTO}) {
            tel.finita = new CountDownLatch(1);
            CountDownLatch partito = new CountDownLatch(1);
            kit.stati.clear();
            kit.stati.add(stato);
            kit.copione = a -> { partito.countDown(); Thread.sleep(20_000); return null; };
            v.scarica(S02);
            assertTrue(partito.await(5, TimeUnit.SECONDS));
            v.annulla(S02);
            assertTrue(tel.finita.await(5, TimeUnit.SECONDS));
            assertEquals(stato == 1 ? "scaricabile" : "inscaricamentosistema", tel.ultima().stato + tel.ultima().motivo);
        }
        v.annulla("mai cominciata");
    }

    @Test public void dueTocchiUnoScaricamentoEIntantoSiVede() throws Exception {
        CountDownLatch via = new CountDownLatch(1), partito = new CountDownLatch(1);
        kit.copione = a -> { a.passo(30, 100); partito.countDown(); via.await(); return null; };
        tel.nuova = S02;
        tel.compareDopo = 1;
        offri(S02, ServizioVoci.SCARICABILE);
        v.scarica(S02);
        v.scarica(S02);
        assertTrue(partito.await(5, TimeUnit.SECONDS));
        VociNaturali.Riga r = v.quadro().righe.get(0);
        assertEquals("inscaricamento30", r.stato + r.percento);
        via.countDown();
        assertTrue(tel.finita.await(5, TimeUnit.SECONDS));
        assertEquals(1, kit.scarichi);
    }

    /** Chi sceglie a mano usa lo stesso lucchetto: non può infilarsi tra il «è libera?» e il salvataggio. */
    @Test public void traIlControlloEIlSalvataggioNonSiInfilaNessuno() throws Exception {
        Object porta = new Object();
        String[] scelta = {""};
        Thread aMano = new Thread(() -> { synchronized (porta) { scelta[0] = "a-mano"; } });
        VociNaturali.Scelta s = new VociNaturali.Scelta() {
            @Override public Object lucchettoScelta() { return porta; }
            @Override public String scelta() {
                String vista = scelta[0];
                if (aMano.getState() == Thread.State.NEW) {
                    aMano.start();
                    while (aMano.getState() != Thread.State.BLOCKED && aMano.getState() != Thread.State.TERMINATED) Thread.yield();
                }
                return vista;
            }
            @Override public void scegli(String n) { scelta[0] = n; }
        };
        s.scegliSeLibera(S02);
        aMano.join(5000);
        assertEquals("a-mano", scelta[0]);
    }

    @Test public void unaDomandaSenzaRispostaHaUnLimite() {
        v.rispostaMax = 30;
        VociNaturali lento = new VociNaturali(new ServizioVoci() {
            @Override public List<Voce> voci() throws Exception { Thread.sleep(20_000); return null; }
            @Override public int perche() { return 0; }
            @Override public int stato(String n) { return 0; }
            @Override public String scarica(String n, Avanzamento a) { return null; }
            @Override public String grezzo() { return ""; }
        }, tel, fili);
        lento.rispostaMax = 30;
        assertEquals("riprova|", righe(lento.quadro()));
    }
}
