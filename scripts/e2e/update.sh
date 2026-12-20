#!/usr/bin/env bash
# Update-Test: ältere Version installieren, Daten anlegen, neue Version darüber installieren (wie ein
# Update aus dem Store oder per APK). Nichts darf verloren gehen: Besprechungen (Status, Titel,
# Protokoll, Transkript, Aufgaben), Einstellungen, eigene Dateien, Modelle. Danach muss die neue Version
# ohne Absturz starten, die alten Besprechungen anzeigen und mit den vorhandenen Modellen (Prüfsummen!)
# eine neue Besprechung fertig verarbeiten.
#
# Aufruf: OLD_APK=<ältere app-debug.apk> bash scripts/e2e/update.sh <modellpaket>
# Die ältere APK muss mit demselben Schlüssel signiert sein und einen kleineren versionCode haben
# (e2e.yml baut sie mit GITHUB_RUN_NUMBER=1).
source scripts/e2e/common.sh
SET=$1
OLD_APK=${OLD_APK:?OLD_APK fehlt}
NEW_APK=app/build/outputs/apk/debug/app-debug.apk

ver() { adb shell dumpsys package $PKG | grep -m1 -oE "versionCode=[0-9]+" | cut -d= -f2; }

# Zustand der App als JSON: Besprechungen (Kernfelder), Einstellungen, eigene Dateien, Modelle
snapshot() {
  local dir=$1; mkdir -p "$dir/prefs" "$dir/meetings"
  # adb liest sonst die restlichen Zeilen der Schleife als Eingabe (nur der erste Eintrag käme an): < /dev/null
  local f id
  for f in $(adb shell "run-as $PKG ls shared_prefs" 2>/dev/null | tr -d '\r'); do
    adb shell "run-as $PKG cat shared_prefs/$f" > "$dir/prefs/$f" 2>/dev/null < /dev/null
  done
  for id in $(adb shell "run-as $PKG ls files/meetings" 2>/dev/null | tr -d '\r'); do
    meeting_json "$id" > "$dir/meetings/$id.json" < /dev/null
  done
  # Alle eigenen Dateien mit Größe (ohne Modelle, Eingang, Zwischenspeicher)
  adb shell "run-as $PKG find files -type f ! -path 'files/models/*' ! -path 'files/in/*' -exec ls -l {} +" 2>/dev/null \
    | tr -d '\r' | awk '{print $5, $NF}' | sort -k2 > "$dir/files.txt"
  adb shell "run-as $PKG ls -l files/models" 2>/dev/null | tr -d '\r' | awk 'NF>=8{print $5, $NF}' | sort -k2 > "$dir/models.txt"
}

# ------------------------------------------------------------------ 1. ältere Version mit Daten
adb install "$OLD_APK" > /dev/null && pass "Ältere Version installiert (versionCode $(ver))" || { fail "Ältere Version ließ sich nicht installieren"; summary; exit 1; }
adb shell pm grant $PKG android.permission.RECORD_AUDIO
adb shell pm grant $PKG android.permission.POST_NOTIFICATIONS 2>/dev/null || true
adb shell "run-as $PKG mkdir -p files/models files/in"
push_models
adb logcat -c
adb shell am start -n $PKG/.MainActivity > /dev/null; sleep 8
r=$(import_and_wait "$SC/drei_personen.wav" "$SET" ALLGEMEIN "Begrüßung|Dienstplan|Verschiedenes" 1500)
case "$r" in
  ""|CRASH:*) fail "Ältere Version: Besprechung nicht verarbeitet ($r)"; summary; exit 1;;
  *) old_done=${r%%:*}; [ "$(status_of "$old_done")" = DONE ] && pass "Ältere Version: Besprechung fertig verarbeitet" \
       || fail "Ältere Version: Besprechung nicht fertig ($(status_of "$old_done"))";;
