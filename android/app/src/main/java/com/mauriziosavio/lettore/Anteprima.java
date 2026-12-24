package com.mauriziosavio.lettore;

/**
 * L'assaggio di una voce: chi sta parlando e quando il pulsante deve tornare «Ascolta».
 * Ogni assaggio finisce con UN solo avviso, comunque vada: finito, fermato o fallito.
 * Uno nuovo prende il posto del precedente senza avviso (il pulsante è già del nuovo).
 */
final class Anteprima {
    interface Eco { void dico(String stato, String nome); }

    private final Eco eco;
    private int gen = 0, ultimo = -1;
    private String nome = "";
    private boolean viva = false;

    Anteprima(Eco eco) { this.eco = eco; }

    synchronized int nuova(String nome) {
        this.nome = nome;
        ultimo = -1;
        viva = true;
        return ++gen;
    }

    synchronized boolean vale(int g) { return viva && g == gen; }
    synchronized boolean viva() { return viva; }

    static String id(int g, int parte) { return "a" + g + "-" + parte; }

    /** Tutte le parti sono state consegnate: la fine di questa è la fine dell'assaggio. */
    synchronized void ultimaParte(int g, int parte) { if (g == gen) ultimo = parte; }

    synchronized void suFine(String id) { if (viva && ultimo >= 0 && id(gen, ultimo).equals(id)) chiudi("fine"); }

    synchronized void suErrore(String id) { if (id != null && id.startsWith("a" + gen + "-")) fallita(gen); }

    synchronized void fallita(int g) { if (vale(g)) chiudi("errore"); }

    /** true = c'era qualcosa da zittire. */
    synchronized boolean ferma() {
        if (!viva) return false;
        chiudi("fine");
        return true;
    }

    private void chiudi(String stato) {
        viva = false;
        gen++;
        eco.dico(stato, nome);
    }
}
