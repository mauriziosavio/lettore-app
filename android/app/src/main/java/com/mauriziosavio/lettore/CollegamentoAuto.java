package com.mauriziosavio.lettore;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.database.Cursor;
import android.net.Uri;

import androidx.core.content.ContextCompat;

/**
 * Il telefono è collegato a un'auto? È la domanda della libreria androidx.car.app
 * (CarConnection), fatta direttamente al provider di Android Auto per non portarsi
 * dietro una libreria intera. Serve a mostrare la frase letta al posto del titolo SOLO
 * in auto: sul telefono, nel blocco schermo, resterebbe una frase vecchia.
 */
final class CollegamentoAuto {
    private static final Uri STATO = Uri.parse("content://androidx.car.app.connection");
    private static final String CAMBIATO = "androidx.car.app.connection.action.CAR_CONNECTION_UPDATED";
    private static final String COLONNA = "CarConnectionState"; // 0 = no, 1 = auto con Android, 2 = Android Auto

    private final Context contesto;
    private final Runnable cambiato; // chiamato da un thread qualunque
    private volatile int stato = -1; // -1 = il provider non risponde
    private volatile boolean visto = false; // Android Auto si è collegato al catalogo

    private final BroadcastReceiver orecchio = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) { chiedi(); }
    };

    CollegamentoAuto(Context c, Runnable cambiato) {
        this.contesto = c;
        this.cambiato = cambiato;
        try { // lo manda l'app Android Auto: deve essere raggiungibile da fuori; porta solo "è cambiato"
            ContextCompat.registerReceiver(c, orecchio, new IntentFilter(CAMBIATO), ContextCompat.RECEIVER_EXPORTED);
        } catch (Throwable ignored) { }
        chiedi();
    }

    boolean collegata() { return stato >= 0 ? stato > 0 : visto; }

    /** Android Auto sfoglia il catalogo: se il provider tace, vale come collegamento. */
    void catalogoAperto() {
        if (!visto) { visto = true; cambiato.run(); }
        chiedi();
    }

    private void chiedi() {
        new Thread(() -> {
            int s = -1;
            try (Cursor c = contesto.getContentResolver().query(STATO, new String[]{COLONNA}, null, null, null)) {
                if (c != null && c.moveToFirst()) {
                    int k = c.getColumnIndex(COLONNA);
                    if (k >= 0) s = c.getInt(k);
                }
            } catch (Throwable ignored) { }
            if (s != stato) { stato = s; cambiato.run(); }
        }).start();
    }

    void chiudi() {
        try { contesto.unregisterReceiver(orecchio); } catch (Throwable ignored) { }
    }
}
