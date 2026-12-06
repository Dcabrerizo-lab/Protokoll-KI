"""Sprachnotiz und Ordner (notiz.py, notizserver.py): Gleichheit mit der App (notiz_paritaet.json), Ablage,
Papierkorb, Austauschpaket, Notiz-Regel im Protokoll-Prompt und Server-Schnittstelle."""
import json
import threading
import urllib.request
import zipfile
from http.server import ThreadingHTTPServer
from pathlib import Path
from zoneinfo import ZoneInfo

import numpy as np
import pytest

from pkpc import audio, core, generator as g, notiz as N, package, templates as T
from pkpc.model import Meeting, Segment, Speaker, Summary, TaskItem, Topic, matches_filter, meeting_from_json, meeting_to_json

ROOT = Path(__file__).resolve().parents[2]
GOLDEN = json.loads((ROOT / "app/src/test/resources/notiz_paritaet.json").read_text("utf-8"))
KT_NOTE = (ROOT / "app/src/main/java/de/protokollki/engine/NoteDoc.kt").read_text("utf-8")


# ---------------------------------------------------------------- Gleichheit mit der App

def test_vorlagen_titel_regeln_wie_golden():
    tz = ZoneInfo(GOLDEN["tz"])
    assert N.RULE == GOLDEN["rule"] and N.RULE_EN == GOLDEN["ruleEn"] and N.SHORT_SEC == GOLDEN["shortSec"]
    for c in GOLDEN["notes"]:
        t = N.template(c["branche"])
        assert N.template_id(c["branche"]) == c["templateId"]
        assert T.to_json(t) == c["template"], c["branche"]
        assert N.builtin(c["templateId"]) == t and N.is_builtin(c["templateId"])
        assert N.note_title(c["branche"], "Frau Meier", GOLDEN["at"], tz) == c["title"]
        assert N.note_title(c["branche"], "  ", GOLDEN["at"], tz) == c["titleNoFolder"]
        assert g.template_head("\n\n".join([g.custom_rule(t), N.RULE]), GOLDEN["header"]) == c["head"]
        assert g.compact(g.sections_grammar(t.used_sections)) == c["grammar"]
        ng = N.limit_grammar(g.sections_grammar(t.used_sections))
        assert g.compact(ng) == c["noteGrammar"]
        assert "thema)*" not in ng and "string){0,2}" in ng and "task){0,5}" in ng and "string){0,3}" in ng
        assert '\\"beschluesse\\": " "[]"' in ng and '\\"offene_punkte\\": " "[]"' in ng
    for x in GOLDEN["builtinUnknown"]:
        assert N.builtin(x) is None


def test_regeltexte_wortgleich_mit_notedoc_kt():
    # die Konstanten stehen in NoteDoc.kt als verkettete Literale: zusammensetzen und vergleichen
    import re
    for name, val in (("RULE", N.RULE), ("RULE_EN", N.RULE_EN)):
        m = re.search(rf'const val {name} = ((?:"(?:[^"\\]|\\.)*"\s*\+?\s*)+)', KT_NOTE)
        assert m, name
        joined = "".join(json.loads(p) for p in re.findall(r'"(?:[^"\\]|\\.)*"', m.group(1)))
        assert joined == val, name


def test_ordner_json_und_sortierung_wie_golden():
    fs = N.folders_from_json(GOLDEN["foldersIn"])
    assert [N.folder_to_json(f) for f in fs] == GOLDEN["folders"]
    assert [f.id for f in N.sorted_folders(fs)] == GOLDEN["sorted"]
    assert {t: N.type_label(t) for t in GOLDEN["typeLabels"]} == GOLDEN["typeLabels"]
    assert N.folder_ref(next(f for f in fs if f.id == "f1")) == GOLDEN["folderRef"]
    assert N.folders_from_json(None) == [] and N.folders_from_json([1, "x", None]) == []


