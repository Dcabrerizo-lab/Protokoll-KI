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
# Feste Stände (Commit) der Hugging-Face-Ablagen, passend zu SHA256
HF_QWEN3_8B = f"{HF}/Qwen/Qwen3-8B-GGUF/resolve/7c41481f57cb95916b40956ab2f0b139b296d974"
HF_QWEN3_4B = f"{HF}/unsloth/Qwen3-4B-Instruct-2507-GGUF/resolve/a06e946bb6b655725eafa393f4a9745d460374c9"
HF_QWEN25_15B = f"{HF}/Qwen/Qwen2.5-1.5B-Instruct-GGUF/resolve/91cad51170dc346986eccefdc2dd33a9da36ead9"
HF_QWEN3_30B = f"{HF}/unsloth/Qwen3-30B-A3B-Instruct-2507-GGUF/resolve/eea7b2be5805a5f151f8847ede8e5f9a9284bf77"
HF_QWEN35_4B = f"{HF}/unsloth/Qwen3.5-4B-GGUF/resolve/e87f176479d0855a907a41277aca2f8ee7a09523"
HF_QWEN35_9B = f"{HF}/unsloth/Qwen3.5-9B-GGUF/resolve/3885219b6810b007914f3a7950a8d1b469d598a5"
HF_QWEN36_35B = f"{HF}/unsloth/Qwen3.6-35B-A3B-GGUF/resolve/a483e9e6cbd595906af30beda3187c2663a1118c"

# Meldung, wenn eine Datei auch beim zweiten Laden nicht zur Prüfsumme passt (M5)
CORRUPT = ("Eine heruntergeladene KI-Datei war beschädigt und wurde gelöscht. Bitte erneut starten, am besten mit "
           "stabiler Internetverbindung. Bereits geladene Teile bleiben erhalten.")
FAILED = ("Download fehlgeschlagen. Bitte Internetverbindung prüfen und erneut versuchen. Bereits geladene Teile "
          "bleiben erhalten.")


class CorruptDownload(RuntimeError):
    """Prüfsumme passt auch nach erneutem Laden nicht."""


class _ChecksumMismatch(RuntimeError):
    """Entpackte Datei aus einem Archiv passt nicht zur Prüfsumme (Archiv wird verworfen und neu geladen)."""

