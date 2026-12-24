package com.mauriziosavio.lettore;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.Map;

/** Il catalogo di Android Auto parla solo del testo che sta in libro.json. */
public class CatalogoTest {
    @Rule public final TemporaryFolder cartella = new TemporaryFolder();

    private static final class Morte extends Error { }

    /** Preferenze finte; il processo può morire prima o dopo la scrittura numero "quando". */
    private static final class Finto implements LibroSuDisco.Deposito {
        final Map<String, String> m = new HashMap<>();
        int scritture = 0, quando = 0;
        boolean dopo;
        @Override public String leggi(String campo) { return m.get(campo); }
        @Override public void scrivi(String... cv) {
            boolean muore = ++scritture == quando;
            if (muore && !dopo) throw new Morte();
            for (int i = 0; i < cv.length; i += 2)
                if (cv[i + 1] == null) m.remove(cv[i]); else m.put(cv[i], cv[i + 1]);
            if (muore) throw new Morte();
        }
    }

    private static Finto finto(String... cv) {
        Finto f = new Finto();
        f.scrivi(cv);
        return f;
    }

    private static byte[] b(String s) { return s.getBytes(StandardCharsets.UTF_8); }

    /** Come JSONObject.toString() di Android, con il testo in testa e l'identità in coda. */
    private static String json(String titolo, String chiave, String versione) {
        return "{\"frasi\":[\"Uno.\"],\"capitoli\":[],\"rate\":1,\"titolo\":\"" + titolo + "\",\"numPages\":12,"
            + "\"chiave\":\"" + chiave + "\"" + (versione != null ? ",\"versione\":\"" + versione + "\"" : "") + "}";
    }

    private File libro() { return new File(cartella.getRoot(), "libro.json"); }
    private File copertina() { return new File(cartella.getRoot(), "copertina.img"); }

    private void scriviLibro(String titolo, String chiave, String versione) {
        assertTrue(LibroSuDisco.sostituisci(libro(), b(json(titolo, chiave, versione)), () -> { }));
    }

    private void salva(Finto c, String titolo, String chiave, String versione, String cop) {
        scriviLibro(titolo, chiave, versione);
        LibroSuDisco.pubblica(c, copertina(), new LibroSuDisco.Testata(chiave, versione, titolo, 12),
            "capitoli di " + titolo, cop != null ? b(cop) : null);
    }

    private LibroSuDisco.Annuncio annuncio(Finto catalogo, Finto vecchio) {
        return LibroSuDisco.annuncio(LibroSuDisco.testata(libro()), catalogo, vecchio);
    }

    /** Qualunque cosa si annunci dev'essere del libro titolo. */
    private void controlla(Finto c, String titolo, String chiave) throws Exception {
        LibroSuDisco.Annuncio a = annuncio(c, new Finto());
        assertEquals(titolo, a.titolo);
        if (a.capitoli != null) assertEquals("capitoli di " + titolo, a.capitoli);
        if (a.copertina && copertina().exists())
            assertEquals("copertina di " + chiave, immagine());
    }

    private String immagine() throws Exception {
        return new String(Files.readAllBytes(copertina().toPath()), StandardCharsets.UTF_8);
    }

    private void morteAOgniPasso(String chiaveB, String versioneB, boolean conCopertina) throws Exception {
        String copB = conCopertina ? "copertina di " + chiaveB : null;
        /* morte fra la sostituzione del file e la prima scrittura */
        Finto c = new Finto();
        salva(c, "A", "a", "1", "copertina di a");
        scriviLibro("B", chiaveB, versioneB);
        controlla(c, "B", chiaveB);
        assertNull(annuncio(c, new Finto()).capitoli);
        for (int passo = 1; passo <= 3; passo++) for (boolean dopo : new boolean[]{false, true}) {
            c = new Finto();
            salva(c, "A", "a", "1", "copertina di a");
            c.scritture = 0; c.quando = passo; c.dopo = dopo;
            try { salva(c, "B", chiaveB, versioneB, copB); } catch (Morte m) { }
            controlla(c, "B", chiaveB);
            /* e dopo quella morte si torna ad A senza copertina: non deve restare quella di B */
            c.quando = 0;
            salva(c, "A", "a", "1", null);
            LibroSuDisco.Annuncio a = annuncio(c, new Finto());
            assertEquals("capitoli di A", a.capitoli);
            if (a.copertina && copertina().exists()) assertEquals("copertina di a", immagine());
        }
    }

