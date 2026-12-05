#!/usr/bin/env bash
# Lange Live-Aufnahme: eine Szenario-Datei (lang.wav, wiederholt auf <minuten>) wird in Echtzeit als „Mikrofon“
# eingespielt, mit Live-Mitschrift und Live-Sprechern, danach automatische Verarbeitung. Gemessen (nur Zahlen):
#   Rechenzeit und CPU-Zeit der Live-Mitschrift je Audiominute, Rückstand bei „Fertig“, Rechenkerne,
#   App-Speicher (PSS), Akku/Wärme laut dumpsys (im Emulator nur angedeutet – echte Werte: RealDeviceTest
#   mit `-e live dauer20`), übernommene Live-Fenster und Übereinstimmung der Live-Sprecher mit dem Endergebnis.
# Aufruf: live_long.sh <modellpaket> [<minuten>=30]
source scripts/e2e/common.sh
SET=${1:-kompakt}; MIN=${2:-30}
install_app; push_models
adb shell svc power stayon true
WAV="$OUT/live_${MIN}min.wav"
python3 - "$SC/lang.wav" "$WAV" "$MIN" <<'PY'
import sys, wave
src, dst, minutes = sys.argv[1], sys.argv[2], float(sys.argv[3])
with wave.open(src, "rb") as r:
    assert r.getframerate() == 16000 and r.getnchannels() == 1 and r.getsampwidth() == 2
    frames = r.readframes(r.getnframes())
target = int(minutes * 60 * 16000)
with wave.open(dst, "wb") as w:
    w.setnchannels(1); w.setsampwidth(2); w.setframerate(16000)
    written = 0
    while written < target:
        n = min(len(frames) // 2, target - written)
        w.writeframes(frames[: n * 2]); written += n
print(f"{dst}: {written / 16000 / 60:.1f} min")
PY
push_app "$WAV" files/in/live_long.wav && rm -f "$WAV"
adb logcat -G 16M 2>/dev/null   # 30 min Aufnahme + Verarbeitung: Berichtszeilen nicht verlieren
adb logcat -c
start_app; sleep 5
batt() { adb shell dumpsys battery 2>/dev/null | tr -d '\r' | awk -F': ' '/level|temperature|charge counter/{printf "%s=%s ", $1, $2}' | sed 's/  */ /g'; }
thermal() { adb shell dumpsys thermalservice 2>/dev/null | tr -d '\r' | grep -m1 -i "Thermal Status" | sed 's/^ *//'; }
info "Akku vorher: $(batt) $(thermal)"
before=$(newest_meeting); t0=$SECONDS
adb shell am start -n $PKG/.MainActivity -a de.protokollki.DEBUG_RECORD --es cmd start \
  --es source "/data/data/$PKG/files/in/live_long.wav" --es model_set "$SET" --ez auto_process true \
  --ez live true --ez live_speakers true > /dev/null
sleep 8
id=$(newest_meeting)
if [ -z "$id" ] || [ "$id" = "$before" ]; then
  fail "[Live lang] Aufnahme aus Datei nicht gestartet"; crash_report; summary; exit 1
fi
pass "[Live lang] Aufnahme gestartet ($MIN min Testquelle)"
# Während der Aufnahme: Speicher und Fortschritt der Live-Fenster beobachten
maxpss=0; samples=0; dead=0
while [ $((SECONDS - t0)) -lt $((MIN * 60 + 600)) ]; do
  sleep 60
  st=$(status_of "$id")
  [ "$st" = RECORDING ] || break
  if ! app_alive; then dead=1; break; fi
  pss=$(adb shell dumpsys meminfo $PKG 2>/dev/null | tr -d '\r' | awk '/TOTAL PSS:/{print $3; exit} /^ *TOTAL /{print $2; exit}')
  [ -n "$pss" ] && [ "$pss" -gt "$maxpss" ] && maxpss=$pss
  samples=$((samples + 1))
  if [ $((samples % 5)) -eq 0 ]; then
    lw=$(adb shell "run-as $PKG cat files/meetings/$id/live-words.json" 2>/dev/null | python3 -c "import json,sys
try:
    d=json.loads(sys.stdin.read()); w=d['windows']; print(f\"{len(w)} Fenster bis {w[-1]['end']/60:.1f} min\" if w else '0 Fenster')
except Exception as e: print('unlesbar')")
    info "[Live lang] nach $((samples)) min: $lw, PSS max $((maxpss / 1024)) MB, $(batt)"
  fi
done
rec_s=$((SECONDS - t0))
if [ "$dead" = 1 ]; then fail "[Live lang] App während der Aufnahme beendet"; crash_report; summary; exit 1; fi
lw=$(adb shell "run-as $PKG cat files/meetings/$id/live-words.json" 2>/dev/null | python3 -c "import json,sys
try:
    d=json.loads(sys.stdin.read()); w=d['windows']; print(f\"{w[-1]['end']:.0f}\" if w else '0')
except Exception: print('0')")
info "[Live lang] Aufnahme beendet nach ${rec_s} s, Live-Fenster bis ${lw} s von $((MIN * 60)) s, PSS max $((maxpss / 1024)) MB"
info "Akku nachher: $(batt) $(thermal)"
behind=$((MIN * 60 - ${lw%.*}))
if [ "$behind" -le 90 ]; then pass "[Live lang] Live-Mitschrift hält Schritt (Rückstand bei Fertig ${behind} s)"
else fail "[Live lang] Live-Mitschrift fällt zurück: Rückstand bei Fertig ${behind} s"; fi
# Verarbeitung abwarten
t1=$SECONDS; st=""
while [ $((SECONDS - t1)) -lt 3600 ]; do
  sleep 20; st=$(status_of "$id"); echo "$st" | grep -qE "^(DONE|ERROR)$" && break
  app_alive || { sleep 5; app_alive || break; }
done
info "[Live lang] Verarbeitung nach Fertig: $((SECONDS - t1)) s, Status $st"
rep() { adb logcat -d | grep -o "PKREPORT schritt\.[0-9]*=$1: .*" | tail -1 | sed 's/^PKREPORT schritt\.[0-9]*=//'; }
lm=$(rep live_mitschrift); ls_=$(rep live_sprecher); lv=$(rep live_sprecher_vergleich); lr=$(rep live)
info "[Live lang] $lm"
info "[Live lang] $ls_"
info "[Live lang] $lr"
info "[Live lang] Live-Sprecher gegen Endergebnis: $lv"
cpu=$(echo "$lm" | grep -oE "CPU [0-9.]+" | awk '{print $2}')
[ -n "$cpu" ] && info "[Live lang] CPU-Zeit der Live-Mitschrift je Audiominute: $(python3 -c "print(f'{$cpu / $MIN:.1f} s')")"
if [ "$st" = DONE ]; then
  pass "[Live lang] Protokoll fertig ($(field_of "$id" segments) Beiträge, $(field_of "$id" speakers) Sprecher)"
  if echo "$lr" | grep -qE "wiederverwendet [1-9][0-9]* von"; then pass "[Live lang] Live-Fenster übernommen: $lr"
  else fail "[Live lang] keine Live-Fenster übernommen ($lr)"; fi
  [ -n "$lv" ] && pass "[Live lang] Live-Sprecher verglichen: $lv" || fail "[Live lang] kein Vergleich der Live-Sprecher im Protokoll"
else
  fail "[Live lang] Verarbeitung: Status $st ($(error_of "$id"))"; debug_log "Live lang"
fi
crash_report
summary
