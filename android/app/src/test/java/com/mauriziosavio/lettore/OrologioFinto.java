package com.mauriziosavio.lettore;

import java.util.ArrayList;
import java.util.List;

/** Il tempo nelle prove: scorre solo con avanza(), eseguendo le sveglie in ordine. */
final class OrologioFinto implements Regia.Orologio {
    private static final class Sveglia { long quando; long ordine; Runnable r; }
    private final List<Sveglia> sveglie = new ArrayList<>();
    private long ora = 1_000_000, contatore = 0;

    @Override public long adesso() { return ora; }

    @Override public void tra(Runnable r, long ms) {
        Sveglia s = new Sveglia();
        s.quando = ora + Math.max(0, ms);
        s.ordine = contatore++;
        s.r = r;
        sveglie.add(s);
    }

    @Override public void togli(Runnable r) { sveglie.removeIf(s -> s.r == r); }

    void avanza(long ms) {
        long fine = ora + ms;
        for (int giri = 0; ; giri++) {
            if (giri > 200_000) throw new AssertionError("ciclo senza fine alle " + ora);
            Sveglia p = null;
            for (Sveglia s : sveglie)
                if (s.quando <= fine && (p == null || s.quando < p.quando
                        || (s.quando == p.quando && s.ordine < p.ordine))) p = s;
            if (p == null) break;
            sveglie.remove(p);
            ora = Math.max(ora, p.quando);
            p.r.run();
        }
        ora = fine;
    }

    /** Sonno profondo: il tempo passa ma nessuna sveglia suona. */
    void dormi(long ms) { ora += ms; }
}
