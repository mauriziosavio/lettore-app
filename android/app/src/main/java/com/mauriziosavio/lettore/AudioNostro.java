package com.mauriziosavio.lettore;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.os.SystemClock;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Un attimo di silenzio suonato dal NOSTRO processo a ogni partenza della lettura: senza, i
 * tasti di cuffie e Bluetooth non arrivano mai al Lettore.
 *
 * Android dà i tasti alla sessione dell'app che ha suonato per ultima, e la riconosce dall'UID
 * di chi ha aperto la traccia audio, non da STATE_PLAYING (AOSP 16:
 * MediaSessionStack.updateMediaButtonSessionIfNeeded scorre gli UID di
 * AudioPlayerStateMonitor.getSortedAudioPlaybackClientUids e salta quelli senza sessione). La
 * voce però esce dal processo del motore vocale, che una sessione non ce l'ha: per Android il
 * Lettore non ha mai suonato niente. Solo chi riceve i tasti, poi, viene ricordato come app da
 * svegliare col ▶ a lettura spenta (MediaSessionService.rememberMediaButtonReceiverLocked).
 *
 * Basta un momento: l'UID resta il primo della lista con una sessione finché non suona un'altra
 * app che ce l'ha, e a ogni ripresa si ripassa di qui. Una traccia tenuta accesa per tutta la
 * lettura non servirebbe ad altro: il primo piano dopo una pausa lunga dipende dallo stato
 * della sessione, non dall'audio (vedi ReadingService.pubblicaStato).
 *
 * Campioni a zero e volume pieno (una traccia a volume zero per Android è "muta" e non conta),
 * niente focus: quello l'ha già chiesto la lettura. Fuori dal thread principale, perché aprire
 * una traccia costa qualche decina di millisecondi proprio mentre deve partire la voce.
 */
final class AudioNostro {
    private static final int HZ = 24_000, DURATA = 300; // ms

    private final AtomicBoolean inCorso = new AtomicBoolean(false);

    void suona() {
        if (!inCorso.compareAndSet(false, true)) return; // ⏭⏭⏭: uno basta
        try {
            new Thread(() -> {
                try { silenzio(); } catch (Throwable ignored) { } finally { inCorso.set(false); }
            }, "audio-nostro").start();
        } catch (Throwable t) { inCorso.set(false); }
    }

    private static void silenzio() {
        short[] zeri = new short[HZ * DURATA / 1000];
        AudioTrack t = new AudioTrack(
            new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build(),
            new AudioFormat.Builder().setSampleRate(HZ).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build(),
            zeri.length * 2, AudioTrack.MODE_STATIC, android.media.AudioManager.AUDIO_SESSION_ID_GENERATE);
        try {
            if (t.write(zeri, 0, zeri.length) <= 0) return;
            t.play();
            SystemClock.sleep(DURATA + 100);
        } finally { t.release(); }
    }
}
