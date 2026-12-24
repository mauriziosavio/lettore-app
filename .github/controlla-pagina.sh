#!/bin/sh
# La pagina dentro l'app dev'essere quella di questa versione (distintivo uguale a versionName) e,
# con un APK, identica byte per byte a quella del commit, insieme al testo delle licenze.
#   controlla-pagina.sh [app.apk]
set -eu
VER=$(sed -n 's/^ *versionName *= *"\([^"]*\)".*/\1/p' android/app/build.gradle)
[ -n "$VER" ] || { echo "versionName non trovato in build.gradle"; exit 1; }
D=$(mktemp -d)
for f in index.html licenze.txt; do
  git show "HEAD:www/$f" > "$D/$f"
  [ -s "$D/$f" ] || { echo "www/$f è vuoto"; exit 1; }
done
grep -q -F "<span class=\"ver\">$VER</span>" "$D/index.html" \
  || { echo "www/index.html non è la pagina della $VER: va rigenerata (sync-web.sh) e committata"; exit 1; }
if [ $# -gt 0 ]; then
  for f in index.html licenze.txt; do
    unzip -p "$1" "assets/public/$f" > "$D/apk-$f"
    cmp "$D/apk-$f" "$D/$f" || { echo "nell'APK $f non è quello del commit"; exit 1; }
  done
fi
rm -rf "$D"
echo "pagina della $VER a posto"
