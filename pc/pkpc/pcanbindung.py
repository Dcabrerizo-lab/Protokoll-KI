"""Anbindungen auch am PC ohne Hausserver (Outlook, To Do, Planner, Teams, Notion, Slack, E-Mail, Webhook).

Gleicher Code und gleiche Regeln wie am Hausserver (connect/): standardmäßig aus, Ziele einrichten unter
„Anbindungen“ (eigene Seite im Programmfenster), Senden nur über „Teilen an …“ mit ausdrücklicher Bestätigung.
Einstellungen in <Programmdaten>/anbindungen/anbindungen.json (nur für den eigenen Benutzer lesbar).
"""
from __future__ import annotations

import json
import logging
import re
from pathlib import Path

from . import hausanbindung
from .model import meeting_to_json
from .paths import app_data

log = logging.getLogger("pkpc")


class _Cfg:
    def __init__(self):
        self.data = {"name": "PC", "devices": {}}

    @staticmethod
    def is_protected(_did) -> bool:
        return False


class PcHaus:
    """Das, was hausanbindung von einem Server braucht – ohne Geräte, Bot und Netzwerkzugang von außen."""

    def __init__(self, root: Path | None = None):
        self.root = root or (app_data() / "anbindungen")
        self.root.mkdir(parents=True, exist_ok=True)
        self.cfg = _Cfg()
        self.connect = hausanbindung.Connect(self)
        self.bots = None


class _Adapter:
    """Übersetzt die Antwort-Hilfen des PC-Handlers (obj, code) auf die des Hausservers (code, obj)."""

    def __init__(self, h):
        self.h = h
        self.headers = h.headers
        self.rfile = h.rfile

    def _json(self, code, obj):
        return self.h._json(obj, code)

    def _err(self, code, msg):
        return self.h._json({"error": msg}, code)

    def _admin(self, _q) -> bool:
        return self.h._authorized()


_pc: PcHaus | None = None


def pc() -> PcHaus:
    global _pc
    if _pc is None:
        _pc = PcHaus()
    return _pc


def sharing_on() -> bool:
    """Anbindungen eingeschaltet (Teilen an Outlook, Planner … möglich). Für die Datenschutz-Aussage der Oberfläche."""
    try:
        return bool(pc().connect.store.enabled)
    except Exception:  # noqa: BLE001
        return False


def handle(h, app, method: str, path: str) -> bool:
    """True, wenn beantwortet. Aufruf erst nach der Prüfung des Programm-Schlüssels (h._authorized())."""
    if path == "/anbindung.js" and method == "GET":
        h._send(200, _SHARE_JS.encode("utf-8"), "text/javascript; charset=utf-8")
        return True
    if path == "/anbindungen" and method == "GET":
        page = page_html(pc())
        h._send(200, page.encode("utf-8"), "text/html; charset=utf-8")
        return True
    if path.startswith("/admin/connect"):
        a = _Adapter(h)
        try:
            hausanbindung._admin(a, pc(), method, path)
        except Exception as e:  # noqa: BLE001
            from .connect.net import ConnectorError       # noqa: PLC0415
            if isinstance(e, (ValueError, ConnectorError)):
                a._err(400, str(e))
            else:
                log.exception("Anbindungen")
                a._err(500, "Interner Fehler")
        return True
    if path == "/api/connect/targets" and method == "GET":
        st = pc().connect.store
        h._json({"enabled": st.enabled, "targets": st.public_targets(False),
                 "allowedMailDomains": st.data.get("allowedMailDomains") or []})
        return True
    m = re.fullmatch(r"/api/connect/share/(\w+)", path)
    if m and method == "GET":
        j = pc().connect.sharer.get(m.group(1), "pc")
        h._json(j.public() if j else {"error": "unbekannt"}, 200 if j else 404)
        return True
    if path == "/api/connect/share" and method == "POST":
        from .connect.share import PolicyError                # noqa: PLC0415
        b = hausanbindung._read_json(_Adapter(h), 65536)
        mt = app.lib.get(str(b.get("meetingId") or ""))
        if mt is None:
            h._json({"error": "Besprechung unbekannt"}, 404)
            return True
        b["meeting"] = meeting_to_json(mt)
        try:
            job = pc().connect.sharer.start(b, "pc", "PC", False)
        except PolicyError as e:
            h._json({"error": str(e)}, 403)
            return True
        h._json(job.public(), 202)
        return True
    return False


def page_html(haus: PcHaus) -> str:
    return f"""<!doctype html><html lang="de"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1"><title>Anbindungen · Protokoll KI</title>
<style>body{{font-family:system-ui,sans-serif;max-width:860px;margin:24px auto;padding:0 16px;color:#1d2433;background:#f5f6f8}}
section{{background:#fff;border-radius:12px;padding:16px 20px;margin:16px 0;box-shadow:0 1px 3px #0001}}
table{{width:100%;border-collapse:collapse}}td,th{{text-align:left;padding:6px 4px;border-bottom:1px solid #eee}}</style></head><body>
<h1>Anbindungen am PC</h1>
<p>Hier richten Sie Ziele ein, an die Sie Protokolle und Aufgaben aus dem Programm heraus senden können
(„🔗 Teilen an …“ bei einer Besprechung). Ohne Einrichtung und solange „Anbindungen erlauben“ aus ist, bleibt
alles offline.</p>
<script>const t=new URLSearchParams(location.search).get('t');let editing=false;</script>
{hausanbindung.admin_section(haus, with_bot=False)}
</body></html>"""


