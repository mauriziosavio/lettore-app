package com.mauriziosavio.lettore;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.SocketException;
import java.net.URL;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Scaricamento vero, da un server HTTP in casa che sa fare i dispetti. */
public class MagazzinoTest {
    @Rule public TemporaryFolder cartella = new TemporaryFolder();

    private final byte[] modello = new byte[300_000], config = "{\"ok\":1}".getBytes(StandardCharsets.UTF_8);
    private ServerSocket server;
    private final List<String> richieste = Collections.synchronizedList(new ArrayList<>());
    private volatile byte[] corpo;           // quello che il server offre
    private volatile int tagliaDopo = -1;     // chiude la linea dopo tanti byte (una volta sola)
    private volatile int cadute = 0;          // quante volte di fila cade subito
    private volatile boolean senzaRipresa = false, ripresaSbagliata = false, siBlocca = false;
    private volatile int codice = 0;
    private volatile String etag = "\"v1\"";
    private volatile boolean troncaSempre, aPezzi, cambiaTag, cambiaTotale;
    private final List<String> seIdentico = Collections.synchronizedList(new ArrayList<>());
    private Magazzino magazzino;
    private final List<Long> dormite = new ArrayList<>();
    private final List<Long> passi = Collections.synchronizedList(new ArrayList<>());
    private final CountDownLatch arrivati = new CountDownLatch(1);
    private final CountDownLatch stacca = new CountDownLatch(1);
    private volatile int preparati = 0;
    private final Magazzino.Avanzamento avanza = new Magazzino.Avanzamento() {
        @Override public void passo(long n, long totali) { passi.add(n); if (n >= 50_000) arrivati.countDown(); }
        @Override public void preparo() { preparati++; }
    };

    private static String sha(byte[] b) throws Exception {
        StringBuilder s = new StringBuilder();
        for (byte x : MessageDigest.getInstance("SHA-256").digest(b)) s.append(String.format("%02x", x));
        return s.toString();
    }

    private static byte[] zip(Object... coppie) throws IOException {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        try (ZipOutputStream z = new ZipOutputStream(o)) {
            for (int i = 0; i < coppie.length; i += 2) {
                z.putNextEntry(new ZipEntry((String) coppie[i]));
                z.write((byte[]) coppie[i + 1]);
            }
        }
        return o.toByteArray();
    }

