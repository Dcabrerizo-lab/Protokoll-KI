"""Schnittstellen und Verwaltung für Anbindungen (connect/) und Meeting-Bot (meetingbot/) am Hausserver.

hausserver.py ruft nur attach(haus) und handle(...) auf; alles andere steht hier, damit sich die Teile
unabhängig weiterentwickeln lassen.
"""
from __future__ import annotations

import html
import json
import logging
import threading

from . import connect as cn
from .connect import microsoft, store as cstore
from .connect.net import ConnectorError
from .connect.share import PolicyError, Sharer
from .meetingbot import BotError, Bots, platforms

log = logging.getLogger("pkpc")
API = "/api/v1"


class Connect:
    def __init__(self, haus):
        self.store = cstore.Store(haus.root)
        self.sharer = Sharer(self.store, lambda: haus.cfg.data.get("name", ""))
        self.login = microsoft.DeviceLogin()
        threading.Thread(target=self._prune_loop, daemon=True).start()

    def _prune_loop(self):
        import time  # noqa: PLC0415
        while True:
            try:
                self.store.prune_sent()
            except Exception:  # noqa: BLE001
                log.exception("Anbindungen aufräumen")
            time.sleep(86400)


def attach(haus, bot_run=None) -> None:
    haus.connect = Connect(haus)
    haus.bots = Bots(haus, run_fn=bot_run)


# ------------------------------------------------------------------ Routen

def handle(h, haus, method: str, path: str, q: dict) -> bool:
    """True, wenn die Anfrage hier beantwortet wurde."""
    if not (path.startswith((f"{API}/connectors", f"{API}/share", f"{API}/bot", "/admin/connect", "/admin/bot"))):
        return False
    if not hasattr(haus, "connect"):
        attach(haus)
    try:
        if path.startswith("/admin/"):
            if not h._admin(q):
                h._err(403, "Kein Zugriff")
                return True
            _admin(h, haus, method, path)
        else:
            did = h._device()
            if not did:
                h._err(401, "Gerät nicht gekoppelt")
                return True
            _device_api(h, haus, method, path, did)
    except (PolicyError, BotError, platforms.LinkError) as e:
        h._err(400 if not isinstance(e, PolicyError) else 403, str(e))
    except ConnectorError as e:
        h._json(502, {"error": str(e)})
    except (ValueError, KeyError, TypeError) as e:
        h._err(400, f"Ungültige Anfrage: {e}")
    except Exception:  # noqa: BLE001
        log.exception("Anfrage Anbindungen/Bot fehlgeschlagen")
        h._err(500, "Interner Fehler des Hausservers")
    return True


def _device_api(h, haus, method: str, path: str, did: str) -> None:
    protected = haus.cfg.is_protected(did)
    dname = haus.cfg.data["devices"].get(did, {}).get("name", "Gerät")
    c: Connect = haus.connect
    if path == f"{API}/connectors" and method == "GET":
        return h._json(200, {"enabled": c.store.enabled, "targets": c.store.public_targets(protected),
                             "levels": [{"id": k, "label": v} for k, v in cn.LEVEL_LABELS.items()],
                             "allowedMailDomains": c.store.data.get("allowedMailDomains") or [],
                             "notice": "Teilen sendet Inhalte an einen Dienst außerhalb des Geräts. "
                                       "Nur nach Prüfung und mit Einverständnis der Beteiligten."})
    if path == f"{API}/share" and method == "POST":
        b = _read_json(h, 16 << 20)                 # Besprechung mit Wortprotokoll kann groß sein
        job = c.sharer.start(b, did, "geschützt" if protected else dname, protected)
        return h._json(202, job.public())
    if path.startswith(f"{API}/share/") and method == "GET":
        j = c.sharer.get(path[len(API) + 7:], did)
        if j is None:
            return h._err(404, "Unbekannt oder abgelaufen")
        return h._json(200, j.public())
    bots: Bots = haus.bots
    if path == f"{API}/bot" and method == "GET":
        return h._json(200, dict(bots.info(), sessions=[s.public() for s in bots.mine(did)]))
    if path == f"{API}/bot/sessions" and method == "POST":
        b = _read_json(h, 65536)
        key = None
        if protected:
            from .hausserver import parse_job_key  # noqa: PLC0415
            key = parse_job_key(h.headers.get("X-Job-Key", ""))
        start = b.get("startAt")
        s = bots.create(did, str(b.get("url") or ""), str(b.get("title") or ""),
                        float(start) / 1000 if start else None, str(b.get("language") or "de"),
                        str(b.get("template") or ""), protected, key)
        return h._json(201, s.public())
    if path.startswith(f"{API}/bot/sessions/"):
        rest = path[len(API) + 14:].split("/")
        s = bots.get(rest[0], did)
        if s is None:
            return h._err(404, "Unbekannt")
        if method == "GET" and len(rest) == 1:
            return h._json(200, s.public())
        if method == "POST" and rest[1:] == ["stop"]:
            bots.cancel(s)
            return h._json(200, s.public())
        if method == "DELETE" and len(rest) == 1:
            bots.remove(s)
            return h._json(200, {"deleted": True})
    return h._err(404, "Unbekannt")