def test_verlauf_eintraege_aufgaben_wie_golden():
    tz = ZoneInfo(GOLDEN["tz"])
    ms = [meeting_from_json(o) for o in GOLDEN["meetings"]]
    assert [meeting_to_json(m) for m in ms] == GOLDEN["meetings"]
    fs = {f.id: f for f in N.folders_from_json(GOLDEN["foldersIn"])}
    assert [m.id for m in N.entries("f1", ms)] == GOLDEN["entries"]
    assert N.entries("", ms) == []
    assert [[m.id, t.id] for m, t in N.open_tasks("f1", ms)] == GOLDEN["openTasks"]
    assert N.counts(ms) == GOLDEN["counts"]
    at = GOLDEN["at"]
    assert meeting_to_json(N.verlauf(fs["f1"], ms, at + 60000, tz=tz)) == GOLDEN["verlauf"]
    assert meeting_to_json(N.verlauf(fs["f1"], ms, at + 60000, en=True, tz=tz)) == GOLDEN["verlaufEn"]
    assert meeting_to_json(N.verlauf(fs["f2"], ms, at, tz=tz)) == GOLDEN["verlaufOne"]
    assert meeting_to_json(N.verlauf(N.Folder("leer", "Leerer Ordner", N.TYPE_PROJEKT), ms, at, tz=tz)) == GOLDEN["verlaufEmpty"]


def test_altes_meeting_json_bleibt_gleich():
    out = meeting_to_json(meeting_from_json(GOLDEN["oldMeeting"]))
    assert out == GOLDEN["oldMeetingOut"]
    assert "kind" not in out and "folderId" not in out
    m = meeting_from_json(GOLDEN["oldMeeting"])
    assert m.kind == "meeting" and m.folder_id == "" and not m.is_note
    n = meeting_from_json(GOLDEN["meetings"][0])
    assert n.is_note and n.folder_id == "f1"
    # vorhandene Golden-Dateien (ohne kind/folderId) bleiben byte-gleich
    v = json.loads((ROOT / "app/src/test/resources/versionen_paritaet.json").read_text("utf-8"))["meeting"]
    assert meeting_to_json(meeting_from_json(v)) == v


def test_filter_nach_ordner():
    a = Meeting(id="a", title="A", created_at=1, folder_id="f1")
    b = Meeting(id="b", title="B", created_at=1)
    assert matches_filter(a, folder="f1") and not matches_filter(b, folder="f1")
    assert matches_filter(b) and matches_filter(a, folder=None)


# ---------------------------------------------------------------- Ablage und Papierkorb

def test_folderstore_dauerhaft(tmp_path):
    st = N.FolderStore(tmp_path)
    f = st.create("  Frau\nMeier ", "Klient", now_ms=5)
    assert f.name == "Frau Meier" and f.type == "klient" and f.created_at == 5
    assert N.FolderStore(tmp_path).get(f.id) == f
    st.update(f.id, name="Frau Meier-Schulz", archived=True)
    assert N.FolderStore(tmp_path).get(f.id).archived
    # Paket bringt vorhandenen Ordner mit anderem Namen: der vorhandene bleibt
    assert st.ensure(N.Folder(f.id, "anders", "projekt")).name == "Frau Meier-Schulz"
    neu = st.ensure(N.Folder("x1", "Projekt X", "projekt", created_at=7))
    assert neu.created_at == 7 and N.FolderStore(tmp_path).get("x1").name == "Projekt X"
    st.remove(f.id)
    assert N.FolderStore(tmp_path).get(f.id) is None
    (tmp_path / "folders.json").write_text("kaputt")
    assert N.FolderStore(tmp_path).all() == []          # unlesbar: leer, kein Absturz
    st.clear()
    assert N.FolderStore(tmp_path).all() == []


def _wav(path: Path) -> Path:
    path.parent.mkdir(parents=True, exist_ok=True)
    audio.write_wav(path, np.zeros(16000, dtype=np.float32))
    return path


