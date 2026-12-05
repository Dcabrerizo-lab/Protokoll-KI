"""Erkennen der Besprechungsplattform und Ablauf beim Beitreten (Teams, Zoom, Google Meet).

Der Bot nutzt die Web-Oberflächen der Dienste wie ein Gast im Browser. Die Oberflächen ändern sich gelegentlich;
deshalb stehen alle Bedienschritte als Daten hier (mehrere Varianten je Schritt, Englisch und Deutsch) und lassen
sich ohne neue Programmversion über ``meetingbot-profile.json`` im Serverordner überschreiben/ergänzen.
"""
from __future__ import annotations

import copy
import json
import logging
import re
import urllib.parse
from pathlib import Path

log = logging.getLogger("pkpc")

PLATFORM_LABELS = {"teams": "Microsoft Teams", "zoom": "Zoom", "meet": "Google Meet"}

_TEAMS_HOSTS = ("teams.microsoft.com", "teams.live.com", "teams.cloud.microsoft", "gov.teams.microsoft.us")
_ZOOM_HOST = re.compile(r"^(?:[a-z0-9-]+\.)?zoom\.(?:us|com|de)$|^(?:[a-z0-9-]+\.)?zoomgov\.com$")
_MEET_HOSTS = ("meet.google.com",)
_MEET_CODE = re.compile(r"^/([a-z]{3}-[a-z]{4}-[a-z]{3})$")
_ZOOM_ID = re.compile(r"^/(?:j|s|w|wc/join|wc)/(\d{9,12})(?:/.*)?$")


class LinkError(ValueError):
    pass


def detect(url: str) -> tuple[str, str]:
    """(Plattform, Adresse für den Browser). Nur bekannte Dienste über https – sonst LinkError."""
    url = (url or "").strip()
    m = re.search(r"https://[^\s<>\"']+", url)       # Einladungstext statt Link: ersten Link nehmen
    if m:
        url = m.group(0).rstrip(").,;")
    p = urllib.parse.urlparse(url)
    host = (p.hostname or "").lower()
    if p.scheme != "https" or not host:
        raise LinkError("Bitte den Einladungslink der Besprechung (https://…) einfügen")
    if p.username or p.password or p.port not in (None, 443):
        raise LinkError("Ungültiger Besprechungslink")
    if host in _TEAMS_HOSTS or any(host.endswith("." + h) for h in _TEAMS_HOSTS):
        if not (p.path.startswith(("/l/meetup-join/", "/meet/", "/v2/", "/_")) or "meetup-join" in url):
            raise LinkError("Das ist kein Teams-Besprechungslink")
        return "teams", url
    if _ZOOM_HOST.match(host):
        mid = _ZOOM_ID.match(p.path)
        if not mid:
            raise LinkError("Das ist kein Zoom-Besprechungslink (…/j/<Meeting-ID>)")
        q = urllib.parse.parse_qs(p.query)
        pwd = (q.get("pwd") or [""])[0]
        web = f"https://{host}/wc/join/{mid.group(1)}" + (f"?pwd={urllib.parse.quote(pwd)}" if pwd else "")
        return "zoom", web
    if host in _MEET_HOSTS:
        mc = _MEET_CODE.match(p.path.rstrip("/"))
        if not mc:
            raise LinkError("Das ist kein Google-Meet-Link (meet.google.com/abc-defg-hij)")
        return "meet", f"https://meet.google.com/{mc.group(1)}"
    raise LinkError("Unterstützt werden Microsoft Teams, Zoom und Google Meet")