def _read_json(h, limit: int) -> dict:
    n = int(h.headers.get("Content-Length") or 0)
    if n < 0 or n > limit:      # -1 hieße „bis zum Verbindungsende lesen“ (Zufallstest: Anfrage hing)
        raise ValueError("zu groß")
    raw = h.rfile.read(n) if n else b""
    o = json.loads(raw or b"{}")
    if not isinstance(o, dict):
        raise ValueError("JSON-Objekt erwartet")
    return o


def _admin(h, haus, method: str, path: str) -> None:
    c: Connect = haus.connect
    bots: Bots | None = getattr(haus, "bots", None)
    if path.startswith("/admin/bot/") and bots is None:
        return h._err(404, "Unbekannt")
    if method == "GET" and path == "/admin/connect/state":
        return h._json(200, admin_state(haus))
    if method == "GET" and path == "/admin/connect/ms-poll":
        return h._json(200, c.login.poll(c.store))
    if method != "POST":
        return h._err(404, "Unbekannt")
    b = _read_json(h, 65536)
    if path == "/admin/connect/global":
        if "enabled" in b:
            c.store.set_enabled(bool(b["enabled"]))
            log.info("Anbindungen %s", "erlaubt" if b["enabled"] else "ausgeschaltet")
        if "allowedMailDomains" in b:
            c.store.set_mail_domains(b["allowedMailDomains"])
    elif path == "/admin/connect/target":
        tid = c.store.save_target(b)
        return h._json(200, dict(admin_state(haus), saved=tid))
    elif path == "/admin/connect/target-remove":
        c.store.remove_target(str(b.get("id") or ""))
    elif path == "/admin/connect/test":
        try:
            text = c.sharer.test(str(b.get("id") or ""))
        except ConnectorError as e:
            return h._json(502, {"error": str(e)})
        return h._json(200, {"ok": True, "text": text})
    elif path == "/admin/connect/ms-app":
        c.store.set_ms_app(str(b.get("clientId") or ""), str(b.get("tenant") or ""))
    elif path == "/admin/connect/ms-login":
        return h._json(200, c.login.start(c.store))
    elif path == "/admin/connect/ms-poll":
        return h._json(200, c.login.poll(c.store))
    elif path == "/admin/connect/ms-logout":
        c.store.ms_sign_out()
        log.info("Microsoft-Konto abgemeldet")
    elif path == "/admin/connect/ms-list":
        g = microsoft.Graph(c.store)
        what, xid = str(b.get("what") or ""), str(b.get("id") or "")
        items = {"todo": g.todo_lists, "plans": g.plans, "teams": g.teams}.get(what)
        if items:
            return h._json(200, {"items": items()})
        if what == "buckets":
            return h._json(200, {"items": g.buckets(xid)})
        if what == "channels":
            return h._json(200, {"items": g.channels(xid)})
        return h._err(400, "Unbekannte Liste")
    elif path == "/admin/bot/settings":
        bots.update_cfg(b)
        log.info("Meeting-Bot Einstellungen geändert (%s)", "an" if bots.enabled else "aus")
    elif path == "/admin/bot/send":
        did = str(b.get("deviceId") or "")
        if did not in haus.cfg.data["devices"]:
            raise BotError("Bitte das Gerät wählen, das das Protokoll erhalten soll")
        if haus.cfg.is_protected(did):
            raise BotError("Geräte von Gremien schicken den Bot selbst (geschützter Modus)")
        start = b.get("startAt")
        bots.create(did, str(b.get("url") or ""), str(b.get("title") or ""),
                    float(start) / 1000 if start else None, str(b.get("language") or "de"), source="verwaltung")
    elif path in ("/admin/bot/stop", "/admin/bot/remove"):
        s = bots.get(str(b.get("sessionId") or ""))
        if s:
            (bots.cancel if path.endswith("stop") else bots.remove)(s)
    else:
        return h._err(404, "Unbekannt")
    return h._json(200, admin_state(haus))


