"""Meeting-Bot: Links erkennen, planen, starten, stoppen, Grenzen, Kalender, Namen zuordnen, Übergabe an die
Auswertung – und ein echter Browserlauf gegen eine nachgebaute Besprechungsseite (WebRTC- und Web-Audio-Ton,
stummgeschaltetes Element, Sprecheranzeige, Ende der Besprechung).
"""
import json
import threading
import time
import wave
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

import numpy as np
import pytest

from mock_dienste import Dienste
from pkpc import catalog, hausclient, hausserver, package
from pkpc.connect import microsoft
from pkpc.meetingbot import Bots, BotError, browser, calendar_pick, names, platforms
from pkpc.model import Segment

from test_hausserver import FakeProcessor, paired


# ------------------------------------------------------------------ Links

@pytest.mark.parametrize("link,plat,web", [
    ("https://teams.microsoft.com/l/meetup-join/19%3ameeting_abc%40thread.v2/0?context=%7b%7d", "teams", None),
    ("https://teams.microsoft.com/meet/3412345678901?p=AbCdEf", "teams", None),
    ("https://teams.live.com/meet/9876543210?p=xyz", "teams", None),
    ("https://us02web.zoom.us/j/81234567890?pwd=AbC123", "zoom", "https://us02web.zoom.us/wc/join/81234567890?pwd=AbC123"),
    ("https://zoom.us/j/1234567890", "zoom", "https://zoom.us/wc/join/1234567890"),
    ("https://meet.google.com/abc-defg-hij", "meet", "https://meet.google.com/abc-defg-hij"),
    ("Hier der Link: https://meet.google.com/abc-defg-hij?authuser=0 bis gleich", "meet",
     "https://meet.google.com/abc-defg-hij"),
])
def test_detect_links(link, plat, web):
    p, w = platforms.detect(link)
    assert p == plat and (web is None or w == web)


@pytest.mark.parametrize("bad", [
    "http://meet.google.com/abc-defg-hij", "https://evil.example/j/123456789", "javascript:alert(1)",
    "https://user:pw@zoom.us/j/1234567890", "https://zoom.us/profile", "https://meet.google.com/",
    "https://teams.microsoft.com/settings", "https://zoom.us.evil.example/j/1234567890",
    "https://meet.google.com.evil.example/abc-defg-hij", "", "file:///etc/passwd",
])
def test_reject_bad_links(bad):
    with pytest.raises(platforms.LinkError):
        platforms.detect(bad)


def test_teams_browser_url_adds_guest_flags_once():
    u = platforms.browser_url("teams", "https://teams.microsoft.com/l/meetup-join/x?context=1",
                              platforms.PROFILES["teams"])
    assert "anon=true" in u and "suppressPrompt=true" in u and u.count("anon=") == 1
    assert platforms.browser_url("teams", u, platforms.PROFILES["teams"]) == u


def test_profile_override_file(tmp_path):
    (tmp_path / "meetingbot-profile.json").write_text(json.dumps({"zoom": {"in_meeting": ["#neu"]}}))
    assert platforms.profiles(tmp_path)["zoom"]["in_meeting"] == ["#neu"]
    assert platforms.profiles(tmp_path)["teams"]["steps"]                 # Rest bleibt
    (tmp_path / "meetingbot-profile.json").write_text("{kaputt")
    assert platforms.profiles(tmp_path)["zoom"]["in_meeting"] == platforms.PROFILES["zoom"]["in_meeting"]


# ------------------------------------------------------------------ Namen

def test_names_assigned_by_overlap_unique_and_conservative():
    segs = [Segment(0, 0, 6, "a"), Segment(1, 6, 12, "b"), Segment(0, 12, 20, "c"), Segment(2, 20, 21, "d"),
            Segment(3, 21, 30, "e")]
    tl = [(0.5, ["Anna Berg"]), (6.4, ["Max Muster"]), (12.5, ["Anna Berg"]), (20.3, ["Kim"]),
          (21.2, ["Protokoll KI (Mitschrift)"]), (25, ["Anna Berg", "Max Muster"]), (30, [])]
    out = names.assign(segs, tl, exclude=["Protokoll KI (Mitschrift)"])
    assert out[0] == "Anna Berg" and out[1] == "Max Muster"
    assert 2 not in out                    # nur 1 s gemeinsam: zu wenig
    assert 3 not in out                    # Bot selbst / mehrere gleichzeitig: kein Name


