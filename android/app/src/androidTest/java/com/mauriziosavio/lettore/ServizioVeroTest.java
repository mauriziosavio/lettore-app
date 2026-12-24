package com.mauriziosavio.lettore;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.content.ComponentName;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.SystemClock;
import android.support.v4.media.MediaBrowserCompat;

import androidx.core.content.ContextCompat;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.getcapacitor.JSObject;
import com.getcapacitor.PluginCall;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;

/**
 * Il servizio di lettura e il suo ponte, dalle porte vere: quelle che la JVM non apre.
 * Nessuna prova ha bisogno che la voce parli.
 */
@RunWith(AndroidJUnit4.class)
public class ServizioVeroTest {
    private final Context c = InstrumentationRegistry.getInstrumentation().getTargetContext();
    private final List<JSObject> eventi = new CopyOnWriteArrayList<>();
    private final List<JSObject> risposte = new CopyOnWriteArrayList<>();
    private LetturaServicePlugin ponte;
    private volatile boolean negato = false; // Android non lascia avviare il servizio in primo piano

    private static void sulPrincipale(Runnable r) {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(r);
    }

    private static void aspetta(String cosa, BooleanSupplier s) {
        long fine = SystemClock.elapsedRealtime() + 30_000;
        while (!s.getAsBoolean()) {
            if (SystemClock.elapsedRealtime() > fine) throw new AssertionError("mai: " + cosa);
            SystemClock.sleep(50);
        }
    }

    private SharedPreferences prefs() { return c.getSharedPreferences("lettura", Context.MODE_PRIVATE); }

    private boolean evento(String azione, String campo, String valore) {
        for (JSObject o : eventi)
            if (azione.equals(o.optString("azione")) && valore.equals(o.optString(campo))) return true;
        return false;
    }

    private PluginCall chiamata(String dati) throws Exception {
        return new PluginCall(null, "LetturaService", "1", "prova", new JSObject(dati)) {
            @Override public void resolve(JSObject o) { risposte.add(o); }
            @Override public void resolve() { }
        };
    }

    private long passo() {
        long[] p = new long[1];
        sulPrincipale(() -> p[0] = ReadingService.passoCorrente());
        return p[0];
    }

    /** Quello che Android Auto vede sfogliando una cartella. */
    private List<String> sfoglia(String cartella) {
        final List<String> ids = new CopyOnWriteArrayList<>();
        final boolean[] arrivato = {false};
        final MediaBrowserCompat[] auto = new MediaBrowserCompat[1];
        sulPrincipale(() -> {
            auto[0] = new MediaBrowserCompat(c, new ComponentName(c, ReadingService.class),
                new MediaBrowserCompat.ConnectionCallback() {
                    @Override public void onConnected() {
                        auto[0].subscribe(cartella, new MediaBrowserCompat.SubscriptionCallback() {
                            @Override public void onChildrenLoaded(String id, List<MediaBrowserCompat.MediaItem> voci) {
                                for (MediaBrowserCompat.MediaItem v : voci) ids.add(v.getMediaId());
                                arrivato[0] = true;
                            }
                        });
                    }
                }, null);
            auto[0].connect();
        });
        aspetta("l'elenco " + cartella, () -> {
            boolean[] si = new boolean[1];
            sulPrincipale(() -> si[0] = arrivato[0]);
            return si[0];
        });
        sulPrincipale(() -> auto[0].disconnect());
        return ids;
    }

    /** Il timer «Fine del capitolo» scelto dalla pagina col libro chiave a schermo (null = non lo dice). */
    private void confiniDi(String chiave, int fine) throws Exception {
        PluginCall timer = chiamata("{\"minuti\":0,\"fineCapitolo\":true,\"fini\":[" + fine + "]"
            + (chiave != null ? ",\"chiave\":\"" + chiave + "\"" : "") + "}");
        sulPrincipale(() -> ponte.timer(timer));
        sulPrincipale(() -> { });
    }

