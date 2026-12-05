#!/usr/bin/env bash
# Prüft, ob alle Modell-Links aus ModelCatalog.kt erreichbar sind (CI: build.yml).
# Kaputt ist ein Link nur bei eindeutiger Antwort (404, 403, 410, 401): dann schlägt die Prüfung fehl.
# Überlastung oder Netzfehler (429, 5xx, keine Verbindung) sind kein kaputter Link: mehrfach mit
# wachsender Wartezeit wiederholen (Retry-After wird beachtet, höchstens 60 s); bleibt es dabei,
# nur eine Warnung. Aufruf: bash scripts/check_model_urls.sh [URL ...] (ohne Argumente: alle Modelle).
# Testbar ohne Netz: CHECK_CURL=<Ersatzprogramm> liefert "code retry_after" je Aufruf.
set -u
ATTEMPTS=${ATTEMPTS:-6}
BASE_DELAY=${BASE_DELAY:-5}

probe() { # $1 URL -> "<http_code> <retry_after_s>"
  if [ -n "${CHECK_CURL:-}" ]; then "$CHECK_CURL" "$1"; return; fi
  local hdr code ra
  hdr=$(curl -sIL --max-time 60 -A "ProtokollKI-CI" "$1" 2>/dev/null | tr -d '\r')
  code=$(printf '%s\n' "$hdr" | awk 'toupper($1) ~ /^HTTP\// {c=$2} END {print c+0}')
  ra=$(printf '%s\n' "$hdr" | awk 'tolower($1)=="retry-after:" {r=$2} END {print r+0}')
  echo "${code:-0} ${ra:-0}"
}

if [ $# -gt 0 ]; then urls=("$@"); else mapfile -t urls < <(python3 "$(dirname "$0")/model_urls.py" | sort -u); fi
broken=0; warn=0
for u in "${urls[@]}"; do
  verdict=""
  for i in $(seq 1 "$ATTEMPTS"); do
    read -r code ra <<< "$(probe "$u")"
    case "$code" in
      200|206) verdict="OK"; break;;
      401|403|404|410) verdict="KAPUTT"; break;;
    esac
    # 429, 5xx, 0 (keine Verbindung) usw.: später erneut versuchen
    wait=$(( BASE_DELAY * i )); [ "${ra:-0}" -gt "$wait" ] && wait=$ra; [ "$wait" -gt 60 ] && wait=60
    echo "  Versuch $i: HTTP $code – warte ${wait} s ($u)"
    [ "$i" -lt "$ATTEMPTS" ] && sleep "$wait"
  done
  case "$verdict" in
    OK) echo "OK      $code  $u";;
    KAPUTT) echo "KAPUTT  $code  $u"; broken=1;;
    *) echo "WARNUNG $code  $u (Server überlastet/nicht erreichbar – kein kaputter Link)"; warn=1
       [ -n "${GITHUB_ACTIONS:-}" ] && echo "::warning::Modell-Link vorübergehend nicht prüfbar (HTTP $code): $u";;
  esac
done
[ $broken = 1 ] && { echo "Mindestens ein Modell-Link ist kaputt."; exit 1; }
[ $warn = 1 ] && echo "Alle eindeutig geprüften Links sind in Ordnung; einige waren nur vorübergehend nicht erreichbar."
exit 0