def test_names_never_twice():
    segs = [Segment(0, 0, 10, "a"), Segment(1, 10, 20, "b")]
    both = [(0.6, ["Anna"]), (20.6, [])]                 # gleich stark bei beiden Stimmen: unklar
    assert names.assign(segs, both) == {}
    mostly = [(0.6, ["Anna"]), (12.6, ["Ben"]), (20.6, [])]
    assert names.assign(segs, mostly) == {0: "Anna", 1: "Ben"}


# ------------------------------------------------------------------ Kalender

def test_calendar_pick():
    ev = {"id": "e1", "subject": "Fallbesprechung", "categories": ["Protokoll KI"], "isCancelled": False,
          "start": {"dateTime": "2026-12-04T09:00:00.0000000", "timeZone": "UTC"},
          "onlineMeeting": {"joinUrl": "https://teams.microsoft.com/l/meetup-join/19%3aabc/0"}}
    url, start = calendar_pick(ev, "Protokoll KI")
    assert url.startswith("https://teams.microsoft.com/") and start == 1796374800.0
    assert calendar_pick(dict(ev, categories=["Privat"]), "Protokoll KI") == ("", 0.0)
    assert calendar_pick(dict(ev, isCancelled=True), "Protokoll KI") == ("", 0.0)
    ev2 = dict(ev, categories=[], subject="Team #protokoll", onlineMeeting=None,
               body={"content": "<a href=\"https://us02web.zoom.us/j/81234567890?pwd=a&amp;x=1\">Zoom</a>"})
    assert calendar_pick(ev2, "Protokoll KI")[0].startswith("https://us02web.zoom.us/j/81234567890")


# ------------------------------------------------------------------ Planen und Übergabe (ohne Browser)

class FakeRun:
    """Ersetzt den Browser: schreibt 8 s Ton, meldet Sprecher und Teilnehmende."""

    def __init__(self, seconds=8.0, block: threading.Event | None = None, fail: Exception | None = None,
                 notice_posted: bool | None = True):
        self.seconds, self.block, self.fail, self.calls = seconds, block, fail, []
        self.notice_posted = notice_posted

    def __call__(self, platform, url, wav, opts, stop, status, prof, work):
        self.calls.append((platform, url, opts))
        status("beitreten", "")
        if self.fail:
            raise self.fail
        status("aufnahme", "")
        if self.block:
            while not stop.is_set() and not self.block.is_set():
                time.sleep(0.02)
        sink = browser.WavSink(wav)
        t = np.arange(int(16000 * self.seconds)) / 16000
        sink.add((np.sin(2 * np.pi * 220 * t) * 8000).astype("<i2").tobytes())
        sink.close()
        return browser.Result(seconds=self.seconds, speakers=[(0.5, ["Anna Berg"])],
                              participants=["Anna Berg", "Protokoll KI (Mitschrift)", "Max Muster"],
                              ended_by="gestoppt" if stop.is_set() else "beendet", notice_posted=self.notice_posted)


@pytest.fixture()
def server(tmp_path, monkeypatch):
    monkeypatch.setattr(catalog, "is_installed", lambda s: True)
    haus = hausserver.Haus(tmp_path / "haus", catalog.by_id("kompakt"), FakeProcessor)
    srv = hausserver.serve(haus, "127.0.0.1", 0)
    yield haus, f"https://127.0.0.1:{srv.server_address[1]}"
    srv.shutdown()
    import shutil
    shutil.rmtree(haus.work, ignore_errors=True)     # Arbeitsordner im RAM (/dev/shm) nicht liegen lassen


def use(haus, run, clock=None):
    haus.bots = Bots(haus, run_fn=run, clock=clock or time.time, loop=False)
    haus.bots.update_cfg({"enabled": True})
    return haus.bots


