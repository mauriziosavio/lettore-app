#!/bin/sh
# La firma dev'essere quella delle versioni già installate: con un'altra Android rifiuta
# l'aggiornamento. Impronta SHA-256 del certificato dell'APK pubblico della release build-35.
#   controlla-firma.sh app.apk
set -eu
ATTESA=5adb72b7e421af06d829d51640b99b2e01dc8b56d2fca6374b9deec909045352
APKSIGNER="$(ls -d "$ANDROID_HOME"/build-tools/*/ | sort -V | tail -1)apksigner"
USCITA=$("$APKSIGNER" verify --print-certs "$1")
VISTA=$(printf '%s\n' "$USCITA" | sed -n 's/.*certificate SHA-256 digest: *//p' | sort -u)
[ "$VISTA" = "$ATTESA" ] || { echo "firma diversa da quella delle versioni pubblicate: «$VISTA»"; exit 1; }
echo "firma uguale a quella delle versioni pubblicate"
