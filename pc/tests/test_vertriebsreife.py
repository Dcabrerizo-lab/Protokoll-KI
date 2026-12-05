"""Vertriebsreife-Prüfung (docs/vertriebsreife.md): Randfälle, die sonst kein Test abdeckt."""
import re
from pathlib import Path

from pkpc.export import sanitize_file_name

ROOT = Path(__file__).resolve().parents[2]
UI = ROOT / "pc" / "pkpc" / "ui" / "index.html"
LIZENZEN = ROOT / "app" / "src" / "main" / "assets" / "legal" / "lizenzen.md"


def test_dateinamen_windows_tauglich():
    assert sanitize_file_name("Teamsitzung 14:30 Übergabe") == "Teamsitzung 14_30 Übergabe"
    assert sanitize_file_name("CON") == "CON_"
    assert sanitize_file_name("com1.txt") == "com1.txt_"
    assert sanitize_file_name("Konferenz") == "Konferenz"
    assert sanitize_file_name("Ende...") == "Ende"
    assert sanitize_file_name("Fall 😀 Müller/Schmidt") == "Fall 😀 Müller_Schmidt"
    long = sanitize_file_name("Ä" * 200)
    assert len(long) == 80 and not long.endswith(" ")
    assert sanitize_file_name("  ///  ") == "Protokoll"


def test_serverfehler_werden_verstaendlich_angezeigt():
    """Englische Kurzmeldungen des Servers („not found“ …) und ein beendetes Programm erscheinen verständlich."""
    html = UI.read_text("utf-8")
    api = html[html.index("async function api("):]
    api = api[:api.index("\n}\n")]
    assert "catch" in api, "Verbindungsfehler (Programm beendet) muss abgefangen werden"
    errors = html[html.index("const SERVER_ERRORS"):]
    errors = errors[:errors.index("};")]
    for raw in ("not found", "forbidden", "no audio"):
        assert re.search(r'"%s"\s*:' % raw, errors), raw


def test_lizenzliste_nennt_alle_modelle_und_bibliotheken():
    """Jede heruntergeladene Modelldatei und jede Laufzeit-Bibliothek steht in den Lizenzhinweisen."""
    from pkpc import catalog
    text = LIZENZEN.read_text("utf-8").lower()
    needed = {
        catalog.EMBEDDING: "3d-speaker",
        catalog.ENHANCER: "dpdfnet",
        catalog.SILERO_VAD: "silero",
        "parakeet": "parakeet",
        "segmentation": "pyannote",
        "wespeaker": "wespeaker",
        "whisper": "whisper",
        "qwen": "qwen",
    }
    for model, name in needed.items():
        assert name in text, f"{model}: „{name}“ fehlt in lizenzen.md"
    req = (ROOT / "pc" / "requirements.txt").read_text("utf-8") + \
        (ROOT / "pc" / "requirements-hausserver.txt").read_text("utf-8")
    nur_bau = {"pyinstaller", "pillow", "pytest", "tzdata"}
    for line in req.splitlines():
        m = re.match(r"\s*([A-Za-z][\w.-]*)", line)
        if not m or line.lstrip().startswith("#"):
            continue
        pkg = m.group(1).lower()
        if pkg in nur_bau:
            continue
        alias = {"av": "pyav", "sherpa-onnx": "sherpa-onnx", "onnxruntime": "onnx runtime"}.get(pkg, pkg)
        assert alias in text, f"Bibliothek {pkg} fehlt in lizenzen.md"


def test_datum_im_format_der_oberflaechensprache():
    html = UI.read_text(encoding="utf-8")
    # Kein fest verdrahtetes deutsches Datumsformat mehr; loc() richtet sich nach uiLang
    assert '"de-DE"' in html.split("function loc()")[1].split("\n")[0]
    assert html.count('"de-DE"') == 1
    assert "toLocaleDateString(loc()" in html