# Jeder Schritt: Liste von Playwright-Selektoren; der erste sichtbare wird genutzt.
# action: click | fill (Text = Name des Bots) | press (Taste) ; optional: Schritt darf fehlen.
PROFILES: dict[str, dict] = {
    "teams": {
        "steps": [
            {"name": "im Browser fortfahren", "optional": True, "timeout": 12, "action": "click", "sel": [
                "button[data-tid='joinOnWeb']", "button:has-text('Continue on this browser')",
                "a:has-text('Continue on this browser')", "button:has-text('In diesem Browser fortfahren')",
                "button:has-text('Join on the web instead')"]},
            {"name": "Name eingeben", "optional": False, "timeout": 45, "action": "fill", "sel": [
                "input[data-tid='prejoin-display-name-input']", "input[placeholder*='name' i]",
                "input[placeholder*='Namen' i]"]},
            {"name": "Kamera aus", "optional": True, "timeout": 3, "action": "off", "sel": [
                "[data-tid='toggle-video'][aria-checked='true']", "div[title*='camera' i] [aria-checked='true']",
                "input[type='checkbox'][title*='camera' i]:checked"]},
            {"name": "Mikrofon aus", "optional": True, "timeout": 3, "action": "off", "sel": [
                "[data-tid='toggle-mute'][aria-checked='true']", "div[title*='microphone' i] [aria-checked='true']",
                "input[type='checkbox'][title*='microphone' i]:checked"]},
            {"name": "Beitreten", "optional": False, "timeout": 20, "action": "click", "sel": [
                "button[data-tid='prejoin-join-button']", "button:has-text('Join now')",
                "button:has-text('Jetzt teilnehmen')", "button:has-text('Join meeting')"]},
        ],
        "in_meeting": ["#hangup-button", "[data-tid='hangup-main-btn']", "button[aria-label*='Leave' i]",
                       "button[aria-label*='Verlassen' i]", "[data-tid='call-hangup']"],
        "lobby": ["text=/someone will let you in|jemand lässt sie|wait for someone|warten sie/i",
                  "[data-tid='lobby-screen']"],
        "ended": ["text=/meeting has ended|you've been removed|you were removed|besprechung wurde beendet|"
                  "sie wurden entfernt|call ended|anruf beendet|denied your request|abgelehnt/i"],
        "leave": ["#hangup-button", "[data-tid='hangup-main-btn']", "button[aria-label*='Leave' i]"],
        "chat_open": ["#chat-button", "[data-tid='chat-button']", "button[aria-label*='Chat' i]"],
        "chat_input": ["[data-tid='ckeditor'] [contenteditable='true']", "div[role='textbox'][contenteditable='true']"],
        "speaker": ["[data-tid='voice-level-stream-outline'] ~ * [data-tid*='display-name']",
                    "[data-is-speaking='true'] [data-tid*='name']",
                    "[data-stream-type='Video'][data-is-speaking='true'] [aria-label]"],
        "participants": ["[data-tid='roster-participant'] [data-tid*='name']", "[data-cid='roster-participant'] span"],
        "query": {"anon": "true", "suppressPrompt": "true", "launchAgent": "join_launcher"},
    },
    "zoom": {
        "steps": [
            {"name": "Hinweise bestätigen", "optional": True, "timeout": 8, "action": "click", "sel": [
                "button:has-text('Accept Cookies')", "#onetrust-accept-btn-handler", "button:has-text('I Agree')",
                "button:has-text('Agree')", "button:has-text('Zustimmen')"]},
            {"name": "Name eingeben", "optional": False, "timeout": 45, "action": "fill", "sel": [
                "#input-for-name", "input[placeholder*='name' i]", "input[aria-label*='name' i]"]},
            {"name": "Beitreten", "optional": False, "timeout": 20, "action": "click", "sel": [
                "button.preview-join-button", "button:has-text('Join')", "button:has-text('Beitreten')"]},
            {"name": "Computeraudio", "optional": True, "timeout": 25, "action": "click", "sel": [
                "button:has-text('Join Audio by Computer')", "button:has-text('Join with Computer Audio')",
                "button:has-text('Per Computer dem Audio beitreten')"]},
        ],
        "in_meeting": ["button[aria-label*='Leave' i]", "button.footer__leave-btn", "button:has-text('Leave')"],
        "lobby": ["text=/waiting for the host|host will let you in|warten sie, bis der host|"
                  "please wait, the meeting host/i"],
        "ended": ["text=/meeting has been ended|this meeting has ended|removed you|meeting ended by host|"
                  "das meeting wurde beendet|vom host entfernt/i"],
        "blocked": ["text=/captcha|verify you are human|security check|sicherheitsprüfung/i",
                    "iframe[src*='captcha']"],
        "leave": ["button[aria-label*='Leave' i]", "button.footer__leave-btn"],
        "leave_confirm": ["button:has-text('Leave Meeting')", "button:has-text('Meeting verlassen')"],
        "chat_open": ["button[aria-label*='chat' i]"],
        "chat_input": ["div[contenteditable='true'].tiptap", "div[contenteditable='true'][aria-label*='chat' i]",
                       "textarea.chat-box__chat-textarea"],
        "speaker": [".speaker-active-container__video-frame .video-avatar__avatar-name",
                    ".speaker-bar-container__video-frame--active .video-avatar__avatar-footer span",
                    ".gallery-video-container__video-frame--active .video-avatar__avatar-footer span"],
        "participants": [".participants-item__display-name"],
    },
    "meet": {
        "steps": [
            {"name": "Hinweise schließen", "optional": True, "timeout": 6, "action": "click", "sel": [
                "button:has-text('Got it')", "button:has-text('Dismiss')", "button:has-text('Verstanden')"]},
            {"name": "ohne Mikrofon/Kamera", "optional": True, "timeout": 6, "action": "click", "sel": [
                "button:has-text('Continue without microphone and camera')",
                "button:has-text('Ohne Mikrofon und Kamera fortfahren')"]},
            {"name": "Name eingeben", "optional": True, "timeout": 30, "action": "fill", "sel": [
                "input[aria-label='Your name']", "input[placeholder='Your name']", "input[aria-label='Ihr Name']",
                "input[type='text'][jsname]"]},
            {"name": "Mikrofon aus", "optional": True, "timeout": 3, "action": "off", "sel": [
                "div[role='button'][aria-label*='Turn off microphone' i]",
                "div[role='button'][aria-label*='Mikrofon deaktivieren' i]"]},
            {"name": "Kamera aus", "optional": True, "timeout": 3, "action": "off", "sel": [
                "div[role='button'][aria-label*='Turn off camera' i]",
                "div[role='button'][aria-label*='Kamera deaktivieren' i]"]},
            {"name": "Beitreten", "optional": False, "timeout": 30, "action": "click", "sel": [
                "button:has-text('Ask to join')", "button:has-text('Join now')", "button:has-text('Teilnahme anfragen')",
                "button:has-text('Jetzt teilnehmen')"]},
        ],
        "in_meeting": ["button[aria-label*='Leave call' i]", "button[aria-label*='Anruf verlassen' i]"],
        "lobby": ["text=/asking to be let in|please wait until a meeting host|warten, bis sie|"
                  "jemand in der besprechung/i"],
        "ended": ["text=/you've been removed|you left the meeting|the call has ended|meeting has ended|"
                  "you can't join this video call|someone in the call denied|"
                  "sie wurden entfernt|sie haben die besprechung verlassen|anfrage wurde abgelehnt/i"],
        "leave": ["button[aria-label*='Leave call' i]", "button[aria-label*='Anruf verlassen' i]"],
        "chat_open": ["button[aria-label*='Chat with everyone' i]", "button[aria-label*='Chat' i]"],
        "chat_input": ["textarea[aria-label*='Send a message' i]", "textarea[aria-label*='Nachricht senden' i]"],
        "speaker": ["div[data-participant-id] [data-self-name]:not([data-self-name=''])"],
        "participants": ["div[role='listitem'][aria-label]"],
    },
}


def profiles(root: Path | None = None) -> dict[str, dict]:
    """Eingebaute Abläufe, ergänzt um meetingbot-profile.json (gleiche Schlüssel überschreiben)."""
    out = copy.deepcopy(PROFILES)
    f = root / "meetingbot-profile.json" if root else None
    if f and f.exists():
        try:
            extra = json.loads(f.read_text("utf-8"))
            for plat, d in extra.items():
                if plat in out and isinstance(d, dict):
                    out[plat].update(d)
        except (ValueError, OSError):
            log.warning("meetingbot-profile.json unlesbar, eingebaute Abläufe")
    return out


def browser_url(platform: str, url: str, prof: dict) -> str:
    q = prof.get("query") or {}
    if platform != "teams" or not q:
        return url
    p = urllib.parse.urlparse(url)
    have = urllib.parse.parse_qs(p.query)
    add = {k: v for k, v in q.items() if k not in have}
    if not add:
        return url
    query = p.query + ("&" if p.query else "") + urllib.parse.urlencode(add)
    return urllib.parse.urlunparse(p._replace(query=query))
