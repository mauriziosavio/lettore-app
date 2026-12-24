package com.mauriziosavio.lettore;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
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
