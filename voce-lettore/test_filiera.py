"""Prove dei controlli che precedono compilazione e pubblicazione."""
from pathlib import Path
import runpy
import subprocess
import sys
import tempfile
import unittest
import zipfile

QUI = Path(__file__).resolve().parent
RADICE = QUI.parent
WORKFLOW = RADICE / ".github/workflows"
PREPARA = runpy.run_path(str(QUI / "prepara.py"))
GRADLE = (RADICE / "android/app/build.gradle").read_text()


class Filiera(unittest.TestCase):
    def test_sherpa_solo_dal_file_verificato(self):
        self.assertEqual(1, GRADLE.count("k2fsa:sherpa-onnx-"))
        self.assertIn("implementation files(sherpaVerificata)", GRADLE)
        self.assertNotIn("implementation 'k2fsa:", GRADLE)
        controllo = GRADLE.split("def sherpaVerificata = ")[1].split("dependencies {")[0]
        self.assertLess(controllo.index("sha != sherpaSha"), controllo.index("return aar"))

    def test_si_pubblica_proprio_l_apk_verificato(self):
        build = (WORKFLOW / "build.yml").read_text()
        copia = build.index("cp android/app/build/outputs/apk/release/app-release.apk lettore.apk")
        firma = build.index('apksigner" verify lettore.apk')
        verifica = build.index('.github/controlla-librerie.sh lettore.apk "arm64-v8a"')
        pubblica = build.index("gh release create")
        self.assertTrue(build.index("assembleRelease") < copia < firma < verifica < pubblica)
        self.assertNotIn("continue-on-error", build[copia:pubblica])
        self.assertNotIn("cp ", build[verifica:pubblica])
        self.assertIn("lettore.apk", build[pubblica:].splitlines()[0])

    def test_prima_di_pubblicare_firma_contenuto_e_commit(self):
        build = (WORKFLOW / "build.yml").read_text()
        pubblica = build.index("gh release create")
        for controllo in ("controlla-firma.sh lettore.apk", "controlla-mlkit.sh lettore.apk assente",
                          "controlla-pagina.sh lettore.apk"):
            self.assertLess(build.index(controllo), pubblica)
        self.assertIn("if: github.ref == 'refs/heads/main'", build)
        self.assertIn('--target "$GITHUB_SHA"', build[pubblica:])
        self.assertNotIn("vociGoogle", build)

    def test_le_voci_di_google_solo_su_richiesta(self):
        prima, dentro = GRADLE.split("if (vociGoogle) {\n        implementation(")
        self.assertNotIn("com.google.mlkit", prima + dentro.split("\n    }\n", 1)[1])
        self.assertFalse(list((RADICE / "android/app/src/main").rglob("VociMlKit.java")))
        self.assertNotIn("mlkit", (RADICE / "android/app/src/main/AndroidManifest.xml").read_text())

    def test_zip_diverso_e_file_corrotto_sono_due_errori_distinti(self):
        self.assertIn("prepara.py --verifica-zip", (WORKFLOW / "prova.yml").read_text())
        self.assertEqual("5eeb1ec276a30aaa80b565a8506af267b99862e97b27222f675ae8cb35ee970a",
                         PREPARA["ZIP_ATTESO"])
        with tempfile.TemporaryDirectory() as d:
            percorso = Path(d) / "prova.zip"
            attesi = {"voce.bin": (3, PREPARA["sha"](b"abc"))}
            with zipfile.ZipFile(percorso, "w") as z:
                z.writestr("voce.bin", b"abc")
            PREPARA["verifica"](percorso, attesi, False)
            with self.assertRaisesRegex(SystemExit, "SHA-256.*zlib"):
                PREPARA["verifica"](percorso, attesi, True)
            with zipfile.ZipFile(percorso, "w") as z:
                z.writestr("voce.bin", b"xyz")
            for rigorosa in (False, True):
                with self.assertRaisesRegex(SystemExit, "Impronta errata.*voce.bin"):
                    PREPARA["verifica"](percorso, attesi, rigorosa)


def prova_gradle():
    # In CI si chiede il classpath direttamente, senza preBuild e senza
    # dipendenze esterne. Un AAR fasullo deve fermare il consumatore.
    with tempfile.TemporaryDirectory() as d:
        progetto = Path(d)
        (progetto / "settings.gradle").write_text("rootProject.name = 'prova'")
        (progetto / "sherpa-onnx-static-link-onnxruntime-2.0.4.aar").write_bytes(b"alterato")
        blocco = GRADLE[GRADLE.index("def sherpaSha"):].split("dependencies {")[0]
        (progetto / "build.gradle").write_text("""
apply plugin: 'java'
repositories { flatDir { dirs '.' } }
""" + blocco + """
dependencies { implementation files(sherpaVerificata) }
tasks.register('consuma') {
    doLast { println configurations.compileClasspath.files }
}
""")
        r = subprocess.run(["sh", str(RADICE / "android/gradlew"), "--offline", "--no-daemon",
                            "consuma"], cwd=d, capture_output=True, text=True)
        if r.returncode == 0 or "sherpa-onnx: impronta " not in r.stderr:
            sys.exit("Controllo AAR non eseguito correttamente\n" + r.stdout + r.stderr)


if __name__ == "__main__":
    if "--gradle" in sys.argv:
        sys.argv.remove("--gradle")
        prova_gradle()
    unittest.main()
