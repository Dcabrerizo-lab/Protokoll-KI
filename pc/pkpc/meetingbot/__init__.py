"""Meeting-Bot des Hausservers: tritt Teams-, Zoom- und Meet-Besprechungen bei, schreibt mit und gibt die
Aufnahme direkt in die Auswertung des eigenen Servers. Ton, Text und Protokoll verlassen das Haus nicht
(nur die Besprechung selbst läuft natürlich beim jeweiligen Anbieter).

* Standardmäßig aus; die Verwaltung schaltet ihn ein.
* Nur gekoppelte Geräte (oder die Verwaltung für ein Gerät) schicken den Bot. Das Ergebnis holt genau dieses
  Gerät ab – wie einen selbst geschickten Auftrag.
* Transparenz: Der Bot erscheint mit erkennbarem Namen („Protokoll KI (Mitschrift)“) und schreibt auf Wunsch
  einen Hinweis in den Chat. Er sendet weder Ton noch Bild.
* Ende: Besprechung beendet, Bot entfernt, 15 min Stille, Höchstdauer oder „Stopp“ am Gerät.
* Kalender (optional, mit Microsoft-Anbindung): nur Termine mit der Kategorie „Protokoll KI“ (oder #protokoll
  im Betreff) werden automatisch besucht.
"""
from __future__ import annotations

import json
import logging
import os
import re
import secrets
import shutil
import threading
import time
import uuid
from dataclasses import dataclass, field
from datetime import datetime, timedelta, timezone
from pathlib import Path

from . import names, platforms

log = logging.getLogger("pkpc")

DEFAULTS = {"enabled": False, "name": "Protokoll KI (Mitschrift)",
            "notice": "Hinweis: Diese Besprechung wird von Protokoll KI für das Protokoll mitgeschrieben. Die "
                      "Verarbeitung erfolgt ausschließlich auf dem eigenen Server der Einrichtung. Wer nicht "
                      "einverstanden ist, sagt es bitte jetzt.",
            "noticeRequired": False, "lobbyMin": 15, "silenceMin": 15, "maxHours": 4, "headless": True, "maxParallel": 2,
            "profileDir": "", "calendar": {"enabled": False, "deviceId": "", "category": "Protokoll KI"}}
STATUS_TEXT = {"geplant": "Geplant", "startet": "Startet", "beitreten": "Tritt bei", "warteraum": "Im Warteraum",
               "aufnahme": "Schreibt mit", "auswertung": "Wird ausgewertet", "fertig": "Übergeben",
               "fehler": "Fehler", "abgebrochen": "Abgebrochen"}
ACTIVE = ("startet", "beitreten", "warteraum", "aufnahme")
KEEP_FINISHED_SEC = 48 * 3600
MAX_PLANNED = 50
PLAN_FILE = "meetingbot-plan.json"


@dataclass
class Session:
    id: str
    device: str
    platform: str
    url: str
    title: str
    start_at: float
    created: float
    language: str = "de"
    template: str = ""
    protected: bool = False
    key: bytes | None = None             # nur im Arbeitsspeicher (geschützte Gremien-Aufträge)
    source: str = "geraet"               # geraet | verwaltung | kalender
    status: str = "geplant"
    text: str = ""
    error: str = ""
    started: float = 0.0
    ended: float = 0.0
    seconds: float = 0.0
    job_id: str = ""
    meeting_id: str = ""
    ended_by: str = ""
    notice_posted: bool | None = None
    calendar_key: str = ""
    stop: threading.Event = field(default_factory=threading.Event)

    def public(self, with_device: bool = False) -> dict:
        d = {"sessionId": self.id, "platform": self.platform,
             "platformLabel": platforms.PLATFORM_LABELS.get(self.platform, self.platform),
             "title": self.title, "startAt": int(self.start_at * 1000), "status": self.status,
             "statusText": self.text or STATUS_TEXT.get(self.status, self.status), "error": self.error or None,
             "seconds": round(self.seconds), "jobId": self.job_id or None, "source": self.source,
             "protected": self.protected, "noticePosted": self.notice_posted}
        if with_device:
            d["device"] = self.device
        return d


class BotError(ValueError):
    pass


