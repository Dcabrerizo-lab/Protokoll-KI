#!/usr/bin/env bash
# Protokoll KI Hausserver: Einrichtung mit einem Befehl (Ubuntu 24.04, x86_64).
#
#   curl -fsSL https://raw.githubusercontent.com/Dcabrerizo-lab/Protokoll-KI/main/deploy/hausserver/installieren.sh | bash
#
# Macht: Pakete installieren, Programm nach ~/protokoll-ki holen, Python-Umgebung, llama.cpp (Prozessor + Vulkan),
# Dienst „protokoll-ki-hausserver“ (startet automatisch mit dem Rechner), Befehl „protokoll-ki-selbsttest“.
# Erneut ausführen = aktualisieren. Beim ersten Start lädt der Server einmalig die Modelle (bis ca. 35 GB).
# Optionen (vor „bash“ setzen): PK_BRANCH=<zweig>  PK_PORT=8443  PK_DIR=~/protokoll-ki
set -euo pipefail

BRANCH="${PK_BRANCH:-main}"
PORT="${PK_PORT:-8443}"
DIR="${PK_DIR:-$HOME/protokoll-ki}"
REPO="https://github.com/Dcabrerizo-lab/Protokoll-KI"
USER_NAME="$(id -un)"
say() { printf '\n\033[1m%s\033[0m\n' "$*"; }

if [ "$(id -u)" = "0" ]; then
  echo "Bitte als normaler Benutzer ausführen (nicht als root). Das Skript fragt selbst nach dem Passwort." >&2
  exit 1
fi
if [ "$(uname -m)" != "x86_64" ]; then
  echo "Dieser Rechner ist kein x86_64-PC. Unterstützt: Intel/AMD mit Ubuntu 24.04." >&2
  exit 1
fi
. /etc/os-release 2>/dev/null || true
if [ "${ID:-}" != "ubuntu" ]; then
  echo "Hinweis: Getestet mit Ubuntu 24.04, gefunden: ${PRETTY_NAME:-unbekannt}. Es geht trotzdem weiter."
fi

say "1/6 Pakete installieren (Passwort wird abgefragt)"
sudo apt-get update -qq
sudo apt-get install -y -qq git python3-venv python3-pip openssl ffmpeg libportaudio2 \
  libvulkan1 mesa-vulkan-drivers vulkan-tools curl >/dev/null

say "2/6 Programm holen ($BRANCH)"
if [ -d "$DIR/.git" ]; then
  git -C "$DIR" fetch -q origin "$BRANCH"
  git -C "$DIR" checkout -q -B "$BRANCH" FETCH_HEAD
else
  git clone -q --branch "$BRANCH" "$REPO" "$DIR"
fi

say "3/6 Python-Umgebung"
cd "$DIR/pc"
python3 -m venv .venv
.venv/bin/pip install -q --upgrade pip
.venv/bin/pip install -q -r requirements.txt -r requirements-hausserver.txt

say "4/6 KI-Laufzeit (llama.cpp)"
.venv/bin/python tools/get_llama.py build/llama linux

say "5/6 Dienst einrichten"
sudo tee /etc/systemd/system/protokoll-ki-hausserver.service >/dev/null <<UNIT
[Unit]
Description=Protokoll KI Hausserver
After=network-online.target
Wants=network-online.target

[Service]
User=$USER_NAME
WorkingDirectory=$DIR/pc
Environment=PK_LLAMA_SERVER=$DIR/pc/build/llama/llama-server
Environment=PYTHONUNBUFFERED=1
ExecStart=$DIR/pc/.venv/bin/python -m pkpc.hausserver --port $PORT
Restart=on-failure
RestartSec=10

[Install]
WantedBy=multi-user.target
UNIT
sudo tee /usr/local/bin/protokoll-ki-selbsttest >/dev/null <<CMD
#!/usr/bin/env bash
cd "$DIR/pc" && exec .venv/bin/python -m pkpc.selbsttest --server https://127.0.0.1:$PORT "\$@"
CMD
sudo chmod +x /usr/local/bin/protokoll-ki-selbsttest
if command -v ufw >/dev/null && sudo ufw status | grep -q "Status: active"; then
  sudo ufw allow "$PORT/tcp" >/dev/null && echo "Firewall: Port $PORT im Hausnetz freigegeben."
fi
sudo systemctl daemon-reload
sudo systemctl enable -q protokoll-ki-hausserver
sudo systemctl restart protokoll-ki-hausserver

say "6/6 Prüfen"
RAM_GB=$(awk '/MemTotal/ {printf "%d", $2/1024/1024}' /proc/meminfo)
GPU=$(vulkaninfo --summary 2>/dev/null | awk -F'= ' '/deviceName/ {print $2; exit}')
echo "Arbeitsspeicher: ${RAM_GB} GB · Grafik: ${GPU:-keine gefunden}"
if [ "$RAM_GB" -ge 60 ]; then echo "Modell: groß (Qwen3 30B-A3B, Q8) + Whisper large-v3-turbo"
elif [ "$RAM_GB" -ge 28 ]; then echo "Modell: mittel (Qwen3 30B-A3B, Q4) + Whisper large-v3-turbo"
else echo "Achtung: unter 28 GB Arbeitsspeicher läuft nur das kleinere PC-Modell."; fi
if echo "${GPU:-}" | grep -qiE "gfx115|8060s|8050s"; then
  VRAM=$(vulkaninfo 2>/dev/null | awk '/memoryHeaps\[0\]/{f=1} f && /size/ {print $3; exit}')
  echo "Ryzen AI Max erkannt. Für volles Tempo im BIOS den Grafikspeicher (UMA Frame Buffer / iGPU Memory)"
  echo "auf 64 GB oder mehr stellen. Aktuell gemeldet: ${VRAM:-unbekannt} Byte."
fi
IP=$(hostname -I | awk '{print $1}')
echo
echo "Der Server lädt jetzt einmalig die Modelle (je nach Internet 15 bis 60 Minuten)."
echo "Fortschritt ansehen:   journalctl -u protokoll-ki-hausserver -f"
echo "Verwaltungsseite:      https://$IP:$PORT/admin?t=<Schlüssel>   (Schlüssel steht im Fortschritt oben)"
echo
echo "Selbsttest (ohne Handy, wartet automatisch, bis die Modelle geladen sind):"
echo "    protokoll-ki-selbsttest"
echo "Ergebnis danach im Ordner ~/Protokoll-KI-Selbsttest (bericht.html an David schicken)."
