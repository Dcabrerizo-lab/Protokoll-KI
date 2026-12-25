"""Gleicht die Prüfsummen-Tabellen gegen die echten Downloads ab (Fable-Kurzprüfung 20.12., K9).

Ein falscher SHA-256-Wert würde den Download dieses Modells bei allen Kunden dauerhaft sperren (jede Datei gilt dann
als beschädigt), und das ließe sich nur mit einem App-Update beheben. Deshalb prüft dieser Abgleich vor jeder
Auslieferung, ohne die Dateien zu laden:

- Hugging Face: für genau die festen Stände (Commit), von denen die Apps laden, liefert der Kopf einer Anfrage
  „X-Linked-Etag“ (= SHA-256 der Datei) und „X-Linked-Size“.
- GitHub-Releases (sherpa-onnx, eigener Spiegel models-v1): das Feld „digest“ jedes Release-Anhangs.
- Handy (ModelCatalog.kt) und iPhone (Models.swift) nutzen dieselben festen Stände wie der PC (catalog.py).

Archive (.tar.bz2) werden nicht verglichen: die entpackten Dateien werden auf dem Gerät einzeln geprüft.
Aufruf (CI, braucht Netz und GH_TOKEN): python scripts/pruefsummen_abgleich.py
"""
from __future__ import annotations

import json
import os
import re
import sys
import time
import urllib.error
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "pc"))

from pkpc import catalog, hausserver  # noqa: E402

HF_RE = re.compile(r"https://huggingface\.co/([\w.-]+/[\w.-]+)/resolve/([0-9a-f]{40})/(.+)$")
GH_RE = re.compile(r"https://github\.com/([\w.-]+/[\w.-]+)/releases/download/([^/]+)/(.+)$")
PIN_RE = re.compile(r"([\w.-]+/[\w.-]+-GGUF)/resolve/([0-9a-f]{40}|main)")


def _req(url: str, method: str = "GET", token: str | None = None):
    req = urllib.request.Request(url, method=method, headers={"User-Agent": "ProtokollKI-CI"})
    if token:
        req.add_header("Authorization", f"Bearer {token}")
        req.add_header("Accept", "application/vnd.github+json")
    for attempt in range(5):
        try:
            return urllib.request.urlopen(req, timeout=60)
        except urllib.error.HTTPError as e:
            if e.code in (429, 500, 502, 503, 504) and attempt < 4:
                time.sleep(5 * (attempt + 1))
                continue
            raise
        except OSError:
            if attempt == 4:
                raise
            time.sleep(5 * (attempt + 1))


class _NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *a, **k):     # Kopf der ersten Antwort lesen (X-Linked-*), nicht dem CDN folgen
        return None


def hf_head(url: str) -> tuple[str, int]:
    opener = urllib.request.build_opener(_NoRedirect)
    req = urllib.request.Request(url, method="HEAD", headers={"User-Agent": "ProtokollKI-CI"})
    for attempt in range(5):
        try:
            r = opener.open(req, timeout=60)
            h = r.headers
            break
        except urllib.error.HTTPError as e:
            if e.code in (301, 302, 303, 307, 308):
                h = e.headers
                break
            if e.code in (429, 500, 502, 503, 504) and attempt < 4:
                time.sleep(5 * (attempt + 1))
                continue
            raise
    sha = (h.get("X-Linked-Etag") or h.get("ETag") or "").strip('"').strip()
    size = int(h.get("X-Linked-Size") or h.get("Content-Length") or -1)
    return sha, size


_releases: dict[tuple[str, str], dict[str, tuple[str, int]]] = {}


def gh_asset(repo: str, tag: str, name: str, token: str | None) -> tuple[str, int] | None:
    key = (repo, tag)
    if key not in _releases:
        r = _req(f"https://api.github.com/repos/{repo}/releases/tags/{tag}", token=token)
        data = json.loads(r.read())
        _releases[key] = {a["name"]: ((a.get("digest") or "").removeprefix("sha256:"), int(a["size"]))
                          for a in data.get("assets", [])}
    return _releases[key].get(name)


def main() -> int:
    token = os.environ.get("GH_TOKEN") or os.environ.get("GITHUB_TOKEN")
    problems: list[str] = []
    checked = 0

    # 1) Handy und iPhone laden von denselben festen Ständen wie der PC
    pc_src = (ROOT / "pc/pkpc/catalog.py").read_text("utf-8")
    pc_pins = set(PIN_RE.findall(pc_src))
    for label, rel in (("Handy", "app/src/main/java/de/protokollki/engine/ModelCatalog.kt"),
                       ("iPhone", "ios/App/Sources/Engine/Models.swift")):
        for pin in set(PIN_RE.findall((ROOT / rel).read_text("utf-8"))):
            if pin not in pc_pins:
                problems.append(f"{label}: Stand {pin[0]}@{pin[1]} fehlt am PC (anderer Commit als die Prüfsumme?)")

    # 2) jede Einzeldatei aller Pakete gegen die Quelle
    files = [f for s in [*catalog.SETS, *catalog.EXTRAS, *hausserver.SERVER_SETS] for f in s.all_files()]
    seen: set[str] = set()
    for f in files:
        want = catalog.SHA256.get(f.name)
        for url in f.urls:
            if url in seen or url.endswith(".tar.bz2"):
                continue
            seen.add(url)
            try:
                if m := HF_RE.match(url):
                    sha, size = hf_head(url)
                elif m := GH_RE.match(url):
                    got = gh_asset(m.group(1), m.group(2), m.group(3), token)
                    if got is None:
                        problems.append(f"{f.name}: Anhang fehlt im Release ({url})")
                        continue
                    sha, size = got
                else:
                    problems.append(f"{f.name}: unbekannte Quelle {url}")
                    continue
            except Exception as e:  # noqa: BLE001
                problems.append(f"{f.name}: nicht abrufbar ({url}): {e!r}")
                continue
            checked += 1
            ok_sha = bool(want) and sha == want
            ok_size = size < 0 or f.size <= 0 or abs(size - f.size) <= max(1024, f.size // 50)
            print(f"{'OK ' if ok_sha else 'FEHLER'} {f.name} sha={sha[:12]}… size={size} ({url})")
            if not want:
                problems.append(f"{f.name}: keine Prüfsumme in der Tabelle")
            elif not sha:
                problems.append(f"{f.name}: Quelle nennt keine Prüfsumme ({url})")
            elif sha != want:
                problems.append(f"{f.name}: Prüfsumme weicht ab – Tabelle {want}, Quelle {sha} ({url})")
            if not ok_size:     # Größe dient nur der Fortschrittsanzeige am PC: Hinweis, kein Fehler
                print(f"HINWEIS {f.name}: Größe im Katalog {f.size}, Quelle {size}")

    print(f"\n{checked} Quellen geprüft.")
    if problems:
        print("\nPROBLEME:")
        for p in problems:
            print(" -", p)
        return 1
    print("Alle Prüfsummen stimmen mit den Quellen überein.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