def admin_state(haus) -> dict:
    c: Connect = haus.connect
    ms = c.store.ms()
    from .connect import targets as tg  # noqa: PLC0415
    tl = c.store.admin_targets()
    for t in tl:
        t["missing"] = tg.ready(t["kind"], c.store.target(t["id"]))
    out = {"connect": {"enabled": c.store.enabled, "allowedMailDomains": c.store.data.get("allowedMailDomains") or [],
                        "targets": tl, "kinds": [{"id": k, "label": v["label"], "levels": list(v["levels"]),
                                                  "settings": v["settings"], "secrets": v["secrets"],
                                                  "ms": bool(v.get("ms"))} for k, v in cstore.KINDS.items()],
                        "microsoft": {"clientId": ms.get("clientId", ""), "tenant": ms.get("tenant") or "organizations",
                                      "connected": c.store.ms_connected(), "account": ms.get("account", ""),
                                      "login": c.login.public()}},
           "devices": [{"deviceId": k, "name": v.get("name", ""), "protected": haus.cfg.is_protected(k)}
                       for k, v in haus.cfg.data["devices"].items() if not v.get("blocked")]}
    if getattr(haus, "bots", None) is not None:
        out["bot"] = dict(haus.bots.info(), settings=_bot_settings(haus.bots.cfg()), sessions=haus.bots.snapshot())
    return out


def _bot_settings(c: dict) -> dict:
    return {k: v for k, v in c.items() if k != "enabled"} | {"enabled": bool(c.get("enabled"))}


# ------------------------------------------------------------------ Verwaltungsseite

