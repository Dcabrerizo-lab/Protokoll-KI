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
