package com.mauriziosavio.lettore;

import android.app.SearchManager;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.provider.MediaStore;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebView;

import androidx.activity.OnBackPressedCallback;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.lifecycle.Lifecycle;

import com.getcapacitor.BridgeActivity;
import com.getcapacitor.WebViewListener;

public class MainActivity extends BridgeActivity {
    private boolean rendererMorto = false;
    private boolean rinata = false; // Activity ricreata da Android: l'intent è quello di allora

    @Override
    public void onCreate(Bundle savedInstanceState) {
        registerPlugin(LetturaServicePlugin.class);
        rinata = savedInstanceState != null;
        super.onCreate(savedInstanceState);
        rinata = false; // da qui in poi le richieste sono nuove
        ApriCon.pulisci(this);
        /* Se il sistema uccide il renderer del WebView (libro enorme, memoria scarsa) senza
           nessuno che risponda "ci penso io" cade l'intero processo, voce compresa. La
           lettura è nativa e può continuare: la pagina si rifà quando l'app torna in vista. */
        try {
            getBridge().addWebViewListener(new WebViewListener() {
                @Override
                public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
                    if (getLifecycle().getCurrentState().isAtLeast(Lifecycle.State.RESUMED)) recreate();
                    else rendererMorto = true;
                    return true;
                }
            });
        } catch (Throwable ignored) { }
        // Edge-to-edge (Android 15+): comunica al WebView i rientri di sistema,
        // così l'header non finisce sotto la barra di stato/fotocamera.
        WebView wv = getBridge().getWebView();
        // Di serie Android "rinuncia" alla priorità del renderer quando l'app non è
        // visibile e ne congela il JavaScript dopo ~1 minuto: con schermo spento
        // nessuno passerebbe più la frase successiva alla voce. Qui gli diciamo di
        // tenere il renderer importante anche in background (il servizio in primo
        // piano fa il resto).
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                wv.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false);
            }
        } catch (Throwable ignored) { }
        float dens = getResources().getDisplayMetrics().density;
        ViewCompat.setOnApplyWindowInsetsListener(wv, (v, insets) -> {
            Insets si = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
            String js = "document.documentElement.style.setProperty('--sat','"
                + Math.round(si.top / dens) + "px');"
                + "document.documentElement.style.setProperty('--sab','"
                + Math.round(si.bottom / dens) + "px');";
            wv.evaluateJavascript(js, null);
            return insets;
        });
        // Tasto/gesto Indietro: prima chiede al JS (chiude un pannello o torna indietro);
        // se il JS non ha nulla da fare, l'app va in secondo piano senza distruggere
        // il WebView (il servizio di lettura continua).
        try {
            getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
                @Override
                public void handleOnBackPressed() {
                    try {
                        WebView w = getBridge() != null ? getBridge().getWebView() : null;
                        if (w == null) { MainActivity.this.moveTaskToBack(true); return; }
                        w.evaluateJavascript(
                            "(window.lettoreIndietro&&window.lettoreIndietro())?'1':'0'",
                            risultato -> {
                                try {
                                    if (risultato == null || !risultato.contains("1")) {
                                        MainActivity.this.moveTaskToBack(true);
                                    }
                                } catch (Throwable ignored) { }
                            });
                    } catch (Throwable t) {
                        try { MainActivity.this.moveTaskToBack(true); } catch (Throwable ignored) { }
                    }
                }
            });
        } catch (Throwable ignored) { }
    }

    @Override
    public void onResume() {
        super.onResume();
        if (rendererMorto) { rendererMorto = false; recreate(); }
    }

    /** Capacitor la chiama anche alla nascita, con l'intent che ha aperto l'app. */
    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        ascoltaRichiesta(intent);
        if (!rinata) ApriCon.accogli(this, intent); // un libro da File, Gmail, WhatsApp…
    }

    /** «Ehi Google, leggi … su Lettore»: l'assistente può aprire l'app con la richiesta
     *  invece di passarla alla sessione. La esegue il servizio, come da Android Auto. */
    private void ascoltaRichiesta(Intent i) {
        try {
            if (i == null || !MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH.equals(i.getAction())) return;
            if ((i.getFlags() & Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) return; // riaperta dalle recenti
            if (rinata) return; // già eseguita prima che il processo morisse: la voce non parte da sola
            i.setAction(Intent.ACTION_MAIN); // una volta sola: l'intent torna a ogni ricreazione dell'Activity
            ContextCompat.startForegroundService(this, new Intent(this, ReadingService.class)
                .setAction(ReadingService.AZ_CERCA)
                .putExtra(SearchManager.QUERY, i.getStringExtra(SearchManager.QUERY)));
        } catch (Throwable ignored) { }
    }
}
