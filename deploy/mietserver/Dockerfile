# Protokoll KI Hausserver als Container (Mietserver mit mehreren Mandanten, je Mandant ein Container).
# Bau aus dem Wurzelordner des Repos:  docker build -f deploy/mietserver/Dockerfile -t protokoll-ki-haus .
# Mit Meeting-Bot (Chromium, ca. +500 MB):  --build-arg BOT=1
FROM python:3.12-slim

ARG BOT=0
ENV PYTHONDONTWRITEBYTECODE=1 PYTHONUNBUFFERED=1 \
    PK_DATA_DIR=/data PK_MODELS_DIR=/models PK_WORK_IN_RAM=1

RUN apt-get update && apt-get install -y --no-install-recommends openssl libgomp1 libsndfile1 tini \
    && rm -rf /var/lib/apt/lists/*

WORKDIR /app
COPY pc/requirements.txt pc/requirements-hausserver.txt ./
# Bau- und Desktop-Pakete (pyinstaller, pywebview, sounddevice …) braucht der Server nicht
RUN grep -viE '^(pyinstaller|pillow|pytest|pywebview|sounddevice|soundcard)' requirements.txt > req-server.txt \
    && grep -viE '^playwright' requirements-hausserver.txt >> req-server.txt \
    && pip install --no-cache-dir -r req-server.txt \
    && if [ "$BOT" = "1" ]; then pip install --no-cache-dir "playwright>=1.49" \
         && python -m playwright install --with-deps chromium; fi

COPY pc/pkpc ./pkpc
RUN useradd --uid 10001 --create-home pk && mkdir -p /data && chown pk /data
USER pk
VOLUME ["/data"]
EXPOSE 8443
ENTRYPOINT ["tini", "--"]
CMD ["python", "-m", "pkpc.hausserver", "--port", "8443", "--no-download"]
