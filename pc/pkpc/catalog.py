"""KI-Modelle für den PC: gleiche Modelle wie die App, Auswahl nach Arbeitsspeicher."""
from __future__ import annotations

import hashlib
import os
import shutil
import tarfile
import threading
import time
import urllib.request
from dataclasses import dataclass, field
from pathlib import Path
from typing import Callable

from .paths import models_dir

GH = "https://github.com/k2-fsa/sherpa-onnx/releases/download"
HF = "https://huggingface.co"
MIRROR = "https://github.com/Dcabrerizo-lab/Protokoll-KI/releases/download/models-v1"

# fp32-Segmentierung + CAM++ (wie die App): int8 versagte bei Hall/Fernmikrofon, siehe scripts/bench
SEGMENTATION = "pyannote-segmentation-3-0.onnx"
EMBEDDING = "3dspeaker_speech_campplus_sv_en_voxceleb_16k.onnx"
CLUSTER_THRESHOLD = 0.6
# Versatz der Segmentierungsfenster (sherpa-Standard 0,1); 0,2 halbiert die Rechenarbeit bei gleicher Güte
SEGMENTATION_SHIFT = 0.2
# Sprachverbesserung bei Lärm (enhance.py, wie SpeechEnhancer.kt): DPDFNet-Grundmodell, Apache-2.0, 8,8 MB.
# Optional: bestehende Installationen gelten ohne die Datei weiter als vollständig (dann ohne Entrauschen).
ENHANCER = "dpdfnet_baseline.onnx"


@dataclass
class ModelFile:
    name: str                       # Zieldatei unter models/
    urls: list[str]                 # werden der Reihe nach versucht
    size: int
    archive_member: str | None = None   # bei .tar.bz2: Pfad im Archiv
    optional: bool = False              # wird mitgeladen, zählt aber nicht für „vollständig installiert“


@dataclass
class ModelSet:
    id: str
    label: str
    description: str
    min_ram_gb: float
    whisper: str                    # Präfix: turbo, small, base
    llm: ModelFile
    context: int
    no_think: bool = False
    files: list[ModelFile] = field(default_factory=list)

    @property
    def download_bytes(self) -> int:
        return sum(f.size for f in self.all_files())

    def all_files(self) -> list[ModelFile]:
        return common_files() + whisper_files(self.whisper) + [self.llm]


def common_files() -> list[ModelFile]:
    return [
        ModelFile(SEGMENTATION, [f"{MIRROR}/{SEGMENTATION}",
                                 f"{GH}/speaker-segmentation-models/sherpa-onnx-pyannote-segmentation-3-0.tar.bz2"],
                  5_992_913, "sherpa-onnx-pyannote-segmentation-3-0/model.onnx"),
        ModelFile(EMBEDDING, [f"{GH}/speaker-recongition-models/{EMBEDDING}"], 29_596_979),
        ModelFile(ENHANCER, [f"{GH}/speech-enhancement-models/{ENHANCER}"], 8_791_035, optional=True),
    ]


_WHISPER_SIZES = {"turbo": (674_000_000, 361_000_000), "small": (112_000_000, 262_000_000),
                  "base": (29_000_000, 130_000_000)}


PARAKEET_ARCHIVE = "sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8"
_PARAKEET_SIZES = {"encoder.int8.onnx": 652_000_000, "decoder.int8.onnx": 11_800_000,
                   "joiner.int8.onnx": 6_400_000, "tokens.txt": 94_000}


def whisper_files(prefix: str) -> list[ModelFile]:
    """Dateien der Spracherkennung (Name historisch: Whisper-Präfix oder "parakeet")."""
    if prefix == "parakeet":
        arch = f"{GH}/asr-models/{PARAKEET_ARCHIVE}.tar.bz2"
        return [ModelFile(f"parakeet-{part}", [f"{MIRROR}/parakeet-{part}", arch], size,
                          f"{PARAKEET_ARCHIVE}/{part}") for part, size in _PARAKEET_SIZES.items()]
    enc, dec = _WHISPER_SIZES[prefix]
    arch = f"{GH}/asr-models/sherpa-onnx-whisper-{prefix}.tar.bz2"
    out = []
    for part, size in (("encoder.int8.onnx", enc), ("decoder.int8.onnx", dec), ("tokens.txt", 800_000)):
        name = f"{prefix}-{part}"
        out.append(ModelFile(name, [f"{MIRROR}/{name}", arch], size,
                             f"sherpa-onnx-whisper-{prefix}/{name}"))
    return out


