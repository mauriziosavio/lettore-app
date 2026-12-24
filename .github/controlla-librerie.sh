#!/bin/sh
# Le librerie native di un APK: solo le architetture attese, e allineate a 16 KB (Android 15 e
# successivi, sui telefoni con pagine da 16 KB, le altre non le caricano).
#   controlla-librerie.sh app.apk "arm64-v8a x86_64"
set -eu
D=$(mktemp -d)
unzip -q "$1" 'lib/*' -d "$D"
for a in "$D"/lib/*; do
  case " $2 " in *" $(basename "$a") "*) ;; *) echo "architettura inattesa: $(basename "$a")"; exit 1;; esac
done
for a in $2; do [ -f "$D/lib/$a/libsherpa-onnx-jni.so" ] || { echo "manca la libreria per $a"; exit 1; }; done
find "$D/lib" -name '*.so' | while read -r f; do
  # un readelf che fallisce o non trova segmenti non deve passare per un controllo riuscito
  elf=$(readelf -lW "$f") || { echo "$f: readelf non riesce a leggerla"; exit 1; }
  segmenti=$(printf '%s\n' "$elf" | awk '$1=="LOAD"{print $NF}')
  [ -n "$segmenti" ] || { echo "$f: nessun segmento LOAD"; exit 1; }
  for p in $segmenti; do
    case "$p" in 0x[0-9a-fA-F]*) ;; *) echo "$f: allineamento illeggibile «$p»"; exit 1;; esac
    [ $((p)) -ge 16384 ] || { echo "$f: segmento allineato a $p"; exit 1; }
  done
  echo "$(basename "$(dirname "$f")")/$(basename "$f"): 16 KB, a posto"
done
ls -l "$1"
rm -rf "$D"