esac
# Zweite Besprechung nur importiert und mitten in der Verarbeitung beendet (Zustand „unterbrochen“)
push_app "$SC/zwei_personen.wav" files/in/zwei.wav
adb shell am start -n $PKG/.MainActivity -a de.protokollki.DEBUG_IMPORT --es path /data/data/$PKG/files/in/zwei.wav \
  --es model_set "$SET" > /dev/null
sleep 20
adb shell am force-stop $PKG; sleep 2
shot update-1-alt
snapshot "$OUT/vorher"
info "Vorher: $(ls "$OUT/vorher/meetings" | wc -l) Besprechungen, $(ls "$OUT/vorher/prefs" | wc -l) Einstellungsdateien, $(wc -l < "$OUT/vorher/files.txt") Dateien"

# ------------------------------------------------------------------ 2. Update auf die neue Version
old_code=$(ver)
if adb install -r "$NEW_APK" > "$OUT/install.txt" 2>&1; then pass "Update installiert ($old_code → $(ver))"
else fail "Update ließ sich nicht installieren: $(tr -d '\r' < "$OUT/install.txt" | tail -1)"; summary; exit 1; fi
adb shell pm grant $PKG android.permission.POST_NOTIFICATIONS 2>/dev/null || true
adb shell am start -n $PKG/.MainActivity > /dev/null; sleep 12
if app_alive; then pass "Neue Version startet nach dem Update"; else fail "Neue Version startet nach dem Update nicht"; fi
shot update-2-neu
adb shell am force-stop $PKG; sleep 2
snapshot "$OUT/nachher"

# ------------------------------------------------------------------ 3. Vergleich
python3 - "$OUT/vorher" "$OUT/nachher" "$old_done" <<'PY' | tee -a "$RESULTS"
import json, os, re, sys
vor, nach, done_id = sys.argv[1:4]
ok = lambda m: print("PASS  " + m)
bad = lambda m: print("FAIL  " + m)
info = lambda m: print("INFO  " + m)

def load(p):
    try:
        return json.load(open(p, encoding="utf-8"))
    except Exception:
        return None

# Besprechungen: keine verschwunden, Kernfelder unverändert
KERN = ["title", "createdAt", "durationSec", "audioFile", "participants", "agenda", "language", "folderId", "tags", "speakers"]
for f in sorted(os.listdir(f"{vor}/meetings")):
    a, b = load(f"{vor}/meetings/{f}"), load(f"{nach}/meetings/{f}")
    mid = f[:-5]
    if a is None:
        info(f"[{mid}] vorher nicht lesbar"); continue
    if b is None:
        bad(f"[{mid}] Besprechung nach dem Update verschwunden oder unlesbar"); continue
    diff = [k for k in KERN if k in a and a.get(k) != b.get(k)]
    segs = (len(a.get("segments") or []), len(b.get("segments") or []))
    if a.get("status") == "DONE":
        if b.get("status") != "DONE": diff.append(f"status {a.get('status')}→{b.get('status')}")
        for k in ("summary", "overview", "topics", "tasks", "decisions", "openPoints", "followUps"):
            if k in a and a.get(k) != b.get(k): diff.append(k)
        if segs[0] != segs[1]: diff.append(f"Transkript {segs[0]}→{segs[1]} Beiträge")
    elif b.get("status") == "DONE" and a.get("status") != "DONE":
        info(f"[{mid}] wurde nach dem Update fertig verarbeitet")
    if diff: bad(f"[{mid}] nach dem Update verändert: {', '.join(map(str, diff))}")
    else: ok(f"[{mid}] Besprechung unverändert ({a.get('status')} → {b.get('status')})")
if done_id and not os.path.exists(f"{nach}/meetings/{done_id}.json"):
    bad("Fertige Besprechung der älteren Version fehlt")

