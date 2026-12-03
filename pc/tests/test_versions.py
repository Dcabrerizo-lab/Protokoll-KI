"""Weitere Fassungen (versions.py): Prompts je Art, Belegprüfung, Übersetzung, Paket, Export, Hausserver."""
import importlib.util
import json
import re
import threading
import time
import zipfile
from pathlib import Path

import pytest

from pkpc import catalog, core, export, hausclient, hausserver, package, versions as V
from pkpc.model import (Meeting, MeetingVersion, Segment, Speaker, Summary, TaskItem, Topic, meeting_from_json,
                        meeting_to_json)

ROOT = Path(__file__).resolve().parents[2]
GOLDEN_FILE = ROOT / "app/src/test/resources/versionen_paritaet.json"


def _tool():
    spec = importlib.util.spec_from_file_location("make_versions_golden", ROOT / "pc/tools/make_versions_golden.py")
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


TOOL = _tool()


def meeting() -> Meeting:
    return TOOL.meeting()


class FakeLlm:
    """Antwortet je nach Prompt; zählt Aufrufe."""
    context_size = 8192

    def __init__(self, answer=None):
        self.answer = answer
        self.calls: list[tuple[str, str, float]] = []

    def count_tokens(self, text):
        return len(text) // 3 + 1

    def complete(self, system, user, max_tokens, temperature, grammar, progress):
        self.calls.append((system, user, temperature))
        if callable(self.answer):
            return self.answer(system, user)
        if self.answer is not None:
            return self.answer
        return answer_for(system, user)


def translate_answer(user: str) -> str:
    """Übersetzt „Kennung: Text“ zu „Kennung: EN Text“ (Zahlen und Namen bleiben)."""
    body = user.split("Zeilen:\n", 1)[1]
    return "\n".join(f"{ln.split(': ', 1)[0]}: EN {ln.split(': ', 1)[1] if ': ' in ln else ''}"
                     for ln in body.split("\n"))


def answer_for(system: str, user: str) -> str:
    if system == V.TRANSLATE_SYSTEM:
        return translate_answer(user)
    if "Ergebnisprotokoll als JSON" in user:
        return json.dumps({"zusammenfassung": "Es ging um den Dienstplan.",
                           "themen": [{"titel": "Dienstplan", "punkte": ["Dienstplan Februar bis 20. Januar. [1]"]}],
                           "beschluesse": ["Die Tour Nord wird geteilt. [2]"], "offene_punkte": [],
                           "aufgaben": [{"aufgabe": "Dienstplan erstellen [1]", "verantwortlich": "Clara",
                                         "frist": "offen"}],
                           "erledigte_aufgaben": [], "sensible_daten": []})
    if "Prüfe jeden Punkt" in user:
        return json.dumps({"aufgaben": [{"nr": 1, "belegt": True}], "beschluesse": [{"nr": 1, "belegt": True}]})
    return "Der Dienstplan für Februar kommt bis 20. Januar. Die Tour Nord wird geteilt."


# ------------------------------------------------------------------ Golden-Datei (wortgleich mit der App)

def test_golden_is_current():
    # dieselbe Datei prüft der App-Unit-Test VersionsTest; nach gewollten Änderungen: tools/make_versions_golden.py
    assert json.loads(GOLDEN_FILE.read_text("utf-8")) == json.loads(json.dumps(TOOL.golden(), ensure_ascii=False))


# ------------------------------------------------------------------ Prompts je Art

def test_prompts_per_kind():
    m = meeting()
    for kind in ("rolle", "kurzfassung", "email", "aktenvermerk", "leichte_sprache"):
        role = "Leitung" if kind == "rolle" else ""
        system, user = V.build_prompt(m, kind, role, "de", TOOL.DATE, 8192)
        assert system == V.SYSTEM
        instr = V.PROMPTS[kind] % role if kind == "rolle" else V.PROMPTS[kind]
        assert instr in user and user.endswith(V.GROUND_RULE)
        assert user.startswith("Besprechung: Fallbesprechung Wohngruppe Nord\nDatum: Montag, 23.11.2026")
        assert "[2] Anna Becker: Herr Brandt stellt den Antrag" in user          # Transkript mit Belegnummern
        assert "- Die Tour Nord wird ab März geteilt. [5]" in user                 # Protokoll mit Belegen
        assert "Schreibe den Text auf Deutsch." in user
    _, user = V.build_prompt(m, "rolle", "Leitung", "de", TOOL.DATE, 8192)
    assert V.ROLE_HINTS["leitung"] in user and V.EXTERNAL_RULE not in user
    _, user = V.build_prompt(m, "email", "", "en", TOOL.DATE, 8192)
    assert "Schreibe den Text auf Englisch." in user
    # gleicher Anfang (Material) für alle internen Fassungen: Prompt-Cache auf dem Handy
    a = V.build_prompt(m, "kurzfassung", "", "de", TOOL.DATE, 8192)[1]
    b = V.build_prompt(m, "email", "", "de", TOOL.DATE, 8192)[1]
    assert a.split("\n\nFasse")[0] == b.split("\n\nSchreibe einen E-Mail")[0]


