package com.mauriziosavio.lettore;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;

public class VociTest {
    private static Voci.Voce voce(String nome, String lingua, int qualita, boolean rete, boolean manca) {
        return new Voci.Voce(nome, lingua, qualita, 200, rete, manca);
    }

    @Test public void n3_laRiservaEItalianaInstallataESenzaRete() {
        assertEquals("it-it-x-itb-local", Voci.ripiego(Arrays.asList(
            voce("it-it-x-kda-network", "it", 500, true, false),
            voce("it-it-x-itd-local", "it", 500, false, true),
            voce("en-us-x-sfg-local", "en", 500, false, false),
            voce("it-it-x-itc-local", "it", 300, false, false),
            voce("it-it-x-itb-local", "it", 400, false, false)), "it-it-x-kda-network").nome);
    }

    @Test public void n3_nonSiRipiegaSullaStessaVoce() {
        assertNull(Voci.ripiego(Collections.singletonList(
            voce("it-it-x-itb-local", "it", 400, false, false)), "it-it-x-itb-local"));
    }
}