    @Test public void morteAOgniPassoUnAltroLibro() throws Exception {
        morteAOgniPasso("b", "1", true);
        morteAOgniPasso("b", "1", false);
    }

    @Test public void morteAOgniPassoStessoLibroTestoNuovo() throws Exception {
        morteAOgniPasso("a", "2", true);
    }

    @Test public void aPubblicazioneFinitaSiAnnunciaTutto() throws Exception {
        Finto c = new Finto();
        salva(c, "A", "a", "1", "copertina di a");
        LibroSuDisco.Annuncio a = annuncio(c, new Finto());
        assertEquals("capitoli di A", a.capitoli);
        assertTrue(a.copertina);
        assertEquals(12, a.numPages);
        salva(c, "A", "a", "2", null); // stesso libro, copertina non rimandata: resta
        a = annuncio(c, new Finto());
        assertTrue(a.copertina && copertina().exists());
        assertEquals("2", a.versione);
        salva(c, "B", "b", "1", null);
        assertFalse(annuncio(c, new Finto()).copertina);
        assertFalse(copertina().exists());
    }

    @Test public void loScrittoDallaVersioneVecchiaValeSoloPerIlSuoFile() {
        Finto vecchio = finto("chiave", "a", "titolo", "A", "numPages", "12", "capitoli", "capitoli di A");
        scriviLibro("A", "a", null);
        LibroSuDisco.Annuncio a = annuncio(new Finto(), vecchio);
        assertEquals("capitoli di A", a.capitoli);
        assertTrue(a.copertina);
        assertEquals("", a.versione);
        scriviLibro("B", "b", null); // il file di un altro libro
        assertNull(annuncio(new Finto(), vecchio).capitoli);
        scriviLibro("A", "a", "7");  // scritto da questa versione, morta prima del catalogo
        assertNull(annuncio(new Finto(), vecchio).capitoli);
        assertFalse(annuncio(new Finto(), vecchio).copertina);
    }

    @Test public void senzaLibroLeggibileNonSiAnnunciaNulla() throws Exception {
        assertNull(annuncio(new Finto(), new Finto()));
        Files.write(libro().toPath(), b("{\"frasi\":[\"a metà"));
        assertNull(annuncio(new Finto(), new Finto()));
    }

    @Test public void laCodaSiLeggeAncheDiUnLibroGrandeEConICaratteriProtetti() throws Exception {
        String frasi = String.join("", java.util.Collections.nCopies(20_000, "\"Una frase.\","));
        Files.write(libro().toPath(), b("{\"frasi\":[" + frasi + "\"Fine.\"],\"rate\":1,"
            + "\"titolo\":\"Il \\\"Gattopardo\\\",\\\"chiave\\\":\\\" 1\\/2 \\u0041è\",\"numPages\":3,"
            + "\"chiave\":\"libri\\/x.pdf|9\",\"versione\":\"\"}"));
        LibroSuDisco.Testata t = LibroSuDisco.testata(libro());
        assertEquals("Il \"Gattopardo\",\"chiave\":\" 1/2 Aè", t.titolo);
        assertEquals("libri/x.pdf|9", t.chiave);
        assertEquals("", t.versione);
        assertEquals(3, t.numPages);
    }

    /* ---- le scelte dagli elenchi ---- */

    @Test public void unaSceltaValeSoloPerIlTestoDelSuoElenco() {
        Regole.Scelta s = Regole.Scelta.di("cap:" + Regole.firma("a", "1") + ":40");
        assertEquals(40, s.frase);
        assertEquals(0, s.pagina);
        assertTrue(s.vale("a", "1"));
        assertFalse(s.vale("b", "1"));
        assertFalse(s.vale("a", "2"));
        assertEquals(7, Regole.Scelta.di("pag:" + Regole.firma("a", "1") + ":7").pagina);
        for (String id : new String[]{"riprendi", "cap:40", "pag:7", null}) {
            Regole.Scelta n = Regole.Scelta.di(id); // anche gli id senza firma: nessuna destinazione
            assertEquals(-1, n.frase);
            assertEquals(0, n.pagina);
        }
    }
}
