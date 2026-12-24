package com.mauriziosavio.lettore;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTimestamp;
import android.media.AudioTrack;
import android.media.PlaybackParams;
import android.os.Build;

/** L'altoparlante di {@link MotoreNeurale}: un AudioTrack da un secondo. Chi chiama tiene un
 *  lucchetto, quindi qui non ce ne sono. */
final class UscitaAudio implements Uscita {
    private AudioTrack t;
    private int hertz, soglia;
    private boolean suona = false;
    private float velocita = 1f;
    private long usciti = 0;
    private Orologio orologio = new Orologio();
    private final AudioTimestamp ora = new AudioTimestamp();

    @Override
    public boolean apri(int hz) {
        hertz = hz;
        try {
            int minimo = AudioTrack.getMinBufferSize(hz, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
            if (minimo <= 0) return false;
            t = new AudioTrack(
                new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build(),
                new AudioFormat.Builder().setSampleRate(hz).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build(),
                Math.max(minimo * 2, hz * 2), AudioTrack.MODE_STREAM, AudioManager.AUDIO_SESSION_ID_GENERATE);
            if (t.getState() != AudioTrack.STATE_INITIALIZED) return false;
            /* di suo una traccia non comincia finché non è piena: un «No.» non uscirebbe mai */
            soglia = t.getBufferSizeInFrames();
            if (Build.VERSION.SDK_INT >= 31) soglia = t.setStartThresholdInFrames(Math.max(1, hz / 10));
            return true;
        } catch (Throwable e) { return false; }
    }

    @Override
    public float velocita(float r) {
        try {
            t.setPlaybackParams(new PlaybackParams().allowDefaults().setPitch(1f).setSpeed(r));
            velocita = r;
        } catch (Throwable ignored) { } // resta quella di prima: meglio lenta che muta
        return velocita;
    }

    @Override public int soglia() { return soglia; }

    @Override
    public int scrivi(short[] pcm, int da, int n) {
        try {
            if (!suona) { t.play(); suona = true; }
            return t.write(pcm, da, n, AudioTrack.WRITE_NON_BLOCKING);
        } catch (Throwable e) { return -1; }
    }

    /** Il campione che si sente adesso: l'orologio dell'uscita, che conta anche il ritardo del
     *  Bluetooth, se è credibile; se no la testina. */
    @Override
    public long usciti() {
        if (t == null || !suona) return usciti;
        try {
            long testina = t.getPlaybackHeadPosition() & 0xffffffffL;
            boolean noto = false;
            try { noto = t.getTimestamp(ora); } catch (Throwable ignored) { }
            long adesso = System.nanoTime();
            long stima = noto ? ora.framePosition + (long) ((adesso - ora.nanoTime) * (velocita * hertz / 1e9)) : -1;
            usciti = orologio.leggi(testina, stima, ora.nanoTime, adesso, hertz);
        } catch (Throwable ignored) { }
        return usciti;
    }

    @Override
    public void taglia() {
        usciti = 0;
        orologio = new Orologio();
        if (t == null || !suona) return;
        suona = false;
        try { t.pause(); t.flush(); } catch (Throwable ignored) { }
    }

    @Override
    public void chiudi() {
        AudioTrack x = t;
        t = null;
        suona = false;
        if (x != null) try { x.release(); } catch (Throwable ignored) { }
    }
}