SETS = [
    ModelSet("ultra", "Höchste Qualität",
             "Parakeet-Spracherkennung und Qwen3 8B. Für PCs mit eigener Grafikkarte (ab 8 GB).", 13.0, "parakeet",
             ModelFile("Qwen3-8B-Q4_K_M.gguf",
                       [f"{HF}/Qwen/Qwen3-8B-GGUF/resolve/main/Qwen3-8B-Q4_K_M.gguf"], 5_027_783_488),
             16384, no_think=True),
    ModelSet("premium", "Sehr gute Qualität",
             "Parakeet-Spracherkennung und Qwen3 4B. Schnell und sehr genau, für PCs ab 8 GB Arbeitsspeicher.", 6.5, "parakeet",
             ModelFile("Qwen3-4B-Instruct-2507-Q4_K_M.gguf",
                       [f"{HF}/unsloth/Qwen3-4B-Instruct-2507-GGUF/resolve/main/Qwen3-4B-Instruct-2507-Q4_K_M.gguf"],
                       2_497_280_000), 16384),
    ModelSet("standard", "Gute Qualität",
             "Parakeet-Spracherkennung und Qwen3 4B (kompakter gespeichert). Für ältere PCs.", 0.0, "parakeet",
             # Apache-2.0; ersetzt Qwen2.5 3B (Qwen Research License, nicht kommerziell nutzbar)
             ModelFile("Qwen3-4B-Instruct-2507-Q3_K_M.gguf",
                       [f"{HF}/unsloth/Qwen3-4B-Instruct-2507-GGUF/resolve/main/Qwen3-4B-Instruct-2507-Q3_K_M.gguf"],
                       2_075_618_400), 8192),
    # Nur für automatische Tests (klein und schnell)
    ModelSet("kompakt", "Kompakt (Test)", "Parakeet-Spracherkennung und Qwen2.5 1.5B.", -1.0, "parakeet",
             ModelFile("qwen2.5-1.5b-instruct-q4_k_m.gguf",
                       [f"{HF}/Qwen/Qwen2.5-1.5B-Instruct-GGUF/resolve/main/qwen2.5-1.5b-instruct-q4_k_m.gguf"],
                       1_117_320_736), 8192),
]


def by_id(i: str | None) -> ModelSet | None:
    return next((s for s in SETS if s.id == i), None)


# ------------------------------------------------------------------ Zusatzpakete (optional)

@dataclass
class ExtraPack:
    """Optionales Modellpaket zusätzlich zur gewählten Qualität (gleiche Downloadwege wie die Pakete)."""
    id: str
    label: str
    description: str
    files: list[ModelFile]

    @property
    def download_bytes(self) -> int:
        return sum(f.size for f in self.files)

    def all_files(self) -> list[ModelFile]:
        return list(self.files)


SILERO_VAD = "silero_vad.onnx"

# Zweiter Erkennungsdurchgang für Fachbegriffe (fach_zweitdurchgang.py): Whisper turbo (int8-ONNX aus den
# sherpa-onnx-Releases bzw. unserem Spiegel) und Silero-VAD gegen Halluzinationen bei Stille. Nur PC.
FACH = ExtraPack(
    "fach", "Fachbegriffe genauer",
    "Prüft Sätze mit möglichen Fachbegriffen ein zweites Mal mit einer zweiten Spracherkennung. "
    "Deutlich weniger verhörte Fachbegriffe, die Auswertung dauert dafür länger.",
    whisper_files("turbo") + [ModelFile(SILERO_VAD, [f"{GH}/asr-models/{SILERO_VAD}"], 643_854)])
EXTRAS = [FACH]


def extra_by_id(i: str | None) -> ExtraPack | None:
    return next((x for x in EXTRAS if x.id == i), None)


def total_ram_gb() -> float:
    try:
        import psutil
        return psutil.virtual_memory().total / 1024 ** 3
    except Exception:
        pass
    if os.name == "nt":
        import ctypes

        class MS(ctypes.Structure):
            _fields_ = [("dwLength", ctypes.c_ulong), ("dwMemoryLoad", ctypes.c_ulong),
                        ("ullTotalPhys", ctypes.c_ulonglong), ("ullAvailPhys", ctypes.c_ulonglong),
                        ("ullTotalPageFile", ctypes.c_ulonglong), ("ullAvailPageFile", ctypes.c_ulonglong),
                        ("ullTotalVirtual", ctypes.c_ulonglong), ("ullAvailVirtual", ctypes.c_ulonglong),
                        ("ullAvailExtendedVirtual", ctypes.c_ulonglong)]
        m = MS()
        m.dwLength = ctypes.sizeof(MS)
        ctypes.windll.kernel32.GlobalMemoryStatusEx(ctypes.byref(m))
        return m.ullTotalPhys / 1024 ** 3
    try:
        return os.sysconf("SC_PAGE_SIZE") * os.sysconf("SC_PHYS_PAGES") / 1024 ** 3
    except (ValueError, OSError, AttributeError):
        return 8.0


def recommended() -> ModelSet:
    forced = by_id(os.environ.get("PK_MODEL_SET"))
    if forced:
        return forced
    from . import hardware
    return by_id(hardware.choose_set_id(hardware.info())) or SETS[1]


def path(name: str) -> Path:
    return models_dir() / name


def is_installed(s: "ModelSet | ExtraPack") -> bool:
    return all(path(f.name).exists() and path(f.name).stat().st_size > 0 for f in s.all_files() if not f.optional)


def installed_sets() -> list[ModelSet]:
    return [s for s in SETS if is_installed(s)]


