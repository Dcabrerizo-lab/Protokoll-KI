#!/usr/bin/env bash
# Einmalige Einrichtung eines gemieteten Servers (Ubuntu 24.04, NVIDIA-GPU, z. B. Hetzner GEX44).
# Aufruf als root im Ordner deploy/mietserver:  bash einrichten.sh
# Danach einmal neu starten (Grafiktreiber), dann:  bash einrichten.sh --weiter
set -euo pipefail
ROOT=${PK_ROOT:-/srv/protokoll-ki}
HIER=$(cd "$(dirname "$0")" && pwd)
[ "$(id -u)" = 0 ] || { echo "Bitte als root ausführen (sudo -i)."; exit 1; }

if [ "${1:-}" != "--weiter" ]; then
  export DEBIAN_FRONTEND=noninteractive
  apt-get update && apt-get -y upgrade
  apt-get install -y docker.io docker-compose-v2 ufw fail2ban unattended-upgrades curl openssl ubuntu-drivers-common
  # automatische Sicherheitsupdates
  dpkg-reconfigure -f noninteractive unattended-upgrades
  # Grafiktreiber (Server-Variante) und NVIDIA Container Toolkit
  ubuntu-drivers install --gpgpu
  curl -fsSL https://nvidia.github.io/libnvidia-container/gpgkey | gpg --dearmor --yes -o /usr/share/keyrings/nvidia-container-toolkit-keyring.gpg
  curl -fsSL https://nvidia.github.io/libnvidia-container/stable/deb/nvidia-container-toolkit.list \
    | sed 's#deb https://#deb [signed-by=/usr/share/keyrings/nvidia-container-toolkit-keyring.gpg] https://#' \
    > /etc/apt/sources.list.d/nvidia-container-toolkit.list
  apt-get update && apt-get install -y nvidia-container-toolkit
  nvidia-ctk runtime configure --runtime=docker
  systemctl restart docker
  # Firewall: nur SSH und die Mandanten-Ports (8443–8499). Hinweis: Docker öffnet veröffentlichte Ports
  # selbst; der interne Inferenzdienst veröffentlicht keinen Port.
  ufw default deny incoming && ufw default allow outgoing
  ufw allow OpenSSH && ufw allow 8443:8499/tcp && ufw --force enable
  systemctl enable --now fail2ban
  echo; echo "Bitte jetzt neu starten (reboot) und danach:  bash $HIER/einrichten.sh --weiter"
  exit 0
fi

install -d -m 0755 "$ROOT" "$ROOT/models" && install -d -m 0711 "$ROOT/mandanten" && install -d -m 0700 "$ROOT/geheim"
chown 10001 "$ROOT/models"
if [ ! -s "$ROOT/geheim/llm.key" ]; then
  openssl rand -hex 32 > "$ROOT/geheim/llm.key"
  # llama-server läuft im Container nicht als root: Schlüssel nur lesbar, Ordner bleibt 0700
  chmod 0444 "$ROOT/geheim/llm.key"
  printf 'PK_LLAMA_KEY=%s\n' "$(cat "$ROOT/geheim/llm.key")" > "$ROOT/geheim/llm.env"
  chmod 0600 "$ROOT/geheim/llm.env"
fi
cd "$HIER"
[ -f .env ] || { cp env.beispiel .env; echo "Bitte $HIER/.env anpassen (PK_PUBLIC_HOST) und erneut aufrufen."; exit 0; }
grep -q '^PK_ROOT=' .env || echo "PK_ROOT=$ROOT" >> .env
set -a; . ./.env; set +a
if [ "${PK_GPU:-1}" != 0 ]; then
  nvidia-smi >/dev/null || { echo "Grafiktreiber nicht aktiv. Neu gestartet?"; exit 1; }
fi
bash "$HIER/mandant.sh" dateien
set -a; . ./.env; set +a
docker compose --profile einmalig build --build-arg BOT="${BOT:-0}"
echo "Lade Modelle (einmalig, ca. 20–35 GB) …"
docker compose run --rm modelle
docker compose up -d llm
echo; echo "Fertig. Ersten Mandanten anlegen:  bash $HIER/mandant.sh neu <name>"
