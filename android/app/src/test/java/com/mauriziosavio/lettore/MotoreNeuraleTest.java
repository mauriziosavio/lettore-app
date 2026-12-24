package com.mauriziosavio.lettore;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;

public class MotoreNeuraleTest extends BancoNeurale {
    private static final String A = "La prima frase del libro, detta con calma.", B = "La seconda frase, un poco più lunga della prima.";

    private void pronto() { motore.prepara(); finche("pronto", () -> ha("pronto:true")); }

    @Test public void gliAvvisiArrivanoQuandoLAudioEsceNonQuandoSiScrive() {
        pronto();
        motore.parla(A, "a", true);
        finche("audio scritto", () -> uscita() != null && uscita().scritti >= HZ);
        assesta();
        assertFalse("niente è ancora uscito", ha("inizio:a"));
        ascolta(100);
        assertTrue(ha("inizio:a"));
        ascolta(A.length() * 70 - 200);
        assertFalse(ha("fine:a"));
        ascolta(800);
        assertTrue(ha("fine:a"));
    }

    @Test public void unaBattutaCortissimaEsceDavvero() {
        pronto();
        motore.parla("No.", "a", true);
        finche("riempita di silenzio", () -> uscita() != null && uscita().scritti >= HZ);
        ascolta(700);
        assertEquals(List.of("inizio:a", "parola:a:0", "fine:a"), eventi.subList(1, 4));
    }

    @Test public void leFrasiSiSeguonoConLaPausaGiustaAlCampione() {
        pronto();
        motore.parla(A, "a", true);
        motore.silenzio(400, "s");
        motore.parla(B, "b", false);
        finche("tutto sintetizzato", () -> modello.chiesti.size() == 2);
        ascolta((A.length() + B.length()) * 70 + 1500);
        ascoltaFino("fine:b");
        List<String> senzaParole = new ArrayList<>(eventi);
        senzaParole.removeIf(e -> e.startsWith("parola"));
        assertEquals(List.of("pronto:true", "inizio:a", "fine:a", "inizio:s", "fine:s", "inizio:b", "fine:b"), senzaParole);
        /* il silenzio che si sente: 400 ms più i bordi delle due frasi (90 + 25) */
        List<Short> x = uscita().sentito;
        int zitto = 0, massimo = 0;
        for (int i = 0; i < x.size() - HZ; i++) { zitto = Math.abs(x.get(i)) < 20 ? zitto + 1 : 0; massimo = Math.max(massimo, zitto); }
        assertEquals(515, massimo * 1000 / HZ, 25);
    }

    @Test public void ferma_eSubitoSilenzioENienteAvvisiVecchi() {
        pronto();
        motore.parla(A, "a", true);
        finche("audio", () -> uscita() != null && uscita().scritti >= HZ);
        uscita().suona(HZ / 2);
        motore.ferma(); // con gli avvisi già in viaggio verso il thread principale
        assertTrue(uscita().silenzio());
        int prima = eventi.size();
        ascolta(1000);
        assertEquals("nessuna notizia dopo ferma()", prima, eventi.size());
    }

    @Test public void saltoDuranteUnaSintesiLunga_ilRisultatoVecchioNonSiSente() {
        pronto();
        CountDownLatch lenta = new CountDownLatch(1);
        modello.blocchi.put(A, lenta);
        motore.parla(A, "vecchia", true);
        finche("sintesi in corso", () -> modello.chiesti.contains(A));
        long t = System.nanoTime();
        motore.ferma();
        motore.parla(B, "nuova", true);
        assertTrue("il thread principale non aspetta la sintesi", System.nanoTime() - t < 500_000_000L);
        lenta.countDown();
        finche("la nuova", () -> modello.chiesti.contains(B));
        finche("scritta", () -> uscita() != null && uscita().scritti > 0);
        ascolta(B.length() * 70 + 800);
        assertTrue(ha("fine:nuova"));
        assertFalse(eventi.toString().contains("vecchia"));
    }

