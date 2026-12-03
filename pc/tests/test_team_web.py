"""Web-Ansicht des Teambereichs im echten Browser (Chromium über Playwright, falls vorhanden)."""
import json
import shutil
import subprocess
from pathlib import Path

import pytest

from pkpc import team
from test_team import _join, _new_team, server  # noqa: F401  (Fixture)


def _playwright() -> bool:
    if not shutil.which("node"):
        return False
    return subprocess.run(["node", "-e", "require('playwright')"], capture_output=True).returncode == 0


@pytest.mark.skipif(not _playwright(), reason="node/playwright fehlt")
def test_web_view_end_to_end(server, tmp_path):  # noqa: F811
    haus, url = server
    anna = _new_team(haus, url, "Team Puckenhof")
    rid = anna.add_task("Dienstplan Januar erstellen", owner="Ben", due="2026-12-15",
                        meetingTitle="Teamsitzung Dezember", meetingDate=1764590000000)
    pid = team.new_record_id("protocol")
    anna.change(pid, {"kind": "protocol", "title": "Teamsitzung Dezember", "date": 1764590000000,
                      "template": "Teamsitzung", "participants": ["Anna", "Ben"],
                      "overview": "Dienstplan und Weihnachtsfeier besprochen.",
                      "topics": [{"title": "Dienstplan", "points": ["Januar wird bis Mitte Dezember erstellt."]}],
                      "decisions": ["Weihnachtsfeier am 19.12."], "openPoints": [], "taskIds": [rid],
                      "sharedBy": "Anna"})
    anna.send_message("Bitte den Dienstplan bis Freitag prüfen", ref={"kind": "task", "id": rid})
    anna.sync()
    code = haus.teams.invite(anna.m.team_id, anna.m.token, "edit", 1)["code"]
    inv = team.Invite([url], haus.fingerprint, anna.m.team_id, code, anna.m.key, "Team Puckenhof")
    out = tmp_path / "web.json"
    js = Path(__file__).parent / "web" / "team_e2e.js"
    subprocess.run(["node", str(js), team.web_link(url, inv), str(out)], timeout=180, check=False,
                   env={**__import__("os").environ, "NODE_PATH": subprocess.run(
                       ["npm", "root", "-g"], capture_output=True, text=True).stdout.strip()})
    res = json.loads(out.read_text())
    assert res["errors"] == [], res
    assert res["steps"] == ["joined", "checked", "added", "protocol", "members", "inbox", "revisit"], res
    # Schlüssel liegt im Browser, aber der Server bekam ihn nie
    assert anna.m.key in res["storage"]
    assert anna.m.key not in (haus.root / "teams" / f"{anna.m.team_id}.json").read_text()
    anna.sync()
    tasks = {v["text"]: v for _, v in anna.tasks()}
    assert tasks["Dienstplan Januar erstellen"]["done"] is True
    assert tasks["Dienstplan Januar erstellen"]["doneBy"] == "Clara Web"
    new = tasks["Getränke für die Feier bestellen"]
    assert new["owner"] == "Clara Web" and new["due"] == "2026-12-18" and not new["done"]
    assert [v["text"] for _, v in anna.messages()] == ["Bitte den Dienstplan bis Freitag prüfen", "Mache ich, danke!"]
    names = [v.get("name") for k, v in anna.state.records.items() if k.startswith("m-")]
    assert "Clara Web" in names
    for p in tmp_path.glob("web-*.png"):
        shutil.copy(p, Path("/tmp") / p.name) if Path("/tmp").exists() else None