# ------------------------------------------------------------------ Download

class Downloader:
    """Lädt fehlende Dateien eines Pakets (fortsetzbar). Einziger Netzwerkzugriff des Programms."""

    def __init__(self):
        self.lock = threading.Lock()
        self.running = False
        self.cancel = False
        self.done_bytes = 0
        self.total_bytes = 0
        self.status = ""
        self.error: str | None = None
        self.finished_set: str | None = None
        self.pack: str | None = None          # Paket, das gerade lädt (Qualität oder Zusatzpaket)

    def snapshot(self) -> dict:
        with self.lock:
            return {"running": self.running, "done": self.done_bytes, "total": self.total_bytes,
                    "status": self.status, "error": self.error, "finished": self.finished_set,
                    "pack": self.pack}

    def start(self, s: "ModelSet | ExtraPack", on_done: Callable[[], None] | None = None) -> None:
        with self.lock:
            if self.running:
                return
            self.running, self.cancel, self.error, self.finished_set = True, False, None, None
            self.pack = s.id
        threading.Thread(target=self._run, args=(s, on_done), daemon=True).start()

    def _run(self, s: ModelSet, on_done) -> None:
        try:
            files = [f for f in s.all_files() if not path(f.name).exists()]
            self.total_bytes = sum(f.size for f in files)
            self.done_bytes = 0
            for i, f in enumerate(files):
                if path(f.name).exists():      # schon aus einem gemeinsamen Archiv entpackt
                    self.done_bytes += f.size
                    continue
                self.status = f"Lade {f.name} ({i + 1}/{len(files)}) …"
                try:
                    self._fetch(f)
                except Exception:  # noqa: BLE001 – optionale Datei: Paket bleibt nutzbar
                    if not f.optional:
                        raise
                if self.cancel:
                    self.status = "Abgebrochen"
                    return
            self.status = "Fertig"
            self.finished_set = s.id
            if on_done:
                on_done()
        except Exception as e:  # noqa: BLE001
            self.error = (f"Download fehlgeschlagen: {e}. Bitte Internetverbindung prüfen und "
                          "erneut versuchen. Bereits geladene Teile bleiben erhalten.")
        finally:
            self.running = False

    def _fetch(self, f: ModelFile) -> None:
        last_err: Exception | None = None
        base_done = self.done_bytes
        for url in f.urls:
            self.done_bytes = base_done
            try:
                if url.endswith(".tar.bz2"):
                    self._fetch_archive(url, f)
                else:
                    self._fetch_direct(url, path(f.name))
                return
            except Exception as e:  # noqa: BLE001
                last_err = e
                if self.cancel:
                    return
        raise last_err or RuntimeError("keine Quelle")

    def _open(self, url: str, offset: int = 0):
        req = urllib.request.Request(url, headers={"User-Agent": "ProtokollKI-PC"})
        if offset:
            req.add_header("Range", f"bytes={offset}-")
        return urllib.request.urlopen(req, timeout=60)

    def _fetch_direct(self, url: str, target: Path) -> None:
        part = target.with_suffix(target.suffix + ".part")
        offset = part.stat().st_size if part.exists() else 0
        for attempt in range(6):
            try:
                with self._open(url, offset) as r:
                    if offset and r.status != 206:
                        offset = 0
                    mode = "ab" if offset else "wb"
                    self.done_bytes += offset
                    with open(part, mode) as out:
                        while True:
                            if self.cancel:
                                return
                            buf = r.read(1 << 20)
                            if not buf:
                                break
                            out.write(buf)
                            self.done_bytes += len(buf)
                break
            except Exception:
                if attempt == 5 or self.cancel:
                    raise
                time.sleep(3 * (attempt + 1))
                offset = part.stat().st_size if part.exists() else 0
                self.done_bytes -= 0
        if part.stat().st_size < 1000:
            part.unlink(missing_ok=True)
            raise RuntimeError(f"{target.name} ist leer")
        os.replace(part, target)

    def _fetch_archive(self, url: str, f: ModelFile) -> None:
        tmp = models_dir() / ("_" + hashlib.md5(url.encode()).hexdigest() + ".tar.bz2")
        if not tmp.exists():
            self._fetch_direct(url, tmp)
        if self.cancel:
            return
        self.status = f"Entpacke {f.name} …"
        with tarfile.open(tmp, "r:bz2") as tar:
            wanted = {m.name: m for m in tar.getmembers()}
            # alle Dateien dieses Archivs übernehmen, die zu einem Paket gehören
            for s in [*SETS, *EXTRAS]:
                for mf in s.all_files():
                    if mf.archive_member in wanted and not path(mf.name).exists():
                        src = tar.extractfile(wanted[mf.archive_member])
                        if src:
                            with open(path(mf.name).with_suffix(".tmp"), "wb") as out:
                                shutil.copyfileobj(src, out)
                            os.replace(path(mf.name).with_suffix(".tmp"), path(mf.name))
        tmp.unlink(missing_ok=True)
        if not path(f.name).exists():
            raise RuntimeError(f"{f.name} fehlt im Archiv")