def wait(cond, t=10):
    end = time.time() + t
    while time.time() < end:
        if cond():
            return True
        time.sleep(0.05)
    return False


def test_bot_off_by_default_and_link_checked(server):
    haus, url = server
    c = paired(haus, url)
    with pytest.raises(hausclient.HausError, match="ausgeschaltet"):
        c.bot_send("https://meet.google.com/abc-defg-hij")
    use(haus, FakeRun())
    with pytest.raises(hausclient.HausError, match="Unterstützt"):
        c.bot_send("https://example.org/meeting")


def test_bot_roundtrip_to_device(server, tmp_path):
    haus, url = server
    run = FakeRun()
    bots = use(haus, run)
    c = paired(haus, url, "Handy Anna")
    s = c.bot_send("https://zoom.us/j/1234567890?pwd=x", "Fallkonferenz")
    assert s["status"] == "geplant" and s["platform"] == "zoom"
    bots.tick()
    assert wait(lambda: c.bot()["sessions"][0]["status"] == "fertig"), c.bot()
    sess = c.bot()["sessions"][0]
    assert sess["jobId"] and sess["seconds"] == 8
    assert run.calls[0][1] == "https://zoom.us/wc/join/1234567890?pwd=x"
    assert run.calls[0][2].name == "Protokoll KI (Mitschrift)" and run.calls[0][2].notice
    assert wait(lambda: c.status(sess["jobId"])["status"] == "DONE")
    out = c.result(sess["jobId"], tmp_path / "erg.protokoll")
    p = package.read(out, None)
    assert p.meeting.title == "Fallkonferenz" and p.meeting.participants == ["Anna Berg", "Max Muster"]
    assert not any(haus.work.glob("bot-*"))                       # Arbeitsdateien weg
    other = paired(haus, url, "Fremd")
    assert other.bot()["sessions"] == []
    with pytest.raises(hausclient.HausError):
        other.status(sess["jobId"])


def test_p62_fehlender_chat_hinweis_steht_im_protokoll(server, tmp_path):
    """P2026-12-62 (M3): ließ sich der Chat-Hinweis nicht senden, stand das nur im Status des Bots. Jetzt steht ein
    Vermerk im Protokoll selbst (Word/PDF/Markdown, am Handy und am PC); ein gesendeter Hinweis wird ebenfalls vermerkt."""
    from pkpc import export
    from pkpc import model
    from pkpc.model import BOT_NOTICE_MISSING
    from pkpc.model import meeting_from_json as from_json, meeting_to_json as to_json
    haus, url = server
    bots = use(haus, FakeRun(notice_posted=False))
    c = paired(haus, url, "Handy Anna")
    c.bot_send("https://zoom.us/j/1234567890?pwd=x", "Fallkonferenz")
    bots.tick()
    assert wait(lambda: c.bot()["sessions"][0]["status"] == "fertig"), c.bot()
    sess = c.bot()["sessions"][0]
    assert "Chat-Hinweis wurde nicht gesendet" in str(sess)
    assert wait(lambda: c.status(sess["jobId"])["status"] == "DONE")
    m = package.read(c.result(sess["jobId"], tmp_path / "erg.protokoll"), None).meeting
    assert m.bot_notice == BOT_NOTICE_MISSING
    assert export.bot_notice_sentence(m) == export.BOT_NOTICE_MISSING_SENTENCE
    assert any(b.text == export.BOT_NOTICE_MISSING_SENTENCE for b in export._vermerke(m))
    # gesendet / kein Bot / Englisch / Rundweg JSON / unbekannter Wert

    def Meeting(**kw):  # noqa: N802
        return model.Meeting(title="T", created_at=0, **kw)
    assert export.bot_notice_sentence(Meeting(id="x", bot_notice="gesendet")) == export.BOT_NOTICE_SENT_SENTENCE
    assert export.bot_notice_sentence(Meeting(id="x")) == ""
    assert export.bot_notice_sentence(Meeting(id="x", bot_notice="fehlt", language="en")).startswith("The notice")
    assert from_json(to_json(Meeting(id="x", bot_notice="fehlt"))).bot_notice == "fehlt"
    assert "botNotice" not in to_json(Meeting(id="x"))
    assert from_json({**to_json(Meeting(id="x")), "botNotice": "<b>"}).bot_notice == ""


