"""PC-Einstellungen im echten Browser (P2026-12-39): Bereiche statt einer langen Liste, Schließen oben,
Speichern immer sichtbar, Technik fürs Fachsystem nur bei passendem Arbeitsfeld, keine Modellnamen."""
import os

import pytest

from test_notiz_ui import _browser_ok, pc  # noqa: F401  (Fixture)


@pytest.mark.skipif(not _browser_ok(), reason="Playwright/Chromium fehlt")
def test_p39_einstellungen_in_bereichen_fuer_laien(pc, tmp_path):  # noqa: F811
    from playwright.sync_api import sync_playwright
    app, url = pc
    errors = []
    with sync_playwright() as pw:
        b = pw.chromium.launch(executable_path=os.environ["PK_BOT_CHROMIUM"])
        page = b.new_page(viewport={"width": 1280, "height": 860})
        page.on("pageerror", lambda e: errors.append(str(e)))
        page.goto(url)
        page.wait_for_selector("#wayNote")
        page.click("button[title='Einstellungen']")
        page.wait_for_selector(".stsec")
        text = page.inner_text("#modalBox")
        for bad in ("Parakeet", "Qwen", "kompakter gespeichert", "mit Nullen", "verlassen den PC nie"):
            assert bad not in text, bad
        assert page.locator(".stsec").count() >= 5
        # Arbeitsfeld Verein: keine Fachsystem-Felder; Medizin: sichtbar, GDT nur dort
        page.select_option("#stBranche", "VEREIN")
        assert not page.is_visible("#stItBox")
        page.select_option("#stBranche", "MEDIZIN")
        assert page.is_visible("#stItBox")
        page.click("#stItBox summary")
        assert page.is_visible("#stGdtBox")
        page.select_option("#stFachZiel", "pflege")
        assert not page.is_visible("#stGdtBox")
        page.screenshot(path=os.environ.get("PK_SHOT_DIR", str(tmp_path)) + "/einstellungen.png", full_page=False)
        # Speichern ist ohne Scrollen sichtbar und speichert
        assert page.locator(".stfoot .btn.primary").is_visible()
        page.fill("#stOrg", "Sozialstation Nord")
        page.click(".stfoot .btn.primary")
        page.wait_for_function("() => !document.querySelector('#modal').classList.contains('on')")
        assert app.settings.value.organization == "Sozialstation Nord" and app.settings.value.branche == "MEDIZIN"
        # Schließen-Kreuz oben
        page.click("button[title='Einstellungen']")
        page.click(".sthead button")
        page.wait_for_function("() => !document.querySelector('#modal').classList.contains('on')")
        assert "für Windows" not in page.inner_text("aside") or os.name == "nt"
        # P2026-12-40: Aussage zum Datenfluss folgt dem tatsächlichen Stand (Anbindungen an/aus)
        assert page.inner_text("#offlineText") == "Offline · bleibt auf diesem PC"
        assert "bleiben auf diesem PC" in page.evaluate("() => { S.sharingOn = false; return privacyLine(); }")
        assert "Teilen" in page.evaluate("() => { S.sharingOn = true; return privacyLine(); }")
        b.close()
    assert not errors, errors


def test_p50_keine_funktion_doppelt_definiert():
    """P2026-12-50: Zusammenführungsfehler: renderResult & Co. standen zweimal in index.html, die alte Fassung gewann
    und die neue Knopfleiste (L5) wirkte nie. Gilt für alle Oberflächen-Dateien."""
    import collections
    import re
    from pathlib import Path
    ui = Path(__file__).resolve().parents[1] / "pkpc" / "ui"
    for f in list(ui.rglob("*.html")) + list(ui.rglob("*.js")):
        names = re.findall(r"^\s*(?:async\s+)?function\s+(\w+)\s*\(", f.read_text("utf-8"), re.M)
        doppelt = [k for k, v in collections.Counter(names).items() if v > 1]
        assert not doppelt, f"{f.name}: {doppelt}"


@pytest.mark.skipif(not _browser_ok(), reason="Playwright/Chromium fehlt")
def test_p50_knopfleiste_am_fertigen_protokoll(pc):  # noqa: F811
    from playwright.sync_api import sync_playwright
    from pkpc.model import Segment, Speaker, Summary, TaskItem, Topic
    app, url = pc
    m = app.lib.create("Teamsitzung Nord", status="DONE", created_at=1_796_100_000_000)
    app.lib.save(m.copy(segments=[Segment(0, 0, 3, "Herr Brandt schickt die Angebote.")], speakers=[Speaker(0, "Anna")],
                        summary=Summary("Kurz.", [Topic("Bus", ["Angebote."], [0])]),
                        tasks=[TaskItem("Angebote schicken", "Herr Brandt", "morgen", id="t1")]))
    errors = []
    with sync_playwright() as pw:
        b = pw.chromium.launch(executable_path=os.environ["PK_BOT_CHROMIUM"])
        page = b.new_page(viewport={"width": 1280, "height": 860})
        page.on("pageerror", lambda e: errors.append(str(e)))
        page.goto(url)
        page.wait_for_selector("#wayNote")
        page.click("text=Teamsitzung Nord")
        page.wait_for_selector("details.more")
        main = page.inner_text("main")
        for bad in ("📊", "📝", "📄", "🕶️", "Aufgaben (CSV)"):
            assert bad not in main, bad
        assert main.count("📁") <= 1               # nur noch die Ordner-Zuordnung oben, kein zweiter Ordner-Knopf
        assert page.locator("text=Weitere Dateien und Aktionen").count() == 1
        assert page.locator("text=Schlagworte").count() == 1           # vollständige Fassung (Schlagworte, Reiter)
        assert page.locator(".tabs button").count() >= 4
        page.click("text=Weitere Dateien und Aktionen")
        assert page.is_visible("text=Aufgaben für Excel") and page.is_visible("text=Ergebnisordner öffnen")
        page.screenshot(path=os.environ.get("PK_SHOT_DIR", "/tmp") + "/protokoll-knoepfe.png")
        b.close()
    assert not errors, errors


@pytest.mark.skipif(not _browser_ok(), reason="Playwright/Chromium fehlt")
def test_p58_abgleich_nur_mit_aufgaben_erkennen(pc):  # noqa: F811
    """P2026-12-58 (Fable N11): „Offene Aufgaben … abgleichen“ war bedienbar, obwohl „Aufgaben erkennen“ aus war
    (Android und iPhone sperren es)."""
    from playwright.sync_api import sync_playwright
    app, url = pc
    with sync_playwright() as pw:
        b = pw.chromium.launch(executable_path=os.environ["PK_BOT_CHROMIUM"])
        page = b.new_page(viewport={"width": 1280, "height": 860})
        page.goto(url)
        page.wait_for_selector("#wayNote")
        page.click("button[title='Einstellungen']")
        page.wait_for_selector("#stTasks", state="attached")
        assert not page.locator("#stTrack").is_disabled()
        page.locator("#stTasks").evaluate("e => { e.checked = false; e.dispatchEvent(new Event('change')); }")
        assert page.locator("#stTrack").is_disabled()
        page.click(".stfoot .btn.primary")
        page.wait_for_function("() => !document.querySelector('#modal').classList.contains('on')")
        assert app.settings.value.detect_tasks is False
        page.click("button[title='Einstellungen']")
        page.wait_for_selector("#stTasks", state="attached")
        assert page.locator("#stTrack").is_disabled()
        page.locator("#stTasks").evaluate("e => { e.checked = true; e.dispatchEvent(new Event('change')); }")
        assert not page.locator("#stTrack").is_disabled()
        b.close()
