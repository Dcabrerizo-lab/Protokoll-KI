#!/usr/bin/env bash
# Mandanten auf dem Mietserver verwalten. Jeder Mandant hat einen eigenen Container mit eigenen Daten,
# eigenem Zertifikat, eigenem Verwaltungsschlüssel, eigenen Geräten und eigenem Port. Kein Mandant sieht
# Daten eines anderen; gemeinsam ist nur das (zustandslose) Sprachmodell im internen Netz.
#
#   bash mandant.sh neu <name> [port]     anlegen und starten (Port frei aus 8443–8499, wenn leer)
#   bash mandant.sh liste                 alle Mandanten mit Port und Zustand
#   bash mandant.sh zugang <name>         Verwaltungsadresse mit Schlüssel (dort Kopplungs-QR-Code)
#   bash mandant.sh stopp <name> | start <name>
#   bash mandant.sh loeschen <name>       Container und ALLE Daten des Mandanten löschen (mit Rückfrage)
set -euo pipefail
HIER=$(cd "$(dirname "$0")" && pwd)
cd "$HIER"
[ -f .env ] || { echo "Erst einrichten.sh ausführen (.env fehlt)."; exit 1; }
set -a; . ./.env; set +a
ROOT=${PK_ROOT:-/srv/protokoll-ki}
DIR="$HIER/mandanten"
mkdir -p "$DIR"

dateien() {   # COMPOSE_FILE in .env neu schreiben: compose.yml und alle Mandanten
  local list="compose.yml"
  [ "${PK_GPU:-1}" = 0 ] || list="$list:compose.gpu.yml"
  for f in "$DIR"/*.yml; do [ -e "$f" ] && list="$list:mandanten/$(basename "$f")"; done
  sed -i '/^COMPOSE_FILE=/d' .env
  echo "COMPOSE_FILE=$list" >> .env
  export COMPOSE_FILE=$list
}

name_ok() { [[ "$1" =~ ^[a-z0-9][a-z0-9-]{1,30}$ ]] || { echo "Name: nur a–z, 0–9 und -, 2–31 Zeichen."; exit 1; }; }

case "${1:-}" in
  neu)
    n=${2:-}; name_ok "$n"
    [ -n "${PK_PUBLIC_HOST:-}" ] || { echo "PK_PUBLIC_HOST in .env fehlt."; exit 1; }
    [ -e "$DIR/$n.yml" ] && { echo "Mandant $n gibt es schon."; exit 1; }
    port=${3:-}
    if [ -z "$port" ]; then
      for p in $(seq 8443 8499); do grep -qs "\"$p:8443\"" "$DIR"/*.yml || { port=$p; break; }; done
    fi
    [[ "$port" =~ ^[0-9]+$ ]] && [ "$port" -ge 8443 ] && [ "$port" -le 8499 ] || { echo "Kein freier Port."; exit 1; }
    grep -qs "\"$port:8443\"" "$DIR"/*.yml && { echo "Port $port ist belegt."; exit 1; }
    uid=$((20000 + port - 8443))                 # eigener Benutzer je Mandant (auch auf der Platte getrennt)
    install -d -m 0700 -o "$uid" -g "$uid" "$ROOT/mandanten/$n" "$ROOT/mandanten/$n/data"
    cat > "$DIR/$n.yml" <<YML
services:
  m-$n:
    image: protokoll-ki-haus
    restart: unless-stopped
    user: "$uid:$uid"
    read_only: true
    cap_drop: [ALL]
    security_opt: ["no-new-privileges:true"]
    tmpfs: ["/tmp:size=2g", "/home/pk:size=512m"]
    shm_size: "${PK_SHM:-8g}"             # Arbeitsordner im RAM: Aufnahmen landen nie auf der Platte
    mem_limit: "${PK_MEM:-16g}"
    environment:
      HOME: /home/pk
      PK_LLAMA_URL: http://llm:8080
      PK_MODEL_SET: ${PK_MODEL_SET:-haus-mittel}
      PK_EXTRA_ADDRESSES: https://${PK_PUBLIC_HOST}:$port
      PK_PUBLIC_ONLY: "1"
    env_file: [$ROOT/geheim/llm.env]
    volumes:
      - $ROOT/mandanten/$n/data:/data
      - $ROOT/models:/models:ro
    ports: ["$port:8443"]
    networks: [intern, aussen]
    depends_on: [llm]
YML
    dateien
    docker compose up -d "m-$n"
    echo "Mandant $n läuft auf Port $port. Zugang:  bash mandant.sh zugang $n"
    ;;
  liste)
    for f in "$DIR"/*.yml; do
      [ -e "$f" ] || { echo "Noch keine Mandanten."; exit 0; }
      n=$(basename "$f" .yml); p=$(grep -o '"[0-9]*:8443"' "$f" | tr -d '"' | cut -d: -f1)
      s=$(docker inspect -f '{{.State.Status}}' "protokoll-ki-m-$n-1" 2>/dev/null || echo "fehlt")
      printf '%-24s Port %s  %s\n' "$n" "$p" "$s"
    done
    ;;
  zugang)
    n=${2:-}; name_ok "$n"; f="$ROOT/mandanten/$n/data/hausserver/hausserver.json"
    [ -s "$f" ] || { echo "Noch nicht gestartet (Datei fehlt): $f"; exit 1; }
    p=$(grep -o '"[0-9]*:8443"' "$DIR/$n.yml" | tr -d '"' | cut -d: -f1)
    k=$(python3 -c 'import json,sys;print(json.load(open(sys.argv[1]))["adminKey"])' "$f")
    echo "Verwaltung: https://${PK_PUBLIC_HOST}:$p/admin?t=$k"
    echo "(Zertifikat ist selbst ausgestellt: Browser-Warnung einmal bestätigen. Schlüssel nicht weitergeben.)"
    ;;
  stopp|start)
    n=${2:-}; name_ok "$n"; dateien
    if [ "$1" = stopp ]; then docker compose stop "m-$n"; else docker compose up -d "m-$n"; fi
    ;;
  loeschen)
    n=${2:-}; name_ok "$n"
    [ -e "$DIR/$n.yml" ] || { echo "Mandant $n gibt es nicht."; exit 1; }
    read -r -p "Alle Daten von $n endgültig löschen? Zur Bestätigung den Namen eingeben: " a
    [ "$a" = "$n" ] || { echo "Abgebrochen."; exit 1; }
    dateien
    docker compose rm -sf "m-$n"
    rm -f "$DIR/$n.yml"; dateien
    rm -rf --one-file-system "${ROOT:?}/mandanten/$n"
    echo "Mandant $n gelöscht."
    ;;
  dateien) dateien ;;
  *) sed -n '2,12p' "$0"; exit 1 ;;
esac