    /** Servizio spento, nessun timer, nessun libro finito di prima. */
    private void pulisci() {
        ReadingService.fermaStatica();
        aspetta("il servizio spento", () -> !ReadingService.vivo());
        sulPrincipale(() -> { });
        prefs().edit().clear().commit();
    }

    @Before public void monta() {
        pulisci();
        sulPrincipale(() -> {
            ponte = new LetturaServicePlugin() {
                @Override public Context getContext() {
                    return !negato ? c : new ContextWrapper(c) {
                        @Override public ComponentName startForegroundService(Intent i) {
                            throw new IllegalStateException("negato");
                        }
                    };
                }
                @Override protected void notifyListeners(String nome, JSObject o) { eventi.add(o); }
            };
            ponte.load();
        });
    }

    @After public void smonta() {
        sulPrincipale(() -> ponte.handleOnDestroy());
        pulisci();
    }

    @Test public void unTimerSopravviveAlServizioSoloSfogliato() {
        sulPrincipale(() -> ReadingService.timerStatico(c, 45, false, 0, null, null, () -> { }));
        final MediaBrowserCompat[] auto = new MediaBrowserCompat[1];
        sulPrincipale(() -> { // come Android Auto: si collega per sfogliare, e se ne va
            auto[0] = new MediaBrowserCompat(c, new ComponentName(c, ReadingService.class),
                new MediaBrowserCompat.ConnectionCallback(), null);
            auto[0].connect();
        });
        aspetta("collegato", () -> {
            boolean[] si = new boolean[1];
            sulPrincipale(() -> si[0] = auto[0].isConnected());
            return si[0] && ReadingService.vivo();
        });
        sulPrincipale(() -> auto[0].disconnect());
        aspetta("il servizio distrutto", () -> !ReadingService.vivo());
        assertEquals(45, ReadingService.timerCorrente().minuti(), 0);
        assertTrue(ReadingService.timerCorrente().resto(SystemClock.elapsedRealtime()) > 44 * 60_000L);
    }

    @Test public void chiusaLActivityTimerEStatisticheNonSiPerdono() throws Exception {
        PluginCall timer = chiamata("{\"minuti\":45}");
        PluginCall stat = chiamata("{\"totale\":7200,\"libri\":3,\"oggi\":0}");
        sulPrincipale(() -> { // nello stesso giro: niente di accodato ha ancora fatto in tempo a girare
            ponte.timer(timer);
            ponte.unisciStat(stat);
            ponte.handleOnDestroy();
        });
        sulPrincipale(() -> { });
        assertEquals(45, ReadingService.timerCorrente().minuti(), 0);
        assertEquals(7200, prefs().getLong("statTot", 0));
        assertEquals(3, prefs().getInt("statLibri", 0));
    }

    @Test public void unTimerRimessoInPariConservaLaScelta() throws Exception {
        PluginCall timer = chiamata("{\"minuti\":35,\"di\":45}");
        sulPrincipale(() -> ponte.timer(timer));
        sulPrincipale(() -> { });
        assertEquals(45, ReadingService.timerCorrente().minuti(), 0);
        assertTrue(ReadingService.timerCorrente().resto(SystemClock.elapsedRealtime()) <= 35 * 60_000L);
        sulPrincipale(ReadingService::fermaStatica); // lo stop lo disdice, e la pagina lo viene a sapere
        sulPrincipale(() -> { });
        assertTrue(evento("timer", "annullato", "true"));
        assertEquals(0, ReadingService.timerCorrente().minuti(), 0);
    }

