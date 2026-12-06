#!/usr/bin/env bash
# Randfälle: Stille, extrem kurz, App-Absturz/Neustart mitten in der Verarbeitung, erneute Verarbeitung,
# Live-Mitschrift während der Aufnahme (auch mit Abschuss mitten in der Aufnahme).
source scripts/e2e/common.sh
SET=$1
install_app; push_models
adb logcat -c
adb shell am start -n $PKG/.MainActivity > /dev/null; sleep 6
for name in stille kurz; do
  r=$(import_and_wait "$SC/$name.wav" "$SET" ALLGEMEIN "" 900)
  case "$r" in
    "") # zu kurze Dateien dürfen schon beim Import mit Meldung abgelehnt werden
        if app_alive; then pass "[$name] Import sauber abgelehnt, App läuft"; else fail "[$name] App nach Import beendet"; fi;;
    CRASH:*) fail "[$name] App abgestürzt";;
    *) id=${r%%:*}; meeting_json "$id" > "$OUT/$name.meeting.json"
       python3 scripts/e2e/check.py "$OUT/$name.meeting.json" "$SC/$name.json" "${r##*:}" | tee -a "$RESULTS";;
  esac
done

# Prozess mitten in der Transkription beenden (wie Absturz oder Systemabschuss)
push_app "$SC/drei_personen.wav" files/in/kill.wav
adb shell am start -n $PKG/.MainActivity -a de.protokollki.DEBUG_IMPORT --es path /data/data/$PKG/files/in/kill.wav --es model_set "$SET" > /dev/null
sleep 25
id=$(newest_meeting); st=$(status_of "$id")
info "Status vor dem Abschuss: $st"
adb shell am kill $PKG; adb shell am force-stop $PKG; sleep 3
adb shell am start -n $PKG/.MainActivity > /dev/null; sleep 8
if app_alive; then pass "App startet nach Abschuss wieder"; else fail "App startet nach Abschuss nicht"; fi
# Der Zustand wird beim Laden repariert (nicht dauerhaft "in Arbeit")
adb shell am force-stop $PKG; sleep 2; adb shell am start -n $PKG/.MainActivity > /dev/null; sleep 8
shot kill-neustart
st2=$(status_of "$id")
info "Status auf Platte nach Neustart: $st2 (hängende Verarbeitung wird beim Laden als unterbrochen gemeldet)"
# Dieselbe Datei noch einmal: ohne Test-Freigabe fragt die App nach (doppelter Import), legt nichts an
before=$(newest_meeting)
adb shell am start -n $PKG/.MainActivity -a de.protokollki.DEBUG_IMPORT --es path /data/data/$PKG/files/in/kill.wav \
  --es model_set "$SET" --ez check_duplicate true > /dev/null
sleep 10
if [ "$(newest_meeting)" = "$before" ] && app_alive; then pass "Doppelter Import fragt nach (kein neuer Eintrag, App läuft)"
else fail "Doppelter Import ohne Rückfrage angelegt oder App beendet"; fi
shot doppelt-import
adb shell input keyevent KEYCODE_BACK; sleep 2
# Erneut verarbeiten über einen neuen Import derselben Datei muss funktionieren (Testlauf: ohne Rückfrage)
r=$(import_and_wait "$SC/drei_personen.wav" "$SET" ALLGEMEIN "" 2400)
case "$r" in
  "") fail "Verarbeitung nach Neustart fehlgeschlagen: kein neuer Eintrag nach dem Import (Datei abgelehnt oder Rückfrage offen)";;
  CRASH:*) fail "Verarbeitung nach Neustart fehlgeschlagen: App abgestürzt (Besprechung ${r#CRASH:})";;
  *) id=${r%%:*}; meeting_json "$id" > "$OUT/nach-neustart.meeting.json"
     python3 scripts/e2e/check.py "$OUT/nach-neustart.meeting.json" "$SC/drei_personen.json" "${r##*:}" | tee -a "$RESULTS";;
esac

