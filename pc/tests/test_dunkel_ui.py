"""L6 (P2026-12-61): die PC-Oberfläche hatte kein dunkles Design. Jetzt folgt sie der Systemeinstellung, mit lesbaren
Kontrasten (WCAG AA 4,5 : 1) auf allen Flächen, wie die Android-App im Dunkelmodus."""
import os
import re

import pytest

from test_notiz_ui import _browser_ok, pc  # noqa: F401  (Fixture)

# Elemente, deren Schrift gegen die tatsächliche Hintergrundfarbe darunter geprüft wird. Der rote Aufnahme-Knopf
# (Aufnahme-Rot wie am Handy, große Fläche) ist ausgenommen.
_CHECKS = ["body", "aside .brand b", "aside .group", ".offline", "h1", ".muted", ".way b", ".way p", ".btn:not(.rec)",
           ".btn.primary", ".btn.online", ".chip", ".tabs button.on", "table.tasks td", ".utt .who"]

_JS = """(sels) => {
  const rgb = s => (s.match(/[\\d.]+/g) || []).map(Number);
  const bgOf = el => { for (let e = el; e; e = e.parentElement) { const c = rgb(getComputedStyle(e).backgroundColor);
      if (c.length >= 3 && (c.length < 4 || c[3] > 0.5)) return c.slice(0, 3); } return [255, 255, 255]; };
  const lum = c => { const v = c.map(x => { x /= 255; return x <= 0.03928 ? x / 12.92 : Math.pow((x + 0.055) / 1.055, 2.4); });
      return 0.2126 * v[0] + 0.7152 * v[1] + 0.0722 * v[2]; };
  const out = {};
  for (const s of sels) { const el = document.querySelector(s); if (!el || !el.offsetParent && s !== "body") continue;
    const a = lum(rgb(getComputedStyle(el).color).slice(0, 3)), b = lum(bgOf(el));
    out[s] = (Math.max(a, b) + 0.05) / (Math.min(a, b) + 0.05); }
  out.__bg = rgb(getComputedStyle(document.body).backgroundColor);
  return out; }"""


@pytest.mark.skipif(not _browser_ok(), reason="Playwright/Chromium fehlt")
@pytest.mark.parametrize("scheme", ["light", "dark"])
def test_p61_dunkles_design_folgt_system_und_ist_lesbar(pc, tmp_path, scheme):  # noqa: F811
    from playwright.sync_api import sync_playwright
    from pkpc.model import Segment, Speaker, Summary, TaskItem, Topic
    app, url = pc
    m = app.lib.create("Teamsitzung Nord", status="DONE", created_at=1_796_100_000_000)
    app.lib.save(m.copy(segments=[Segment(0, 0, 3, "Herr Brandt schickt die Angebote.")], speakers=[Speaker(0, "Anna")],
                        summary=Summary("Kurz.", [Topic("Bus", ["Angebote."], [0])]),
                        tasks=[TaskItem("Angebote schicken", "Herr Brandt", "morgen", id="t1")]))
    shots = os.environ.get("PK_SHOT_DIR", str(tmp_path))
    errors = []
    with sync_playwright() as pw:
        b = pw.chromium.launch(executable_path=os.environ["PK_BOT_CHROMIUM"])
        page = b.new_page(viewport={"width": 1280, "height": 860}, color_scheme=scheme)
        page.on("pageerror", lambda e: errors.append(str(e)))
        page.goto(url)
        page.wait_for_selector("#wayNote")
        start = page.evaluate(_JS, _CHECKS)
        page.screenshot(path=f"{shots}/pc-start-{scheme}.png")
        page.click("aside .item")
        page.wait_for_selector(".tabs")
        result = page.evaluate(_JS, _CHECKS)
        page.screenshot(path=f"{shots}/pc-protokoll-{scheme}.png")
        page.click("button[title='Einstellungen']")
        page.wait_for_selector(".stsec")
        modal = page.evaluate(_JS, ["#modalBox", ".stsec>summary", ".sthead h2", "#modalBox .muted", "#modalBox label"])
        page.screenshot(path=f"{shots}/pc-einstellungen-{scheme}.png")
        b.close()
    assert not errors, errors
    dark = sum(start["__bg"]) < 3 * 60
    assert dark == (scheme == "dark"), start["__bg"]
    schwach = {k: round(v, 2) for d in (start, result, modal) for k, v in d.items() if k != "__bg" and v < 4.5}
    assert not schwach, schwach


def test_p61_keine_festen_hellen_flaechen_ohne_dunkle_fassung():
    """Jede Regel mit fest heller Fläche (#fff, #F…) hat im Dunkelblock eine Gegenregel; Inline-Farben nur über Variablen."""
    from pathlib import Path
    html = (Path(__file__).resolve().parents[1] / "pkpc" / "ui" / "index.html").read_text("utf-8")
    css = html.split("<style>", 1)[1].split("</style>", 1)[0]
    light, dark = css.split("@media (prefers-color-scheme:dark){", 1)
    hell = re.compile(r"background:(?:#fff\b|#F[0-9A-F]{5}|#E[0-9A-F]{5}|linear-gradient\([^)]*#F)", re.I)
    fehlt = []
    for sel, body in re.findall(r"([^{}]+)\{([^{}]*)\}", light):
        if hell.search(body):
            for one in sel.split(","):
                if one.strip() not in dark and not one.strip().startswith(":root"):
                    fehlt.append(one.strip())
    assert not fehlt, fehlt
    assert 'name="color-scheme" content="light dark"' in html
