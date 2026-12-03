"""Anbindungen ohne Cloud: Kalender (.ics), Aufgaben-CSV, Schwärzen und der lokale MCP-Server."""
import csv
import io
import json
import os
import subprocess
import sys
from datetime import datetime, timezone
from pathlib import Path

import pytest

from pkpc import export, kalender, redact
from pkpc.model import Meeting, Segment, Speaker, Summary, TaskItem, Topic, meeting_to_json

PC = Path(__file__).resolve().parents[1]
CREATED = int(datetime(2026, 11, 23, 10, 0).timestamp() * 1000)     # Montag
NOW = datetime(2026, 11, 23, 12, 0, tzinfo=timezone.utc)


def meeting(**kw) -> Meeting:
    base = dict(
        id="m-1", title="Elterngespräch Kita Sonnenschein, Gruppe 2", created_at=CREATED, status="DONE",
        template="ELTERNGESPRAECH", location="Raum 3; Erdgeschoss",
        speakers=[Speaker(0, "Jonas Becker"), Speaker(1, "Frau Kaya")],
        segments=[Segment(0, 0, 4, "Lena Schulz hat sich gut eingelebt, Telefon der Mutter 0171 1234567."),
                  Segment(1, 4, 9, "Wir treffen uns wieder am 15.01. um 14:30 Uhr.")],
        summary=Summary("Lena Schulz hat sich gut eingelebt.",
                        [Topic("Anlass", ["Eingewöhnung von Lena Schulz"]),
                         Topic("Nächster Termin", ["Folgegespräch am 15.01.2027 um 14:30 Uhr"])],
                        ["Lena geht ab Januar in die Vorschulgruppe"], ["Logopädie klären"]),
        tasks=[TaskItem("Antrag Logopädie stellen; Formular \"A\", Kopie an Leitung", "Frau Kaya", "Fr., 05.12.2026",
                        id="t-1"),
               TaskItem("=SUMME(A1) Rückmeldung an Eltern", "offen", "offen", id="t-2"),
               TaskItem("Fotos aussortieren", "Jonas Becker", "bis Freitag", done=True, id="t-3"),
               TaskItem("Sehr lange Aufgabe " + "mit äöü-Umlauten und Text " * 6, "Jonas Becker", "Ende Januar",
                        id="t-4")],
        sensitive_terms=["Lena Schulz"],
    )
    base.update(kw)
    return Meeting(**base)


# ------------------------------------------------------------------ .ics

def unfold(ics: str) -> list[str]:
    assert "\n" not in ics.replace("\r\n", "")              # nur CRLF
    return ics.replace("\r\n ", "").split("\r\n")[:-1]


def unescape(v: str) -> str:
    out, i = [], 0
    while i < len(v):
        if v[i] == "\\" and i + 1 < len(v):
            out.append("\n" if v[i + 1] in "nN" else v[i + 1])
            i += 2
        else:
            out.append(v[i])
            i += 1
    return "".join(out)


def components(ics: str) -> list[dict]:
    """Winziger Parser: Liste von {"_type": "VTODO", "SUMMARY": …} (Parameter abgetrennt)."""
    comps, cur = [], None
    for line in unfold(ics):
        name, _, value = line.partition(":")
        if name == "BEGIN" and value in ("VTODO", "VEVENT"):
            cur = {"_type": value}
        elif name == "END" and cur is not None and value == cur["_type"]:
            comps.append(cur)
            cur = None
        elif cur is not None:
            key = name.split(";")[0]
            cur[key] = unescape(value)
            if ";" in name:
                cur[key + "_params"] = name.split(";", 1)[1]
    return comps





def test_tasks_csv_excel_friendly():
    m = meeting()
    raw = kalender.render_tasks_csv(m)
    rows = list(csv.reader(io.StringIO(raw), delimiter=";"))
    assert rows[0] == kalender.CSV_HEADER
    assert rows[1][1] == 'Antrag Logopädie stellen; Formular "A", Kopie an Leitung'
    assert rows[1][4:6] == ["05.12.2026", "2026-12-05"]
    assert rows[2][1].startswith("'=SUMME")                  # keine Formel in Excel
    assert rows[3][6] == "ja" and rows[1][6] == "nein"
    assert raw.endswith("\r\n")


def test_export_all_writes_csv(tmp_path):
    files = export.export_all(meeting(), tmp_path / "out")
    assert files["csv"].suffix == ".csv"
    assert files["csv"].read_bytes().startswith(b"\xef\xbb\xbf")     # UTF-8 mit BOM für Excel


# ------------------------------------------------------------------ Schwärzen

def test_redaction_like_app():
    r = redact.redact(meeting())
    assert "Lena Schulz" not in r.summary.overview and r.summary.overview.startswith("Person A")
    assert "Person A" in r.summary.decisions[0]                  # abgeleiteter Vorname „Lena“
    assert "[Telefon]" in r.segments[0].text
    assert r.speakers[0].name == "Jonas Becker"                  # Teilnehmende bleiben
    assert "07.11.2026" in redact.apply_patterns("am 07.11.2026 um 14:00")
    assert redact.RedactionPlan.build(["Frau Dr. Müller"], []).apply("Müllers Antrag, Annahme") == "Person As Antrag, Annahme"


# ------------------------------------------------------------------ MCP