def test_ordner_loeschen_papierkorb_wiederherstellen(tmp_path):
    lib = core.Library(tmp_path)
    f = lib.folders.create("Frau Meier", "klient")
    m = lib.create("Notiz", status="DONE", created_at=1000)
    _wav(Path(m.audio_file))
    lib.save(m.copy(folder_id=f.id, kind=N.KIND_NOTE))
    other = lib.create("Andere", status="DONE")
    assert lib.delete_folder(f.id) == 1
    assert lib.get(m.id) is None and lib.get(other.id) is not None and lib.folders.get(f.id) is None
    tr = lib.trash()
    assert [t["id"] for t in tr] == [m.id]
    # neu geladen: der Papierkorb ist keine Besprechung
    assert core.Library(tmp_path).get(m.id) is None
    back = lib.restore_from_trash(m.id)
    assert back is not None and back.folder_id == "" and back.is_note and Path(back.audio_file).exists()
    assert lib.trash() == []
    # erneut löschen und Frist ablaufen lassen
    lib.save(back.copy(folder_id=lib.folders.create("B", "klient").id))
    assert lib.move_to_trash(m.id, now_ms=0)
    assert lib.purge_trash(now_ms=lib.TRASH_DAYS * core.DAY_MS - 1) == []
    assert lib.purge_trash(now_ms=lib.TRASH_DAYS * core.DAY_MS + 1) == [m.id]
    assert not (lib.trash_root / m.id).exists()


def test_laufende_aufnahme_bleibt_beim_ordner_loeschen(tmp_path):
    lib = core.Library(tmp_path)
    f = lib.folders.create("Gremium", "gremium")
    m = lib.create("Läuft", status="RECORDING")
    lib.save(m.copy(folder_id=f.id))
    assert lib.delete_folder(f.id) == 0
    assert lib.get(m.id).folder_id == ""


def test_loeschfristen_leeren_papierkorb(tmp_path):
    lib = core.Library(tmp_path)
    s = core.SettingsStore(tmp_path)
    r = core.Retention(lib, s, tmp_path, clock=lambda: (lib.TRASH_DAYS + 1) * 86400)
    m = lib.create("Notiz", status="DONE", created_at=0)
    lib.save(m.copy(kind=N.KIND_NOTE))
    assert lib.move_to_trash(m.id, now_ms=0)
    r.apply()
    assert lib.trash() == []
    assert any(e.get("id") == m.id or e.get("meetingId") == m.id for e in r.log.entries()) or "Papierkorb" in json.dumps(r.log.entries(), ensure_ascii=False)


# ---------------------------------------------------------------- Austauschpaket

def test_paket_mit_ordner_und_import_legt_ordner_an(tmp_path):
    wav = _wav(tmp_path / "a.wav")
    m = Meeting(id="n1", title="Pflegebericht", created_at=1, audio_file=str(wav), kind=N.KIND_NOTE, folder_id="f9",
                custom_template_id="notiz-pflege", template_chosen=True, expected_speakers=1)
    ref = {"id": "f9", "name": "Frau Meier", "type": "klient"}
    f = package.write(tmp_path / "x.protokoll", package.Package(m, folder=ref, templates=[N.template("PFLEGE")]), wav)
    with zipfile.ZipFile(f) as z:
        info = json.loads(z.read("protokoll.json"))
    assert info["folder"] == ref and info["meeting"]["kind"] == "note" and info["meeting"]["folderId"] == "f9"
    back = package.read(f, tmp_path / "out" / "audio.wav")
    assert back.folder == ref and back.meeting.is_note
    # ohne Ordner: kein Feld (ältere Versionen sehen dieselbe Datei)
    f2 = package.write(tmp_path / "y.protokoll", package.Package(Meeting(id="m2", title="B", created_at=1)), None)
    with zipfile.ZipFile(f2) as z:
        assert "folder" not in json.loads(z.read("protokoll.json"))
    lib = core.Library(tmp_path / "lib")
    got, _ = core.import_file(lib, f, "ALLGEMEIN")
    assert got.folder_id == "f9" and lib.folders.get("f9").name == "Frau Meier"
    # eingebaute Notiz-Vorlage wird nicht als eigene Vorlage gespeichert
    assert lib.templates.find("notiz-pflege") is None
    assert lib.custom_template(got).document_title == "Pflegebericht – Verlaufseintrag"