# Einstellungen: kein Schlüssel verloren (geänderte Werte nur als Hinweis, Umzüge sind erlaubt)
FLUECHTIG = {"llm_eta", "llm_guard"}
def prefs(p):
    out = {}
    try:
        txt = open(p, encoding="utf-8").read()
    except Exception:
        return out
    for m in re.finditer(r'<(\w+) name="([^"]+)"(?: value="([^"]*)")?\s*/?>(?:([^<]*)</\1>)?', txt):
        out[m.group(2)] = m.group(3) if m.group(3) is not None else (m.group(4) or "")
    return out
lost = []
for f in sorted(os.listdir(f"{vor}/prefs")):
    if f.removesuffix(".xml") in FLUECHTIG: continue
    a, b = prefs(f"{vor}/prefs/{f}"), prefs(f"{nach}/prefs/{f}")
    lost += [f"{f}:{k}" for k in a if k not in b]
    changed = [k for k in a if k in b and a[k] != b[k]]
    if changed: info(f"Einstellungen {f}: geänderte Werte {', '.join(changed[:8])}")
if lost: bad(f"Einstellungen nach dem Update verloren: {', '.join(lost[:12])}")
else: ok(f"Einstellungen vollständig ({len(os.listdir(f'{vor}/prefs'))} Dateien)")

# Eigene Dateien und Modelle: nichts verschwunden
def files(p):
    try:
        return {l.split(' ', 1)[1]: l.split(' ', 1)[0] for l in open(p) if ' ' in l.strip()}
    except Exception:
        return {}
fa, fb = files(f"{vor}/files.txt"), files(f"{nach}/files.txt")
gone = [k for k in fa if k not in fb and "/live" not in k and not k.endswith(".tmp")]
if gone: bad(f"Dateien nach dem Update verschwunden: {', '.join(gone[:10])}")
else: ok(f"Eigene Dateien vollständig ({len(fa)})")
ma, mb = files(f"{vor}/models.txt"), files(f"{nach}/models.txt")
mgone = [k for k in ma if k not in mb or ma[k] != mb[k]]
if mgone: bad(f"Modelle nach dem Update gelöscht oder verändert (neuer Download nötig): {', '.join(mgone[:10])}")
else: ok(f"Modelle unverändert ({len(ma)} Dateien, kein neuer Download)")
PY

# ------------------------------------------------------------------ 4. Neue Version arbeitet mit den alten Daten
adb shell am start -n $PKG/.MainActivity > /dev/null; sleep 8
title=$(meeting_json "$old_done" | python3 -c "import sys,json;print(json.loads(sys.stdin.read()).get('title',''))" 2>/dev/null)
ui_dump > "$OUT/ui-nachher.xml" 2>/dev/null
# Die neuere (unterbrochene) Besprechung steht oben, die alte fertige darunter: bei Bedarf scrollen
if [ -n "$title" ] && { grep -qF "$(echo "$title" | cut -c1-20)" "$OUT/ui-nachher.xml" 2>/dev/null || ui_has_scroll "$title"; }; then
  pass "Alte Besprechung erscheint nach dem Update in der Liste"
else fail "Alte Besprechung „$title“ nach dem Update nicht in der Liste sichtbar (Bildschirm: $(grep -o ' text="[^"]\+"' "$OUT/ui-nachher.xml" 2>/dev/null | head -25 | tr '\n' ' '))"; fi
r=$(import_and_wait "$SC/fallbesprechung.wav" "$SET" ALLGEMEIN "" 1500)
case "$r" in
  ""|CRASH:*) fail "Neue Version: Besprechung nach dem Update nicht verarbeitet ($r)";;
  *) [ "$(status_of "${r%%:*}")" = DONE ] && pass "Neue Version verarbeitet nach dem Update mit den vorhandenen Modellen" \
       || fail "Neue Version: Besprechung nach dem Update nicht fertig ($(status_of "${r%%:*}"): $(meeting_json "${r%%:*}" | python3 -c "import sys,json;print(json.loads(sys.stdin.read()).get('error',''))" 2>/dev/null))";;
esac
shot update-3-fertig
crash_report
summary