def share_js() -> str:
    """Dialog „Teilen an …“ für die Oberfläche (nutzt api(), modal(), esc() aus index.html)."""
    return _SHARE_JS


_SHARE_JS = r"""
async function shareServices(mid) {
  const t = await api('/api/connect/targets');
  if (!t.enabled || !t.targets.length) {
    modal(`<h2>Teilen an …</h2><p>Noch keine Ziele eingerichtet oder Anbindungen ausgeschaltet. Unter
      <b>Anbindungen</b> lassen sich Outlook, Planner, Teams, Notion, Slack, E-Mail oder ein Webhook einrichten.
      Standardmäßig bleibt alles offline.</p><div class="row"><span class="spacer"></span>
      <button class="btn" onclick="closeModal()">Schließen</button>
      <button class="btn primary" onclick="window.open('/anbindungen?t='+encodeURIComponent(TOKEN))">Anbindungen einrichten</button></div>`);
    return;
  }
  const m = await api('/api/meeting/' + mid);
  const tasks = (m.tasks || []).filter(x => !x.done && (x.text || '').trim());
  const LV = {aufgaben: 'Nur Aufgaben', ergebnis: 'Ergebnisprotokoll mit Aufgaben', wort: 'Ergebnisprotokoll mit Wortprotokoll'};
  modal(`<h2>Teilen an …</h2>
    <p style="color:#b00020">Inhalte verlassen dabei den PC und liegen danach beim gewählten Dienst. Bitte vorher prüfen,
      ob das Protokoll stimmt und das Teilen zulässig ist.</p>
    <div class="field"><label>Ziele</label>${t.targets.map(x => `<label class="row" style="margin:4px 0"><input type="checkbox" class="svT" value="${esc(x.id)}" data-email="${x.email ? 1 : 0}" data-rec="${esc((x.defaultRecipients || []).join(', '))}" data-levels="${esc(x.levels.join(','))}" data-tasks="${x.tasksOnly ? 1 : 0}"> ${esc(x.label)} <span class="muted">${esc(x.service)}${x.tasksOnly ? ' · nur Aufgaben' : ''}</span></label>`).join('')}</div>
    <div class="field"><label>Umfang</label><select id="svLevel">${Object.entries(LV).map(([k, l]) => `<option value="${k}" ${k === 'ergebnis' ? 'selected' : ''}>${l}</option>`).join('')}</select></div>
    ${tasks.length ? `<div class="field"><label>Aufgaben</label>${tasks.map(x => `<label class="row" style="margin:2px 0"><input type="checkbox" class="svTask" value="${esc(x.id)}" checked> ${esc(x.text)}</label>`).join('')}</div>` : ''}
    <div class="field" id="svMailBox" style="display:none"><label>E-Mail an (mehrere mit Komma)</label><input id="svMail" style="width:100%"></div>
    <div class="field"><label>Kurze Nachricht (optional)</label><input id="svNote" maxlength="500" style="width:100%"></div>
    <label class="row"><input type="checkbox" id="svOk"> Ich habe den Inhalt geprüft und darf ihn teilen.</label>
    <p id="svMsg"></p>
    <div class="row"><button class="btn ghost small" onclick="window.open('/anbindungen?t='+encodeURIComponent(TOKEN))">Anbindungen einrichten …</button>
    <span class="spacer"></span><button class="btn" onclick="closeModal()">Abbrechen</button>
    <button class="btn primary" id="svSend" onclick="shareServicesSend('${esc(mid)}')">Jetzt senden</button></div>`);
  document.querySelectorAll('.svT').forEach(c => c.onchange = () => {
    const sel = [...document.querySelectorAll('.svT:checked')];
    const mail = sel.some(x => x.dataset.email === '1');
    document.getElementById('svMailBox').style.display = mail ? '' : 'none';
    if (mail && !document.getElementById('svMail').value) document.getElementById('svMail').value =
      [...new Set(sel.filter(x => x.dataset.email === '1').flatMap(x => x.dataset.rec.split(', ').filter(Boolean)))].join(', ');
  });
}
async function shareServicesSend(mid) {
  const msg = document.getElementById('svMsg');
  if (!document.getElementById('svOk').checked) { msg.textContent = 'Bitte bestätigen, dass Sie den Inhalt geprüft haben.'; return; }
  const targets = [...document.querySelectorAll('.svT:checked')].map(x => x.value);
  if (!targets.length) { msg.textContent = 'Bitte mindestens ein Ziel wählen.'; return; }
  document.getElementById('svSend').disabled = true;
  try {
    let r = await api('/api/connect/share', {meetingId: mid, targets, confirmed: true, level: document.getElementById('svLevel').value,
      taskIds: [...document.querySelectorAll('.svTask:checked')].map(x => x.value),
      recipients: (document.getElementById('svMail').value || '').split(/[,;\s]+/).filter(Boolean),
      note: document.getElementById('svNote').value});
    const show = r => msg.innerHTML = r.results.map(x => `${x.status === 'ok' ? '✓' : x.status === 'fehler' ? '✗' : '…'} ${esc(x.label)}: ${esc(x.text)}`).join('<br>');
    for (let i = 0; i < 180 && !r.done; i++) { show(r); await new Promise(z => setTimeout(z, 1000)); r = await api('/api/connect/share/' + r.shareId); }
    show(r);
  } catch (e) { msg.textContent = e.message || String(e); document.getElementById('svSend').disabled = false; }
}
"""