# ---------------------------------------------------------------- Protokoll: Notiz-Regel und Abschnitte

class NoteModel:
    context_size = 8192

    def __init__(self):
        self.users, self.prefixes = [], []

    def count_tokens(self, text):
        return len(text) // 4 + 1

    def complete(self, system, user, max_tokens, temperature, grammar, progress):
        self.users.append(user)
        if grammar == g.TASKS_GRAMMAR:
            return '{"aufgaben":[{"aufgabe":"Hausarzt anrufen","verantwortlich":"offen","frist":"Montag"}],' \
                   '"erledigte_aufgaben":[],"sensible_daten":["Frau Meier"]}'
        return ('{"zusammenfassung":"Frau Meier war unruhig.","themen":[{"titel":"Beobachtung","punkte":["Unruhig. [0]"]},'
                '{"titel":"Maßnahme","punkte":["Gespräch geführt. [1]"]},{"titel":"Absprachen","punkte":["Hausarzt anrufen. [1]"]}],'
                '"beschluesse":[],"offene_punkte":[],"aufgaben":[{"aufgabe":"Hausarzt anrufen","verantwortlich":"offen",'
                '"frist":"Montag"}],"erledigte_aufgaben":[],"sensible_daten":["Frau Meier"]}')

    def complete_cached(self, system, user, max_tokens, temperature, grammar, progress, cache_prefix):
        self.prefixes.append(cache_prefix)
        return self.complete(system, user, max_tokens, temperature, grammar, progress)


def test_notiz_prompt_mit_regel_und_abschnitten():
    segs = [Segment(0, 0, 6, "Frau Meier war heute Vormittag unruhig."),
            Segment(0, 6, 12, "Ich habe mit ihr gesprochen, bitte Montag den Hausarzt anrufen.")]
    md = NoteModel()
    res = g.ProtocolGenerator(md).generate("Pflegebericht Frau Meier", 1796477400000, segs, [Speaker(0, "Anna Becker")],
                                           True, template="UEBERGABE", custom=N.template("PFLEGE"), note_rule=N.RULE)
    assert any(N.RULE in u for u in md.users)
    assert [t.title for t in res.summary.topics][:3] == ["Beobachtung", "Maßnahme", "Absprachen"]
    assert any(t.text.startswith("Hausarzt anrufen") for t in res.tasks)
    md2 = NoteModel()
    g.ProtocolGenerator(md2).generate("B", 1796477400000, segs, [Speaker(0, "Anna Becker")], True, template="UEBERGABE",
                                      custom=N.template("PFLEGE"))
    assert not any(N.RULE in u for u in md2.users)          # ohne Notiz-Regel: Besprechung wie bisher


# ---------------------------------------------------------------- Server-Schnittstelle

@pytest.fixture()
def web(tmp_path):
    from pkpc import server
    app = server.App.__new__(server.App)
    app.settings = core.SettingsStore(tmp_path)
    app.lib = core.Library(tmp_path)
    app.docs = tmp_path / "docs"
    app.proc = core.Processor(app.lib, app.settings, app.docs)
    app.retention = core.Retention(app.lib, app.settings, tmp_path)
    app.token = "tok"
    queued = []
    app.proc.enqueue = lambda mid, *a, **k: queued.append(mid)
    srv = ThreadingHTTPServer(("127.0.0.1", 0), server.make_handler(app))
    threading.Thread(target=srv.serve_forever, daemon=True).start()
    base = f"http://127.0.0.1:{srv.server_address[1]}"

    def call(path, body=None):
        req = urllib.request.Request(base + path, data=None if body is None else json.dumps(body).encode(),
                                     headers={"X-Token": "tok", "Content-Type": "application/json"})
        try:
            with urllib.request.urlopen(req) as r:
                return r.status, json.loads(r.read())
        except urllib.error.HTTPError as e:
            return e.code, json.loads(e.read() or b"{}")
    yield app, call, queued
    srv.shutdown()


