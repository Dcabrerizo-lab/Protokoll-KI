#!/usr/bin/env bash
# Sprachnotiz im Emulator: Aufnahme aus einer Datei (Piper-Stimme, wie am Mikrofon, mit Live-Mitschrift) als
# „Notiz einsprechen“ in einen Ordner, danach sofort Dokumentation je Branche. Misst die Zeit vom Ende der Aufnahme
# bis zum fertigen Eintrag („notiz_fertig“) und prüft Vermerk, Abschnitte, Aufgaben und Ordner.
# Aufruf: notiz.sh <modellpaket> [<szenario> ...]   (Standard: notiz_pflege)
source scripts/e2e/common.sh
SET=$1; shift
NAMES=("$@"); [ ${#NAMES[@]} -eq 0 ] && NAMES=(notiz_pflege)
install_app; push_models
adb logcat -c
adb shell am start -n $PKG/.MainActivity > /dev/null; sleep 6
for name in "${NAMES[@]}"; do
  meta="$SC/$name.json"
  branche=$(python3 -c "import json,sys;print(json.load(open(sys.argv[1]))['branche'])" "$meta")
  folder=$(python3 -c "import json,sys;print(json.load(open(sys.argv[1]))['folder'])" "$meta")
  secs=$(python3 -c "import json,sys;r=json.load(open(sys.argv[1]))['ref'];print(int(r[-1]['end'])+1)" "$meta")
  push_app "$SC/$name.wav" "files/in/$name.wav"
  before=$(newest_meeting)
  info "Notiz $name ($branche, Ordner „$folder“, ${secs} s, Modelle $SET)"
  adb shell am start -n $PKG/.MainActivity -a de.protokollki.DEBUG_RECORD --es cmd start \
    --es source "/data/data/$PKG/files/in/$name.wav" --es model_set "$SET" --ez auto_process false \
    --ez live true --ez live_speakers false --es branche "$branche" --es note "'$folder'" > /dev/null
  id=""
  for _ in $(seq 1 30); do sleep 1; id=$(newest_meeting); [ -n "$id" ] && [ "$id" != "$before" ] && break; done
  if [ -z "$id" ] || [ "$id" = "$before" ]; then fail "[$name] Notiz wurde nicht angelegt"; continue; fi
  # Aufnahme endet am Dateiende von selbst (wie „Fertig – dokumentieren“)
  t0=$SECONDS; st=""
  while [ $((SECONDS - t0)) -lt $((secs + 60)) ]; do st=$(status_of "$id"); [ "$st" != "RECORDING" ] && [ -n "$st" ] && break; sleep 1; done
  t1=$SECONDS; dead=0
  while [ $((SECONDS - t1)) -lt 1200 ]; do
    st=$(status_of "$id")
    [ "$st" = "DONE" ] || [ "$st" = "ERROR" ] && break
    if app_alive; then dead=0; else dead=$((dead+1)); [ $dead -ge 3 ] && { fail "[$name] App abgestürzt"; break; }; fi
    sleep 2
  done
  wall=$((SECONDS - t1))
  meeting_json "$id" > "$OUT/$name.meeting.json"
  adb shell "run-as $PKG cat files/folders.json" > "$OUT/$name.folders.json" 2>/dev/null
  adb logcat -d > "$OUT/logcat.txt"
  app_s=$(grep -o "PKREPORT schritt\.[0-9]*=notiz_fertig: [0-9.]*" "$OUT/logcat.txt" | tail -1 | sed 's/.*: //')
  info "[$name] Aufnahme ${secs} s · fertig ${wall} s nach Ende der Aufnahme (App-Messung Verarbeitung: ${app_s:-?} s)"
  python3 scripts/e2e/check_notiz.py "$OUT/$name.meeting.json" "$meta" "$OUT/$name.folders.json" "$wall" | tee -a "$RESULTS"
  shot "$name"
done
crash_report
grep -o "PKREPORT schritt\.[0-9]*=.*" "$OUT/logcat.txt" 2>/dev/null | sed 's/^PKREPORT //' | while read -r l; do info "$l"; done
summary
