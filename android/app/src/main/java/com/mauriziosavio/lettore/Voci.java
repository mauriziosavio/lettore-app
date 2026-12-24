package com.mauriziosavio.lettore;

import java.util.List;

/** Quale voce usare: regole senza Android, sulle caratteristiche dichiarate dal motore. */
final class Voci {
    private Voci() { }

    /** Quello che ci serve sapere di android.speech.tts.Voice. */
    static final class Voce {
        final String nome, lingua;
        final int qualita, latenza;      // scale di android.speech.tts.Voice (100-500)
        final boolean rete, daScaricare;

        Voce(String nome, String lingua, int qualita, int latenza, boolean rete, boolean daScaricare) {
            this.nome = nome;
            this.lingua = lingua;
            this.qualita = qualita;
            this.latenza = latenza;
            this.rete = rete;
            this.daScaricare = daScaricare;
        }

        boolean italiana() { return "it".equals(lingua) || "ita".equals(lingua); }
        /** Legge anche in galleria: installata e senza bisogno di internet. */
        boolean sulDispositivo() { return !rete && !daScaricare; }
    }

    /** La migliore voce italiana sul dispositivo diversa da quella che non parla
     *  (null = nessuna). A pari qualità vince la più pronta, poi il nome: scelta stabile. */
    static Voce ripiego(List<Voce> tutte, String esclusa) {
        Voce m = null;
        for (Voce v : tutte) {
            if (!v.italiana() || !v.sulDispositivo() || v.nome.equals(esclusa)) continue;
            if (m == null || confronta(v, m) < 0) m = v;
        }
        return m;
    }

    private static int confronta(Voce a, Voce b) {
        if (a.qualita != b.qualita) return b.qualita - a.qualita;
        if (a.latenza != b.latenza) return a.latenza - b.latenza;
        return a.nome.compareTo(b.nome);
    }
}