    @Test public void dopoLaPausaLaFraseNonSiRisintetizza() {
        pronto();
        motore.parla(A, "a", true);
        finche("scritta", () -> uscita() != null && uscita().scritti >= HZ);
        ascolta(500);
        motore.ferma();
        motore.parla(A, "a2", true);
        finche("subito", () -> uscita().scritti >= HZ);
        ascolta(200);
        assertTrue(ha("inizio:a2"));
        assertEquals(1, Collections.frequency(modello.chiesti, A));
        motore.velocita(1.5f); // la velocità la fa l'uscita: stesso audio
        motore.parla(A, "a3", true);
        finche("più svelta", () -> uscita().scritti >= HZ);
        assertEquals(1.5f, uscita().velocita, 0);
        assertEquals(1, Collections.frequency(modello.chiesti, A));
        motore.voce(6); // un'altra voce no
        motore.parla(A, "a4", true);
        finche("rifatta", () -> Collections.frequency(modello.chiesti, A) == 2);
    }

    @Test public void aUnAltraVelocita_iSilenziDuranoQuelloCheDevono() {
        pronto();
        motore.velocita(2f);
        motore.parla(A, "a", true);
        motore.silenzio(400, "s");
        motore.parla(B, "b", false);
        finche("tutto sintetizzato", () -> modello.chiesti.size() == 2 && uscita() != null && uscita().scritti >= HZ);
        ascolta(A.length() * 35 + 100);
        assertTrue(ha("inizio:s"));
        ascolta(250);
        assertFalse(ha("fine:s"));
        ascolta(200);
        assertTrue(ha("fine:s"));
    }

    @Test public void lErroreRiguardaIlSuoBranoENonFermaChiSiSente() {
        pronto();
        modello.guasti.put(B, new RuntimeException("rotto"));
        motore.parla(A, "a", true);
        motore.silenzio(300, "s");
        motore.parla(B, "b", false);
        motore.parla("Una terza.", "c", false);
        finche("errore", () -> ha("errore:b:-3"));
        ascolta(A.length() * 70 + 1500);
        assertTrue(ha("fine:a"));
        assertTrue(ha("fine:s"));
        assertFalse("oltre il guasto non si va", eventi.toString().contains(":c"));
        assertFalse(modello.chiesti.contains("Una terza."));
    }

    @Test public void memoriaFinitaOLibreriaMancante_unErroreNonUnCrash() {
        for (Error e : new Error[]{new OutOfMemoryError(), new UnsatisfiedLinkError("libsherpa"), new NoClassDefFoundError()}) {
            eventi.clear();
            modello.guastoCarico = e;
            motore.prepara();
            motore.parla(A + e.getClass().getSimpleName(), "x", true); // mai detta prima
            finche("errore per " + e, () -> ha("errore:x:-3"));
            assertFalse(modello.inMemoria);
            modello.guastoCarico = null;
            motore.parla(B + e.getClass().getSimpleName(), "y", true); // passato il guaio funziona
            finche("riparte", () -> uscita() != null && uscita().scritti > 0);
            motore.ferma();
        }
    }

    @Test public void audioMutoOInUnLampo_eUnErrore() {
        pronto();
        modello.muto = true;
        motore.parla(A, "a", true);
        finche("errore", () -> ha("errore:a:-3"));
        assertFalse(ha("inizio:a"));
    }

    @Test public void uscitaAudioNegataOPersa_eUnErrore() {
        uscitaRotta = true;
        pronto();
        motore.parla(A, "a", true);
        finche("errore", () -> ha("errore:a:-3"));
        uscitaRotta = false;
        motore.parla(A, "b", true);
        finche("scritta", () -> uscita() != null && uscita().scritti >= HZ);
        uscita().morto = true;
        uscita().suona(HZ);
        finche("errore a metà", () -> ha("errore:b:-3"));
        motore.parla(A, "c", true); // con una traccia nuova
        finche("riparte", () -> uscite.size() == 3 && uscita().scritti >= HZ);
        ascolta(200);
        assertTrue(ha("inizio:c"));
    }

    @Test public void unGuastoInattesoNellUscita_nonFaCadereLApp() {
        pronto();
        motore.parla(A, "a", true);
        finche("scritta", () -> uscita() != null && uscita().scritti >= HZ);
        uscita().scoppia = true;
        uscita().suona(HZ);
        finche("errore", () -> ha("errore:a:-3"));
        assertFalse(motore.creato());
        motore.prepara();
        motore.parla(A, "b", true);
        finche("riparte", () -> uscite.size() == 2 && uscita().scritti >= HZ);
        ascolta(200);
        assertTrue(ha("inizio:b"));
    }