# Drehen des Bildschirms während der Verarbeitung
push_app "$SC/zwei_personen.wav" files/in/rot.wav
adb shell am start -n $PKG/.MainActivity -a de.protokollki.DEBUG_IMPORT --es path /data/data/$PKG/files/in/rot.wav --es model_set "$SET" > /dev/null
for i in 1 2 3 4 5 6; do adb shell settings put system accelerometer_rotation 0; adb shell settings put system user_rotation $((i % 2)); sleep 4; done
adb shell settings put system user_rotation 0
if app_alive; then pass "Drehen während der Verarbeitung ohne Absturz"; else fail "Absturz beim Drehen"; fi
# ---------------------------------------------------------------- Live-Mitschrift
# Eine Szenario-Datei wird in Echtzeit als „Mikrofon“ eingespielt (Testquelle des Recorders), die
# Live-Mitschrift erkennt dabei schon Fenster; danach läuft die normale Verarbeitung.
live_rec() { # $1 Datei im App-Ordner, $2 auto_process (true/false)
  adb shell am start -n $PKG/.MainActivity -a de.protokollki.DEBUG_RECORD --es cmd start \
    --es source "/data/data/$PKG/files/in/$1" --es model_set "$SET" --ez auto_process "$2" --ez live true > /dev/null
}
wait_status() { # $1 ID, $2 Zielzustände (Regex), $3 Timeout s
  local t0=$SECONDS st=""
  while [ $((SECONDS - t0)) -lt "$3" ]; do st=$(status_of "$1"); echo "$st" | grep -qE "^($2)$" && break; sleep 5; done
  echo "$st"
}
live_report() { adb logcat -d | grep -o "PKREPORT schritt\.[0-9]*=live[^ ]*: .*" | tail -${1:-3}; }

info "=== Live-Mitschrift während der Aufnahme ==="
# Vorige Verarbeitung (Drehen) erst abschließen lassen, damit die Messung nicht verfälscht wird
rid=$(newest_meeting); [ -n "$rid" ] && info "Vorige Verarbeitung: $(wait_status "$rid" "DONE|ERROR" 1500)"
adb logcat -c
push_app "$SC/drei_personen.wav" files/in/live.wav
before=$(newest_meeting); t0=$SECONDS; live_rec live.wav true; sleep 5
lid=$(newest_meeting)
if [ -z "$lid" ] || [ "$lid" = "$before" ]; then fail "[Live] Aufnahme aus Datei nicht gestartet"
else
  st=$(wait_status "$lid" "RECORDED|QUEUED|TRANSCRIBING|SUMMARIZING|DONE|ERROR" 180)
  sleep 20
  lw=$(file_size "files/meetings/$lid/live-words.json")
  if [ "${lw:-0}" -gt 0 ]; then pass "[Live] live-words.json während der Aufnahme geschrieben (${lw} Byte)"
  else info "[Live] live-words.json nicht (mehr) vorhanden (Status $(status_of "$lid"))"; fi
  st=$(wait_status "$lid" "DONE|ERROR" 2400)
  secs=$((SECONDS - t0))
  info "[Live] $(live_report | tr '\n' ' ')"
  if [ "$st" = DONE ]; then
    meeting_json "$lid" > "$OUT/live.meeting.json"
    python3 scripts/e2e/check.py "$OUT/live.meeting.json" "$SC/drei_personen.json" "$secs" | sed 's/\[drei_personen\]/[Live · drei_personen]/' | tee -a "$RESULTS"
    if live_report 5 | grep -qE "wiederverwendet [1-9][0-9]* von"; then pass "[Live] Verarbeitung hat Live-Fenster übernommen: $(live_report 5 | grep -o 'wiederverwendet.*' | tail -1)"
    else fail "[Live] kein Live-Fenster übernommen ($(live_report 5 | tr '\n' ' '))"; fi
    lw=$(file_size "files/meetings/$lid/live-words.json")
    if [ -z "$lw" ]; then pass "[Live] Zwischenstand nach der Verarbeitung gelöscht"; else fail "[Live] live-words.json liegt nach der Verarbeitung noch da"; fi
  else fail "[Live] Verarbeitung nach Live-Aufnahme: Status $st ($(error_of "$lid"))"; debug_log "Live"; fi
fi