def test_p62_android_vermerk_gleich_wie_pc():
    """Gleiche Sätze und Werte in ExportContent.kt/Model.kt wie am PC (Handy erstellt die Dokumente selbst)."""
    from pathlib import Path
    from pkpc import export, model
    root = Path(__file__).resolve().parents[2] / "app/src/main/java/de/protokollki"
    ec = (root / "export/ExportContent.kt").read_text("utf-8")
    mk = (root / "data/Model.kt").read_text("utf-8")
    assert export.BOT_NOTICE_SENT_SENTENCE in ec and export.BOT_NOTICE_MISSING_SENTENCE in ec
    assert f'BOT_NOTICE_SENT = "{model.BOT_NOTICE_SENT}"' in mk and f'BOT_NOTICE_MISSING = "{model.BOT_NOTICE_MISSING}"' in mk
    assert 'put("botNotice", botNotice)' in mk


def test_bot_schedule_parallel_limit_cancel_and_stop(server):
    haus, url = server
    now = [1_800_000_000.0]
    block = threading.Event()
    bots = use(haus, FakeRun(block=block), clock=lambda: now[0])
    bots.update_cfg({"maxParallel": 1})
    c = paired(haus, url)
    later = c.bot_send("https://meet.google.com/abc-defg-hij", "Später", int((now[0] + 3600) * 1000))
    a = bots.create(c_dev(haus), "https://meet.google.com/aaa-bbbb-ccc", "A")
    b = bots.create(c_dev(haus), "https://meet.google.com/ddd-eeee-fff", "B")
    with pytest.raises(BotError, match="schon"):
        bots.create(c_dev(haus), "https://meet.google.com/aaa-bbbb-ccc", "A doppelt")
    assert [x.id for x in bots.tick()] == [a.id]                  # nur einer gleichzeitig
    assert bots.get(later["sessionId"]).status == "geplant" and b.status == "geplant"
    assert wait(lambda: a.status == "aufnahme")
    bots.cancel(a)                                                # läuft: verlässt, wertet Bisheriges aus
    assert wait(lambda: a.status == "fertig") and a.ended_by == "gestoppt"
    assert [x.id for x in bots.tick()] == [b.id]
    c.bot_stop(later["sessionId"])                                # geplant: abgesagt
    assert bots.get(later["sessionId"]).status == "abgebrochen"
    block.set()
    assert wait(lambda: b.status == "fertig")
    with pytest.raises(BotError, match="Vergangenheit"):
        bots.create(c_dev(haus), "https://meet.google.com/ggg-hhhh-iii", "alt", now[0] - 3600)


def c_dev(haus):
    return next(iter(haus.cfg.data["devices"]))


def test_bot_join_error_reported(server):
    haus, url = server
    bots = use(haus, FakeRun(fail=browser.JoinError("Nicht eingelassen (Wartezeit abgelaufen)")))
    c = paired(haus, url)
    c.bot_send("https://meet.google.com/abc-defg-hij")
    bots.tick()
    assert wait(lambda: c.bot()["sessions"][0]["status"] == "fehler")
    assert "Wartezeit" in c.bot()["sessions"][0]["error"] and haus.jobs.jobs == {}