    @Test public void laScortaSiFermaAMezzoMinuto() {
        pronto();
        List<String> tante = new ArrayList<>();
        for (int i = 0; i < 12; i++) tante.add("Frase numero " + (char) ('a' + i) + " che dura circa cinque secondi, né più né meno di così.");
        for (int i = 0; i < 12; i++) motore.parla(tante.get(i), "f" + i, i == 0);
        finche("scorta", () -> modello.chiesti.size() >= 6);
        for (int k = 0; k < 20; k++) assesta();
        int raffica = modello.chiesti.size();
        assertTrue("si riposa: " + raffica, raffica <= 9);
        ascolta(12_000);
        assertEquals("finché ce n'è per 12 secondi non lavora", raffica, modello.chiesti.size());
        ascolta(14_000);
        finche("seconda raffica", () -> modello.chiesti.size() > raffica);
    }

    @Test public void fraseLunga_primoPezzoCortoParoleAlPostoGiusto() {
        pronto();
        String t = "Quando la nonna apriva la credenza, l'odore di cannella e di legno vecchio riempiva la cucina, scivolava lungo il corridoio e arrivava fino alle stanze dei bambini, che facevano finta di dormire e intanto ascoltavano.";
        motore.parla(t, "a", true);
        finche("pezzi", () -> modello.chiesti.size() >= 2);
        assertEquals("Quando la nonna apriva la credenza,", modello.chiesti.get(0));
        ascoltaFino("fine:a");
        List<Integer> dove = new ArrayList<>();
        for (String e : eventi) if (e.startsWith("parola:a:")) dove.add(Integer.parseInt(e.substring(9)));
        List<Integer> vere = new ArrayList<>();
        for (int i = 0; i < t.length(); i++) if (i == 0 || t.charAt(i - 1) == ' ') vere.add(i);
        assertEquals(vere, dove);
        assertEquals(1, Collections.frequency(eventi, "inizio:a"));
        for (String p : modello.chiesti) assertTrue(p, p.length() <= 140);
    }

    @Test public void soliSegni_finisceSenzaSintesi() {
        pronto();
        motore.parla("* * *", "a", true);
        finche("fine", () -> ha("fine:a"));
        assertTrue(modello.chiesti.isEmpty());
    }

    @Test public void telefonoLento_menoPassiPoiCede() {
        andatura = new Andatura(Andatura.PASSI);
        for (int i = 0; i < 6; i++) andatura.misura(700, 1000);
        assertEquals(Andatura.PASSI_MINIMI, andatura.passi());
        assertFalse(andatura.basta());
        for (int i = 0; i < 3; i++) andatura.misura(1100, 1000);
        assertTrue(andatura.basta());
        andatura.daCapo();
        assertFalse(andatura.basta());
    }

    @Test public void telefonoRovente_unErroreEDecideLaRegia() {
        pronto();
        andatura.calore(Andatura.CALDO);
        motore.parla(A, "a", true);
        finche("coi passi minimi", () -> modello.passi.size() == 1);
        assertEquals(Andatura.PASSI_MINIMI, (int) modello.passi.get(0));
        andatura.calore(Andatura.ROVENTE);
        motore.parla(B, "b", true);
        finche("cede", () -> ha("errore:b:-3"));
    }

    @Test public void chiudiDuranteUnaSintesi_ilModelloSiLiberaDopo() {
        pronto();
        CountDownLatch b = new CountDownLatch(1);
        modello.blocchi.put(A, b);
        motore.parla(A, "a", true);
        finche("in corso", () -> modello.chiesti.size() == 1);
        motore.chiudi();
        assertTrue("mai liberare sotto i piedi di chi sintetizza", modello.inMemoria);
        assertFalse(motore.pronto());
        assertFalse(motore.parla(B, "b", true));
        motore.prepara(); // e intanto si riapre
        motore.parla(B, "b", true);
        b.countDown();
        finche("la nuova vita parla", () -> uscita() != null && uscita().scritti > 0);
        ascolta(300);
        assertTrue(ha("inizio:b"));
        assertFalse(eventi.toString().contains(":a"));
    }

