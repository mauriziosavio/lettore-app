package com.mauriziosavio.lettore;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.List;
import java.util.Random;

/** Motori capricciosi e dita impazienti, a caso ma ripetibili (il seme è nel messaggio). */
public class CasoTest extends BancoDiProva {
    private static final int SEMI = 1500;

    private void motoreCapriccioso(Random r) {
        motore.diceInizio = r.nextInt(6) != 0;
        motore.diceParole = r.nextBoolean();
        motore.accettaSilenzi = r.nextInt(6) != 0;
        motore.silenziVeri = r.nextInt(6) != 0;
        motore.silenziInErrore = r.nextInt(8) == 0;
        motore.fineDoppia = r.nextInt(4) == 0;
        motore.consegnaAncheDopoFerma = r.nextInt(3) == 0;
        motore.haRiserva = r.nextBoolean();
        motore.generativa = r.nextInt(3) == 0;
    }

    /** Senza interventi il testo si sente tutto e in ordine; un guasto può fermare la
     *  lettura (con avviso) ma mai farle saltare una frase. */
    @Test public void nessunaFraseSaltataPerUnErrore() {
        for (int seme = 0; seme < SEMI; seme++) {
            monta();
            Random r = new Random(seme);
            motoreCapriccioso(r);
            int guasti = r.nextInt(30);
            motore.copione = t -> {
                int x = r.nextInt(100);
                if (x >= guasti) return MotoreFinto.Sorte.NORMALE;
                MotoreFinto.Sorte[] s = { MotoreFinto.Sorte.ERRORE, MotoreFinto.Sorte.ERRORE_RETE,
                    MotoreFinto.Sorte.BLOCCATA, MotoreFinto.Sorte.SENZA_NOTIZIE };
                return s[x % 4];
            };
            List<String> f = frasi(25);
            leggi(f, 0);
            orologio.avanza(3 * 3600_000L);
            String dove = "seme " + seme;
            assertFalse(dove, regia.suona());
            assertTrue(dove, casa.ha("fine:-1:false") || casa.quanti("errore:") > 0);
            int prima = -1;
            for (String t : motore.testiSentiti()) {
                int i = f.indexOf(t);
                assertTrue(dove + ": dalla " + prima + " alla " + i, i == prima || i == prima + 1);
                prima = i;
            }
            if (casa.ha("fine:-1:false")) assertEquals(dove, 24, prima);
        }
    }

    /** Qualunque cosa si tocchi, "in lettura" vuol dire che la voce esce entro poco. */
    @Test public void maiMutiConScrittoInLettura() {
        for (int seme = 0; seme < SEMI; seme++) {
            monta();
            Random r = new Random(seme);
            motoreCapriccioso(r);
            motore.copione = t -> {
                int x = r.nextInt(100);
                return x < 20 ? MotoreFinto.Sorte.values()[1 + x % 6] : MotoreFinto.Sorte.NORMALE;
            };
            List<String> f = frasi(400);
            leggi(f, 0);
            for (int k = 0; k < 40; k++) {
                orologio.avanza(r.nextInt(6_000));
                switch (r.nextInt(9)) {
                    case 0: regia.pausa(); break;
                    case 1: regia.salta(r.nextInt(400), 0, r.nextBoolean()); break;
                    case 2: regia.salta(-1, 0.8f + r.nextFloat(), regia.suona()); break;
                    case 3: regia.voceCambiata(); break;
                    case 4: regia.focusSospeso(); break;
                    case 5: regia.focusTornato(); break;
                    case 6: regia.spostati(r.nextBoolean() ? 1 : -1); break;
                    case 7: regia.salta(-1, 0, true); break;
                    default: motore.ferma(); // il motore perde la coda senza dirlo
                }
                assertTrue("seme " + seme, regia.pos() >= 0 && regia.pos() < 400);
            }
            for (int k = 0; k < 20 && regia.suona(); k++) {
                int prima = motore.sentiti.size();
                orologio.avanza(4 * 60_000);
                assertTrue("seme " + seme + ": muto per 4 minuti",
                    !regia.suona() || motore.sentiti.size() > prima);
            }
            regia.pausa();
            int n = motore.sentiti.size();
            orologio.avanza(3600_000);
            assertEquals("seme " + seme + ": dopo la pausa si tace", n, motore.sentiti.size());
        }
    }
}
