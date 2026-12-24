import zipfile, os
os.makedirs("libri", exist_ok=True)
cap = lambda k: "Capitolo %d\n\nPrima frase del capitolo %d. Seconda frase, un poco piu lunga. Terza frase.\n\nUn altro capoverso qui. Ecco la fine del capitolo %d.\n\n" % (k, k, k)
open("libri/Capitoli.txt", "w").write("".join(cap(k) for k in range(1, 9)))
par = "".join("<p>Frase numero %d del libro. E una seconda frase, tanto per leggere.</p>" % k for k in range(20))
def epub(nome):
    with zipfile.ZipFile(nome, "w") as z:
        z.writestr("mimetype", "application/epub+zip")
        z.writestr("META-INF/container.xml", '<container xmlns="urn:oasis:names:tc:opendocument:xmlns:container" version="1.0"><rootfiles><rootfile full-path="c.opf" media-type="application/oebps-package+xml"/></rootfiles></container>')
        z.writestr("c.opf", '<package xmlns="http://www.idpf.org/2007/opf" version="3.0"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>Libro di prova</dc:title></metadata><manifest><item id="a" href="a.xhtml" media-type="application/xhtml+xml"/></manifest><spine><itemref idref="a"/></spine></package>')
        z.writestr("a.xhtml", '<html xmlns="http://www.w3.org/1999/xhtml"><body><h1>Capitolo 1</h1>' + par + "</body></html>")
epub("libri/Libro.epub"); epub("libri/Senzanome")
open("libri/Terzo.fb2", "w").write('<?xml version="1.0" encoding="utf-8"?><FictionBook xmlns="http://www.gribuser.ru/xml/fictionbook/2.0"><description><title-info><book-title>Terzo</book-title></title-info></description><body><section><title><p>Capitolo 1</p></title>' + par + "</section></body></FictionBook>")