def write_library(root: Path, *meetings: Meeting) -> None:
    for m in meetings:
        d = root / "meetings" / m.id
        d.mkdir(parents=True)
        (d / "meeting.json").write_text(json.dumps({"meeting": meeting_to_json(m), "extra": {}}), "utf-8")


class Client:
    def __init__(self, data_dir: Path, full: bool = False):
        env = dict(os.environ, PK_DATA_DIR=str(data_dir), PYTHONPATH=str(PC))
        env.pop("PK_MCP_FULL", None)
        if full:
            env["PK_MCP_FULL"] = "1"
        self.p = subprocess.Popen([sys.executable, "-m", "pkpc.mcp"], cwd=PC, env=env, stdin=subprocess.PIPE,
                                  stdout=subprocess.PIPE, stderr=subprocess.PIPE)
        self.n = 0

    def send(self, obj) -> None:
        self.p.stdin.write(json.dumps(obj).encode("utf-8") + b"\n")
        self.p.stdin.flush()

    def recv(self):
        line = self.p.stdout.readline()
        assert line, self.p.stderr.read().decode()
        return json.loads(line)

    def call(self, method, params=None):
        self.n += 1
        self.send({"jsonrpc": "2.0", "id": self.n, "method": method, **({"params": params} if params else {})})
        r = self.recv()
        assert r["jsonrpc"] == "2.0" and r["id"] == self.n
        return r

    def tool(self, name, **args):
        r = self.call("tools/call", {"name": name, "arguments": args})["result"]
        if r["isError"]:
            return r
        assert json.loads(r["content"][0]["text"]) == r["structuredContent"]
        return r["structuredContent"]

    def close(self):
        self.p.stdin.close()
        assert self.p.wait(10) == 0


@pytest.fixture()
def library(tmp_path):
    other = Meeting(id="m-2", title="Teamsitzung Dezember", created_at=CREATED + 86400000, status="DONE",
                    template="TEAMSITZUNG", summary=Summary("Dienstplan besprochen."),
                    tasks=[TaskItem("Dienstplan aushängen", "Anna", "Mi., 25.11.2026", id="t-9")])
    write_library(tmp_path, meeting(), other)
    return tmp_path


def test_mcp_protocol(library):
    c = Client(library)
    try:
        init = c.call("initialize", {"protocolVersion": "2025-06-18", "capabilities": {},
                                     "clientInfo": {"name": "test", "version": "1"}})["result"]
        assert init["protocolVersion"] == "2025-06-18" and "tools" in init["capabilities"]
        assert init["serverInfo"]["name"] == "protokoll-ki"
        c.send({"jsonrpc": "2.0", "method": "notifications/initialized"})     # keine Antwort
        assert c.call("ping")["result"] == {}
        tools = {t["name"]: t for t in c.call("tools/list")["result"]["tools"]}
        assert set(tools) == {"list_meetings", "get_protocol", "search", "open_tasks"}
        assert all(t["inputSchema"]["type"] == "object" and t["annotations"]["readOnlyHint"] for t in tools.values())

        lst = c.tool("list_meetings")["meetings"]
        assert [m["id"] for m in lst] == ["m-2", "m-1"]
        assert lst[1]["template"] == "Elterngespräch" and lst[1]["anonymized"] and not lst[0]["anonymized"]
        assert lst[1]["date"].startswith("2026-11-23")

        p = c.tool("get_protocol", id="m-1", include_transcript=True)
        assert p["decisions"] and p["tasks"][0]["due_date"] == "2026-12-05"
        assert "Lena" not in json.dumps(p, ensure_ascii=False)          # geschwärzt (sensitiveTerms)
        assert "Person A" in p["overview"] and "[Telefon]" in p["transcript"][0]["text"]
        assert p["markdown"].startswith("# ")

        hits = c.tool("search", query="dienstplan")["hits"]
        assert {h["meeting_id"] for h in hits} == {"m-2"}
        assert c.tool("search", query="Lena")["hits"] == []             # Geschwärztes ist nicht auffindbar
        assert c.tool("search", query="14:30 wieder")["hits"][0]["field"].startswith("Transkript")

        tasks = c.tool("open_tasks")["tasks"]
        assert [t["id"] for t in tasks][:2] == ["t-9", "t-1"]           # früheste Frist zuerst
        assert "t-3" not in [t["id"] for t in tasks]                    # erledigt
        assert [t["id"] for t in c.tool("open_tasks", owner="anna")["tasks"]] == ["t-9"]

        err = c.tool("get_protocol", id="gibt-es-nicht")
        assert err["isError"] and "list_meetings" in err["content"][0]["text"]
        assert c.call("tools/call", {"name": "delete_all", "arguments": {}})["error"]["code"] == -32602
        assert c.call("unbekannt")["error"]["code"] == -32601
        c.p.stdin.write(b"{kaputt\n")
        c.p.stdin.flush()
        assert c.recv()["error"]["code"] == -32700
    finally:
        c.close()


def test_mcp_full_text_opt_in(library):
    c = Client(library, full=True)
    try:
        c.call("initialize", {"protocolVersion": "2024-11-05", "capabilities": {}, "clientInfo": {"name": "t"}})
        p = c.tool("get_protocol", id="m-1")
        assert "Lena Schulz" in p["overview"] and not p["anonymized"]
    finally:
        c.close()
