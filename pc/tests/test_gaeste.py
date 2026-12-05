"""Kurzfassung für Gäste in ihrer Sprache (gaeste.py): wortgleich mit der App, Nachfassen, Export, Einstellung."""
import importlib.util
import json
from pathlib import Path

from pkpc import export, gaeste as G, versions as V
from pkpc.model import meeting_from_json, meeting_to_json

ROOT = Path(__file__).resolve().parents[2]
GOLDEN_FILE = ROOT / "app/src/test/resources/gaeste_paritaet.json"
GOLDEN = json.loads(GOLDEN_FILE.read_text("utf-8"))
spec = importlib.util.spec_from_file_location("make_gaeste_golden", ROOT / "pc/tools/make_gaeste_golden.py")
TOOL = importlib.util.module_from_spec(spec)
spec.loader.exec_module(TOOL)


class Answers:
    context_size = 8192

    def __init__(self, *out):
        self.out, self.calls = out, []

    def complete(self, system, user, max_tokens, temperature, grammar, progress):
        self.calls.append(temperature)
        return self.out[min(len(self.calls) - 1, len(self.out) - 1)]


def test_golden_is_current():
    # dieselbe Datei prüft der App-Unit-Test GuestSummaryTest; nach gewollten Änderungen: tools/make_gaeste_golden.py
    assert GOLDEN == json.loads(json.dumps(TOOL.golden(), ensure_ascii=False))


def test_generate_retries_and_keeps_tasks():
    m = meeting_from_json(GOLDEN["meeting"])
    good = Answers(GOLDEN["answers"][0]["raw"])
    v = G.generate(m, "tr", good, "m", GOLDEN["date"])
    assert good.calls == [0.1] and v.kind == "gaeste" and v.text == GOLDEN["answers"][0]["composed"]
    # Deutsch, erfundene Zahl, fehlende Zeilen: einmal nachgefragt, Aufgaben trotzdem vollständig
    bad = Answers(GOLDEN["answers"][1]["raw"])
    w = G.generate(m, "tr", bad, "m", GOLDEN["date"])
    assert bad.calls == [0.1, 0.0] and w.text == GOLDEN["answers"][1]["composed"]
    assert not G.missing(w.text, G.required(m)) and "45" not in w.text and "wurde" not in w.text
    # zweiter Versuch ergänzt nur die fehlenden Zeilen
    mixed = Answers(GOLDEN["answers"][1]["raw"], GOLDEN["answers"][0]["raw"])
    x = G.generate(m, "tr", mixed, "m", GOLDEN["date"]).text
    assert "## Ana noktalar" in x and "## Kararlar" in x and "- Planı as – sorumlu: Yılmaz Bey" in x
    assert G.generate(m, "hu", good, "m", GOLDEN["date"]) is None
    assert G.generate(m.copy(tasks=[]), "tr", Answers("   "), "m", GOLDEN["date"]) is None


def test_versions_request_label_export(tmp_path):
    m = meeting_from_json(GOLDEN["meeting"])
    reqs = V.requests_from_json([{"kind": "gaeste", "lang": "tr"}, {"kind": "gaeste", "lang": "hu"},
                                 {"kind": "gaeste", "lang": "pl"}], "pl")
    assert [r.lang for r in reqs] == ["tr", "pl"]
    v = V.generate(m, reqs[0], Answers(GOLDEN["answers"][0]["raw"]), "m", GOLDEN["date"])
    assert V.label(v) == "Kurzfassung auf Türkisch"
    m2 = m.copy(versions=[v])
    assert meeting_from_json(meeting_to_json(m2)).versions[0].text == v.text
    assert "versions" not in meeting_to_json(m)
    assert G.missing_languages(m2) == [] and G.missing_languages(m) == ["tr"]
    # Hauptdokument (Word/PDF/Text) enthält die Kurzfassung als eigenen Abschnitt
    blocks = export.build_blocks(m2)
    heads = [b.text for b in blocks if b.kind == "heading"]
    assert "Özet · Türkçe" in heads
    assert any(b.kind == "sub" and b.text == "Ana noktalar" for b in blocks)
    assert "Özet · Türkçe" not in [b.text for b in export.build_blocks(m) if b.kind == "heading"]


def test_notice_and_compact_model():
    m = meeting_from_json(GOLDEN["meeting"])
    v = G.generate(m, "tr", Answers(GOLDEN["answers"][0]["raw"]), "m", GOLDEN["date"])
    assert "⚠ Makine çevirisidir" in v.text and "⚠ Maschinell übersetzt – vor Weitergabe bitte prüfen." in v.text
    paras = [b.text for b in export.build_blocks(m.copy(versions=[v])) if b.kind == "para"]
    assert "⚠ Maschinell übersetzt – vor Weitergabe bitte prüfen." in paras
    assert all(w.notice for w in G.WORDS.values())
    assert G.compact_model("qwen2.5-1.5b-instruct-q4_k_m.gguf") and not G.compact_model("Qwen3-4B-Instruct-2507-Q4_0.gguf")
    assert G.accurate("en") and not G.accurate("tr") and not G.accurate("en", compact=True) and not G.auto_allowed("kompakt") and G.auto_allowed("premium")


def test_processor_requests_setting_and_button(tmp_path):
    from pkpc import core
    lib, settings = core.Library(tmp_path), core.SettingsStore(tmp_path)
    proc = core.Processor(lib, settings, tmp_path / "docs")
    from types import SimpleNamespace
    m = meeting_from_json(GOLDEN["meeting"]).copy(status="DONE")
    lib.save(m)
    # Standard an: Türkisch wird nach der Verarbeitung miterstellt, mit „kompakt“ nur auf Knopfdruck
    assert settings.value.guest_summary is True
    proc.model_set = lambda: SimpleNamespace(id="kompakt")
    assert proc.version_requests(m.id) == []
    proc.model_set = lambda: SimpleNamespace(id="standard")
    assert [(r.kind, r.lang) for r in proc.version_requests(m.id)] == [("gaeste", "tr")]
    settings.update(guest_summary=False)
    assert proc.version_requests(m.id) == []
    # Knopf am fertigen Protokoll gilt auch bei ausgeschalteter Einstellung
    queued = []
    proc.enqueue_versions = queued.append
    proc.request_guest_summary(m.id, "tr")
    assert queued == [m.id] and [r.lang for r in proc.version_requests(m.id)] == ["tr"]
    try:
        proc.request_guest_summary(m.id, "hu")
        raise AssertionError("Ungarisch darf nicht angeboten werden")
    except ValueError:
        pass
    # vorhandene Kurzfassung: nichts mehr zu tun; deutsches Protokoll ohne andere Sprache: keine Kurzfassung
    settings.update(guest_summary=True)
    proc.guest_requests.clear()
    v = G.generate(m, "tr", Answers(GOLDEN["answers"][0]["raw"]), "m", GOLDEN["date"])
    lib.update(m.id, lambda x: x.copy(versions=[v]))
    assert proc.version_requests(m.id) == []
    lib.update(m.id, lambda x: x.copy(versions=[], spoken_languages=["de"]))
    assert proc.version_requests(m.id) == []