# fp32-Segmentierung + CAM++ (wie die App): int8 versagte bei Hall/Fernmikrofon, siehe scripts/bench
# SHA-256 der Modelldateien (gleich im Spiegel und in den sherpa-Archiven; Quelle: GitHub-Release models-v1).
# Abgebrochener oder veränderter Download fällt sofort auf statt erst beim Laden mit unklarer Meldung (P2026-12-38).
# Gleiche Werte in ModelCatalog.kt und Models.swift (Tests: test_p38_*, test_p60_*). M5 (P2026-12-60): auch die großen
# Sprachmodelle (GGUF) und die Stimmen-Modelle; Quelle: Workflow models-pruefsummen.yml (Hugging Face „X-Linked-Etag“,
# sherpa-onnx „digest“). Hugging-Face-Adressen sind auf einen festen Stand gebunden (HF_* unten), damit eine spätere
# Änderung der Datei dort die Prüfsumme nicht bricht.
SHA256 = {
    "3dspeaker_speech_campplus_sv_en_voxceleb_16k.onnx": "98daf9bcf1c8abf3db374fec4c27a5eda7c58705bb3f180d057b085a72a88bb5",
    "wespeaker_en_voxceleb_resnet34_LM.onnx": "ce2c5db3fb2c438f1d58de35577c951bc27ea0d41ef74968de4a480a1a59e39b",
    "dpdfnet_baseline.onnx": "debaf0e8893479fca91b8b4c1eae8db195aa8980ccc9012f5809fde2b738151a",
    "silero_vad.onnx": "9e2449e1087496d8d4caba907f23e0bd3f78d91fa552479bb9c23ac09cbb1fd6",
    "Qwen3-8B-Q4_K_M.gguf": "d98cdcbd03e17ce47681435b5150e34c1417f50b5c0019dd560e4882c5745785",
    "Qwen3-4B-Instruct-2507-Q4_0.gguf": "e0ba675d86ab277c61701c6793659b2ae801d95e3be791464c321e6fbf613be2",
    "Qwen3-4B-Instruct-2507-Q4_K_M.gguf": "3605803b982cb64aead44f6c1b2ae36e3acdb41d8e46c8a94c6533bc4c67e597",
    "Qwen3-4B-Instruct-2507-Q3_K_M.gguf": "9c6e0763577125a994a9bea0bbd7a737ac4498b8a6a4e0f788727553af1806c9",
    "qwen2.5-1.5b-instruct-q4_k_m.gguf": "6a1a2eb6d15622bf3c96857206351ba97e1af16c30d7a74ee38970e434e9407e",
    "Qwen3-30B-A3B-Instruct-2507-Q8_0.gguf": "47514861adaa7ae7f32818fe54595c7cbed2753417ba78df53054fcf7b9dcd88",
    "Qwen3-30B-A3B-Instruct-2507-Q4_K_M.gguf": "6c997b8af17debdfb01d890214400ccbab00db6acc0ba8da5de1cc906c4774d0",
    "Qwen3-30B-A3B-Instruct-2507-UD-Q3_K_XL.gguf": "36c21449a36760933709aa8fe6ffafe946961a6dc9174b6ad10ba6000e649121",
    "Qwen3.5-4B-Q4_K_M.gguf": "00fe7986ff5f6b463e62455821146049db6f9313603938a70800d1fb69ef11a4",
    "Qwen3.5-9B-Q4_K_M.gguf": "03b74727a860a56338e042c4420bb3f04b2fec5734175f4cb9fa853daf52b7e8",
    "Qwen3.6-35B-A3B-UD-IQ3_S.gguf": "66a3ca888ce13482b40c333db2432c0ebde3a7b13754fc29f0c6f5e89703ec66",
    "base-decoder.int8.onnx": "9759d217388a01b3a4c7c15533201067b48ae819c4daafc8624e64b9409dc02d",
    "base-encoder.int8.onnx": "0b8fb1304b6109976038efff5ace81720e00386f3ff6b54ee8c75291ca0a1e11",
    "base-tokens.txt": "b34b360dbb493e781e479794586d661700670d65564001f23024971d1f2fa126",
    "parakeet-decoder.int8.onnx": "0222a86147299d4dee90edf95b6d13827edb42ad8b7c9cf0b2582f030937c0b5",
    "parakeet-encoder.int8.onnx": "1afbe69c1ffdabee94755f42e4daf1d93549131a3da11356bda84fcef0f2c479",
    "parakeet-joiner.int8.onnx": "cbd02f3696e9944970111fb439d9c3fd365a80374565f13f2b9c7007d253fc98",
    "parakeet-tokens.txt": "d58544679ea4bc6ac563d1f545eb7d474bd6cfa467f0a6e2c1dc1c7d37e3c35d",
    "pyannote-segmentation-3-0.int8.onnx": "d582f4b4c6b48205de7e0643c57df0df5615a3c176189be3fc461e9d18827b5d",
    "pyannote-segmentation-3-0.onnx": "220ad67ca923bef2fa91f2390c786097bf305bceb5e261d4af67b38e938e1079",
    "small-decoder.int8.onnx": "acad50b5c782696e91b55914cc5ab4f756f1532f76e22aa6fc615f39fb69a8ee",
    "small-encoder.int8.onnx": "4cbe7b22fa9026b843b60a68640c747de05bafb1a11b57edc0e66c232d9f33a9",
    "small-tokens.txt": "b34b360dbb493e781e479794586d661700670d65564001f23024971d1f2fa126",
    "turbo-decoder.int8.onnx": "20accd02388482eb3a46bd615631adfdc85e1eb2c7db9ea3f02a40ffe6b81547",
    "turbo-encoder.int8.onnx": "b02dcdf54f348741e93fe732b67d933c8dcb6735655f710640143081db38878b",
    "turbo-tokens.txt": "b34b360dbb493e781e479794586d661700670d65564001f23024971d1f2fa126",
}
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
    # L6 (Laienprüfung 13.12.): gleiche Paketnamen wie Handy und iPhone (Ultra/Premium/Standard)
    ModelSet("ultra", "Ultra",
             "Ausführlichste Protokolle. Für PCs mit eigener Grafikkarte (ab 8 GB Grafikspeicher).", 13.0, "parakeet",
             ModelFile("Qwen3-8B-Q4_K_M.gguf",
                       [f"{HF_QWEN3_8B}/Qwen3-8B-Q4_K_M.gguf"], 5_027_783_488),
             16384, no_think=True),
    ModelSet("premium", "Premium",
             "Schnell und sehr genau. Für PCs ab 8 GB Arbeitsspeicher.", 6.5, "parakeet",
             ModelFile("Qwen3-4B-Instruct-2507-Q4_K_M.gguf",
                       [f"{HF_QWEN3_4B}/Qwen3-4B-Instruct-2507-Q4_K_M.gguf"],
                       2_497_281_120), 16384),
    ModelSet("standard", "Standard",
             "Gute Protokolle, braucht weniger Speicher. Für ältere PCs.", 0.0, "parakeet",
             # Apache-2.0; ersetzt Qwen2.5 3B (Qwen Research License, nicht kommerziell nutzbar)
             ModelFile("Qwen3-4B-Instruct-2507-Q3_K_M.gguf",
                       [f"{HF_QWEN3_4B}/Qwen3-4B-Instruct-2507-Q3_K_M.gguf"],
                       2_075_618_400), 8192),
    # Nur für automatische Tests (klein und schnell)
    ModelSet("kompakt", "Kompakt (Test)", "Nur für automatische Tests.", -1.0, "parakeet",
             ModelFile("qwen2.5-1.5b-instruct-q4_k_m.gguf",
                       [f"{HF_QWEN25_15B}/qwen2.5-1.5b-instruct-q4_k_m.gguf"],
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

def sha256_ok(name: str, p: Path) -> bool:
    """True, wenn keine Prüfsumme bekannt ist oder sie stimmt."""
    want = SHA256.get(name)
    if not want:
        return True
    h = hashlib.sha256()
    with open(p, "rb") as f:
        for b in iter(lambda: f.read(1 << 20), b""):
            h.update(b)
    return h.hexdigest() == want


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
        self._part = "Download"               # „Teil 2 von 5“ für die Statuszeile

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
                    if sha256_ok(f.name, path(f.name)):
                        self.done_bytes += f.size
                        continue
                    path(f.name).unlink(missing_ok=True)
                self._part = f"Teil {i + 1} von {len(files)}"     # Laien-Sprache statt Dateinamen
                self.status = f"Lade {self._part} …"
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
        except CorruptDownload as e:
            print(f"Download: {e}", flush=True)
            self.error = CORRUPT
        except Exception as e:  # noqa: BLE001
            print(f"Download fehlgeschlagen: {e!r}", flush=True)   # Technik nur ins Protokoll, nicht in die Anzeige
            self.error = FAILED
        finally:
            self.running = False

    def _fetch(self, f: ModelFile) -> None:
        """Lädt f von der ersten erreichbaren Quelle. Passt die Prüfsumme nicht (abgebrochen, verändert), wird die
        Datei verworfen und von derselben Quelle einmal ganz neu geladen, danach die nächste Quelle versucht (M5).
        K7 (Fable 20.12.): geprüft wird die „.part“-Datei, erst danach bekommt sie ihren endgültigen Namen. Wird das
        Programm während der Prüfung beendet, gilt keine ungeprüfte Datei als installiert."""
        last_err: Exception | None = None
        base_done = self.done_bytes
        target = path(f.name)
        for url in f.urls:
            for _attempt in range(2):
                self.done_bytes = base_done
                try:
                    if url.endswith(".tar.bz2"):
                        self._fetch_archive(url, f)       # prüft jede entpackte Datei vor dem Umbenennen
                        if self.cancel or target.exists():
                            return
                        raise RuntimeError(f"{f.name} fehlt im Archiv")
                    part = target.with_suffix(target.suffix + ".part")
                    self._download(url, part)
                    if self.cancel:
                        return                            # .part bleibt zum Fortsetzen liegen
                    self.status = f"Prüfe {self._part} …"
                    if sha256_ok(f.name, part):
                        os.replace(part, target)
                        return
                    part.unlink(missing_ok=True)
                    last_err = CorruptDownload(f"{f.name}: Prüfsumme stimmt nicht ({url})")
                except _ChecksumMismatch as e:
                    last_err = CorruptDownload(f"{f.name}: Prüfsumme stimmt nicht ({url}): {e}")
                except Exception as e:  # noqa: BLE001
                    last_err = e
                    if self.cancel:
                        return
                    break                      # Netzfehler: nächste Quelle (Wiederholungen macht _download)
        raise last_err or RuntimeError("keine Quelle")

    def _open(self, url: str, offset: int = 0):
        req = urllib.request.Request(url, headers={"User-Agent": "ProtokollKI-PC"})
        if offset:
            req.add_header("Range", f"bytes={offset}-")
        return urllib.request.urlopen(req, timeout=60)

    def _fetch_direct(self, url: str, target: Path) -> None:
        """Lädt url nach target (über „.part“, fortsetzbar)."""
        part = target.with_suffix(target.suffix + ".part")
        self._download(url, part)
        if not self.cancel:
            os.replace(part, target)

    def _download(self, url: str, part: Path) -> None:
        """Lädt url in die Datei part (setzt einen vorhandenen Teil fort). Benennt nichts um."""
        offset = part.stat().st_size if part.exists() else 0
        for attempt in range(6):
            try:
                with self._open(url, offset) as r:
                    if offset and r.status != 206:
                        offset = 0
                    mode = "ab" if offset else "wb"
                    self.done_bytes += offset
                    length = int(r.headers.get("Content-Length") or -1)
                    got = 0
                    with open(part, mode) as out:
                        while True:
                            if self.cancel:
                                return
                            buf = r.read(1 << 20)
                            if not buf:
                                break
                            out.write(buf)
                            got += len(buf)
                            self.done_bytes += len(buf)
                    # Verbindung ohne Fehlermeldung vorzeitig beendet: fortsetzen statt Rest als fertig werten
                    if length >= 0 and got < length:
                        raise OSError(f"Download unvollständig ({got} von {length} Byte)")
                break
            except Exception:
                if attempt == 5 or self.cancel:
                    raise
                time.sleep(3 * (attempt + 1))
                offset = part.stat().st_size if part.exists() else 0
        if self.cancel:
            return
        if part.stat().st_size < 1000:
            part.unlink(missing_ok=True)
            raise RuntimeError(f"{part.name} ist leer")

    def _fetch_archive(self, url: str, f: ModelFile) -> None:
        tmp = models_dir() / ("_" + hashlib.md5(url.encode()).hexdigest() + ".tar.bz2")
        if not tmp.exists():
            self._fetch_direct(url, tmp)
        if self.cancel:
            return
        self.status = f"Entpacke {self._part} …"
        bad: list[str] = []
        try:
            with tarfile.open(tmp, "r:bz2") as tar:
                wanted = {m.name: m for m in tar.getmembers()}
                # alle Dateien dieses Archivs übernehmen, die zu einem Paket gehören
                for s in [*SETS, *EXTRAS]:
                    for mf in s.all_files():
                        if mf.archive_member in wanted and not path(mf.name).exists():
                            src = tar.extractfile(wanted[mf.archive_member])
                            if src:
                                part = path(mf.name).with_suffix(".tmp")
                                with open(part, "wb") as out:
                                    shutil.copyfileobj(src, out)
                                # K7: erst prüfen, dann umbenennen
                                if sha256_ok(mf.name, part):
                                    os.replace(part, path(mf.name))
                                else:
                                    part.unlink(missing_ok=True)
                                    bad.append(mf.name)
        except Exception:
            # K8 (Fable 20.12.): ein beschädigtes Archiv nicht liegen lassen, sonst würde es bei jedem neuen Versuch
            # wiederverwendet und der Weg über das Archiv bliebe gesperrt, bis jemand die Datei von Hand löscht.
            tmp.unlink(missing_ok=True)
            raise
        tmp.unlink(missing_ok=True)
        if bad:
            raise _ChecksumMismatch(", ".join(bad))