def test_external_audience_gets_no_client_data():
    m = meeting()
    _, user = V.build_prompt(m, "rolle", "Kostenträger", "de", TOOL.DATE, 8192)
    assert V.EXTERNAL_RULE in user and "Kaiser" not in user and "Frau [anonym]" in user
    # Angehörige der genannten Person: ihr Name bleibt, andere sensible Begriffe nicht
    _, user = V.build_prompt(m, "rolle", "Angehörige von Frau Kaiser", "de", TOOL.DATE, 8192)
    assert "Frau Kaiser" in user and V.EXTERNAL_RULE in user
    # auch wenn das Modell den Namen trotzdem schreibt: Satz fliegt raus
    llm = FakeLlm("Der Antrag wird bis Freitag gestellt. Frau Kaiser bekommt zwei Stunden mehr. "
                  "Die Tour Nord wird geteilt.")
    v = V.generate(m, V.VersionRequest("rolle", "Kostenträger"), llm, "test", TOOL.DATE)
    assert v is not None and "Kaiser" not in v.text and "Antrag" in v.text


def test_transcript_shortened_or_left_out_for_small_context():
    m = meeting()
    full = V.build_prompt(m, "kurzfassung", "", "de", TOOL.DATE, 8192)[1]
    none = V.build_prompt(m, "aktenvermerk", "", "de", TOOL.DATE, 1500)[1]
    assert "Transkript (Zeilennummer" in full and "Transkript (Zeilennummer" not in none
    assert V.transcript_text(m, 200).endswith("\n[…]")


# ------------------------------------------------------------------ Belegprüfung

def test_grounding_drops_invented_names_and_numbers():
    src = V.protocol_text(meeting(), TOOL.DATE)
    out, dropped = V.ground("Herr Brandt stellt den Antrag. Frau Müller hilft. Die Tour Nord wird geteilt.", src)
    assert out == "Herr Brandt stellt den Antrag. Die Tour Nord wird geteilt." and dropped == ["Frau Müller hilft."]
    out, _ = V.ground("Maria Schulz übernimmt. Das kostet 4500 Euro. Die Tour Nord wird geteilt.", src)
    assert out is None                                                         # zu viel ohne Beleg: verworfen
    out, _ = V.ground("Ab 15. Januar gibt es 2 Stunden mehr.", src)            # Ordnungszahl, kleine Zahl
    assert out == "Ab 15. Januar gibt es 2 Stunden mehr."


def test_generate_rejects_invented_text_after_retry():
    m = meeting()
    llm = FakeLlm("Frau Müller und Herr Schmidt übernehmen. Dr. Wagner prüft am 31. März.")
    assert V.generate(m, V.VersionRequest("kurzfassung"), llm, "test", TOOL.DATE) is None
    assert [c[2] for c in llm.calls] == [0.2, 0.0]                              # ein zweiter Versuch, dann Schluss
    ok = V.generate(m, V.VersionRequest("kurzfassung"), FakeLlm(), "qwen", TOOL.DATE)
    assert ok.kind == "kurzfassung" and ok.lang == "de" and ok.model == "qwen" and ok.created_at > 0


def test_my_tasks_without_llm():
    m = meeting()
    llm = FakeLlm()
    v = V.generate(m, V.VersionRequest("meine_aufgaben", "Brandt"), llm, "test", TOOL.DATE)
    assert llm.calls == [] and "Antrag beim Kostenträger stellen – Frist: Freitag" in v.text
    assert "Dienstplan" not in v.text.split("Gemeinsame")[0]
    assert V.owner_matches("Frau Becker", "Anna Becker") and not V.owner_matches("Ben", "Anna Becker")


# ------------------------------------------------------------------ Übersetzung

