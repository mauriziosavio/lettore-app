package com.mauriziosavio.lettore;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

public class VociTest {
    private static final String GOOGLE = "com.google.android.tts";

    private static Voci.Voce voce(String nome, String lingua, int qualita, boolean rete, boolean manca) {
        return new Voci.Voce(nome, lingua, qualita, 200, rete, manca, GOOGLE);
    }

    private static final Voci.Voce KDA_RETE = voce("it-it-x-kda-network", "it", 500, true, false);
    private static final Voci.Voce ITB = voce("it-it-x-itb-local", "it", 400, false, false);
    private static final Voci.Voce ITC = voce("it-it-x-itc-local", "it", 300, false, false);
    private static final Voci.Voce ITD_MANCA = voce("it-it-x-itd-local", "it", 500, false, true);
    private static final Voci.Voce INGLESE = voce("en-us-x-star02-local", "en", 500, false, false);
    private static final Voci.Voce STAR05 = voce("it-it-x-star05-local", "it", 300, false, false);
    private static final Voci.Voce STAR02_MANCA = voce("it-it-x-star02-local", "it", 300, false, true);

    @Test public void n3_laRiservaEClassicaItalianaInstallataESenzaRete() {
        assertEquals(ITB, Voci.ripiego(Arrays.asList(KDA_RETE, ITD_MANCA, INGLESE, STAR05, ITC, ITB), KDA_RETE.nome));
        assertNull("non si ripiega sulla stessa voce", Voci.ripiego(Collections.singletonList(ITB), ITB.nome));
    }

    @Test public void chiNonHaSceltoSenteLaGenerativaSeCe() {
        assertEquals(STAR05, Voci.predefinita(Arrays.asList(ITB, KDA_RETE, STAR05, STAR02_MANCA, INGLESE), ITB.nome));
    }

    @Test public void seNoLaMiglioreSulDispositivoEMaiInRete() {
        assertEquals(ITB, Voci.predefinita(Arrays.asList(KDA_RETE, ITC, ITB, STAR02_MANCA), KDA_RETE.nome));
        assertNull(Voci.predefinita(Arrays.asList(KDA_RETE, ITD_MANCA, INGLESE), KDA_RETE.nome));
    }

    @Test public void aPariQualitaRestaQuellaDelMotore() {
        Voci.Voce a = voce("it-it-x-ita-local", "it", 400, false, false);
        assertEquals(ITB, Voci.predefinita(Arrays.asList(a, ITB), ITB.nome));
        assertEquals(a, Voci.predefinita(Arrays.asList(ITB, a), "altra"));
    }

    @Test public void generativaSoloNelMotoreDiGoogle() {
        assertTrue(STAR05.generativa);
        assertFalse(ITB.generativa);
        assertFalse(new Voci.Voce(STAR05.nome, "it", 300, 200, false, false, "com.samsung.SMT").generativa);
        assertFalse(voce("it-it-x-star5-local", "it", 300, false, false).generativa);
        assertFalse(voce("it-it-x-star05-network", "it", 300, true, false).generativa);
    }

    @Test public void etichette() {
        List<String> e = new ArrayList<>();
        for (Voci.Riga r : Voci.elenco(Arrays.asList(KDA_RETE, ITC, STAR02_MANCA, ITB, INGLESE, STAR05), "", true))
            e.add(r.etichetta);
        assertEquals(Arrays.asList("Uomo, tono basso — predefinita", "Voce 1", "Voce 2",
            "Voce 3 (con internet)", "Donna, tono medio (da scaricare)"), e);
        assertEquals("quelle da scaricare solo su richiesta", 4,
            Voci.elenco(Arrays.asList(KDA_RETE, ITC, STAR02_MANCA, ITB, INGLESE, STAR05), "", false).size());
    }

    @Test public void ripiego_siProvanoTutteLeClassicheFinoAQuellaAccettata() {
        List<Voci.Voce> tutte = Arrays.asList(STAR05, ITB, ITC);
        Voci.Voce prima = Voci.ripiego(tutte, null);
        List<String> provate = new java.util.ArrayList<>();
        Voci.Voce seconda = Voci.ripiego(tutte, null, v -> { provate.add(v.nome); return v != prima; });
        assertEquals(2, provate.size());
        assertEquals(prima.nome, provate.get(0));
        org.junit.Assert.assertNotEquals(prima.nome, seconda.nome);
        org.junit.Assert.assertFalse(seconda.generativa);
        provate.clear();
        org.junit.Assert.assertNull("finite: lo si dice", Voci.ripiego(tutte, null, v -> { provate.add(v.nome); return false; }));
        assertEquals("una volta ciascuna, e mai la generativa", 2, provate.size());
    }

    @Test public void leOttoVociDiGoogle() {
        String[][] attese = {{"02", "Donna, tono medio"}, {"04", "Uomo, tono medio-alto"}, {"05", "Uomo, tono basso"},
            {"08", "Donna, tono basso"}, {"11", "Uomo, voce giovane"}, {"12", "Donna, tono medio-alto"},
            {"13", "Uomo, tono medio"}, {"16", "Donna, tono medio-basso"}, {"20", "Voce generativa 20"}};
        for (String[] a : attese) {
            Voci.Voce v = voce("it-it-x-star" + a[0] + "-local", "it", 300, false, false);
            assertEquals(a[1] + " — predefinita", Voci.elenco(Collections.singletonList(v), "", false).get(0).etichetta);
        }
    }

    /** 11,8 secondi di modello, a 70 ms per lettera; più lenti si taglia prima, più veloci no. */
    @Test public void ilTettoDelleGenerativeAOgniVelocita() {
        assertEquals(150, Voci.limiteGenerative(1f));
        assertEquals(150, Voci.limiteGenerative(1.75f));
        assertEquals(131, Voci.limiteGenerative(0.8f));
        for (float v : new float[]{0.5f, 0.8f, 0.9f, 1f, 1.5f})
            org.junit.Assert.assertTrue(v + "×", Voci.limiteGenerative(v) * 70 / Marcatori.ritmo(v) < 11_800);
    }
}