def test_plan_survives_restart_but_not_protected(server):
    haus, url = server
    use(haus, FakeRun())
    c = paired(haus, url)
    s = c.bot_send("https://meet.google.com/abc-defg-hij", "Morgen", int((time.time() + 86400) * 1000))
    gid = haus.cfg.add_group("MAV")
    m = hausclient.HausClient(url, haus.fingerprint)
    m.pair(haus.pairing.current(gid), "MAV")
    with pytest.raises(hausclient.HausError, match="Schlüssel"):
        m.bot_send("https://meet.google.com/xyz-abcd-efg", "MAV")
    ms = m.bot_send("https://meet.google.com/xyz-abcd-efg", "MAV", int((time.time() + 86400) * 1000),
                    key=m.new_key())
    assert ms["protected"] is True
    plan = (haus.root / "meetingbot-plan.json").read_text()
    assert "abc-defg-hij" in plan and "xyz-abcd-efg" not in plan     # geschützt: nichts auf der Platte
    again = Bots(haus, run_fn=FakeRun(), loop=False)
    assert again.get(s["sessionId"]).title == "Morgen"
    devices = [x["device"] for x in haus.bots.snapshot()]
    assert "geschützt" in devices and "MAV" not in devices        # Verwaltung sieht das Gremiengerät nicht


def test_calendar_autojoin_only_marked(server, monkeypatch):
    haus, url = server
    d = Dienste()
    try:
        monkeypatch.setattr(microsoft, "LOGIN", d.url + "/login")
        monkeypatch.setattr(microsoft, "GRAPH", d.url + "/graph")
        st = haus.connect.store
        st.set_ms_app("11111111-2222-3333-4444-555555555555", "organizations")
        st.ms_store_tokens({"access_token": "AT-1", "refresh_token": "RT-1", "expires_in": 3600})
        bots = use(haus, FakeRun())
        c = paired(haus, url)
        soon = time.strftime("%Y-%m-%dT%H:%M:%S", time.gmtime(time.time() + 1800))
        d.calendar = [
            {"id": "e1", "subject": "Fallbesprechung", "categories": ["Protokoll KI"], "start": {"dateTime": soon,
             "timeZone": "UTC"}, "onlineMeeting": {"joinUrl": "https://teams.microsoft.com/l/meetup-join/19%3aa/0"}},
            {"id": "e2", "subject": "Privat", "categories": [], "start": {"dateTime": soon, "timeZone": "UTC"},
             "onlineMeeting": {"joinUrl": "https://teams.microsoft.com/l/meetup-join/19%3ab/0"}}]
        assert bots.calendar_tick() == 0                               # Kalender noch nicht eingeschaltet
        bots.update_cfg({"calendar": {"enabled": True, "deviceId": c_dev(haus)}})
        assert bots.calendar_tick() == 1
        assert bots.calendar_tick() == 0                               # kein zweites Mal
        s = c.bot()["sessions"]
        assert len(s) == 1 and s[0]["title"] == "Fallbesprechung" and s[0]["source"] == "kalender"
    finally:
        d.close()


def test_admin_can_send_bot_for_device(server):
    haus, url = server
    use(haus, FakeRun())
    c = paired(haus, url)
    from test_hausserver_anbindungen import admin
    st, j = admin(haus, url, "/admin/bot/send", {"url": "https://meet.google.com/abc-defg-hij", "deviceId": "x"})
    assert st == 400 and "Gerät" in j["error"]
    st, j = admin(haus, url, "/admin/bot/send", {"url": "https://meet.google.com/abc-defg-hij",
                                                 "deviceId": c_dev(haus), "title": "Von der Verwaltung"})
    assert st == 200 and j["bot"]["sessions"][0]["title"] == "Von der Verwaltung"
    assert c.bot()["sessions"][0]["source"] == "verwaltung"
    st, j = admin(haus, url, "/admin/bot/settings", {"name": "x"})
    assert st == 400


def test_names_hook_runs_before_summary(tmp_path, monkeypatch):
    """Der echte HausProcessor ruft den Namensschritt vor der Zusammenfassung auf."""
    from pkpc import core
    called = []
    proc = hausserver.HausProcessor.__new__(hausserver.HausProcessor)
    proc.before_summary = {"m1": lambda mid: called.append(mid)}
    proc.cancelled = threading.Event()
    monkeypatch.setattr(core.Processor, "_summarize", lambda self, mid, s, keep_edits=False: called.append("sum"))
    monkeypatch.setattr(hausserver, "verify_enabled", lambda s: False)
    proc._versions = lambda mid, s: None
    proc._warm = None
    hausserver.HausProcessor._summarize(proc, "m1", catalog.by_id("kompakt"))
    assert called == ["m1", "sum"] and proc.before_summary == {}


