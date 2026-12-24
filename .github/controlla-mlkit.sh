#!/bin/sh
# ML Kit (voci di Google, in alfa) non può stare nella versione pubblica.
#   controlla-mlkit.sh app.apk assente     # quella che si pubblica
#   controlla-mlkit.sh app.apk presente    # la build di prova con -PvociGoogle (controprova)
set -eu
D=$(mktemp -d)
unzip -p "$1" 'classes*.dex' > "$D/dex"
unzip -Z1 "$1" > "$D/nomi"
[ -s "$D/dex" ] && grep -a -q -F 'com/mauriziosavio/lettore/PonteVoci;' "$D/dex" \
  || { echo "$1: non riesco a leggere le classi"; exit 1; }
CLASSI=$(grep -a -c -e 'com/google/mlkit' -e 'mauriziosavio/lettore/VociMlKit;' "$D/dex" || true)
FILE=$(grep -i -c 'mlkit' "$D/nomi" || true)
case "$2" in
  assente) [ "$CLASSI" = 0 ] && [ "$FILE" = 0 ] || { echo "$1 contiene ML Kit: non si pubblica"; exit 1; };;
  presente) [ "$CLASSI" != 0 ] || { echo "$1 doveva contenere ML Kit"; exit 1; };;
  *) echo "uso: $0 app.apk assente|presente"; exit 1;;
esac
rm -rf "$D"
echo "ML Kit $2: a posto"