def _done_note(app, title, at, fid):
    m = app.lib.create(title, status="DONE", created_at=at)
    _wav(Path(m.audio_file))
    return app.lib.save(m.copy(kind=N.KIND_NOTE, folder_id=fid, segments=[Segment(0, 0, 3, "Frau Meier war unruhig.")],
                               speakers=[Speaker(0, "Anna")],
                               summary=Summary("Frau Meier war unruhig.", [Topic("Beobachtung", ["Unruhig."], [0])]),
                               tasks=[TaskItem("Hausarzt anrufen", "Anna", "Montag", id="t1")],
                               custom_template_id="notiz-pflege", template_chosen=True))


def test_server_ordner_ablauf(web):
    app, call, queued = web
    assert call("/api/folders/create", {"name": " ", "type": "klient"})[0] == 400
    st, f = call("/api/folders/create", {"name": "Frau Meier", "type": "klient"})
    assert st == 200 and f["type"] == "klient"
    fid = f["id"]
    n1 = _done_note(app, "Pflegebericht 1", 1000, fid)
    _done_note(app, "Pflegebericht 2", 2000, fid)
    plain = app.lib.create("Teamsitzung", status="DONE")
    st, d = call("/api/folders")
    assert st == 200 and d["folders"][0]["count"] == 2 and d["folders"][0]["openTasks"] == 2
    assert [t["id"] for t in d["types"]] == list(N.TYPES)
    b = app.meeting_brief(n1)
    assert b["kind"] == "note" and b["folderId"] == fid and app.meeting_brief(plain)["folderId"] == ""
    # Besprechung in den Ordner verschieben
    assert call(f"/api/meeting/{plain.id}/folder", {"folderId": "gibtsnicht"})[0] == 400
    assert call(f"/api/meeting/{plain.id}/folder", {"folderId": fid})[0] == 200
    st, d = call(f"/api/folder/{fid}")
    assert [e["title"] for e in d["entries"]][-1] == "Pflegebericht 1"      # neueste zuerst
    assert len(d["entries"]) == 3 and len(d["openTasks"]) == 2 and d["openTasks"][0]["meetingId"] == n1.id
    assert d["entries"][-1]["templateLabel"] == "Pflegebericht – Verlaufseintrag"
    # Export: Verlauf als PDF/Word und Sammlung .protokoll
    st, r = call(f"/api/folder/{fid}/export", {"format": "pdf"})
    assert st == 200 and len(r["files"]) == 1 and r["files"][0].endswith(".pdf") and Path(r["files"][0]).stat().st_size > 3000
    st, r = call(f"/api/folder/{fid}/export", {"format": "docx"})
    assert r["files"][0].endswith(".docx")
    st, r = call(f"/api/folder/{fid}/export", {"format": "protokoll"})
    assert len(r["files"]) == 3 and all(package.is_package(Path(p)) for p in r["files"])
    infos = [package.read(Path(p), Path(app.docs) / "tmp" / f"{i}.wav") for i, p in enumerate(r["files"])]
    assert all(x.folder == {"id": fid, "name": "Frau Meier", "type": "klient"} for x in infos)
    # umbenennen, archivieren
    st, f2 = call(f"/api/folder/{fid}/update", {"name": "Frau Meier-Schulz", "archived": True})
    assert f2["name"] == "Frau Meier-Schulz" and f2["archived"]
    # löschen: Einträge in den Papierkorb
    st, r = call(f"/api/folder/{fid}/delete", {})
    assert r["moved"] == 3 and app.lib.all() == []
    st, d = call("/api/folders")
    assert d["folders"] == [] and len(d["trash"]) == 3
    assert call("/api/trash/restore", {"id": n1.id})[1]["ok"]
    assert app.lib.get(n1.id).folder_id == ""
    assert call("/api/trash/delete", {"id": d["trash"][0]["id"] if d["trash"][0]["id"] != n1.id else d["trash"][1]["id"]})[0] == 200
    assert call("/api/trash/empty", {})[1]["deleted"] == 1
    assert call("/api/folders")[1]["trash"] == []
    assert call("/api/folder/gibtsnicht")[0] == 404


