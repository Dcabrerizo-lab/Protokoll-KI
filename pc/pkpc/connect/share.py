"""Teilen-Vorgänge: Prüfen (Hauptschalter, Ziel, Umfang, Gremium, Empfänger), im Hintergrund senden, Status
ohne Inhalte bis zu einer Stunde vorhalten.
"""
from __future__ import annotations

import logging
import secrets
import threading
import time
from dataclasses import dataclass, field

from .. import model as mdl
from . import level_rank, targets as tg
from .content import Share
from .net import ConnectorError
from .store import EMAIL, KINDS, Store

log = logging.getLogger("pkpc")

KEEP_SEC = 3600
MAX_RECIPIENTS = 25
MAX_TARGETS = 10


class PolicyError(Exception):
    """Teilen nicht erlaubt (HTTP 403/400 mit Erklärung)."""


@dataclass
class ShareJob:
    id: str
    device: str
    created: float
    results: dict = field(default_factory=dict)     # Ziel → {"status": warten|läuft|ok|fehler, "text": …}
    done: bool = False

    def public(self) -> dict:
        return {"shareId": self.id, "done": self.done,
                "results": [{"target": k, **v} for k, v in self.results.items()]}


class Sharer:
    def __init__(self, store: Store, server_name=lambda: "", sleep=time.sleep):
        self.store = store
        self.server_name = server_name
        self.sleep = sleep
        self.lock = threading.Lock()
        self.jobs: dict[str, ShareJob] = {}

    # ---------------------------------------------------- Prüfen
    def check(self, body: dict, device: str, protected: bool) -> tuple[Share, list[str]]:
        st = self.store
        if not st.enabled:
            raise PolicyError("Anbindungen sind auf diesem Server ausgeschaltet")
        ids = body.get("targets")
        if not isinstance(ids, list) or not ids or len(ids) > MAX_TARGETS:
            raise PolicyError("Kein Ziel gewählt")
        ids = list(dict.fromkeys(str(x) for x in ids))
        level = str(body.get("level") or "ergebnis")
        if level_rank(level) < 0:
            raise PolicyError("Unbekannter Umfang")
        mj = body.get("meeting")
        if not isinstance(mj, dict) or not mj.get("id"):
            raise PolicyError("Besprechung fehlt")
        if body.get("confirmed") is not True:
            raise PolicyError("Teilen muss am Gerät ausdrücklich bestätigt werden")
        m = mdl.meeting_from_json(mj)
        if m.status not in ("DONE", "") and not m.tasks and not m.summary.overview:
            raise PolicyError("Besprechung ist noch nicht ausgewertet")
        recips: list[str] = []
        for a in body.get("recipients") or []:
            a = str(a).strip()
            if not a:
                continue
            if not EMAIL.match(a):
                raise PolicyError(f"Ungültige E-Mail-Adresse: {a}")
            if not st.mail_allowed(a):
                raise PolicyError(f"E-Mail an {a.split('@')[-1]} ist auf diesem Server nicht erlaubt")
            recips.append(a)
        recips = list(dict.fromkeys(recips))
        if len(recips) > MAX_RECIPIENTS:
            raise PolicyError(f"Höchstens {MAX_RECIPIENTS} Empfänger")
        for tid in ids:
            t = st.target(tid)
            if not t or not t.get("enabled"):
                raise PolicyError("Ziel unbekannt oder ausgeschaltet")
            spec = KINDS[t["kind"]]
            if protected and not t.get("allowProtected"):
                raise PolicyError(f"„{t.get('label')}“ ist für den geschützten Bereich (Gremium) nicht freigegeben")
            eff = level if level in spec["levels"] else spec["levels"][-1]
            if level_rank(eff) > level_rank(t.get("maxLevel", "aufgaben")):
                raise PolicyError(f"„{t.get('label')}“ erlaubt höchstens: {t.get('maxLevel')}")
            if spec.get("ms") and not st.ms_connected():
                raise PolicyError("Microsoft-Konto des Servers ist nicht angemeldet")
            if t["kind"] in ("outlook_mail", "email_smtp"):
                fallback = [a for a in tg._default_recips(t) if st.mail_allowed(a)]
                if not recips and not fallback:
                    raise PolicyError("Bitte Empfänger angeben")
            missing = tg.ready(t["kind"], t)
            if missing:
                raise PolicyError(f"„{t.get('label')}“ ist noch nicht fertig eingerichtet")
        tids = body.get("taskIds")
        task_ids = [str(x) for x in tids] if isinstance(tids, list) else None
        share = Share(m, level, task_ids, str(body.get("note") or "")[:500], device, recips)
        return share, ids

    # ---------------------------------------------------- Senden
    def start(self, body: dict, device: str, device_name: str, protected: bool, wait: bool = False) -> ShareJob:
        share, ids = self.check(body, device_name, protected)
        job = ShareJob(secrets.token_hex(8), device, time.time(),
                       {tid: {"status": "warten", "text": "", "label": self.store.target(tid).get("label", "")}
                        for tid in ids})
        with self.lock:
            self._prune()
            self.jobs[job.id] = job
        th = threading.Thread(target=self._run, args=(job, share, ids, protected), daemon=True, name="teilen")
        th.start()
        if wait:
            th.join()
        return job

    def _run(self, job: ShareJob, share: Share, ids: list[str], protected: bool) -> None:
        for tid in ids:
            t = self.store.target(tid)
            r = job.results[tid]
            r["status"] = "läuft"
            spec = KINDS[t["kind"]]
            s = share
            if share.level not in spec["levels"]:          # z. B. Planner: nur Aufgaben
                s = Share(share.meeting, spec["levels"][-1], share.task_ids, share.note, share.shared_by,
                          share.recipients)
            if t["kind"] in ("outlook_mail", "email_smtp") and not s.recipients:
                s = Share(s.meeting, s.level, s.task_ids, s.note, s.shared_by,
                          [a for a in tg._default_recips(t) if self.store.mail_allowed(a)])
            try:
                fn = tg.SENDERS[t["kind"]]
                if t["kind"] == "webhook":
                    text = fn(s, tid, t, self.store, self.sleep, server=self.server_name())
                else:
                    text = fn(s, tid, t, self.store, self.sleep)
                r.update(status="ok", text=text)
            except ConnectorError as e:
                r.update(status="fehler", text=str(e))
            except Exception as e:  # noqa: BLE001  ein Ziel darf die anderen nicht aufhalten
                log.exception("Anbindung %s", t["kind"])
                r.update(status="fehler", text=f"Interner Fehler ({type(e).__name__})")
            self.store.note_result(tid, r["text"])
            if protected:
                log.info("Teilen (geschützt) an %s: %s", t["kind"], r["status"])
            else:
                log.info("Teilen von Gerät %s an %s (%s): %s", job.device, t["kind"], s.level, r["text"])
        share.meeting = None                               # Inhalte sofort vergessen
        job.done = True

    def get(self, sid: str, device: str) -> ShareJob | None:
        with self.lock:
            j = self.jobs.get(sid)
        return j if j and j.device == device else None

    def _prune(self) -> None:
        now = time.time()
        for k in [k for k, j in self.jobs.items() if now - j.created > KEEP_SEC]:
            self.jobs.pop(k)

    # ---------------------------------------------------- Test von der Verwaltungsseite
    def test(self, tid: str) -> str:
        """Probesendung mit Beispielinhalt (keine echten Daten)."""
        t = self.store.target(tid)
        if not t:
            raise PolicyError("Ziel unbekannt")
        missing = tg.ready(t["kind"], t)
        if missing:
            raise PolicyError(f"Es fehlt noch: {missing}")
        m = mdl.Meeting(id=f"probe-{secrets.token_hex(4)}", title="Probesendung Protokoll KI",
                        created_at=int(time.time() * 1000), status="DONE",
                        summary=mdl.Summary("Dies ist eine Probesendung vom Hausserver. Sie enthält keine echten "
                                            "Daten.", [mdl.Topic("Probe", ["Verbindung funktioniert"])],
                                            ["Anbindung ist eingerichtet"], []),
                        tasks=[mdl.TaskItem("Probeaufgabe von Protokoll KI (kann gelöscht werden)", "offen", "offen",
                                            id=f"probe-{secrets.token_hex(4)}")])
        spec = KINDS[t["kind"]]
        lvl = "ergebnis" if "ergebnis" in spec["levels"] else "aufgaben"
        s = Share(m, lvl, None, "", "Verwaltung", tg._default_recips(t)[:1])
        if t["kind"] in ("outlook_mail", "email_smtp") and not s.recipients:
            raise PolicyError("Für die Probe zuerst eine Standard-Empfängeradresse eintragen")
        fn = tg.SENDERS[t["kind"]]
        try:
            text = fn(s, tid, t, self.store, self.sleep, server=self.server_name()) if t["kind"] == "webhook" \
                else fn(s, tid, t, self.store, self.sleep)
        except ConnectorError as e:
            self.store.note_result(tid, f"Probe fehlgeschlagen: {e}")
            raise
        self.store.note_result(tid, f"Probe: {text}")
        log.info("Probesendung an %s: ok", t["kind"])
        return text
