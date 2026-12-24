#!/usr/bin/env python3
"""Prepara il pacchetto della voce del Lettore. NON pubblica niente.

    python3 -I prepara.py sherpa-onnx-supertonic-3-tts-int8-2026-05-11.tar.bz2 voce-lettore-1.zip

L'archivio ufficiale si scarica da
https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/ (128.774.318 byte).
Con --verifica-zip anche l'impronta dello zip deve coincidere con quella di pubblicazione.
Stesso archivio, stesso zip byte per byte (a parita' di versione di zlib). L'app non si fida
dello zip ma dell'impronta di ogni file dentro (VociLettore.java): qui se ne controllano le
stesse, lette da quel file, cosi' un pacchetto che l'app rifiuterebbe non nasce nemmeno.

Per pubblicarlo (lo fa il proprietario; l'indirizzo e' quello scritto in VociLettore.java, e
senza --latest=false il sito offrirebbe questo al posto dell'APK):

    gh release create voce-lettore-1 voce-lettore-1.zip -R mauriziosavio/lettore-app --latest=false \\
        --title "Voci del Lettore" --notes-file AVVISO.txt
"""
import hashlib
import pathlib
import re
import sys
import tarfile
import zipfile
import zlib

ZIP_ATTESO = "5eeb1ec276a30aaa80b565a8506af267b99862e97b27222f675ae8cb35ee970a"
SORGENTE = "82fa96f91c4ef8abaae3a14a3f4153facf88bed821d1f7331cec2700f432c427"
QUI = pathlib.Path(__file__).resolve().parent
JAVA = QUI.parent / "android/app/src/main/java/com/mauriziosavio/lettore/VociLettore.java"


def sha(dati):
    return hashlib.sha256(dati).hexdigest()


def verifica(uscita, attesi, verifica_zip):
    # Anche con una zlib diversa, ogni singolo file deve essere identico.
    with zipfile.ZipFile(uscita) as z:
        if sorted(z.namelist()) != sorted(attesi):
            sys.exit("Elenco dei file nello ZIP diverso da VociLettore.java")
        for nome, (peso, impronta) in attesi.items():
            if z.getinfo(nome).file_size != peso or sha(z.read(nome)) != impronta:
                sys.exit("Impronta errata nello ZIP per " + nome)
    impronta = sha(uscita.read_bytes())
    if verifica_zip and impronta != ZIP_ATTESO:
        sys.exit(f"SHA-256 dello ZIP {impronta}, atteso {ZIP_ATTESO}. "
                 f"I file interni sono identici. Verificare la versione di zlib "
                 f"({zlib.ZLIB_RUNTIME_VERSION}): una versione diversa può cambiare la compressione.")
    return impronta


def main():
    argomenti = sys.argv[1:]
    verifica_zip = argomenti[:1] == ["--verifica-zip"]
    if verifica_zip:
        argomenti = argomenti[1:]
    if len(argomenti) != 2:
        sys.exit(__doc__)
    archivio, uscita = map(pathlib.Path, argomenti)
    if sha(archivio.read_bytes()) != SORGENTE:
        sys.exit("L'archivio non e' quello ufficiale: impronta diversa.")
    attesi = {n: (int(p.replace("_", "")), s) for n, p, s in
              re.findall(r'\.con\("([^"]+)", ([\d_]+), "([0-9a-f]{64})"\)', JAVA.read_text())}
    file = {}
    with tarfile.open(archivio) as t:
        for m in t:
            nome = m.name.rsplit("/", 1)[-1]
            if m.isfile() and nome in attesi:
                file[nome] = t.extractfile(m).read()
            elif m.isfile() and nome == "LICENSE":
                file["LICENZA-CODICE.txt"] = t.extractfile(m).read()
    for nome in ("LICENZA-MODELLO.txt", "AVVISO.txt"):
        file[nome] = (QUI / nome).read_bytes()
    errori = [n for n in sorted(set(attesi) | set(file))
              if n not in file or n not in attesi or (len(file[n]), sha(file[n])) != attesi[n]]
    if errori:
        for n in errori:
            if n in file:
                print('        .con("%s", %s, "%s")' % (n, f"{len(file[n]):_}", sha(file[n])))
        sys.exit("Non tornano con VociLettore.java: " + ", ".join(errori))
    with zipfile.ZipFile(uscita, "w", zipfile.ZIP_DEFLATED, compresslevel=9) as z:
        for nome in sorted(file):
            info = zipfile.ZipInfo(nome, (2026, 1, 1, 0, 0, 0))
            info.compress_type = zipfile.ZIP_DEFLATED
            info.external_attr = 0o644 << 16
            info.create_system = 3
            z.writestr(info, file[nome], compresslevel=9)
    impronta = verifica(uscita, attesi, verifica_zip)
    pathlib.Path(str(uscita) + ".sha256").write_text(f"{impronta}  {uscita.name}\n")
    print(f"{uscita}: {uscita.stat().st_size} byte, SHA-256 {impronta}, zlib {zlib.ZLIB_RUNTIME_VERSION}")


if __name__ == "__main__":
    main()
