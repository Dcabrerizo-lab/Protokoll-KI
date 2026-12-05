"""PC-Oberfläche (index.html) im echten Browser: Ordner anlegen, Notiz-Dialog, Eintrag im Ordner, Verschieben,
Ordner-Filter in der Liste, Verlauf exportieren, Löschen nur mit Bestätigung, Papierkorb. Ohne Mikrofon/Modelle."""
import os
import threading
from http.server import ThreadingHTTPServer
from pathlib import Path

import pytest

from pkpc import notiz as N
from pkpc.model import Segment, Speaker, Summary, TaskItem, Topic


def _browser_ok() -> bool:
    try:
        import playwright  # noqa: F401
    except ImportError:
        return False
    exe = os.environ.get("PK_BOT_CHROMIUM")
    return bool(exe and Path(exe).exists())


@pytest.fixture()
def pc(tmp_path, monkeypatch):
    monkeypatch.setenv("PK_DATA_DIR", str(tmp_path / "data"))
    monkeypatch.setenv("PK_OUTPUT_DIR", str(tmp_path / "docs"))
    monkeypatch.setenv("PK_MODELS_DIR", str(tmp_path / "models"))
    monkeypatch.setenv("PK_NO_MEETING_DETECT", "1")
    from pkpc import server
    app = server.App()
    app.proc.enqueue = lambda *a, **k: None
    srv = ThreadingHTTPServer(("127.0.0.1", 0), server.make_handler(app))
    threading.Thread(target=srv.serve_forever, daemon=True).start()
    yield app, f"http://127.0.0.1:{srv.server_address[1]}/?t={app.token}"
    srv.shutdown()
    if hasattr(app.retention, "stop"):
        app.retention.stop()


def _note(app, title, at, fid=""):
    m = app.lib.create(title, status="DONE", created_at=at)
    return app.lib.save(m.copy(kind=N.KIND_NOTE, folder_id=fid, segments=[Segment(0, 0, 3, "Frau Meier war unruhig.")],
                               speakers=[Speaker(0, "Anna")], summary=Summary("Frau Meier war unruhig.",
                                                                              [Topic("Beobachtung", ["Unruhig."], [0])]),
                               tasks=[TaskItem("Hausarzt anrufen", "Anna", "Montag", id="t1")],
                               custom_template_id="notiz-pflege", template_chosen=True))


@pytest.mark.skipif(not _browser_ok(), reason="Playwright/Chromium fehlt")
def test_ordner_und_notiz_in_der_pc_oberflaeche(pc):
    from playwright.sync_api import sync_playwright
    app, url = pc
    loose = _note(app, "Pflegebericht ohne Ordner", 1_796_000_000_000)
    other = app.lib.create("Teamsitzung", status="DONE", created_at=1_796_100_000_000)
    errors = []
    with sync_playwright() as pw:
        b = pw.chromium.launch(executable_path=os.environ["PK_BOT_CHROMIUM"])
        page = b.new_page()
        page.on("pageerror", lambda e: errors.append(str(e)))
        page.on("dialog", lambda d: d.accept())
        page.goto(url)
        page.wait_for_selector("#wayNote")
        # Ordner anlegen
        page.click("#wayFolders button")
        page.click("#folderCreate")
        page.fill("#folderName", "Frau Meier")
        page.select_option("#folderType", "klient")
        page.click("#folderSave")
        page.wait_for_selector("#folderNote")
        f = next(x for x in app.lib.folders.all() if x.name == "Frau Meier")
        assert f.type == "klient"
        # Notiz-Dialog aus dem Ordner: Ordner vorausgewählt
        page.click("#folderNote")
        page.wait_for_selector("#noteFolder")
        assert page.input_value("#noteFolder") == f.id
        page.click("text=Abbrechen")
        # vorhandene Notiz über die Besprechungsansicht in den Ordner verschieben
        page.click(f"text=Pflegebericht ohne Ordner")
        page.wait_for_selector("#btnFolder")
        page.click("#btnFolder")
        page.select_option("#moveFolder", f.id)
        page.click("#moveGo")
        page.wait_for_function(f"() => document.querySelector('#btnFolder') && "
                               f"document.querySelector('#btnFolder').textContent.includes('Frau Meier')")
        assert app.lib.get(loose.id).folder_id == f.id
        # Ordner-Filter in der Liste
        page.wait_for_selector("#fFolder")
        page.select_option("#fFolder", f.id)
        items = page.locator("#list .item").all_inner_texts()
        assert any("Pflegebericht ohne Ordner" in t for t in items) and not any("Teamsitzung" in t for t in items)
        page.select_option("#fFolder", "")
        # Ordneransicht: Eintrag, offene Aufgabe, Export
        page.evaluate("openFolders()")
        page.click("[data-folder='Frau Meier']")
        page.wait_for_selector(f"[data-entry='{loose.id}']")
        assert "Hausarzt anrufen" in page.inner_text("#folderTasks")
        page.click("#folderPdf")
        page.wait_for_function("() => document.querySelector('#toast').classList.contains('on')")
        assert list((Path(app.docs) / "Ordner" / "Frau Meier").glob("*.pdf"))
        # Löschen: erst Bestätigung, dann Papierkorb
        page.click("#folderDelete")
        page.wait_for_selector("#folderDeleteConfirm")
        assert app.lib.folders.get(f.id) is not None
        page.click("#folderDeleteConfirm")
        page.wait_for_selector("#trashOpen")
        assert app.lib.folders.get(f.id) is None and app.lib.get(loose.id) is None
        page.click("#trashOpen")
        page.wait_for_selector("#trashList")
        page.click("#trashList >> text=Wiederherstellen")
        page.wait_for_function("() => document.querySelector('#trashList') && "
                               "document.querySelector('#trashList').innerText.includes('leer')")
        assert app.lib.get(loose.id) is not None and app.lib.get(other.id) is not None
        b.close()
    assert not errors, errors