    @Test public void unSaltoRifiutatoNonCambiaLaVelocitaUnoAccettatoHaRisposta() {
        prefs().edit().putFloat("rate", 1f).commit();
        final Boolean[] ok = new Boolean[1];
        long prima = passo();
        sulPrincipale(() -> ReadingService.saltaStatica(c, 3, 2f, true, "altro", prima + 1, (si, quale) -> ok[0] = si));
        aspetta("la risposta", () -> ok[0] != null);
        assertFalse(ok[0]);
        assertEquals(1f, prefs().getFloat("rate", 0), 0);
        assertEquals("un comando rifiutato non fa avanzare il passo", prima, passo());
        final Boolean[] serve = new Boolean[1];
        sulPrincipale(() -> ReadingService.riprendiStatica(c, "altro", "1", 3, 2f, false, prima + 2, s -> serve[0] = s));
        aspetta("la risposta", () -> serve[0] != null);
        assertTrue(serve[0]);
        assertEquals(prima, passo());
        ok[0] = null;
        eventi.clear();
        sulPrincipale(() -> ReadingService.saltaStatica(c, -1, 1.5f, false, "altro", prima + 3, (si, quale) -> ok[0] = si));
        aspetta("la risposta", () -> ok[0] != null);
        assertTrue(ok[0]);
        assertEquals(1.5f, prefs().getFloat("rate", 0), 0);
        assertEquals(1, eventi.size());
        assertEquals("stato", eventi.get(0).optString("azione"));
        assertEquals("altro", eventi.get(0).optString("chiave"));
        assertEquals(prima + 3, eventi.get(0).optLong("passo"));
        assertFalse(eventi.get(0).optBoolean("playing", true));
    }

    @Test public void aFreddoPausaESaltoAllUltimaFraseNonRicomincianoIlLibro() {
        prefs().edit().putString("chiave", "finito").putBoolean("finito", true).putInt("pos", 4).commit();
        List<String> frasi = new ArrayList<>(Arrays.asList("Uno.", "Due.", "Tre.", "Quattro.", "Cinque."));
        int[] pagine = {1, 1, 1, 1, 1}, pause = {100, 100, 100, 100, 100};
        sulPrincipale(() -> { // play, ⏸ e salto arrivano prima che il servizio sia nato
            ReadingService.caricaCoda(c, frasi, pagine, pause, 4, 1f, "Prova", 1, "finito", "1",
                new ArrayList<>(), new int[0], new int[0], null, new int[]{0}, false);
            ReadingService.pausaStatica();
            ReadingService.saltaStatica(c, 4, 0f, false, "finito", 9, (si, quale) -> { });
        });
        aspetta("il libro in mano al servizio", () -> "finito".equals(ReadingService.chiaveCorrente()));
        sulPrincipale(() -> { });
        int[] p = ReadingService.posizione(c, new String[1]);
        assertEquals(4, p[0]);
        assertEquals(0, p[1]);
    }

