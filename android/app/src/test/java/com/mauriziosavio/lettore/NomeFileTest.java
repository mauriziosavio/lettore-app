package com.mauriziosavio.lettore;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertArrayEquals;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Il nome dei libri che arrivano da altre app: spesso senza estensione, o col tipo sbagliato. */
public class NomeFileTest {
    private static final String DOCX = "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
    @Rule public TemporaryFolder cartella = new TemporaryFolder();

    private File con(String testo) throws Exception {
        File f = cartella.newFile();
        try (OutputStream o = new FileOutputStream(f)) { o.write(testo.getBytes(StandardCharsets.ISO_8859_1)); }
        return f;
    }

    private File zip(String... voci) throws Exception {
        File f = cartella.newFile();
        try (ZipOutputStream z = new ZipOutputStream(new FileOutputStream(f))) {
            for (String v : voci) { z.putNextEntry(new ZipEntry(v)); z.write(1); z.closeEntry(); }
        }
        return f;
    }

    @Test public void f11_unFornitoreBloccatoNonMetteInCodaIlProssimo() throws Exception {
        ExecutorService fili = NomeFile.copisti("prova");
        CountDownLatch dentro = new CountDownLatch(1), sblocca = new CountDownLatch(1);
        try {
            // Simula un fornitore che non sente neanche la richiesta di chiusura.
            Future<?> primo = fili.submit(() -> { dentro.countDown(); sblocca.await(); return null; });
            assertTrue(dentro.await(2, TimeUnit.SECONDS));
            Future<Long> secondo = fili.submit(() -> NomeFile.copia(new ByteArrayInputStream(new byte[8]),
                new ByteArrayOutputStream(), 10, -1, () -> false));
            assertEquals(8, secondo.get(2, TimeUnit.SECONDS).longValue());
            assertFalse(primo.isDone());
            assertThrows(RejectedExecutionException.class, () -> {
                for (int i = 0; i < 10; i++) fili.submit(() -> { sblocca.await(); return null; });
            });
        } finally {
            sblocca.countDown();
            fili.shutdownNow();
        }
    }

    @Test public void f11_dopoLAnnullamentoNonSiRilegge() {
        ByteArrayInputStream in = new ByteArrayInputStream(new byte[10]);
        assertThrows(IOException.class, () -> NomeFile.copia(in, new ByteArrayOutputStream(), 10, -1, () -> true));
        assertEquals(10, in.available());
    }

    @Test public void f12_cartellePrivateEAltriNomiDellaStessaCartella() {
        String casa = "/mnt/expand/vol/user/10/lettore";
        for (String p : new String[]{casa, casa + "/files/libro.json", "/data/user/10/lettore/f",
                "/data/user_de/10/lettore/f", "/data/data/lettore/f", "/proc/self/fd/8",
                "/storage/emulated/0/Android/data/lettore/x", "/sdcard/Android/obb/lettore/x"})
            assertTrue(p, NomeFile.privato(p, "lettore", casa));
        assertFalse(NomeFile.privato(casa + "2/libro.txt", "lettore", casa));
        assertFalse(NomeFile.privato("/sdcard/Download/Libro.pdf", "lettore", casa));
    }

    @Test public void f13_mancanoByteMaLaFineSembraNormale() {
        for (int arrivati : new int[]{0, 7}) {
            ByteArrayInputStream in = new ByteArrayInputStream(new byte[arrivati]);
            assertThrows(EOFException.class, () -> NomeFile.copia(in, new ByteArrayOutputStream(), 10, 8, () -> false));
        }
    }