def test_translation_keeps_refs_ids_owners_and_dates():
    m = meeting()
    llm = FakeLlm()
    v = V.generate(m, V.VersionRequest("uebersetzung", lang="en"), llm, "test", TOOL.DATE)
    assert v.kind == "uebersetzung" and v.lang == "en"
    assert all(c[0] == V.TRANSLATE_SYSTEM and "Zielsprache: Englisch." in c[1] for c in llm.calls)
    s = v.summary
    assert [t.refs for t in s.topics] == [t.refs for t in m.summary.topics]
    assert s.decision_refs == m.summary.decision_refs and s.open_point_refs == m.summary.open_point_refs
    assert [(t.id, t.ref, t.owner, t.done) for t in v.tasks] == \
        [("t1", 2, "Herr Brandt", False), ("t2", 3, "Clara Wiese", False), ("t3", 4, "alle", True)]
    assert [t.due for t in v.tasks] == ["Freitag", "20.01.2027", "EN offen"]    # „offen“ übersetzt, Daten bleiben
    assert s.topics[0].points[0] == "EN Ab 15. Januar zwei Stunden mehr Betreuung am Tag."
    assert v.text.startswith("# EN Protokoll: EN Fallbesprechung Wohngruppe Nord")


def test_translation_falls_back_per_line_and_rejects_empty_answers():
    m = meeting()
    # erfundene Zahl in einer Zeile: Originalzeile bleibt
    def ans(system, user):
        return translate_answer(user).replace("EN Antrag folgt.", "EN Application on 31 March.")
    v = V.generate(m, V.VersionRequest("uebersetzung", lang="en"), FakeLlm(ans), "test", TOOL.DATE)
    assert v.summary.topics[0].points[1] == "Antrag folgt."
    assert V.generate(m, V.VersionRequest("uebersetzung", lang="en"), FakeLlm("Sorry."), "t", TOOL.DATE) is None


# ------------------------------------------------------------------ Datenformat, Paket, keine Änderung ohne Fassungen

def test_json_unchanged_without_versions_and_roundtrip_with():
    m = meeting()
    j = meeting_to_json(m)
    assert "versions" not in j
    assert meeting_to_json(meeting_from_json(j)) == j
    v = V.generate(m, V.VersionRequest("uebersetzung", lang="en"), FakeLlm(), "test", TOOL.DATE)
    k = V.generate(m, V.VersionRequest("kurzfassung"), FakeLlm(), "test", TOOL.DATE)
    m2 = m.copy(versions=[k, v])
    j2 = json.loads(json.dumps(meeting_to_json(m2)))
    assert list(j2)[-1] == "versions"
    assert set(j2["versions"][0]) == {"id", "kind", "role", "lang", "text", "createdAt", "model"}
    assert set(j2["versions"][1]) == {"id", "kind", "role", "lang", "text", "createdAt", "model", "summary", "tasks"}
    assert meeting_to_json(meeting_from_json(j2)) == j2
    old = dict(j2, versions=[{"kind": ""}, {"kind": "kurzfassung", "text": "x"}])   # Unbekanntes wird toleriert
    assert [x.kind for x in meeting_from_json(old).versions] == ["kurzfassung"]


def test_package_roundtrip_with_requests(tmp_path):
    m = meeting().copy(versions=[MeetingVersion("v1", "kurzfassung", "", "de", "Kurz.", 1, "m")])
    reqs = [{"kind": "rolle", "role": "Leitung", "lang": ""}, {"kind": "uebersetzung", "role": "", "lang": "en"}]
    f = package.write(tmp_path / "x.protokoll", package.Package(m, versions=reqs), None)
    back = package.read(f, None)
    assert back.versions == reqs and back.meeting.versions[0].text == "Kurz."
    with zipfile.ZipFile(f) as z:
        info = json.loads(z.read("protokoll.json"))
    assert info["settings"]["versions"] == reqs
    plain = package.write(tmp_path / "y.protokoll", package.Package(meeting()), None)
    with zipfile.ZipFile(plain) as z:
        info = json.loads(z.read("protokoll.json"))
    assert "versions" not in info["settings"] and "versions" not in info["meeting"]