    /** Le porte di play(): rifiutato, accettato, salvato su disco, riletto a freddo. */
    @Test public void lUltimaFraseDiOgniCapitoloArrivaFinoAlDisco() throws Exception {
        String versione = String.valueOf(SystemClock.elapsedRealtime());
        long prima = passo();
        String dati = "{\"frasi\":[\"Uno.\",\"Due.\",\"Tre.\"],\"pagine\":[1,1,1],"
            + "\"pause\":[100,100,100],\"capitoli\":[{\"i\":0,\"t\":\"Primo\",\"p\":1,\"f\":1}],\"fini\":[0,2],"
            + "\"rate\":1.75,\"passo\":" + (prima + 1) + ","
            + "\"chiave\":\"effe\",\"versione\":\"" + versione + "\",\"titolo\":\"Prova\"}";
        prefs().edit().putFloat("rate", 1f).commit();
        negato = true;
        PluginCall rifiutato = chiamata(dati);
        sulPrincipale(() -> ponte.play(rifiutato));
        aspetta("la risposta", () -> !risposte.isEmpty());
        assertFalse(risposte.get(0).optBoolean("ok", true));
        assertTrue(evento("errore", "chiave", "effe"));
        assertEquals("un play rifiutato non fa avanzare il passo", prima, passo());
        assertEquals("né cambia la velocità", 1f, prefs().getFloat("rate", 0), 0);
        String[] chiave = new String[1];
        sulPrincipale(() -> ReadingService.posizione(c, chiave));
        assertFalse("niente resta in coda", "effe".equals(chiave[0]));

        negato = false;
        risposte.clear();
        PluginCall play = chiamata(dati);
        sulPrincipale(() -> {
            ponte.play(play);
            ReadingService.pausaStatica();
        });
        aspetta("la risposta", () -> !risposte.isEmpty());
        assertTrue(risposte.get(0).optBoolean("ok", false));
        File libro = new File(c.getFilesDir(), "libro.json");
        aspetta("l'ultima frase del capitolo nel libro salvato", () -> {
            try {
                String s = new String(Files.readAllBytes(libro.toPath()), StandardCharsets.UTF_8);
                return s.contains("\"chiave\":\"effe\"") && s.contains("\"f\":1") && s.contains("\"fini\":[0,2]");
            } catch (Exception e) { return false; }
        });
        aspetta("il libro annunciato", () -> "Prova".equals(prefs().getString("titolo", "")));
        assertEquals(prima + 1, passo());

        /* la coda del libro salvato da Android si rilegge, e il catalogo ne porta chiave e versione */
        LibroSuDisco.Testata testata = LibroSuDisco.testata(libro);
        assertEquals("effe", testata.chiave);
        assertEquals(versione, testata.versione);
        assertEquals("Prova", testata.titolo);
        SharedPreferences catalogo = c.getSharedPreferences("catalogo", Context.MODE_PRIVATE);
        assertEquals("effe", catalogo.getString("chiave", ""));
        assertEquals(versione, catalogo.getString("versione", ""));

        /* i confini arrivati col timer: restano fino al prossimo play, anche a servizio chiuso */
        confiniDi("effe", 1);
        assertEquals("[1]", Arrays.toString(ReadingService.confiniCorrenti()));
        confiniDi("un altro", 0); // a schermo c'è un altro libro: i suoi confini non valgono per questo
        confiniDi(null, 0);
        assertEquals("[1]", Arrays.toString(ReadingService.confiniCorrenti()));

        /* le preferenze parlano di un altro libro: a freddo quello sul disco non si legge per lui */
        ReadingService.fermaStatica();
        aspetta("il servizio spento", () -> !ReadingService.vivo());
        assertEquals("[1]", Arrays.toString(ReadingService.confiniCorrenti()));
        /* app riaperta su un altro libro, timer, poi ▶ dalle cuffie: si leggerà ancora quello sul disco */
        confiniDi("un altro", 0);
        assertEquals("[1]", Arrays.toString(ReadingService.confiniCorrenti()));
        confiniDi("effe", 2);
        assertEquals("[2]", Arrays.toString(ReadingService.confiniCorrenti()));

        /* Auto elenca i capitoli solo se il catalogo parla del libro sul disco */
        List<String> capitoli = sfoglia("capitoli");
        assertEquals(1, capitoli.size());
        assertEquals("cap:" + Regole.firma("effe", versione) + ":0", capitoli.get(0));
        ReadingService.fermaStatica();
        aspetta("il servizio spento", () -> !ReadingService.vivo());
        catalogo.edit().putString("versione", "di prima").commit();
        assertTrue(sfoglia("capitoli").isEmpty());
        ReadingService.fermaStatica();
        aspetta("il servizio spento", () -> !ReadingService.vivo());

        prefs().edit().putString("chiave", "un altro").commit();
        eventi.clear();
        sulPrincipale(() -> ContextCompat.startForegroundService(c,
            new Intent(c, ReadingService.class).setAction(ReadingService.AZ_PLAY)));
        aspetta("il rifiuto", () -> evento("errore", "motivo", "libro"));
        aspetta("il servizio spento", () -> !ReadingService.vivo());

        risposte.clear();
        PluginCall nuovo = chiamata(dati);
        sulPrincipale(() -> {
            ponte.play(nuovo);
            ReadingService.pausaStatica();
        });
        aspetta("la risposta", () -> !risposte.isEmpty());
        assertTrue("un play nuovo toglie i confini", ReadingService.confiniCorrenti() == null);
    }
}