    @Test public void pocaMemoria_siMollaSoloDaFermi() {
        pronto();
        motore.parla(A, "a", true);
        finche("scritta", () -> uscita() != null && uscita().scritti > 0);
        motore.stringi();
        assesta();
        assertTrue("sta leggendo", modello.inMemoria);
        motore.ferma();
        motore.stringi();
        finche("mollato", () -> !modello.inMemoria);
        motore.parla(B, "b", true);
        finche("ricaricato", () -> modello.carichi == 2);
    }

    /** Pause, salti e cambi di velocità a caso, coi fili che corrono: alla fine si legge ancora. */
    @Test public void mitragliataDiComandi() {
        java.util.Random caso = new java.util.Random(7);
        pronto();
        for (int i = 0; i < 400; i++) {
            switch (caso.nextInt(7)) {
                case 0: motore.ferma(); break;
                case 1: motore.velocita(0.8f + caso.nextInt(4) * 0.25f); break;
                case 2: motore.chiudi(); motore.prepara(); break;
                case 3: { Altoparlante a = uscita(); if (a != null) a.suona(caso.nextInt(HZ)); break; }
                case 4: motore.silenzio(100 + caso.nextInt(300), "s" + i); break;
                default: motore.parla("Frase " + caso.nextInt(5) + ", detta così.", "f" + i, caso.nextBoolean());
            }
            if (caso.nextInt(3) == 0) smaltisci();
            if (caso.nextInt(8) == 0) assesta();
        }
        eventi.clear();
        motore.parla(A, "ultima", true);
        finche("scritta", () -> uscita() != null && uscita().scritti >= HZ);
        ascoltaFino("fine:ultima");
        assertTrue(eventi.toString(), ha("inizio:ultima"));
        assertTrue(ha("fine:ultima"));
        assertFalse(eventi.toString().contains("errore"));
    }

    @Test public void saltoConUnBucoPrimaDiMezzoMinutoInMemoria() {
        pronto();
        motore.parla(A, "memoria", true);
        finche("già in memoria", () -> uscita() != null && uscita().scritti >= HZ);
        CountDownLatch inCorso = new CountDownLatch(1);
        modello.blocchi.put(B, inCorso);
        motore.parla(B, "prima", true);
        finche("prima del salto", () -> modello.chiesti.contains(B));
        motore.parla("Manca.", "buco", true);
        for (int i = 0; i < 12; i++) motore.parla(A, "dietro" + i, false);
        inCorso.countDown();
        finche("riempito il buco", () -> modello.chiesti.contains("Manca."));
        finche("scritto", () -> uscita().scritti >= HZ);
        ascoltaFino("fine:buco");
        assertEquals(1, Collections.frequency(modello.chiesti, A));
    }

    @Test public void uscitaPersaDopoLaScritturaPrimaDellaFine() {
        pronto();
        motore.parla("No.", "corta", true);
        finche("in pancia", () -> uscita() != null && uscita().scritti >= HZ);
        uscita().morto = true;
        motore.silenzio(500, "pausa"); // la prossima scrittura scopre il guasto
        finche("anche l'ultimo", () -> ha("errore:pausa:-3"));
        assertEquals(List.of("pronto:true", "errore:corta:-3", "errore:pausa:-3"), eventi);
    }

    @Test public void secondoFiloSenzaMemoria_ritiraIlPrimoERispondeDiNo() {
        motore = new MotoreNeurale(modello, Altoparlante::new, principale::add, r -> {
            Thread t = fili.isEmpty() ? new Thread(r) : new Thread(r) {
                @Override public synchronized void start() { throw new OutOfMemoryError("start"); }
            };
            t.setDaemon(true);
            fili.add(t);
            return t;
        }, andatura, () -> 0, 4);
        registra();
        motore.prepara();
        finche("avvio rifiutato", () -> ha("pronto:false") && !fili.get(0).isAlive());
        assertFalse(motore.creato());
        assertFalse(motore.parla(A, "a", true));
        assertEquals(0, modello.carichi);
    }

