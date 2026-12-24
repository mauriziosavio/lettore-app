#!/bin/sh
# Chiamato da prova.yml con l'emulatore acceso.
mkdir -p emulatore
adb push voce-lettore.zip /data/local/tmp/voce-lettore.zip
adb shell chmod 644 /data/local/tmp/voce-lettore.zip
adb logcat -c
adb install -r android/app/build/outputs/apk/debug/app-debug.apk
adb install -r android/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
timeout 780 adb shell am instrument -w -r \
  com.mauriziosavio.lettore.test/androidx.test.runner.AndroidJUnitRunner > emulatore/prove.txt 2>&1
adb logcat -d > emulatore/logcat.txt
adb exec-out run-as com.mauriziosavio.lettore cat files/prova.pcm > emulatore/prova-44100-mono-16bit.pcm
grep -E "ProvaVoce" emulatore/logcat.txt
grep -vE "INSTRUMENTATION_STATUS: (class|current|id|numtests)" emulatore/prove.txt | tail -60
# am instrument esce sempre con 0: conta quello che dice
grep -q "^OK (11 tests)" emulatore/prove.txt || { echo "PROVE FALLITE"; exit 1; }
! grep -q "Process crashed\|INSTRUMENTATION_STATUS_CODE: -[34]" emulatore/prove.txt
