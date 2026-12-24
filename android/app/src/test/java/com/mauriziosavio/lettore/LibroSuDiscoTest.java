package com.mauriziosavio.lettore;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** libro.json: chi lo annuncia deve parlare dello stesso libro che c'è dentro. */
public class LibroSuDiscoTest {
    @Rule public final TemporaryFolder cartella = new TemporaryFolder();

    private static byte[] b(String s) { return s.getBytes(StandardCharsets.UTF_8); }

    @Test public void v9_siAnnunciaSoloDopoAverSostituitoIlFile() throws Exception {
        File f = new File(cartella.getRoot(), "libro.json");
        String[] visto = {null};
        Runnable annuncia = () -> {
            try { visto[0] = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8); }
            catch (Exception e) { throw new AssertionError(e); }
        };
        assertTrue(LibroSuDisco.sostituisci(f, b("primo"), annuncia));
        assertEquals("primo", visto[0]);
        assertTrue(LibroSuDisco.sostituisci(f, b("secondo"), annuncia));
        assertEquals("secondo", visto[0]);
        assertFalse(new File(cartella.getRoot(), "libro.json.tmp").exists());
    }

    @Test public void v9_seLaScritturaFallisceNonCambiaNulla() throws Exception {
        /* il posto del file provvisorio è occupato: come un disco pieno, non si scrive */
        File f = cartella.newFile("libro.json");
        Files.write(f.toPath(), b("vecchio"));
        cartella.newFolder("libro.json.tmp", "dentro");
        boolean[] annunciato = {false};
        assertFalse(LibroSuDisco.sostituisci(f, b("nuovo"), () -> annunciato[0] = true));
        assertFalse(annunciato[0]);
        assertArrayEquals(b("vecchio"), Files.readAllBytes(f.toPath()));
    }

    @Test public void v9_seIlCambioDiNomeFallisceNonSiAnnuncia() throws Exception {
        File f = cartella.newFolder("libro.json");
        new File(f, "x").createNewFile();
        boolean[] annunciato = {false};
        assertFalse(LibroSuDisco.sostituisci(f, b("nuovo"), () -> annunciato[0] = true));
        assertFalse(annunciato[0]);
    }

    @Test public void v9_aFreddoSiLeggeSoloIlLibroAnnunciatoNellaSuaVersione() {
        assertTrue(LibroSuDisco.combacia("A", "2", "A", "2"));
        assertFalse("il file è del libro di prima", LibroSuDisco.combacia("A", "2", "B", "2"));
        assertFalse("testo di un'altra versione: il segno non vale", LibroSuDisco.combacia("A", "1", "A", "2"));
        assertFalse(LibroSuDisco.combacia("A", "1", "", null));
        /* chi arriva da una versione precedente non ha la versione nelle preferenze */
        assertTrue(LibroSuDisco.combacia("A", "1", "A", null));
        assertTrue(LibroSuDisco.combacia("", "", "", null));
    }
}