# ------------------------------------------------------------------ echter Browser gegen nachgebaute Besprechung

FAKE_MEETING = """<!doctype html><html><body>
<div id="pre"><input id="name" placeholder="Type your name"><button id="join">Join now</button></div>
<div id="call" style="display:none"><button id="hangup-button" aria-label="Leave">Leave</button>
<div id="sp"></div><div id="roster"><span class="p">Anna Berg</span><span class="p">Max Muster</span></div>
<div role="textbox" contenteditable="true" id="chat"></div></div>
<script>
const params = new URLSearchParams(location.search);
const DUR = +(params.get('dur') || 7000);
document.getElementById('join').onclick = async () => {
  if (document.getElementById('name').value.length < 3) return;
  document.getElementById('pre').style.display = 'none';
  document.getElementById('call').style.display = 'block';
  const ac = new AudioContext();
  // 1. „Teilnehmende“ über WebRTC (440 Hz), abgespielt über ein <audio>-Element
  const o1 = ac.createOscillator(); o1.frequency.value = 440;
  const d1 = ac.createMediaStreamDestination(); const g1 = ac.createGain(); g1.gain.value = 0.5;
  o1.connect(g1); g1.connect(d1); o1.start();
  const a = new RTCPeerConnection(), b = new RTCPeerConnection();
  a.onicecandidate = e => e.candidate && b.addIceCandidate(e.candidate);
  b.onicecandidate = e => e.candidate && a.addIceCandidate(e.candidate);
  b.ontrack = e => { const el = new Audio(); el.srcObject = e.streams[0]; el.play(); window.__remote = el; };
  d1.stream.getTracks().forEach(t => a.addTrack(t, d1.stream));
  const off = await a.createOffer(); await a.setLocalDescription(off); await b.setRemoteDescription(off);
  const ans = await b.createAnswer(); await b.setLocalDescription(ans); await a.setRemoteDescription(ans);
  // 2. Ton über Web Audio direkt an den Lautsprecher (660 Hz), wie der Zoom-Webclient
  const ac2 = new AudioContext();
  const o2 = ac2.createOscillator(); o2.frequency.value = 660; const g2 = ac2.createGain(); g2.gain.value = 0.3;
  o2.connect(g2); g2.connect(ac2.destination); o2.start();
  // 3. stummes Trägerelement (1230 Hz) darf NICHT aufgenommen werden
  const o3 = ac.createOscillator(); o3.frequency.value = 1230; const d3 = ac.createMediaStreamDestination();
  o3.connect(d3); o3.start(); const m = new Audio(); m.muted = true; m.srcObject = d3.stream; m.play();
  // Sprecheranzeige
  const sp = document.getElementById('sp');
  setTimeout(() => sp.innerHTML = '<span class="active">Anna Berg</span>', 500);
  setTimeout(() => sp.innerHTML = '<span class="active">Max Muster</span>', DUR / 2);
  setTimeout(() => { document.body.innerHTML = '<p>The meeting has ended</p>'; }, DUR);
};
</script></body></html>"""

TEST_PROFILE = {
    "steps": [{"name": "Name eingeben", "action": "fill", "timeout": 10, "sel": ["#name"]},
              {"name": "Beitreten", "action": "click", "timeout": 10, "sel": ["button:has-text('Join now')"]}],
    "in_meeting": ["#hangup-button"], "lobby": ["text=/let you in/i"], "ended": ["text=/meeting has ended/i"],
    "leave": ["#hangup-button"], "chat_open": [], "chat_input": ["#chat"],
    "speaker": ["#sp .active"], "participants": ["#roster .p"],
}