    @Test public void f13_laMisuraDichiarataNonTroncaENonScavalcaIlLimite() throws Exception {
        byte[] libro = new byte[100_000];
        libro[libro.length - 1] = 7;
        for (int attesi : new int[]{-1, 0, 3, libro.length}) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            assertEquals(libro.length, NomeFile.copia(new ByteArrayInputStream(libro), out,
                libro.length, attesi, () -> false));
            assertArrayEquals(libro, out.toByteArray());
            assertThrows(NomeFile.TroppoGrande.class, () -> NomeFile.copia(new ByteArrayInputStream(libro),
                new ByteArrayOutputStream(), libro.length - 1, attesi, () -> false));
        }
    }

    @Test public void f23_ogniSelettoreHaLaSuaCopia() throws Exception {
        File dir = cartella.getRoot();
        File a = NomeFile.nuovaCopia(dir), b = NomeFile.nuovaCopia(dir);
        assertNotEquals(a, b);
        assertTrue(NomeFile.ritrovaCopia(dir, b.getName()).delete());
        assertTrue(NomeFile.ritrovaCopia(dir, a.getName()).isFile());
        assertNull(NomeFile.ritrovaCopia(dir, "../" + a.getName()));
        assertNull(NomeFile.ritrovaCopia(dir, "libro.json"));
    }

    @Test public void unNomeBuonoNonSiTocca() throws Exception { // o cambierebbe la chiave del segnalibro
        File f = con("%PDF-1.7");
        for (String n : new String[]{"Il mare d'inverno.pdf", "BOZZA_2.DOCX", "a.b.c.epub", "x.fb2.zip", "note (1).txt", "vecchio.doc", "k.azw3"})
            assertEquals(n, NomeFile.completo(n, "application/octet-stream", f));
    }

    @Test public void senzaEstensioneSiGuardaDentro() throws Exception {
        assertEquals("Libro.pdf", NomeFile.completo(null, null, con("%PDF-1.4 …")));
        assertEquals("DOC-20261224-WA0003.pdf", NomeFile.completo("DOC-20261224-WA0003", "application/octet-stream", con("\n\n%PDF-1.4")));
        assertEquals("a.epub", NomeFile.completo("a", null, zip("mimetype", "META-INF/container.xml", "OEBPS/1.xhtml")));
        assertEquals("a.docx", NomeFile.completo("a", "application/zip", zip("[Content_Types].xml", "word/document.xml")));
        assertEquals("a.fb2.zip", NomeFile.completo("a.zip", "application/zip", zip("Romanzo.FB2")));
        assertEquals("a.epub", NomeFile.completo("a.epub.zip", "application/zip", zip("META-INF/container.xml")));
        assertEquals("a.fb2", NomeFile.completo("a", "application/octet-stream", con("<?xml version=\"1.0\"?>\n<FictionBook xmlns=\"x\">")));
        assertEquals("a.xml.fb2", NomeFile.completo("a.xml", "text/xml", con("<FictionBook>")));
        assertEquals("a.mobi", NomeFile.completo("a", null, con(new String(new char[60]).replace('\0', 'x') + "BOOKMOBI")));
    }

    @Test public void altrimentiValeIlTipoDichiarato() throws Exception {
        File f = con("Era una notte buia.");
        assertEquals("appunti.txt", NomeFile.completo("appunti", "text/plain; charset=utf-8", f));
        assertEquals("note.md.txt", NomeFile.completo("note.md", "text/plain", f));
        assertEquals("a.docx", NomeFile.completo("a", DOCX, f)); // rovinato: lo dirà la pagina
        assertEquals("foto.jpg", NomeFile.completo("foto.jpg", "image/jpeg", f));
        assertEquals("altro.zip", NomeFile.completo("altro.zip", "application/zip", zip("x.txt")));
        assertNull(NomeFile.daContenuto(new File(cartella.getRoot(), "sparito")));
    }

    @Test public void nomiStrani() {
        assertEquals("passwd", NomeFile.pulito("../../etc/passwd"));
        assertEquals("b.pdf", NomeFile.pulito("C:\\Libri\\b.pdf"));
        assertEquals("Libro", NomeFile.pulito("  "));
        assertEquals("Libro", NomeFile.pulito(".."));
        assertEquals("a b.pdf", NomeFile.pulito("a\nb.pdf"));
        String lungo = NomeFile.pulito(new String(new char[400]).replace('\0', 'a') + ".epub");
        assertEquals(200, lungo.length());
        assertEquals(".epub", lungo.substring(195));
    }
}
