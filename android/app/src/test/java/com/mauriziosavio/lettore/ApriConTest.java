package com.mauriziosavio.lettore;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.util.HashSet;
import java.util.Set;

import javax.xml.parsers.DocumentBuilderFactory;

import org.junit.Test;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

/** Le dichiarazioni del manifest. Il vero abbinamento degli intent lo prova prova-emulatore. */
public class ApriConTest {
    @Test public void f27_estensioniEAliasNelFiltroGiusto() throws Exception {
        File manifest = new File("src/main/AndroidManifest.xml");
        if (!manifest.isFile()) manifest = new File("android/app/src/main/AndroidManifest.xml");
        NodeList filtri = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(manifest).getElementsByTagName("intent-filter");
        Set<String> invio = new HashSet<>(), generici = new HashSet<>(), suffissi = new HashSet<>(), vecchi = new HashSet<>();
        for (int i = 0; i < filtri.getLength(); i++) {
            Element filtro = (Element) filtri.item(i);
            String azione = ((Element) filtro.getElementsByTagName("action").item(0)).getAttribute("android:name");
            NodeList dati = filtro.getElementsByTagName("data");
            Set<String> tipi = new HashSet<>();
            for (int k = 0; k < dati.getLength(); k++) {
                String tipo = ((Element) dati.item(k)).getAttribute("android:mimeType");
                if (!tipo.isEmpty()) tipi.add(tipo);
            }
            if ("android.intent.action.SEND".equals(azione)) invio.addAll(tipi);
            if (!"android.intent.action.VIEW".equals(azione) || !tipi.contains("application/octet-stream")) continue;
            generici.addAll(tipi);
            for (int k = 0; k < dati.getLength(); k++) {
                Element d = (Element) dati.item(k);
                suffissi.add(d.getAttribute("android:pathSuffix"));
                vecchi.add(d.getAttribute("android:pathPattern"));
            }
        }
        assertTrue(generici.contains("application/x-zip-compressed"));
        assertTrue(generici.contains("text/xml"));
        assertTrue(generici.contains("application/xml"));
        assertTrue(invio.containsAll(generici));
        for (String e : new String[]{".PDF", ".DOCX", ".EPUB", ".TXT", ".FB2", ".FB2.ZIP"}) {
            assertTrue(e, suffissi.contains(e));
            String punti = "\\\\.";
            String prefisso = "";
            for (int k = 0; k < 6; k++) prefisso += ".*" + punti;
            assertTrue(e, vecchi.contains(prefisso + ".*" + e.replace(".", punti)));
        }
        assertFalse(suffissi.contains(".zip"));
        assertFalse(vecchi.contains(".*"));
    }
}