def test_no_llm_and_identical_exports_without_versions(tmp_path, monkeypatch):
    lib = core.Library(tmp_path / "lib")
    settings = core.SettingsStore(tmp_path / "lib")
    proc = core.Processor(lib, settings, tmp_path / "docs")
    m = lib.save(meeting())
    import pkpc.llm

    def boom(*a, **k):
        raise AssertionError("Sprachmodell darf ohne Anfrage nicht starten")
    monkeypatch.setattr(pkpc.llm, "LocalLlm", boom)
    proc.make_versions(m.id, catalog.by_id("kompakt"))
    assert lib.get(m.id).versions == []
    a = export.export_all(m, tmp_path / "a")
    assert set(a) == set(export.export_all(m.copy(versions=[]), tmp_path / "b"))
    assert not any("(" in p.name and p.suffix != ".csv" for p in (tmp_path / "a").iterdir())   # CSV = Aufgabenliste
    assert (tmp_path / "a" / a["md"].name).read_bytes() == (tmp_path / "b" / a["md"].name).read_bytes()


def test_pc_processor_makes_requested_versions(tmp_path, monkeypatch):
    lib = core.Library(tmp_path / "lib")
    proc = core.Processor(lib, core.SettingsStore(tmp_path / "lib"), tmp_path / "docs")
    m = lib.save(meeting(), {"versions": [{"kind": "kurzfassung"}, {"kind": "uebersetzung", "lang": "en"},
                                          {"kind": "meine_aufgaben", "role": "Clara Wiese"}]})
    llm = FakeLlm()
    llm.close = lambda: None
    import pkpc.llm
    monkeypatch.setattr(pkpc.llm, "LocalLlm", lambda *a, **k: llm)
    proc.make_versions(m.id, catalog.by_id("kompakt"))
    got = lib.get(m.id)
    assert [v.kind for v in got.versions] == ["kurzfassung", "uebersetzung", "meine_aufgaben"]
    # erneut: ersetzt statt verdoppelt
    proc.make_versions(m.id, catalog.by_id("kompakt"))
    assert len(lib.get(m.id).versions) == 3
    files = export.export_all(lib.get(m.id), tmp_path / "out")
    names = sorted(p.name for p in (tmp_path / "out").iterdir())
    assert "Fallbesprechung Wohngruppe Nord (Englisch).md" in names
    assert "Fallbesprechung Wohngruppe Nord (Englisch).docx" in names
    assert "Fallbesprechung Wohngruppe Nord (Kurzfassung).md" in names
    assert "Fallbesprechung Wohngruppe Nord (Aufgaben von Clara Wiese).md" in names
    md = (tmp_path / "out" / "Fallbesprechung Wohngruppe Nord (Englisch).md").read_text("utf-8")
    assert md.startswith("# EN Protokoll: EN Fallbesprechung Wohngruppe Nord")
    assert sum(1 for k in files if k.startswith("version")) == 4


def test_done_phone_package_with_request_makes_only_versions(tmp_path, monkeypatch):
    """„Am PC erstellen“: fertiges Protokoll vom Handy mit Fassungswunsch → nur die Fassung, kein neues Protokoll."""
    m = meeting().copy(status="DONE")
    f = package.write(tmp_path / "x.protokoll", package.Package(m, versions=[{"kind": "kurzfassung", "role": "", "lang": ""}]), None)
    lib = core.Library(tmp_path / "lib")
    proc = core.Processor(lib, core.SettingsStore(tmp_path / "lib"), tmp_path / "docs")
    got, done = core.import_file(lib, f, "ALLGEMEIN")
    assert done and lib.extra[got.id]["versions"]
    llm = FakeLlm()
    llm.close = lambda: None
    import pkpc.llm
    monkeypatch.setattr(pkpc.llm, "LocalLlm", lambda *a, **k: llm)
    monkeypatch.setattr(proc, "model_set", lambda: catalog.by_id("kompakt"))

    def boom(*a, **k):
        raise AssertionError("Transkript und Protokoll bleiben unverändert")
    monkeypatch.setattr(proc, "_transcribe", boom)
    monkeypatch.setattr(proc, "_summarize", boom)
    written = []
    monkeypatch.setattr(proc, "write_outputs", lambda x: written.append(x) or {})
    proc._run(got.id, core.VERSIONS_ONLY)
    after = lib.get(got.id)
    assert [v.kind for v in after.versions] == ["kurzfassung"]
    assert after.status == "DONE" and after.summary == m.summary
    assert written and written[-1].versions
    # dieselbe Besprechung ohne Wunsch erneut vom Handy: die alte Anfrage gilt nicht mehr
    f2 = package.write(tmp_path / "y.protokoll", package.Package(after), None)
    core.import_file(lib, f2, "ALLGEMEIN")
    assert not lib.extra[got.id]["versions"]


def test_requests_validation():
    out = V.requests_from_json([{"kind": "uebersetzung", "lang": "en"}], "en")
    assert out == []                                                        # nicht in die eigene Sprache
    assert V.merge([MeetingVersion("a", "rolle", "Leitung", "de", "alt")],
                   [MeetingVersion("b", "rolle", "leitung", "de", "neu")])[0].text == "neu"