def admin_section(haus, with_bot: bool = True) -> str:
    """Zwei Abschnitte für die Verwaltungsseite; Inhalt wird per JavaScript aus /admin/connect/state aufgebaut."""
    if not hasattr(haus, "connect"):
        attach(haus)
    state = json.dumps(admin_state(haus), ensure_ascii=False).replace("<", "\\u003c")
    levels = json.dumps(cn.LEVEL_LABELS, ensure_ascii=False)
    bot_html = """<section id="bot"><h2>Meeting-Bot (Teams, Zoom, Google Meet)</h2>
<p>Der Bot tritt Online-Besprechungen als erkennbarer Gast bei, schreibt mit und gibt die Aufnahme direkt in die
Auswertung dieses Servers. Ton und Protokoll bleiben im Haus. <b>Standardmäßig aus.</b> Er sendet weder Ton noch
Bild. Bitte alle Teilnehmenden vorab informieren (Einwilligung).</p><div id="botBox"></div></section>""" if with_bot else ""
    return f"""{bot_html}
<section id="anbindungen"><h2>Anbindungen (Outlook, Planner, Teams, Notion, Slack, Webhook)</h2>
<p><b>Achtung: Anbindungen senden Inhalte an Dienste außerhalb des Hauses.</b> Standardmäßig aus. Gesendet wird
nur, wenn jemand am Gerät ausdrücklich „Teilen an …“ wählt – nie automatisch – und höchstens in dem Umfang,
den Sie je Ziel erlauben. Gremien (geschützter Bereich) senden nur an ausdrücklich freigegebene Ziele.</p>
<div id="conBox"></div></section>
<script>
const ANB={state};const LEVELS={levels};
function esc(s){{return String(s==null?'':s).replace(/[&<>"']/g,c=>({{'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}})[c])}}
async function api(p,b){{const r=await fetch(p+'?t='+encodeURIComponent(t),b===undefined?{{}}:{{method:'POST',headers:{{'Content-Type':'application/json'}},body:JSON.stringify(b)}});
const j=await r.json().catch(()=>({{}}));if(!r.ok)throw new Error(j.error||('Fehler '+r.status));return j}}
async function anbDo(p,b,msgEl){{try{{const j=await api(p,b);if(j.connect)Object.assign(ANB,j);anbRender();if(msgEl)msgEl.textContent='';return j}}
catch(e){{(msgEl||document.getElementById('anbMsg')||{{}}).textContent=e.message;throw e}}}}
function devOpts(sel){{return ANB.devices.filter(d=>!d.protected).map(d=>`<option value="${{esc(d.deviceId)}}" ${{d.deviceId===sel?'selected':''}}>${{esc(d.name)}}</option>`).join('')}}
function botRender(){{const b=ANB.bot,s=b.settings;const box=document.getElementById('botBox');
const rows=b.sessions.map(x=>`<tr><td>${{esc(x.title)}}<br><small>${{esc(x.platformLabel)}} · ${{new Date(x.startAt).toLocaleString('de-DE')}} · ${{esc(x.device)}}</small></td><td>${{esc(x.statusText)}}${{x.error?'<br><small style="color:#b00020">'+esc(x.error)+'</small>':''}}</td>
<td>${{['geplant','startet','beitreten','warteraum','aufnahme'].includes(x.status)?`<button onclick="anbDo('/admin/bot/stop',{{sessionId:'${{esc(x.sessionId)}}'}})">Stopp</button>`:''}}
<button onclick="anbDo('/admin/bot/remove',{{sessionId:'${{esc(x.sessionId)}}'}})">Entfernen</button></td></tr>`).join('')||'<tr><td colspan=3>Keine Bot-Besuche.</td></tr>';
box.innerHTML=`<p><label><input type="checkbox" id="botOn" ${{s.enabled?'checked':''}} onchange="anbDo('/admin/bot/settings',{{enabled:this.checked}})"> <b>Meeting-Bot einschalten</b></label>
${{b.browser?'':'<br><span style="color:#b00020">'+esc(b.browserHint)+'</span>'}}</p>
<p><label>Name im Meeting <input id="botName" value="${{esc(s.name)}}" maxlength="60"></label></p>
<p><label>Hinweis im Chat (leer = keiner)<br><textarea id="botNotice" rows="2" style="width:100%">${{esc(s.notice)}}</textarea></label></p>
<p><label><input type="checkbox" id="botNoticeReq" ${{s.noticeRequired?'checked':''}}> Ohne gesendeten Hinweis nicht aufnehmen</label></p>
<p>Warteraum höchstens <input id="botLobby" type="number" min="1" max="60" value="${{s.lobbyMin}}" style="width:4em"> min ·
Ende nach <input id="botSil" type="number" min="2" max="120" value="${{s.silenceMin}}" style="width:4em"> min Stille ·
höchstens <input id="botMax" type="number" min="1" max="12" value="${{s.maxHours}}" style="width:4em"> h ·
gleichzeitig <input id="botPar" type="number" min="1" max="8" value="${{s.maxParallel}}" style="width:4em"></p>
<p><button onclick="anbDo('/admin/bot/settings',{{name:el('botName').value,notice:el('botNotice').value,noticeRequired:el('botNoticeReq').checked,lobbyMin:+el('botLobby').value,silenceMin:+el('botSil').value,maxHours:+el('botMax').value,maxParallel:+el('botPar').value}},el('botMsg'))">Speichern</button></p>
<h3>Bot jetzt oder später schicken</h3>
<p><input id="botUrl" placeholder="Einladungslink (Teams, Zoom, Meet)" style="width:100%"></p>
<p><input id="botTitle" placeholder="Titel (optional)" style="width:50%"> <input id="botAt" type="datetime-local">
Protokoll an <select id="botDev">${{devOpts('')}}</select>
<button onclick="anbDo('/admin/bot/send',{{url:el('botUrl').value,title:el('botTitle').value,deviceId:el('botDev').value,startAt:el('botAt').value?new Date(el('botAt').value).getTime():null}},el('botMsg'))">Bot schicken</button></p>
<p id="botMsg" style="color:#b00020"></p>
<table><tr><th>Besprechung</th><th>Status</th><th></th></tr>${{rows}}</table>
<h3>Automatisch aus dem Outlook-Kalender</h3>
<p><label><input type="checkbox" id="calOn" ${{s.calendar.enabled?'checked':''}}> Termine mit der Kategorie
<input id="calCat" value="${{esc(s.calendar.category)}}" style="width:9em"> (oder „#protokoll“ im Betreff) automatisch besuchen,
Protokoll an <select id="calDev"><option value="">–</option>${{devOpts(s.calendar.deviceId)}}</select></label>
<button onclick="anbDo('/admin/bot/settings',{{calendar:{{enabled:el('calOn').checked,category:el('calCat').value,deviceId:el('calDev').value}}}},el('botMsg'))">Speichern</button>
<br><small>Braucht die Microsoft-Anbindung unten (Kalender lesen). Nur markierte Termine, nie alle.</small></p>`}}
function conRender(){{const c=ANB.connect,ms=c.microsoft;const box=document.getElementById('conBox');
const kinds=c.kinds.map(k=>`<option value="${{k.id}}">${{esc(k.label)}}</option>`).join('');
const rows=c.targets.map((x,i)=>`<tr><td><b>${{esc(x.label)}}</b><br><small>${{esc(x.service)}}${{x.missing?' · <span style="color:#b00020">fehlt: '+esc(x.missing)+'</span>':''}}</small>
${{x.lastResult?'<br><small>'+esc(x.lastResult)+'</small>':''}}</td><td>${{x.enabled?'an':'aus'}}</td><td>${{esc(LEVELS[x.maxLevel]||x.maxLevel)}}${{x.allowProtected?'<br><small>auch Gremien</small>':''}}</td>
<td><button onclick="conEdit(${{i}})">Bearbeiten</button> <button onclick="conTest('${{esc(x.id)}}')">Probe</button>
<button onclick="if(confirm('Anbindung entfernen?'))anbDo('/admin/connect/target-remove',{{id:'${{esc(x.id)}}'}})">Entfernen</button></td></tr>`).join('')||'<tr><td colspan=4>Noch keine Anbindung.</td></tr>';
box.innerHTML=`<p><label><input type="checkbox" ${{c.enabled?'checked':''}} onchange="if(!this.checked||confirm('Anbindungen erlauben? Inhalte können dann – nach Freigabe am Gerät – an die eingerichteten Dienste gesendet werden.'))anbDo('/admin/connect/global',{{enabled:this.checked}});else this.checked=false">
<b>Anbindungen erlauben</b></label></p>
<p><label>E-Mail nur an diese Domänen (leer = alle): <input id="conDom" value="${{esc(c.allowedMailDomains.join(', '))}}" placeholder="puckenhof.de" style="width:40%"></label>
<button onclick="anbDo('/admin/connect/global',{{allowedMailDomains:el('conDom').value}})">Speichern</button></p>
<h3>Microsoft 365 (Outlook, To Do, Planner, Teams, Kalender)</h3>
<p>Anwendungs-ID <input id="msCid" value="${{esc(ms.clientId)}}" placeholder="00000000-0000-0000-0000-000000000000" style="width:22em">
Mandant <input id="msTen" value="${{esc(ms.tenant)}}" style="width:12em"> <button onclick="anbDo('/admin/connect/ms-app',{{clientId:el('msCid').value,tenant:el('msTen').value}})">Speichern</button></p>
<p>${{ms.connected?'Angemeldet'+(ms.account?' als <b>'+esc(ms.account)+'</b>':'')+` <button onclick="anbDo('/admin/connect/ms-logout',{{}})">Abmelden</button>`:
(ms.clientId?`<button onclick="msLogin()">Mit Microsoft anmelden</button>`:'Zuerst die Anwendungs-ID der App-Registrierung eintragen (Anleitung: docs/hausserver-anbindungen.md).')}}
<span id="msLogin"></span></p>
<h3>Ziele</h3><table><tr><th>Ziel</th><th>Status</th><th>Umfang höchstens</th><th></th></tr>${{rows}}</table>
<p><select id="conKind">${{kinds}}</select> <button onclick="conEdit(-1)">Neues Ziel</button></p>
<div id="conForm"></div><p id="anbMsg" style="color:#b00020"></p>`}}
const FIELD={{defaultRecipients:'Standard-Empfänger (Kommas)',listId:'Liste',planId:'Plan',bucketId:'Bucket',assign:'Verantwortliche zuweisen (1/0)',
teamId:'Team',channelId:'Kanal',url:'Webhook-Adresse',databaseId:'Notion-Datenbank für Protokolle (Link)',taskDatabaseId:'Notion-Datenbank für Aufgaben (Link)',
token:'Token',channel:'Slack-Kanal (ID, nur mit Bot-Token)',host:'Mailserver',port:'Port',security:'Verschlüsselung (starttls/ssl/none)',user:'Benutzer',
password:'Passwort',sender:'Absenderadresse',attachDocx:'Word-Datei anhängen (1/0)',secret:'Signatur-Geheimnis (HMAC)'}};
const PICK={{listId:['todo'],planId:['plans'],bucketId:['buckets','planId'],teamId:['teams'],channelId:['channels','teamId']}};
function conEdit(i){{const c=ANB.connect;editing=true;const x=i>=0?c.targets[i]:{{id:'',kind:el('conKind').value,label:'',enabled:false,maxLevel:'',allowProtected:false,settings:{{}},secretsSet:[]}};
const k=c.kinds.find(k=>k.id===x.kind);const f=document.getElementById('conForm');
const sets=k.settings.filter(n=>!n.endsWith('Name')).map(n=>`<p><label>${{esc(FIELD[n]||n)}}<br><input class="cs" data-n="${{n}}" value="${{esc(x.settings[n]||'')}}" style="width:70%"></label>
${{PICK[n]&&k.ms?` <button onclick="conPick('${{n}}')">Auswählen …</button> <select class="pk" data-n="${{n}}" style="display:none"></select>`:''}}</p>`).join('');
const secs=k.secrets.map(n=>`<p><label>${{esc(FIELD[n]||n)}}<br><input class="cx" data-n="${{n}}" type="password" placeholder="${{x.secretsSet.includes(n)?'gespeichert – leer lassen zum Behalten, - zum Löschen':''}}" style="width:70%" autocomplete="off"></label></p>`).join('');
const lv=k.levels.map(l=>`<option value="${{l}}" ${{l===(x.maxLevel||k.levels[0])?'selected':''}}>${{esc(LEVELS[l])}}</option>`).join('');
f.innerHTML=`<div style="border-top:1px solid #eee;margin-top:12px;padding-top:8px"><h3>${{esc(k.label)}}</h3>
<p><label>Bezeichnung (sehen die Geräte) <input id="cfLabel" value="${{esc(x.label)}}" maxlength="60"></label></p>
<p><label><input type="checkbox" id="cfOn" ${{x.enabled?'checked':''}}> eingeschaltet</label> ·
<label>Umfang höchstens <select id="cfLvl">${{lv}}</select></label> ·
<label><input type="checkbox" id="cfProt" ${{x.allowProtected?'checked':''}}> auch für Gremien (geschützter Bereich)</label></p>
${{sets}}${{secs}}<p><button onclick="conSave('${{esc(x.id)}}','${{x.kind}}')">Speichern</button> <button onclick="editing=false;el('conForm').innerHTML=''">Abbrechen</button></p></div>`;f.scrollIntoView()}}
async function conPick(n){{const [what,dep]=PICK[n];const id=dep?document.querySelector('.cs[data-n="'+dep+'"]').value:'';
try{{const j=await api('/admin/connect/ms-list',{{what,id}});const s=document.querySelector('.pk[data-n="'+n+'"]');
s.innerHTML='<option value="">– wählen –</option>'+j.items.map(o=>`<option value="${{esc(o.id)}}">${{esc(o.name)}}</option>`).join('');s.style.display='';
s.onchange=()=>{{document.querySelector('.cs[data-n="'+n+'"]').value=s.value;const nm=n.replace(/Id$/,'Name');s.dataset.name=s.options[s.selectedIndex].text;s.dataset.target=nm}}}}
catch(e){{el('anbMsg').textContent=e.message}}}}
async function conSave(id,kind){{const settings={{}},secrets={{}};document.querySelectorAll('#conForm .cs').forEach(i=>settings[i.dataset.n]=i.value);
document.querySelectorAll('#conForm .pk').forEach(s=>{{if(s.dataset.target)settings[s.dataset.target]=s.dataset.name}});
document.querySelectorAll('#conForm .cx').forEach(i=>{{if(i.value)secrets[i.dataset.n]=i.value}});
try{{await anbDo('/admin/connect/target',{{id,kind,label:el('cfLabel').value,enabled:el('cfOn').checked,maxLevel:el('cfLvl').value,allowProtected:el('cfProt').checked,settings,secrets}});editing=false}}catch(e){{}}}}
async function conTest(id){{el('anbMsg').textContent='Probe läuft …';try{{const j=await api('/admin/connect/test',{{id}});el('anbMsg').style.color='#1b5e20';el('anbMsg').textContent='Probe: '+j.text}}
catch(e){{el('anbMsg').style.color='#b00020';el('anbMsg').textContent=e.message}}const s=await api('/admin/connect/state');Object.assign(ANB,s);conRender()}}
async function msLogin(){{editing=true;try{{const j=await api('/admin/connect/ms-login',{{}});msShow(j);const iv=setInterval(async()=>{{const p=await api('/admin/connect/ms-poll');msShow(p);
if(p.status!=='warten'){{clearInterval(iv);editing=false;const s=await api('/admin/connect/state');Object.assign(ANB,s);anbRender()}}}},4000)}}catch(e){{el('anbMsg').textContent=e.message;editing=false}}}}
function msShow(p){{el('msLogin').innerHTML=p.status==='warten'?` Bitte <a href="${{esc(p.url)}}" target="_blank" rel="noopener">${{esc(p.url)}}</a> öffnen und den Code <b style="font-size:1.3em;letter-spacing:.1em">${{esc(p.userCode)}}</b> eingeben (noch ${{Math.floor(p.validSec/60)}} min).`:' '+esc(p.error||p.status)}}
function anbRender(){{if(ANB.bot&&el('botBox'))botRender();conRender()}}
document.addEventListener('focusin',e=>{{if(e.target.closest&&e.target.closest('#bot,#anbindungen'))editing=true}});
function el(id){{return document.getElementById(id)}}
anbRender();
</script>"""
