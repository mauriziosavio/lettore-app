package com.mauriziosavio.lettore;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

public class BraniTest {
    private static List<String> parti(String t, int max) {
        List<String> l = new ArrayList<>();
        for (int da = 0; da < t.length(); ) {
            int a = Brani.fine(t, da, max);
            assertTrue("si avanza sempre", a > da);
            l.add(t.substring(da, a));
            da = Brani.prossimo(t, a);
        }
        return l;
    }

    @Test public void unaFraseCortaRestaIntera() {
        assertEquals(1, parti("Una frase qualunque, con la sua virgola.", 150).size());
    }

    @Test public void siTagliaAllaPunteggiaturaPiuForte() {
        assertEquals(Arrays.asList(
            "Era una notte buia, tempestosa, e il vento portava le foglie fino alla porta di casa;",
            "nessuno, a quell'ora, avrebbe avuto il coraggio di uscire a vedere chi bussava, neppure lui."),
            parti("Era una notte buia, tempestosa, e il vento portava le foglie fino alla porta di casa; "
                + "nessuno, a quell'ora, avrebbe avuto il coraggio di uscire a vedere chi bussava, neppure lui.", 150));
    }

    @Test public void iNumeriNonSiSpezzanoEPesanoDiPiu() {
        for (String p : parti("Totale 1.234,56 euro, poi 7.890,12 euro, poi 3.456,78 euro, e ancora 9.012,34 euro, infine 5,5", 60)) {
            assertTrue(p, p.length() < 60);
            assertTrue("numero spezzato: " + p, !p.matches(".*\\d[.,]?$") || p.endsWith("5,5"));
        }
    }

    @Test public void nullaSiPerdeENienteSuperaIlTetto() {
        Random r = new Random(7);
        String alfabeto = "abcdeèò  ,;.:1234  ";
        for (int giro = 0; giro < 3000; giro++) {
            StringBuilder b = new StringBuilder("x");
            for (int k = r.nextInt(500); k > 0; k--) b.append(alfabeto.charAt(r.nextInt(alfabeto.length())));
            String t = b.toString();
            StringBuilder riunito = new StringBuilder();
            for (String p : parti(t, 150)) { assertTrue(p.length() <= 150); riunito.append(p); }
            assertEquals(t.replaceAll("\\s", ""), riunito.toString().replaceAll("\\s", ""));
        }
    }

    @Test public void unaParolaInterminabileNonSpezzaUnCarattereDoppio() {
        StringBuilder b = new StringBuilder("a");
        for (int k = 0; k < 200; k++) b.append("\uD83D\uDE00");
        for (String p : parti(b.toString(), 150)) assertTrue(!Character.isHighSurrogate(p.charAt(p.length() - 1)));
    }
}