def test_language_rule_for_other_languages():
    from pkpc import generator as g
    llm = FakeLlm()
    gen = g.ProtocolGenerator(llm, language="fr")
    gen.generate("Réunion", 1795431600000, [Segment(0, 0, 3, "Bonjour, on parle du planning.")],
                 [Speaker(0, "Anne")], True)
    assert "Schreibe alle Texte im JSON" in llm.calls[0][1] and "auf Französisch" in llm.calls[0][1]
    llm2 = FakeLlm()
    g.ProtocolGenerator(llm2, language="de").generate("T", 1795431600000, [Segment(0, 0, 3, "Hallo zusammen.")],
                                                      [Speaker(0, "Anne")], True)
    assert "Sprache:" not in llm2.calls[0][1]


def test_language_setting_reaches_asr(tmp_path):
    lib = core.Library(tmp_path / "lib")
    settings = core.SettingsStore(tmp_path / "lib")
    proc = core.Processor(lib, settings, tmp_path / "docs")
    m = lib.save(meeting(), {"language": "pl"})
    assert proc.language(m.id) == "pl"
    lib.save(m.copy(language="fr"))
    assert proc.language(m.id) == "fr"
    lib.save(m.copy(language="xx"))
    assert proc.language(m.id) == "de"


# ------------------------------------------------------------------ Hausserver: Auftrag mit Fassungen

class _FakeReal(FakeLlm):
    def __init__(self, *a, **k):
        super().__init__()
        self._cancel = threading.Event()
        self._proc = type("P", (), {"poll": lambda self: None})()     # „läuft“: bleibt geladen
        self.settings = "fake"
        _FakeReal.last = self

    def cancel(self):
        self._cancel.set()

    def close(self):
        pass


def test_server_job_with_versions(tmp_path, monkeypatch):
    monkeypatch.setattr(catalog, "is_installed", lambda s: True)
    monkeypatch.setattr(hausserver, "_RealLlm", _FakeReal)
    monkeypatch.setenv("PK_VERIFY", "1")
    order = []

    class Proc(hausserver.HausProcessor):
        def _transcribe(self, mid, s):
            src = meeting()
            self.lib.update(mid, lambda x: x.copy(segments=src.segments, speakers=src.speakers,
                                                  sensitive_terms=src.sensitive_terms))

        def _preload(self):
            pass

        def make_versions(self, mid, s, llm=None):
            order.append(("fassungen", len(_FakeReal.last.calls)))
            return super().make_versions(mid, s, llm)

    model = catalog.by_id("kompakt")
    haus = hausserver.Haus(tmp_path / "haus", model,
                           lambda lib, st: Proc(lib, st, tmp_path / "haus" / "out", model))
    srv = hausserver.serve(haus, "127.0.0.1", 0)
    try:
        url = f"https://127.0.0.1:{srv.server_address[1]}"
        c = hausclient.HausClient(url, haus.fingerprint)
        c.pair(haus.pairing.current(), "Handy")
        m = Meeting(id="m-v", title="Fallbesprechung Wohngruppe Nord", created_at=1795431600000, status="RECORDED")
        reqs = [{"kind": "rolle", "role": "Kostenträger", "lang": ""}, {"kind": "uebersetzung", "role": "", "lang": "en"},
                {"kind": "meine_aufgaben", "role": "Clara", "lang": ""}]
        up = package.write(tmp_path / "x.protokoll", package.Package(m, versions=reqs, created_by="android"), None)
        out = c.run(up, tmp_path / "ergebnis.protokoll", poll=0.1)
        info = json.loads(zipfile.ZipFile(out).read("protokoll.json"))
    finally:
        srv.shutdown()
    vs = info["meeting"]["versions"]
    assert [v["kind"] for v in vs] == ["rolle", "uebersetzung", "meine_aufgaben"]
    assert "Kaiser" not in vs[0]["text"] and vs[1]["lang"] == "en" and vs[1]["summary"]["topics"]
    assert "Dienstplan erstellen" in vs[2]["text"]
    prompts = [c[1] for c in _FakeReal.last.calls]
    # Reihenfolge: Protokoll, Gegenprüfung, dann Fassungen
    assert "Ergebnisprotokoll als JSON" in prompts[0] and "Prüfe jeden Punkt" in prompts[1]
    assert order == [("fassungen", 2)]
