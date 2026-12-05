#!/usr/bin/env bash
# Szenario-Lauf: Testbesprechungen nacheinander importieren, verarbeiten und prüfen.
# Aufruf: scenarios.sh <modellpaket> <szenario> [<szenario> ...]
source scripts/e2e/common.sh
SET=$1; shift
install_app; push_models
adb logcat -c
adb shell am start -n $PKG/.MainActivity > /dev/null; sleep 6
for name in "$@"; do
  meta="$SC/$name.json"
  tpl=$(python3 -c "import json;print(json.load(open('$meta'))['template'])")
  agenda=$(python3 -c "import json;print('|'.join(json.load(open('$meta')).get('agenda',[])))")
  info "Szenario $name (Vorlage $tpl, Modelle $SET)"
  r=$(import_and_wait "$SC/$name.wav" "$SET" "$tpl" "$agenda" 2400)
  case "$r" in
    "") fail "[$name] Import hat keine Besprechung angelegt"; continue;;
    CRASH:*) fail "[$name] App abgestürzt während der Verarbeitung"; crash_report
             adb shell am start -n $PKG/.MainActivity > /dev/null; sleep 6; continue;;
  esac
  id=${r%%:*}; secs=${r##*:}
  # Kurzfassung für Gäste: entsteht nach dem Protokoll als weitere Fassung; abwarten und Dauer messen
  guest=$(python3 -c "import json;print(json.load(open('$meta'))['expect'].get('guest',''))")
  if [ -n "$guest" ]; then
    # mit dem kompakten Paket nur auf Knopfdruck: Knopf „Kurzfassung in … erstellen“ über den Testzugang
    [ "$SET" = kompakt ] && adb shell am start -n $PKG/.MainActivity -a de.protokollki.DEBUG_RECORD \
      --es cmd guest --es id "$id" --es lang "$guest" > /dev/null
    t0=$SECONDS
    while [ $((SECONDS - t0)) -lt 900 ]; do
      meeting_json "$id" | python3 -c "import sys,json;m=json.loads(sys.stdin.read());sys.exit(0 if any(v.get('kind')=='gaeste' and v.get('lang')=='$guest' for v in m.get('versions',[])) else 1)" 2>/dev/null && break
      app_alive || break
      sleep 5
    done
    info "[$name] Kurzfassung für Gäste ($guest) nach weiteren $((SECONDS - t0)) s"
  fi
  meeting_json "$id" > "$OUT/$name.meeting.json"
  python3 scripts/e2e/check.py "$OUT/$name.meeting.json" "$meta" "$secs" | tee -a "$RESULTS"
  shot "$name"
done
crash_report
# Zeiten der Verarbeitungsschritte (u. a. Fachbegriff-Nachprüfung, falls aktiv) ins Ergebnis
grep -o "PKREPORT schritt\.[0-9]*=.*" "$OUT/logcat.txt" 2>/dev/null | sed 's/^PKREPORT //' | while read -r l; do info "$l"; done
summary