def test_server_vorhandene_aufnahme_als_notiz(web):
    app, call, queued = web
    f = app.lib.folders.create("Projekt X", "projekt")
    m = app.lib.create("Hochgeladen", status="RECORDED")
    st, r = call("/api/note/from-meeting", {"id": m.id, "folderId": f.id})
    assert st == 200 and queued == [m.id]
    got = app.lib.get(m.id)
    assert got.is_note and got.folder_id == f.id and got.expected_speakers == 1
    assert got.custom_template_id == N.template_id(app.settings.value.branche)
    assert call("/api/note/from-meeting", {"id": "nix"})[0] == 404
    app.lib.update(m.id, lambda x: x.copy(status="TRANSCRIBING"))
    assert call("/api/note/from-meeting", {"id": m.id})[0] == 400


# ---------------------------------------------------------------- Nachbereinigung der Notiz-Aufgaben

def test_aufgaben_nachbereinigung_wie_golden():
    tin = [TaskItem(o["text"], o["owner"], o["due"], id=o["id"], ref=o["ref"]) for o in GOLDEN["tasksIn"]]
    out = [{"text": t.text, "owner": t.owner, "due": t.due, "id": t.id, "ref": t.ref} for t in N.clean_tasks(tin)]
    assert out == GOLDEN["tasksOut"]
    assert {w: N.infinitive(w) for w in GOLDEN["infinitives"]} == GOLDEN["infinitives"]
    assert N.MAX_TOKENS == GOLDEN["maxTokens"]
    texts = [t["text"] for t in out]
    assert not any("verantwortlich" in t.lower() or t.lower().startswith("abgesprochen") for t in texts)
    assert "Blutdruck wurde gemessen" not in texts and all(t["owner"] != "Person 1" for t in out)


def test_notiz_antwortlaenge_begrenzt():
    md = NoteModel()
    md.context_size = 16384
    caps = []
    orig = md.complete

    def complete(system, user, max_tokens, temperature, grammar, progress):
        caps.append(max_tokens)
        return orig(system, user, max_tokens, temperature, grammar, progress)
    md.complete = complete
    segs = [Segment(0, 0, 6, "Frau Meier war unruhig, bitte Montag den Hausarzt anrufen.")]
    g.ProtocolGenerator(md).generate("Notiz", 1796477400000, segs, [Speaker(0, "Anna")], True, template="UEBERGABE",
                                     custom=N.template("PFLEGE"), note_rule=N.RULE)
    assert caps[0] == N.MAX_TOKENS
    caps.clear()
    g.ProtocolGenerator(md).generate("B", 1796477400000, segs, [Speaker(0, "Anna")], True, template="UEBERGABE")
    assert caps[0] == min(2600, 16384 // 3)


# ---------------------------------------------------------------- Aufgaben aus dem Diktat

def test_aufgaben_aus_dem_diktat_wie_golden():
    from datetime import date
    for c in GOLDEN["dictation"]:
        r = N.dictated_task(c["sentence"])
        assert (list(r) if r else None) == c["task"], c["sentence"]
    tasks = [TaskItem(t["text"], t["owner"], t["due"], ref=0) for t in GOLDEN["modelTasks"]]
    out = N.clean_tasks(N.with_dictated(tasks, N.dictated_tasks(GOLDEN["dictationTexts"],
                                                                date.fromisoformat(GOLDEN["dictationDate"]))))
    assert [{"text": t.text, "owner": t.owner, "due": t.due, "ref": t.ref} for t in out] == GOLDEN["dictatedOut"]
    texts = [t.text for t in out]
    # die Aufgaben des Pflege-Diktats mit aufgelöster Frist; Sätze über die Klientin und Erledigtes keine Aufgabe
    assert {"Rollator reparieren", "Inkontinenzmaterialien nachbestellen", "Tochter anrufen"} <= set(texts)
    assert "Bis Donnerstag nachbestellen" not in texts and "Blutzucker kontrollieren" in texts
    assert "Tochter über Termin informieren" in texts and "Wiedervorlage in zwei Wochen" in texts
    assert not any(t.startswith(("Viel trinken", "Sich schonen")) for t in texts)