    @Test public void unSoloGiroPerInizioEFine_conservaLaDurataAccelerata() {
        ora = () -> 10_000;
        pronto();
        motore.velocita(2f);
        motore.parla("No.", "corta", true);
        finche("in pancia", () -> uscita() != null && uscita().scritti >= HZ);
        uscita().suona(HZ / 2);
        finche("fine", () -> ha("fine:corta"));
        assertEquals(9500, (long) tempi.get("inizio:corta"));
        assertEquals((210 + 115) / 2.0, tempi.get("fine:corta") - tempi.get("inizio:corta"), 1);
    }

    @Test public void velocitaRifiutataDallUscita_gliAvvisiContanoQuellaCheSiSente() {
        ora = () -> 10_000;
        velocitaRifiutata = true;
        pronto();
        motore.velocita(2f);
        motore.parla("No.", "corta", true);
        finche("in pancia", () -> uscita() != null && uscita().scritti >= HZ);
        uscita().suona(HZ / 2);
        finche("fine", () -> ha("fine:corta"));
        assertEquals(210 + 115, tempi.get("fine:corta") - tempi.get("inizio:corta"), 1);
        motore.parla("Sì.", "altra", false);
        finche("anche questa", () -> modello.chiesti.size() == 2);
        ascoltaFino("fine:altra");
        assertEquals("un rifiuto non si ripete a ogni brano", 1, uscita().richieste);
    }

    @Test public void cambioBluetooth_unaTestinaAvantiNonBruciaISegni() {
        Uscita.Orologio o = new Uscita.Orologio();
        assertEquals(800, o.leggi(2000, 800, 1, 1, HZ));
        assertEquals(800, o.leggi(2500, -1, 0, 2, HZ));
        assertEquals(800, o.leggi(2600, 950, 3, 3, HZ));
        assertEquals(800, o.leggi(2700, 960, 3, 4, HZ)); // stesso timestamp
        assertEquals(1000, o.leggi(2800, 1000, 5, 5, HZ));
        assertEquals(1000, o.leggi(3000, -1, 0, 6, HZ));
        assertEquals(1700, o.leggi(3500, -1, 0, 1_000_000_006L, HZ));
        assertEquals(3500, o.leggi(3500, -1, 0, 2_000_000_006L, HZ));
        assertEquals(300, new Uscita.Orologio().leggi(300, -1, 0, 0, HZ));
    }

    @Test public void andaturaMisuraIlPcmCheEsceEUsaIlCollaudoSubito() throws Exception {
        long[] misurati = {0};
        andatura = new Andatura(Andatura.PASSI) {
            @Override synchronized void misura(long ms, long audio) { misurati[0] = audio; }
        };
        motore = nuovo();
        assertEquals(Andatura.PASSI, andatura.passi());
        andatura.collauda(fili -> 0.7f, 8); // a motore già montato
        motore.prepara();
        motore.velocita(2f);
        motore.parla(A, "a", true);
        finche("scritto", () -> uscita() != null && uscita().scritti >= HZ);
        assertEquals(Andatura.PASSI_MINIMI, (int) modello.passi.get(0));
        assertEquals((A.length() * 70 + 115) / 2.0, misurati[0], 5);
    }

    @Test public void collaudo_quattroFiliSoloSeGuadagnanoEIPassiValgonoSubito() throws Exception {
        Andatura.Collaudo c = andatura.collauda(fili -> fili == 2 ? 1f : 0.5f, 8);
        assertEquals(4, c.fili);
        assertEquals(Andatura.PASSI, c.passi);
        assertTrue(c.svelta);
        c = andatura.collauda(fili -> fili == 2 ? 1.2f : 1.1f, 8);
        assertEquals(2, c.fili);
        assertEquals(Andatura.PASSI_MINIMI, andatura.passi());
        assertFalse(c.svelta);
        List<Integer> provati = new ArrayList<>();
        andatura.collauda(fili -> { provati.add(fili); return 0.3f; }, 4);
        assertEquals(List.of(2), provati);
        assertEquals(Andatura.PASSI, andatura.passi());
    }
}