    @Before public void monta() throws Exception {
        new Random(1).nextBytes(modello);
        corpo = zip("modello.onnx", modello, "tts.json", config);
        try { server = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1")); }
        catch (SocketException e) {
            /* In una sandbox anche localhost può essere vietato. Le stesse risposte
               passano allora da una HttpURLConnection in memoria, senza saltare prove. */
            if (!String.valueOf(e).contains("Operation not permitted")) throw e;
            magazzino = magazzino(corpo.length);
            return;
        }
        Thread t = new Thread(() -> {
            while (!server.isClosed()) try (Socket s = server.accept()) { servi(s); } catch (IOException ignored) { }
        }, "server-finto");
        t.setDaemon(true);
        t.start();
        magazzino = magazzino(corpo.length);
    }

    @After public void smonta() throws Exception { stacca.countDown(); if (server != null) server.close(); }

    private Magazzino magazzino(long peso) throws Exception {
        return magazzino(peso, new File(cartella.getRoot(), "voce"));
    }

    private Magazzino magazzino(long peso, File radice) throws Exception {
        Magazzino m = new Magazzino(radice, new Magazzino.Pacchetto("v1",
            "http://127.0.0.1:" + (server == null ? 80 : server.getLocalPort()) + "/v1.zip", peso)
            .con("modello.onnx", modello.length, sha(modello)).con("tts.json", config.length, sha(config)));
        if (server == null) m.rete = Linea::new;
        m.soloSicuro = false;
        m.attesaRete = 1500;
        m.attesa = dormite::add;
        return m;
    }

    private void servi(Socket s) throws IOException {
        BufferedReader r = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.US_ASCII));
        String range = "", se = "";
        for (String l; (l = r.readLine()) != null && !l.isEmpty(); )
            if (l.toLowerCase().startsWith("range:")) range = l.substring(6).trim();
            else if (l.toLowerCase().startsWith("if-range:")) se = l.substring(9).trim();
        Linea l = new Linea(new URL("http://127.0.0.1/"));
        l.rispondi(range, se);
        OutputStream o = s.getOutputStream();
        scrivi(o, "HTTP/1.1 " + l.esito + " Risposta\r\nConnection: close\r\n");
        for (String nome : l.campi.keySet()) scrivi(o, nome + ": " + l.campi.get(nome) + "\r\n");
        scrivi(o, "\r\n");
        if (aPezzi) scrivi(o, Integer.toHexString(l.lunghezza) + "\r\n");
        o.write(corpo, l.da, l.lunghezza);
        if (aPezzi) scrivi(o, "\r\n0\r\n\r\n");
        o.flush();
        if (siBlocca) aspettaDistacco();
    }

    private void aspettaDistacco() throws IOException {
        try { if (!stacca.await(10, TimeUnit.SECONDS)) throw new IOException("tempo scaduto"); }
        catch (InterruptedException e) { throw new IOException(e); }
    }

    private final class Linea extends HttpURLConnection {
        final java.util.Map<String, String> campi = new java.util.TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        int esito, da, lunghezza;

        Linea(URL url) { super(url); }

        void rispondi(String range, String se) throws IOException {
            richieste.add(range);
            seIdentico.add(se);
            if (cadute > 0) { cadute--; throw new IOException("caduta"); }
            if (codice != 0) { esito = codice; campi.put("Content-Length", "0"); return; }
            da = range.isEmpty() || senzaRipresa ? 0 : Integer.parseInt(range.replaceAll("\\D", ""));
            if (da >= corpo.length) {
                esito = 416;
                da = 0;
                campi.put("Content-Range", "bytes */" + corpo.length);
                return;
            }
            esito = da == 0 ? 200 : 206;
            if (da > 0) campi.put("Content-Range", "bytes " + (ripresaSbagliata ? da + 7 : da)
                + "-" + (corpo.length - 1) + "/" + (corpo.length + (cambiaTotale ? 1 : 0)));
            campi.put("ETag", cambiaTag && da > 0 ? "\"v2\"" : etag);
            lunghezza = corpo.length - da;
            if (aPezzi) campi.put("Transfer-Encoding", "chunked");
            else campi.put("Content-Length", Integer.toString(lunghezza));
            if (troncaSempre && da == 0) lunghezza = 100_000;
            if (tagliaDopo >= 0) { lunghezza = Math.min(lunghezza, tagliaDopo); tagliaDopo = -1; }
        }

        @Override public int getResponseCode() throws IOException {
            String r = getRequestProperty("Range"), se = getRequestProperty("If-Range");
            rispondi(r == null ? "" : r, se == null ? "" : se);
            return esito;
        }
        @Override public String getHeaderField(String nome) { return campi.get(nome); }
        @Override public InputStream getInputStream() {
            return new java.io.FilterInputStream(new ByteArrayInputStream(corpo, da, lunghezza)) {
                @Override public int read(byte[] b, int i, int n) throws IOException {
                    int k = super.read(b, i, n);
                    if (k < 0 && siBlocca) aspettaDistacco();
                    return k;
                }
            };
        }
        @Override public void disconnect() { stacca.countDown(); }
        @Override public boolean usingProxy() { return false; }
        @Override public void connect() { }
    }

    private static void scrivi(OutputStream o, String t) throws IOException { o.write(t.getBytes(StandardCharsets.US_ASCII)); }

    private void scarica() throws Exception { magazzino.scarica(Long.MAX_VALUE, avanza); }

    private String motivo() throws Exception {
        try { scarica(); } catch (Magazzino.Guasto g) { return g.motivo; }
        return "";
    }

    private void tuttoAPosto() throws Exception {
        assertTrue(magazzino.installato());
        assertArrayEquals(modello, Files.readAllBytes(new File(magazzino.cartella(), "modello.onnx").toPath()));
        assertArrayEquals(new String[]{"v1"}, magazzino.cartella().getParentFile().list());
    }

    @Test public void filaLiscia() throws Exception {
        assertFalse(magazzino.installato());
        scarica();
        tuttoAPosto();
        assertEquals(1, preparati);
        assertEquals(corpo.length, (long) passi.get(passi.size() - 1));
        scarica(); // già fatto: non si disturba il server
        assertEquals(1, richieste.size());
    }

    @Test public void lineaCaduta_riprendeDaDoveEra() throws Exception {
        tagliaDopo = 100_000;
        scarica();
        tuttoAPosto();
        assertEquals("[, bytes=100000-]", richieste.toString());
    }

    @Test public void nemmenoChiudereLAppPerdeQuelloCheCEra() throws Exception {
        tagliaDopo = 120_000;
        magazzino.attesa = ms -> { throw new InterruptedException(); }; // l'app muore qui
        try { scarica(); fail(); } catch (InterruptedException atteso) { }
        magazzino = magazzino(corpo.length);
        assertEquals(120_000, magazzino.scaricati());
        scarica();
        tuttoAPosto();
        assertEquals("bytes=120000-", richieste.get(1));
    }

    @Test public void serverCheNonSaRiprendere_daCapo() throws Exception {
        tagliaDopo = 100_000;
        senzaRipresa = true;
        scarica();
        tuttoAPosto();
    }

    @Test public void ripresaDalPuntoSbagliato_nonSiCuceMale() throws Exception {
        tagliaDopo = 100_000;
        ripresaSbagliata = true;
        scarica();
        tuttoAPosto();
        assertEquals("[, bytes=100000-, ]", richieste.toString());
    }

    @Test public void giaTuttoScaricatoMaNonAperto() throws Exception {
        File parte = new File(cartella.getRoot(), "voce/v1.parte");
        assertTrue(parte.getParentFile().mkdirs());
        Files.write(parte.toPath(), corpo);
        scarica();
        tuttoAPosto();
    }

    @Test public void senzaRete_siArrendeEDiceRete() throws Exception {
        cadute = 1000;
        assertEquals("rete", motivo());
        assertEquals("[1000, 3000, 8000, 15000, 30000]", dormite.toString());
        cadute = 0;
        assertEquals("", motivo());
        tuttoAPosto();
    }

    @Test public void serverMuto_nonSiAspettaPerSempre() throws Exception {
        siBlocca = true;
        byte[] intero = corpo;
        tagliaDopo = 50_000;
        java.util.concurrent.FutureTask<String> esito = new java.util.concurrent.FutureTask<>(this::motivo);
        new Thread(esito).start();
        assertTrue(arrivati.await(5, TimeUnit.SECONDS));
        magazzino.annulla();
        assertEquals("annullato", esito.get(5, TimeUnit.SECONDS));
        assertTrue(magazzino.scaricati() > 0 && magazzino.scaricati() < intero.length);
        assertFalse(magazzino.installato());
    }

    @Test public void annullatoPrimaAncoraDiCominciare() throws Exception {
        magazzino.annulla();
        assertEquals("annullato", motivo());
        assertEquals("", motivo()); // e la volta dopo si scarica
        tuttoAPosto();
    }

    @Test public void fileManomesso_nonDiventaLaVoceESiButta() throws Exception {
        byte[] altro = modello.clone();
        altro[1000] ^= 1;
        corpo = zip("modello.onnx", altro, "tts.json", config);
        assertEquals("scaricamento", motivo());
        assertFalse(magazzino.installato());
        assertEquals(0, magazzino.scaricati());
        assertEquals(0, new File(cartella.getRoot(), "voce").list().length);
    }

    @Test public void nomiFuoriPosto_nonEsconoDallaCartella() throws Exception {
        corpo = zip("../fuori.txt", config, "modello.onnx", modello, "tts.json", config);
        assertEquals("scaricamento", motivo());
        assertFalse(new File(cartella.getRoot(), "fuori.txt").exists());
        corpo = zip("modello.onnx", modello); // e uno che manca
        assertEquals("scaricamento", motivo());
        assertFalse(magazzino.installato());
    }

    @Test public void paginaDellAlbergo_eUnProblemaDiRete() throws Exception {
        corpo = "<html>Accedi al Wi-Fi</html>".getBytes(StandardCharsets.UTF_8);
        assertEquals("rete", motivo());
        assertEquals(0, magazzino.scaricati());
    }

    @Test public void nonPubblicato() throws Exception {
        codice = 404;
        assertEquals("scaricamento", motivo());
        assertEquals("inutile insistere", 1, richieste.size());
        codice = 503;
        assertEquals("rete", motivo());
        assertEquals(1 + 6, richieste.size());
    }

    @Test public void pocoSpazio_nonSiComincia() throws Exception {
        try { magazzino.scarica(1 << 20, avanza); fail(); } catch (Magazzino.Guasto g) { assertEquals("spazio", g.motivo); }
        assertTrue(richieste.isEmpty());
    }

    @Test public void soloConnessioniSicure() throws Exception {
        magazzino.soloSicuro = true;
        assertEquals("scaricamento", motivo());
        assertTrue(richieste.isEmpty());
        assertTrue(VociLettore.SUPERTONIC.url.startsWith("https://"));
    }

    @Test public void eliminaTogliePropioTutto() throws Exception {
        scarica();
        magazzino.elimina();
        assertFalse(magazzino.installato());
        assertEquals(0, new File(cartella.getRoot(), "voce").list().length);
        tagliaDopo = 1000;
        magazzino.attesa = ms -> { throw new InterruptedException(); };
        try { scarica(); } catch (InterruptedException ignored) { }
        magazzino.elimina();
        assertEquals(0, magazzino.scaricati());
    }

    @Test public void unFileAccorciatoDopo_nonEInstallato() throws Exception {
        scarica();
        Files.write(new File(magazzino.cartella(), "tts.json").toPath(), new byte[2]);
        assertFalse(magazzino.installato());
        scarica();
        tuttoAPosto();
    }

    /* ---- la parte che vede l'utente ---- */

    private final class Telefono implements VoceLettore.Casa {
        boolean adatto = true, naturale = false, svelta = true;
        Runnable duranteLaDomanda = () -> { };
        boolean fermata, sottoLucchetto;
        boolean fermaFallisce;
        @Override public void ferma() {
            if (fermaFallisce) throw new IllegalStateException("voce ancora in uso");
            fermata = true;
        }
        java.util.function.LongSupplier spazio = () -> Long.MAX_VALUE;
        CountDownLatch nativo;           // il collaudo resta dentro finché non si conta
        volatile boolean incantata;      // quello che direbbe la Memoria dopo il suo limite
        @Override public void senzaModello(Runnable via) {
            assertTrue(fermata);
            assertTrue(magazzino.installato());
            sottoLucchetto = true;
            via.run();
            assertFalse(magazzino.installato());
        }
        int aperture = 0, collaudi = 0, riapplicate = 0;
        Exception guasto;
        String scelta = "";
        final List<String> notizie = Collections.synchronizedList(new ArrayList<>());
        volatile VociNaturali.Riga ultima;
        @Override public boolean adatto() { return adatto; }
        @Override public boolean bloccata() { return aperture >= 2 || incantata; }
        @Override public void sblocca() { aperture = 0; }
        @Override public long spazioLibero() { return spazio.getAsLong(); }
        @Override public String scelta() { return scelta; }
        @Override public void scegli(String n) { scelta = n; }
        @Override public void riapplica() { riapplicate++; }
        boolean muto;                    // il motore di sistema non risponde in tempo
        @Override public List<Voci.Voce> vociDelMotore() {
            duranteLaDomanda.run();
            if (muto) return null;
            List<Voci.Voce> l = new ArrayList<>();
            if (naturale) l.add(new Voci.Voce("it-it-x-star02-local", "it", 400, 200, false, false, Voci.MOTORE_GOOGLE));
            return l;
        }
        final CountDownLatch finita = new CountDownLatch(1);
        @Override public boolean collauda() throws Exception {
            collaudi++;
            if (nativo != null) {
                incantata = true;
                assertTrue(nativo.await(20, TimeUnit.SECONDS));
            }
            if (guasto != null) throw guasto;
            return svelta;
        }
        @Override public void notizia(VociNaturali.Riga r) {
            ultima = r;
            String n = r.stato + (r.motivo.isEmpty() ? "" : ":" + r.motivo);
            if (notizie.isEmpty() || !notizie.get(notizie.size() - 1).equals(n)) notizie.add(n);
            if (!r.stato.equals(VociNaturali.INSCARICAMENTO)) finita.countDown();
        }
    }

    @Test public void dallInizioAllaVoceScelta() {
        Telefono t = new Telefono();
        VoceLettore v = new VoceLettore(magazzino, t, Runnable::run);
        assertEquals("scaricabile", v.adesso().stato);
        v.scarica();
        assertEquals("[inscaricamento, inscaricamento:preparo, pronta]", t.notizie.toString());
        assertTrue(t.ultima.scelta);
        assertEquals("lettore-it-4", t.scelta);
        assertTrue(v.installata());
        assertTrue(v.elimina());
        assertEquals("torna quella di sistema", "", t.scelta);
        assertEquals("scaricabile", v.adesso().stato);
    }

    @Test public void chiHaGiaUnaVoceNonSeLaTrovaCambiata() {
        Telefono t = new Telefono();
        t.naturale = true; // quelle di Google vengono prima
        VoceLettore v = new VoceLettore(magazzino, t, Runnable::run);
        v.scarica();
        assertFalse(t.ultima.scelta);
        assertEquals("", t.scelta);
        v.elimina();
        t.naturale = false;
        t.scelta = "it-it-x-itb-local";
        v.scarica();
        v.elimina();
        assertEquals("it-it-x-itb-local", t.scelta);
        t.scelta = "lettore-it-6"; // scelta tempo fa, poi perso il modello (telefono nuovo)
        v.scarica();
        assertEquals("lettore-it-6", t.scelta);
        assertEquals(1, t.riapplicate);
    }

    @Test public void telefonoCheNonCeLaFa() {
        Telefono t = new Telefono();
        VoceLettore v = new VoceLettore(magazzino, t, Runnable::run);
        t.svelta = false;
        v.scarica();
        assertEquals("pronta", t.ultima.stato);
        assertEquals("lenta", t.ultima.motivo);
        assertEquals("non si sceglie da sola", "", t.scelta);
        v.elimina();
        t.guasto = new Exception("prova muta");
        v.scarica();
        assertEquals("guasta", t.ultima.motivo);
        assertFalse("145 MB inutili non restano", magazzino.installato());
        assertTrue(v.guasto().contains("prova muta"));
        t.guasto = null;
        v.scarica();
        t.aperture = 2; // l'app è morta due volte aprendo il modello
        assertFalse(v.installata());
        assertEquals("no:guasta", v.adesso().stato + ":" + v.adesso().motivo);
        t.adatto = false;
        v.scarica();
        assertEquals("no:telefono", t.ultima.stato + ":" + t.ultima.motivo);
    }

    @Test public void dueTocchiValgonoUno_eAnnullaTieneIlPezzoFatto() throws Exception {
        Telefono t = new Telefono();
        siBlocca = true;
        tagliaDopo = 50_000;
        List<Thread> fili = new ArrayList<>();
        VoceLettore v = new VoceLettore(magazzino, t, r -> { Thread f = new Thread(r); fili.add(f); f.start(); });
        assertTrue(v.scarica());
        assertFalse(v.scarica());
        assertEquals(1, fili.size());
        for (int i = 0; i < 300 && magazzino.scaricati() < 50_000; i++) Thread.sleep(10);
        assertEquals("inscaricamento", v.adesso().stato);
        assertFalse("non mentre scarica", v.elimina());
        assertTrue(v.annulla());
        fili.get(0).join(5000);
        assertFalse(v.annulla());
        assertEquals("scaricabile", v.adesso().stato);
        assertEquals("", v.adesso().motivo);
        assertEquals(50_000, v.adesso().scaricati);
    }

    @Test public void ricevutaAllAttivazione_ancheSeLaMisuraNonCambia() throws Exception {
        scarica();
        File d = magazzino.cartella(), ricevuta = new File(d, ".verifica"), f = new File(d, "tts.json");
        assertTrue(ricevuta.isFile());
        byte[] prima = Files.readAllBytes(ricevuta.toPath());
        assertTrue(f.setLastModified(f.lastModified() - 10_000));
        assertTrue(magazzino.verificato(false));
        assertFalse(java.util.Arrays.equals(prima, Files.readAllBytes(ricevuta.toPath())));
        long vecchio = f.lastModified();
        Files.write(f.toPath(), new byte[config.length]);
        assertTrue(f.setLastModified(vecchio + 20_000));
        assertFalse(magazzino.verificato(false));
        assertFalse(magazzino.installato());
        scarica();
        tuttoAPosto();
    }

    @Test public void dopoUnCrashRicontrollaAncheLeDateIdentiche() throws Exception {
        scarica();
        File f = new File(magazzino.cartella(), "modello.onnx");
        long data = f.lastModified();
        Files.write(f.toPath(), new byte[modello.length]);
        assertTrue(f.setLastModified(data));
        assertFalse(magazzino.verificato(true));
        assertFalse(magazzino.verificato(false));
    }

    @Test public void laRimozioneFermaPoiPassaDalLucchetto() throws Exception {
        scarica();
        Telefono t = new Telefono();
        VoceLettore v = new VoceLettore(magazzino, t, Runnable::run);
        assertTrue(v.elimina());
        assertTrue(t.sottoLucchetto);
    }

    @Test public void troncaERifiutaLaRipresa_smetteAncheSeArrivanoByte() throws Exception {
        troncaSempre = ripresaSbagliata = true;
        magazzino.attesa = ms -> {
            assertTrue("troppi tentativi", richieste.size() < Magazzino.TENTATIVI);
        };
        assertEquals("rete", motivo());
        assertEquals(Magazzino.TENTATIVI, richieste.size());
    }

    @Test public void ilTempoScadeAncheDuranteUnUnicoTrasferimento() throws Exception {
        magazzino.ora = () -> passi.size() < 2 ? 0 : Magazzino.TEMPO_MS;
        assertEquals("rete", motivo());
        assertTrue(magazzino.scaricati() < corpo.length);
        assertEquals(1, richieste.size());
    }

    @Test public void senzaContentLength_nonScriveOltreIlLimite() throws Exception {
        aPezzi = true;
        corpo = new byte[2 * corpo.length];
        assertEquals("scaricamento", motivo());
        assertTrue(Collections.max(passi) <= magazzino.pacchetto().peso * 11 / 10);
        assertEquals(0, magazzino.scaricati());
        assertEquals(0, preparati);
    }

    @Test public void ifRangePersistente_eNienteCucitureSeCambiaETagOTotale() throws Exception {
        for (int i = 0; i < 2; i++) {
            magazzino.elimina();
            richieste.clear();
            seIdentico.clear();
            cambiaTag = i == 0;
            cambiaTotale = i == 1;
            tagliaDopo = 120_000;
            magazzino.attesa = ms -> { throw new InterruptedException(); };
            try { scarica(); fail(); } catch (InterruptedException atteso) { }
            magazzino = magazzino(corpo.length);
            scarica();
            tuttoAPosto();
            assertEquals(List.of("", "bytes=120000-", ""), richieste);
            assertEquals(List.of("", "\"v1\"", ""), seIdentico);
        }
    }

    @Test public void etagDebole_nonSiUnisconoDueRisposte() throws Exception {
        etag = "W/\"v1\"";
        tagliaDopo = 100_000;
        scarica();
        tuttoAPosto();
        assertEquals(List.of("", ""), richieste);
    }

    @Test public void primaDiMisurareLoSpazioToglieLoStagingAbbandonato() throws Exception {
        File d = new File(cartella.getRoot(), "voce/v1.nuova");
        assertTrue(d.mkdirs());
        Files.write(new File(d, "a.meta").toPath(), modello);
        magazzino.scarica(() -> d.exists() ? 0 : Long.MAX_VALUE, avanza);
        tuttoAPosto();
    }

    @Test public void laSceltaFattaMentreGoogleRispondeRestaQuella() {
        Telefono t = new Telefono();
        t.duranteLaDomanda = () -> {
            assertFalse(Thread.holdsLock(t.lucchettoScelta()));
            t.scegli("it-it-x-itb-local");
        };
        VoceLettore v = new VoceLettore(magazzino, t, Runnable::run);
        assertTrue(v.scarica());
        assertFalse(t.ultima.scelta);
        assertEquals("it-it-x-itb-local", t.scelta);
    }

    @Test public void discoPienoDuranteLEstrazione_siTieneLoZipAncheSenzaETag() throws Exception {
        File radice = new File(cartella.getRoot(), "voce") {
            @Override public long getUsableSpace() {
                return new File(this, "v1.nuova/modello.onnx").exists() ? 0 : Long.MAX_VALUE;
            }
        };
        magazzino = magazzino(corpo.length, radice);
        aPezzi = true;
        magazzino.scrittura = f -> {
            if (f.getName().equals("tts.json")) throw new IOException("scrittura fallita");
            return new java.io.FileOutputStream(f);
        };
        assertEquals("spazio", motivo());
        assertFalse(new File(radice, "v1.nuova").exists());
        assertEquals(corpo.length, magazzino.scaricati());
        magazzino = magazzino(corpo.length);
        scarica();
        assertEquals(1, richieste.size());
        tuttoAPosto();
    }

    @Test public void collaudoAppeso_finisceGuastaEIlRestoTornaLibero() throws Exception {
        Telefono t = new Telefono();
        t.nativo = new CountDownLatch(1);
        VoceLettore v = new VoceLettore(magazzino, t, r -> { Thread f = new Thread(r); f.setDaemon(true); f.start(); });
        try {
            assertTrue(v.scarica());
            assertTrue("non resta in «preparo» per sempre", t.finita.await(10, TimeUnit.SECONDS));
            assertEquals("no:guasta", t.ultima.stato + ":" + t.ultima.motivo);
            assertEquals("no:guasta", v.adesso().stato + ":" + v.adesso().motivo);
            assertFalse(v.installata());
            assertFalse(v.annulla());
            assertFalse(v.scarica());
        } finally { t.nativo.countDown(); }
        assertTrue("tornato il nativo si può togliere", v.elimina());
        t.incantata = false;
        assertEquals("tolta, il blocco non resta", "scaricabile", v.adesso().stato);
        assertTrue(v.scarica());
    }

    @Test public void v12_bloccataDopoDueCrashSiPuoTogliereERiscaricare() {
        Telefono t = new Telefono();
        VoceLettore v = new VoceLettore(magazzino, t, Runnable::run);
        v.scarica();
        assertFalse(v.eliminabile());
        t.aperture = 2; // due morti aprendo il modello
        assertEquals("no:guasta", v.adesso().stato + ":" + v.adesso().motivo);
        assertTrue("il pacchetto è ancora lì: la pagina deve poterlo togliere", v.eliminabile());
        assertTrue(v.elimina());
        assertEquals("scaricabile", v.adesso().stato);
        assertFalse(v.eliminabile());
        assertTrue(v.scarica());
        assertEquals("pronta", v.adesso().stato);
    }

    @Test public void collaudoFallito_laSceltaSalvataResta() {
        Telefono t = new Telefono();
        t.scelta = "lettore-it-6";
        t.guasto = new Exception("prova muta");
        new VoceLettore(magazzino, t, Runnable::run).scarica();
        assertFalse(magazzino.installato());
        assertEquals("lettore-it-6", t.scelta);
    }

    @Test public void cancellazioneFallita_laSceltaSalvataResta() {
        Telefono t = new Telefono();
        VoceLettore v = new VoceLettore(magazzino, t, Runnable::run);
        v.scarica();
        assertEquals("lettore-it-4", t.scelta);
        t.fermaFallisce = true;
        assertFalse(v.elimina());
        assertEquals("lettore-it-4", t.scelta);
    }

    @Test public void annullaArrivatoAFineScaricamento_nonAvvelenaIlProssimo() {
        Telefono t = new Telefono();
        VoceLettore v = new VoceLettore(magazzino, t, Runnable::run);
        boolean[] accettato = {false};
        /* toString() viene chiamato tra la fine dello scaricamento e la sua chiusura:
           è l'istante esatto della corsa, senza contare sulla velocità della macchina */
        t.spazio = () -> { throw new IllegalStateException() {
            @Override public String toString() { accettato[0] = v.annulla(); return "caduto"; }
        }; };
        v.scarica();
        assertTrue(accettato[0]);
        assertEquals("annulla ha detto sì: risulta annullato", "", t.ultima.motivo);
        t.spazio = () -> Long.MAX_VALUE;
        v.scarica();
        assertEquals("pronta", t.ultima.stato);
    }

    @Test public void senzaETagForte_nonSiPrometteDiRiprendere() {
        etag = "W/\"v1\"";
        tagliaDopo = 100_000;
        magazzino.attesa = ms -> { throw new InterruptedException(); };
        Telefono t = new Telefono();
        VoceLettore v = new VoceLettore(magazzino, t, Runnable::run);
        v.scarica();
        assertEquals("scaricabile", t.ultima.stato);
        assertEquals(0, t.ultima.scaricati);
        assertEquals(0, v.adesso().scaricati);
    }

    @Test public void motoreCheNonRisponde_nonVuolDireNessunaVoceNaturale() {
        Telefono t = new Telefono();
        t.muto = true;
        VoceLettore v = new VoceLettore(magazzino, t, Runnable::run);
        v.scarica();
        assertEquals("pronta", t.ultima.stato);
        assertFalse(t.ultima.scelta);
        assertEquals("", t.scelta);
    }

    /** Il limite proprio del collaudo, per un blocco che la Memoria non vede. Il tempo è finto. */
    @Test public void collaudoOltreIlLimite_siSmetteDiAspettare() throws Exception {
        Telefono t = new Telefono();
        CountDownLatch dentro = new CountDownLatch(1), esci = new CountDownLatch(1);
        AtomicLong ora = new AtomicLong();
        VoceLettore.Casa lenta = new Delega(t) {
            @Override public boolean collauda() throws Exception {
                dentro.countDown();
                assertTrue(esci.await(20, TimeUnit.SECONDS));
                return true;
            }
        };
        VoceLettore v = new VoceLettore(magazzino, lenta, r -> { Thread f = new Thread(r); f.setDaemon(true); f.start(); });
        v.ora = ora::get;
        v.passo = 5;
        try {
            v.scarica();
            assertTrue(dentro.await(10, TimeUnit.SECONDS));
            assertEquals("preparo", v.adesso().motivo);
            ora.set(VoceLettore.COLLAUDO_MS);
            assertTrue(t.finita.await(10, TimeUnit.SECONDS));
            assertEquals("no:guasta", t.ultima.stato + ":" + t.ultima.motivo);
        } finally { esci.countDown(); }
    }

    /** Il telefono di prova, con un pezzo da cambiare. */
    private static class Delega implements VoceLettore.Casa {
        private final VoceLettore.Casa c;
        Delega(VoceLettore.Casa c) { this.c = c; }
        @Override public boolean adatto() { return c.adatto(); }
        @Override public boolean bloccata() { return c.bloccata(); }
        @Override public void sblocca() { c.sblocca(); }
        @Override public long spazioLibero() { return c.spazioLibero(); }
        @Override public void ferma() throws Exception { c.ferma(); }
        @Override public void senzaModello(Runnable via) throws Exception { c.senzaModello(via); }
        @Override public void riapplica() { c.riapplica(); }
        @Override public List<Voci.Voce> vociDelMotore() { return c.vociDelMotore(); }
        @Override public boolean collauda() throws Exception { return c.collauda(); }
        @Override public void notizia(VociNaturali.Riga r) { c.notizia(r); }
        @Override public String scelta() { return c.scelta(); }
        @Override public void scegli(String n) { c.scegli(n); }
    }

    @Test public void annullaUnaVolta_eDuranteLaPreparazioneNonSiAccetta() {
        Telefono t = new Telefono();
        VoceLettore v = new VoceLettore(magazzino, t, Runnable::run);
        List<Boolean> risposte = new ArrayList<>();
        t.spazio = () -> { risposte.add(v.annulla()); risposte.add(v.annulla()); return Long.MAX_VALUE; };
        assertTrue(v.scarica());
        assertEquals("[true, false]", risposte.toString());
        assertEquals("scaricabile", t.ultima.stato);
        assertEquals("", t.ultima.motivo);
        assertFalse(magazzino.installato());
        risposte.clear();
        t.spazio = () -> Long.MAX_VALUE;
        t.duranteLaDomanda = () -> risposte.add(v.annulla()); // a «preparo» già annunciato
        assertTrue(v.scarica());
        assertEquals("[false]", risposte.toString());
        assertEquals("pronta", t.ultima.stato);
    }

    @Test public void annullatoMentreSiComincia_laPreparazioneNonParte() throws Exception {
        Magazzino.Annullo suo = new Magazzino.Annullo();
        scarica();                       // già installata: resta solo il «preparo»
        try {
            magazzino.scarica(() -> Long.MAX_VALUE, new Magazzino.Avanzamento() {
                @Override public void passo(long n, long totali) { }
                @Override public void preparo() { suo.segna(); }
            }, suo);
            fail();
        } catch (Magazzino.Guasto g) { assertEquals("annullato", g.motivo); }
        scarica();
    }
}