class Bots:
    def __init__(self, haus, run_fn=None, clock=time.time, loop: bool = True):
        self.haus = haus
        self.run_fn = run_fn                     # Tests: Ersatz für browser.run
        self.clock = clock
        self.lock = threading.RLock()
        self.sessions: dict[str, Session] = {}
        self.cal_seen: dict[str, float] = {}
        self._load_plan()
        self._wake = threading.Event()
        if loop:                                 # Tests steuern tick() selbst
            threading.Thread(target=self._loop, daemon=True, name="meetingbot").start()

    # ---------------------------------------------------- Einstellungen
    def cfg(self) -> dict:
        c = self.haus.cfg.data.setdefault("meetingBot", {})
        for k, v in DEFAULTS.items():
            if k not in c:
                c[k] = json.loads(json.dumps(v))
        for k, v in DEFAULTS["calendar"].items():
            c["calendar"].setdefault(k, v)
        return c

    @property
    def enabled(self) -> bool:
        return bool(self.cfg().get("enabled"))

    def update_cfg(self, b: dict) -> dict:
        c = self.cfg()
        if "enabled" in b:
            c["enabled"] = bool(b["enabled"])
        if "name" in b:
            n = re.sub(r"\s+", " ", str(b["name"])).strip()[:60]
            if len(n) < 3:
                raise BotError("Name des Bots: mindestens 3 Zeichen")
            c["name"] = n
        if "notice" in b:
            c["notice"] = str(b["notice"]).strip()[:500]
        if "noticeRequired" in b:
            c["noticeRequired"] = bool(b["noticeRequired"])
        for k, lo, hi in (("lobbyMin", 1, 60), ("silenceMin", 2, 120), ("maxHours", 1, 12), ("maxParallel", 1, 8)):
            if k in b:
                c[k] = max(lo, min(hi, int(b[k])))
        if "headless" in b:
            c["headless"] = bool(b["headless"])
        if "profileDir" in b:
            c["profileDir"] = str(b["profileDir"]).strip()[:300]
        if isinstance(b.get("calendar"), dict):
            cal = c["calendar"]
            cb = b["calendar"]
            if "enabled" in cb:
                cal["enabled"] = bool(cb["enabled"])
            if "deviceId" in cb:
                did = str(cb["deviceId"])
                if did and did not in self.haus.cfg.data["devices"]:
                    raise BotError("Gerät unbekannt")
                cal["deviceId"] = did
            if "category" in cb:
                cal["category"] = str(cb["category"]).strip()[:60] or "Protokoll KI"
        self.haus.cfg.save()
        self._wake.set()
        return c

    def info(self) -> dict:
        from .browser import available            # noqa: PLC0415
        ok, why = available()
        return {"enabled": self.enabled, "browser": ok, "browserHint": why,
                "platforms": [{"id": k, "label": v} for k, v in platforms.PLATFORM_LABELS.items()],
                "name": self.cfg()["name"]}

    # ---------------------------------------------------- Aufträge
    def create(self, device: str, url: str, title: str = "", start_at: float | None = None, language: str = "de",
               template: str = "", protected: bool = False, key: bytes | None = None, source: str = "geraet",
               calendar_key: str = "") -> Session:
        if not self.enabled:
            raise BotError("Der Meeting-Bot ist auf diesem Server ausgeschaltet")
        plat, web = platforms.detect(url)
        now = self.clock()
        start = float(start_at) if start_at else now
        if start < now - 300:
            raise BotError("Startzeit liegt in der Vergangenheit")
        if start > now + 60 * 86400:
            raise BotError("Startzeit höchstens 60 Tage im Voraus")
        if protected and key is None:
            raise BotError("Geschützter Modus: Schlüssel des Geräts fehlt (App aktualisieren)")
        language = language if language in ("de", "en", "auto") else "de"
        title = re.sub(r"\s+", " ", title or "").strip()[:120] or \
            f"{platforms.PLATFORM_LABELS[plat]}-Besprechung {datetime.fromtimestamp(start):%d.%m.%Y %H:%M}"
        with self.lock:
            mine = [s for s in self.sessions.values() if s.device == device and s.status in ("geplant",) + ACTIVE]
            if len(mine) >= MAX_PLANNED:
                raise BotError("Zu viele geplante Bot-Besuche")
            if any(s.url == web and abs(s.start_at - start) < 600 and s.status in ("geplant",) + ACTIVE
                   for s in self.sessions.values()):
                raise BotError("Für diese Besprechung ist der Bot schon unterwegs oder geplant")
            s = Session(secrets.token_hex(6), device, plat, web, title, start, now, language, template[:40],
                        protected, key, source, calendar_key=calendar_key)
            self.sessions[s.id] = s
            self._save_plan()
        log.info("Meeting-Bot %s geplant (%s, %s)", s.id, plat, source)
        self._wake.set()
        return s

    def mine(self, device: str) -> list[Session]:
        with self.lock:
            return sorted((s for s in self.sessions.values() if s.device == device), key=lambda s: -s.start_at)

    def get(self, sid: str, device: str | None = None) -> Session | None:
        with self.lock:
            s = self.sessions.get(sid)
        return s if s and (device is None or s.device == device) else None

    def cancel(self, s: Session) -> None:
        """Geplant: streichen. Läuft: Bot verlässt die Besprechung, bisher Aufgenommenes wird ausgewertet."""
        with self.lock:
            if s.status == "geplant":
                s.status, s.text = "abgebrochen", "Abgesagt"
                self._save_plan()
            elif s.status in ACTIVE:
                s.stop.set()
        log.info("Meeting-Bot %s gestoppt", s.id)

    def remove(self, s: Session) -> None:
        self.cancel(s)
        with self.lock:
            if s.status not in ACTIVE:
                self.sessions.pop(s.id, None)
                self._save_plan()

    def running(self) -> int:
        with self.lock:
            return sum(1 for s in self.sessions.values() if s.status in ACTIVE)

    def snapshot(self) -> list[dict]:
        with self.lock:
            items = sorted(self.sessions.values(), key=lambda s: -s.start_at)
        names_ = {k: v.get("name", "") for k, v in self.haus.cfg.data["devices"].items()}
        out = []
        for s in items:
            d = s.public()
            d["device"] = "geschützt" if s.protected else names_.get(s.device, s.device)
            out.append(d)
        return out

    # ---------------------------------------------------- Ablauf
    def _loop(self) -> None:
        last_cal = 0.0
        while True:
            self._wake.wait(15)
            self._wake.clear()
            try:
                self.tick()
                if self.clock() - last_cal > 300:
                    last_cal = self.clock()
                    self.calendar_tick()
            except Exception:  # noqa: BLE001
                log.exception("Meeting-Bot")

    def tick(self) -> list[Session]:
        """Fällige Besuche starten (höchstens maxParallel gleichzeitig). Gibt die gestarteten zurück."""
        started = []
        with self.lock:
            now = self.clock()
            for k in [k for k, s in self.sessions.items()
                      if s.status in ("fertig", "fehler", "abgebrochen") and now - max(s.ended, s.created)
                      > KEEP_FINISHED_SEC]:
                self.sessions.pop(k)
            if not self.enabled:
                return started
            due = sorted((s for s in self.sessions.values() if s.status == "geplant" and s.start_at - 60 <= now),
                         key=lambda s: s.start_at)
            free = int(self.cfg()["maxParallel"]) - self.running()
            for s in due:
                if now - s.start_at > 3 * 3600:
                    s.status, s.error = "fehler", "Startzeit verpasst (Server war aus?)"
                    s.ended = now
                    continue
                if free <= 0:
                    s.text = "Wartet auf freien Platz"
                    continue
                free -= 1
                s.status, s.text, s.started = "startet", "", now
                started.append(s)
            self._save_plan()
        for s in started:
            threading.Thread(target=self._run, args=(s,), daemon=True, name=f"bot-{s.id}").start()
        return started

    def _options(self):
        from .browser import Options              # noqa: PLC0415
        c = self.cfg()
        return Options(name=c["name"], notice=c["notice"], require_notice=bool(c.get("noticeRequired")),
                       lobby_wait_sec=int(c["lobbyMin"]) * 60,
                       max_sec=int(c["maxHours"]) * 3600, silence_end_sec=int(c["silenceMin"]) * 60,
                       headless=bool(c["headless"]), profile_dir=c.get("profileDir") or "",
                       executable=os.environ.get("PK_BOT_CHROMIUM", ""))

    def _run(self, s: Session) -> None:
        from . import browser                     # noqa: PLC0415
        work = Path(self.haus.work) / f"bot-{s.id}"
        work.mkdir(parents=True, exist_ok=True)
        wav = work / "audio.wav"

        def status(code: str, text: str = "") -> None:
            s.status, s.text = code, text
            log.info("Meeting-Bot %s: %s", s.id, code)

        try:
            run = self.run_fn or browser.run
            prof = platforms.profiles(Path(self.haus.root))[s.platform]
            res = run(s.platform, s.url, wav, self._options(), s.stop, status, prof, work)
            s.seconds, s.ended_by = res.seconds, res.ended_by
            s.notice_posted = getattr(res, "notice_posted", None)
            if res.seconds < 5:
                raise browser.JoinError("Keine verwertbare Aufnahme (kein Ton empfangen)")
            s.status, s.text = "auswertung", "Wird ausgewertet"
            self._submit(s, wav, res)
            s.status, s.text = "fertig", f"Übergeben ({round(res.seconds / 60)} min)"
            if getattr(res, "notice_posted", None) is False:
                s.text += " · Chat-Hinweis wurde nicht gesendet"
        except browser.BotStopped:
            s.status, s.text = "abgebrochen", "Vor Beginn gestoppt"
        except browser.JoinError as e:
            s.status, s.error, s.text = "fehler", str(e), ""
        except Exception as e:  # noqa: BLE001
            log.exception("Meeting-Bot %s", s.id)
            s.status, s.error, s.text = "fehler", f"Interner Fehler ({type(e).__name__})", ""
        finally:
            s.ended = self.clock()
            s.key = None                          # Schlüssel nie länger als nötig
            shutil.rmtree(work, ignore_errors=True)
            with self.lock:
                self._save_plan()
            log.info("Meeting-Bot %s Ende: %s (%s, %.0f s)", s.id, s.status, s.ended_by or "-", s.seconds)

    def _submit(self, s: Session, wav: Path, res) -> None:
        from .. import package                    # noqa: PLC0415
        from ..model import BOT_NOTICE_MISSING, BOT_NOTICE_SENT, Meeting   # noqa: PLC0415
        people = [p for p in res.participants if p.strip() and p.strip() != self.cfg()["name"]]
        m = Meeting(id=str(uuid.uuid4()), title=s.title, created_at=int((s.started or s.start_at) * 1000),
                    duration_sec=res.seconds, status="RECORDED", template=s.template or "ALLGEMEIN",
                    template_chosen=bool(s.template), language=s.language, participants=people[:50],
                    # M3: fehlender Chat-Hinweis steht als Vermerk im Protokoll, nicht nur im Status
                    bot_notice={True: BOT_NOTICE_SENT, False: BOT_NOTICE_MISSING}.get(getattr(res, "notice_posted", None), ""))
        pkg = package.Package(m, s.language if s.language != "auto" else "de", created_by="hausserver-bot")
        up = wav.parent / f"bot{package.EXT}"
        package.write(up, pkg, wav)
        timeline = list(res.speakers)
        bot_name = self.cfg()["name"]
        proc = self.haus.jobs.proc
        hooks = getattr(proc, "before_summary", None)
        if hooks is not None:
            hooks[m.id] = lambda mid: names.apply(self.haus.jobs.lib, mid, timeline, exclude=[bot_name])
        try:
            job = self.haus.jobs.submit(up, s.device, s.protected, s.key)
        finally:
            up.unlink(missing_ok=True)
        s.job_id, s.meeting_id, s.key = job.id, m.id, None

    # ---------------------------------------------------- Kalender (Microsoft 365)
    def calendar_tick(self) -> int:
        cal = self.cfg()["calendar"]
        conn = getattr(self.haus, "connect", None)
        if not (self.enabled and cal.get("enabled") and cal.get("deviceId") and conn and conn.store.ms_connected()):
            return 0
        if cal["deviceId"] not in self.haus.cfg.data["devices"]:
            return 0
        from ..connect.microsoft import Graph     # noqa: PLC0415
        from ..connect.net import ConnectorError  # noqa: PLC0415
        now = datetime.now(timezone.utc)
        try:
            events = Graph(conn.store).calendar_view(now.isoformat(timespec="seconds").replace("+00:00", "Z"),
                                                     (now + timedelta(hours=2)).isoformat(timespec="seconds")
                                                     .replace("+00:00", "Z"))
        except ConnectorError as e:
            log.warning("Meeting-Bot Kalender: %s", e)
            return 0
        n = 0
        for ev in events:
            url, start = calendar_pick(ev, cal.get("category") or "Protokoll KI")
            if not url:
                continue
            key = f"{ev.get('id', '')}|{int(start)}"
            if key in self.cal_seen:
                continue
            self.cal_seen[key] = start
            try:
                self.create(cal["deviceId"], url, str(ev.get("subject") or ""), max(start, self.clock()),
                            source="kalender", calendar_key=key)
                n += 1
            except (BotError, platforms.LinkError) as e:
                log.info("Meeting-Bot Kalender: Termin übersprungen (%s)", e)
        for k in [k for k, v in self.cal_seen.items() if v < self.clock() - 86400]:
            self.cal_seen.pop(k)
        return n

    # ---------------------------------------------------- geplante Besuche über Neustarts
    def _plan_path(self) -> Path:
        return Path(self.haus.root) / PLAN_FILE

    def _save_plan(self) -> None:
        items = [{"id": s.id, "device": s.device, "url": s.url, "title": s.title, "startAt": s.start_at,
                  "created": s.created, "language": s.language, "template": s.template, "source": s.source,
                  "calendarKey": s.calendar_key}
                 for s in self.sessions.values() if s.status == "geplant" and not s.protected]
        p = self._plan_path()
        tmp = p.with_suffix(".tmp")
        try:
            fd = os.open(tmp, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
            with os.fdopen(fd, "w", encoding="utf-8") as f:
                json.dump(items, f, ensure_ascii=False)
            tmp.replace(p)
        except OSError:
            log.warning("Meeting-Bot: Plan nicht gespeichert", exc_info=True)

    def _load_plan(self) -> None:
        p = self._plan_path()
        if not p.exists():
            return
        try:
            for d in json.loads(p.read_text("utf-8")):
                plat, web = platforms.detect(d["url"])
                s = Session(d["id"], d["device"], plat, web, d["title"], float(d["startAt"]), float(d["created"]),
                            d.get("language", "de"), d.get("template", ""), source=d.get("source", "geraet"),
                            calendar_key=d.get("calendarKey", ""))
                self.sessions[s.id] = s
                if s.calendar_key:
                    self.cal_seen[s.calendar_key] = s.start_at
        except (ValueError, KeyError, TypeError, OSError, platforms.LinkError):
            log.warning("Meeting-Bot: Plan unlesbar")


_LINK = re.compile(r"https://[^\s\"'<>]+")


def calendar_pick(ev: dict, category: str) -> tuple[str, float]:
    """(Besprechungslink, Startzeit) für einen markierten Kalendertermin, sonst ("", 0)."""
    if ev.get("isCancelled"):
        return "", 0.0
    cats = [str(c).strip().lower() for c in ev.get("categories") or []]
    subj = str(ev.get("subject") or "")
    if category.strip().lower() not in cats and "#protokoll" not in subj.lower():
        return "", 0.0
    cands = []
    om = ev.get("onlineMeeting") or {}
    if om.get("joinUrl"):
        cands.append(om["joinUrl"])
    loc = (ev.get("location") or {}).get("displayName") or ""
    body = (ev.get("body") or {}).get("content") or ""
    cands += _LINK.findall(loc) + _LINK.findall(body.replace("&amp;", "&"))
    url = ""
    for c in cands:
        try:
            platforms.detect(c)
            url = c
            break
        except platforms.LinkError:
            continue
    if not url:
        return "", 0.0
    st = ev.get("start") or {}
    try:
        dt = datetime.fromisoformat(str(st.get("dateTime", ""))[:26])
        tz = str(st.get("timeZone") or "UTC")
        if dt.tzinfo is None:
            if tz.upper() in ("UTC", "Z", "COORDINATED UNIVERSAL TIME"):
                dt = dt.replace(tzinfo=timezone.utc)
            else:
                dt = dt.astimezone()
        return url, dt.timestamp()
    except ValueError:
        return "", 0.0