@pytest.fixture()
def fake_meeting():
    class H(BaseHTTPRequestHandler):
        def log_message(self, *a):
            pass

        def do_GET(self):
            b = FAKE_MEETING.encode()
            self.send_response(200)
            self.send_header("Content-Type", "text/html; charset=utf-8")
            self.send_header("Content-Length", str(len(b)))
            self.end_headers()
            self.wfile.write(b)

    srv = ThreadingHTTPServer(("127.0.0.1", 0), H)
    threading.Thread(target=srv.serve_forever, daemon=True).start()
    yield f"http://127.0.0.1:{srv.server_address[1]}/meeting"
    srv.shutdown()


def _peak_power(x: np.ndarray, f: float) -> float:
    spec = np.abs(np.fft.rfft(x * np.hanning(len(x))))
    freqs = np.fft.rfftfreq(len(x), 1 / 16000)
    i = int(np.argmin(np.abs(freqs - f)))
    return float(spec[max(0, i - 3):i + 4].max())


@pytest.mark.skipif(not browser.available()[0], reason="Playwright/Chromium fehlt")
def test_real_browser_captures_audible_audio_only(fake_meeting, tmp_path):
    stop = threading.Event()
    seen = []
    opts = browser.Options(notice="Hinweis: Protokoll KI schreibt mit.", silence_end_sec=60, lobby_wait_sec=20,
                           join_timeout_sec=20, executable=__import__("os").environ.get("PK_BOT_CHROMIUM", ""))
    res = browser.run("teams", fake_meeting + "?dur=7000", tmp_path / "a.wav", opts, stop,
                      lambda s, t="": seen.append(s), TEST_PROFILE, tmp_path)
    assert seen[:2] == ["startet", "beitreten"] and "aufnahme" in seen
    assert res.ended_by == "beendet"
    with wave.open(str(tmp_path / "a.wav")) as w:
        assert w.getframerate() == 16000 and w.getnchannels() == 1
        x = np.frombuffer(w.readframes(w.getnframes()), dtype="<i2").astype(np.float32)
    assert 4.5 < len(x) / 16000 < 9.5, len(x) / 16000
    mid = x[len(x) // 4: 3 * len(x) // 4]
    assert np.sqrt(np.mean(mid ** 2)) > 500                               # deutlich Ton
    p440, p660, p880 = (_peak_power(mid, f) for f in (440, 660, 1230))
    floor = _peak_power(mid, 1750)
    assert p440 > 20 * floor, (p440, floor)                               # WebRTC über <audio>
    assert p660 > 20 * floor, (p660, floor)                               # Web Audio an den Lautsprecher
    assert p880 < 3 * floor, (p880, floor)                                # stummes Element nicht
    spoken = [n for _, ns in res.speakers for n in ns]
    assert "Anna Berg" in spoken and "Max Muster" in spoken
    t_max = next(t for t, ns in res.speakers if ns == ["Max Muster"])
    assert 2.0 < t_max < 5.5                                              # Zeit = Sekunden der Aufnahme


@pytest.mark.skipif(not browser.available()[0], reason="Playwright/Chromium fehlt")
def test_real_browser_join_failure_is_clear(tmp_path, fake_meeting):
    prof = dict(TEST_PROFILE, steps=[{"name": "Name eingeben", "action": "fill", "timeout": 3,
                                      "sel": ["#gibt-es-nicht"]}])
    with pytest.raises(browser.JoinError, match="Name eingeben"):
        browser.run("teams", fake_meeting, tmp_path / "a.wav", browser.Options(join_timeout_sec=5),
                    threading.Event(), lambda *a: None, prof, tmp_path)


@pytest.mark.skipif(not browser.available()[0], reason="Playwright/Chromium fehlt")
def test_real_browser_stop_leaves(tmp_path, fake_meeting):
    stop = threading.Event()
    threading.Timer(4.0, stop.set).start()
    res = browser.run("teams", fake_meeting + "?dur=60000", tmp_path / "a.wav", browser.Options(), stop,
                      lambda *a: None, TEST_PROFILE, tmp_path)
    assert res.ended_by == "gestoppt" and 1.0 < res.seconds < 5.0


# ------------------------------------------------------------------ P2026-12-37: Meeting-Bot robuster

def test_p37_wav_kuerzen_ohne_ganz_einzulesen(tmp_path):
    p = tmp_path / "a.wav"
    with wave.open(str(p), "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(16000)
        w.writeframes(np.arange(48000, dtype="<i2").tobytes())
    browser.truncate_wav(p, 16000)
    with wave.open(str(p)) as r:
        assert r.getnframes() == 16000
        assert np.array_equal(np.frombuffer(r.readframes(16000), dtype="<i2"), np.arange(16000, dtype="<i2"))
    assert p.stat().st_size == 44 + 32000


def test_p37_browserkennung_folgt_chromium():
    ua = browser.user_agent("145.0.7632.6")
    assert "Chrome/145.0.0.0" in ua and "131" not in ua
    assert "Chrome/140.0.0.0" in browser.user_agent("")


class _FakePage:
    def __init__(self, seq):
        self.seq = list(seq)          # je Prüfung: (ended, in_meeting)
        self.state = (False, False)

    def wait(self, ms):
        if self.seq:
            self.state = self.seq.pop(0)


def test_p37_ende_erst_bei_fehlender_leiste_und_stille(monkeypatch):
    t = [0.0]
    sink = type("S", (), {"last_sound": 0.0})()

    def run(seq, sound_until):
        page = _FakePage(seq)
        monkeypatch.setattr(browser, "_any_visible",
                            lambda p, sels: page.state[0] if sels == ["E"] else page.state[1])

        def wait(ms):
            t[0] += ms / 1000
            if t[0] <= sound_until:
                sink.last_sound = t[0]
            page.wait(ms)
        t[0], sink.last_sound = 0.0, 0.0
        return browser._confirm_end(page, {"ended": ["E"], "in_meeting": ["I"]}, sink, False, threading.Event(),
                                    wait=wait, now=lambda: t[0])

    assert run([(False, False)] * 3 + [(False, True)], 0) is False        # Leiste kommt nach 6 s wieder
    assert run([(False, False)] * 20, 100) is False                       # Leiste weg, aber Ton läuft weiter
    assert run([(False, False)] * 20, 0) is True                          # Leiste weg und still: Ende
    assert run([(False, False), (True, False)], 0) is True                # Ende-Anzeige erscheint


@pytest.mark.skipif(not browser.available()[0], reason="Playwright/Chromium fehlt")
def test_p37_ohne_chat_hinweis_keine_aufnahme(tmp_path, fake_meeting):
    prof = dict(TEST_PROFILE, chat_input=["#gibt-es-nicht"])
    opts = browser.Options(notice="Hinweis", require_notice=True, join_timeout_sec=20,
                           executable=__import__("os").environ.get("PK_BOT_CHROMIUM", ""))
    with pytest.raises(browser.JoinError, match="Hinweis im Chat"):
        browser.run("teams", fake_meeting + "?dur=60000", tmp_path / "a.wav", opts, threading.Event(),
                    lambda *a: None, prof, tmp_path)


def test_p46_ton_nur_aus_der_besprechungsseite():
    """P2026-12-46 (L14): jede Seite im Bot-Browser konnte über __pkAudio Ton einspeisen."""
    class F:
        def __init__(self, url):
            self.url = url

    class P:
        def __init__(self, main):
            self.main_frame = main
    main = F("https://teams.microsoft.com/v2/?meetingjoin=true")
    ok = {"frame": main, "page": P(main)}
    assert browser.trusted_source(ok, set())
    sub = F("https://werbung.example/ad")
    assert not browser.trusted_source({"frame": sub, "page": P(main)}, set())       # eingebetteter Rahmen
    fremd = F("https://boese.example/")
    assert not browser.trusted_source({"frame": fremd, "page": P(fremd)}, set())    # fremde Seite im Hauptrahmen
    assert browser.trusted_source({"frame": fremd, "page": P(fremd)}, {"boese.example"})  # Einladungs-Host
    sub2 = F("https://us02web.zoom.us/wc/join/1")
    assert browser.trusted_source({"frame": sub2, "page": P(sub2)}, set())
    assert not browser.trusted_source({"frame": F("https://zoom.us.evil.io/"), "page": None}, set())