# Abschuss (kill -9) mitten in der Live-Aufnahme: Aufnahme bleibt, Live-Fenster werden danach weiterverwendet
adb logcat -c
push_app "$SC/drei_personen.wav" files/in/live2.wav
before=$(newest_meeting); live_rec live2.wav false; sleep 55
kid=$(newest_meeting)
lw=$(file_size "files/meetings/$kid/live-words.json")
info "[Live/Abschuss] vor dem Abschuss: Status $(status_of "$kid"), live-words.json ${lw:-fehlt} Byte"
info "[Live/Abschuss] Live-Fenster: $(adb shell "run-as $PKG cat files/meetings/$kid/live-words.json" 2>/dev/null | python3 -c "import json,sys
try:
    d=json.loads(sys.stdin.read()); print([(round(w['start'],2), round(w['end'],2), round(w['gain'],3), len(w['words'])) for w in d['windows']])
except Exception as e: print('unlesbar', e)")"
# Verstärkungen der Live-Fenster (gerastert, siehe AudioLevel.rasterGain), für die Prüfung nach dem Neustart
live_gains=$(adb shell "run-as $PKG cat files/meetings/$kid/live-words.json" 2>/dev/null | python3 -c "import json,sys
try: print(' '.join(sorted({'%.3f' % w['gain'] for w in json.loads(sys.stdin.read())['windows']})))
except Exception: print('')")
if kill9_app; then pass "[Live/Abschuss] Prozess während der Live-Aufnahme per kill -9 beendet"; else fail "[Live/Abschuss] kill -9 nicht möglich"; fi
start_app; sleep 8
st=$(status_of "$kid")
if [ "$st" = RECORDED ]; then pass "[Live/Abschuss] Aufnahme nach Abschuss erhalten ($(field_of "$kid" durationSec) s)"
else fail "[Live/Abschuss] Status nach Abschuss: $st ($(error_of "$kid"))"; fi
adb logcat -c
adb shell am start -n $PKG/.MainActivity -a de.protokollki.DEBUG_RECORD --es cmd process --es id "$kid" --ez auto_process false > /dev/null
st=$(wait_status "$kid" "DONE|ERROR" 2400)
info "[Live/Abschuss] $(live_report | tr '\n' ' ')"
if [ "$st" = DONE ]; then
  n=$(field_of "$kid" segments)
  if [ "${n:-0}" -gt 3 ]; then pass "[Live/Abschuss] nach Neustart fertig verarbeitet: $n Beiträge"; else fail "[Live/Abschuss] nur ${n:-0} Beiträge"; fi
  if [ "${lw:-0}" -gt 0 ]; then
    # Die Verarbeitung übernimmt ein Live-Fenster nur bei exakt gleicher Verstärkung (LiveWords.gainMatches,
    # sonst änderten sich einzelne Wörter). Sie wird über die ganze Aufnahme bestimmt; endet die Aufnahme
    # durch den Abschuss früher, kann sie eine Rasterstufe neben der Live-Schätzung liegen (Lauf 47237592672:
    # live 0,794, nach Abschuss bei 54 s 1,0). Dann ist die Neuerkennung richtig und kein Fehler.
    final_gain=$(live_report 5 | grep -o 'Verstärkung [0-9.]*' | tail -1 | awk '{printf "%.3f", $2}')
    if live_report 5 | grep -qE "wiederverwendet [1-9][0-9]* von"; then pass "[Live/Abschuss] Live-Fenster von vor dem Abschuss übernommen"
    elif [ -n "$final_gain" ] && [ -n "$live_gains" ] && ! echo " $live_gains " | grep -q " $final_gain "; then
      pass "[Live/Abschuss] Live-Fenster richtig neu erkannt: Verstärkung nach dem Abschuss $final_gain, live $live_gains"
    else fail "[Live/Abschuss] Live-Fenster von vor dem Abschuss nicht übernommen (live ${live_gains:-?}; $(live_report 5 | tr '\n' ' '))"; fi
  fi
else fail "[Live/Abschuss] Verarbeitung nach Abschuss: Status $st ($(error_of "$kid"))"; debug_log "Live-Abschuss"; fi

crash_report
summary
