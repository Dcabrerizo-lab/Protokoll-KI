"""Online-Besprechungen: Zwei-Spur-Aufnahme (Mikrofon = ich, Systemton = die anderen) ohne echte Geräte.

Synthetische Aufnahmen aus echten Sprachaufnahmen (zweispur_synth.py): Echo-Fall (Lautsprecher ins Mikrofon,
Raumhall, Verzögerung), Kopfhörer-Fall, Doppelsprechen, Startversatz der Aufnahmeströme. Dazu die
Sprecherzuordnung „Ich“ im Verarbeitungsablauf (Diarisierung/Erkennung durch Attrappen ersetzt).
"""
from __future__ import annotations

import json
import os
from pathlib import Path

import numpy as np
import pytest

import zweispur_synth as S
from pkpc import audio, core, export, online, transcribe as tr, zweispur as z
from pkpc.model import Segment, Speaker


def _prepared(tmp_path: Path, sc: S.Scene, offsets: dict | None = None):
    audio.write_wav(tmp_path / "mic.wav", sc.mic)
    audio.write_wav(tmp_path / "system.wav", sc.system)
    info = z.prepare(tmp_path, tmp_path / "audio.wav", offsets)
    a = z.load_analysis(tmp_path)
    n = len(a["near"])
    return info, a, S.frames(sc.near_truth, z.HOP, n), S.frames(sc.sys_truth, z.HOP, n)


def _far_from(m: np.ndarray, frames: int = 20) -> np.ndarray:
    return ~np.convolve(m, np.ones(2 * frames + 1), mode="same").astype(bool)


def _mic_part(tmp_path: Path, info: dict) -> np.ndarray:
    """Bereinigte Mikrofonspur; zur Probe gegen die Mischung (Mischung minus ausgerichteter Systemton)."""
    clean = z.read_all(tmp_path / "mic.wav")
    mix = z.read_all(tmp_path / "audio.wav")
    sys_al = z.read_all(tmp_path / "system.wav")
    n = min(len(mix), len(sys_al), len(clean))
    from_mix = (mix[:n] - sys_al[:n] * info["gain_system"]) / info["gain_mic"]
    assert np.mean((from_mix - clean[:n]) ** 2) < 1e-6
    return clean


def _energy(x: np.ndarray, mask: np.ndarray) -> float:
    m = mask[:len(x)]
    return float(np.mean(x[:len(m)][m] ** 2)) if m.any() else 0.0


# ------------------------------------------------------------------ Kreuzkorrelation

def test_gcc_phat_findet_verzoegerung_auch_mit_hall():
    sc = S.scene(echo=False)
    sysx = sc.system[: 12 * 16000]
    echo = np.convolve(sysx, S.room_ir(), mode="full")[: len(sysx)] * 0.3
    d = int(0.12 * 16000)
    mic = np.concatenate([np.zeros(d, np.float32), echo[:-d]]) + np.random.default_rng(0).standard_normal(len(sysx)) * 1e-3
    lag, q = z.gcc_phat(mic, sysx)
    assert abs(lag - d) <= 2 and q > 7
    # ohne Echo (Kopfhörer) keine klare Spitze
    _, q0 = z.gcc_phat(np.random.default_rng(1).standard_normal(len(sysx)).astype(np.float32) * 1e-3, sysx)
    assert q0 < 7


# ------------------------------------------------------------------ Echo-Fall

def test_echo_fall_eigene_stimme_erkannt_echo_nicht(tmp_path):
    sc = S.scene(echo=True)
    info, a, nt, st = _prepared(tmp_path, sc)
    assert info["lags_ms"][0] == 70 and not info["headset"]
    hit = (a["near"] & nt).sum() / nt.sum()
    echo_only = st & _far_from(nt)
    false = (a["near"] & echo_only).sum() / echo_only.sum()
    assert hit > 0.95, hit
    assert false < 0.03, false
    assert a["sys"][st].mean() > 0.95 and not a["sys"][_far_from(st, 40)].any()


def test_echo_wird_in_der_mischung_gedaempft_eigene_stimme_nicht(tmp_path):
    sc = S.scene(echo=True)
    info, a, nt, st = _prepared(tmp_path, sc)
    mic_clean = _mic_part(tmp_path, info)
    per_sample = lambda m: np.repeat(m, z.HOP)[: len(mic_clean)]  # noqa: E731
    echo_only = per_sample(st & _far_from(nt))
    near_only = per_sample(nt & ~st & _far_from(st))
    erle = 10 * np.log10(_energy(sc.mic, echo_only) / max(_energy(mic_clean, echo_only), 1e-12))
    keep = 10 * np.log10(_energy(mic_clean, near_only) / _energy(sc.mic, near_only))
    assert erle > 20, f"Echo nur um {erle:.1f} dB gedämpft"
    assert abs(keep) < 1.0, f"eigene Stimme um {keep:.1f} dB verändert"
    assert len(z.read_all(tmp_path / "audio.wav")) == len(sc.mic)


def test_lautes_echo_mit_bluetooth_verzoegerung(tmp_path):
    sc = S.scene(echo=True, echo_gain=0.8, delay=0.2)
    info, a, nt, st = _prepared(tmp_path, sc)
    assert abs(info["lags_ms"][0] - 200) <= 1
    echo_only = st & _far_from(nt)
    assert (a["near"] & echo_only).sum() / echo_only.sum() < 0.03
    assert (a["near"] & nt).sum() / nt.sum() > 0.95


def test_doppelsprechen_eigener_beitrag_mitten_im_ferngespraech(tmp_path):
    sc = S.scene(echo=True, double_talk=True)
    info, a, nt, st = _prepared(tmp_path, sc)
    t0, t1 = 26.0, 26.0 + 4.6
    rng = slice(int(t0 / z.FRAME_SEC) + 15, int(t1 / z.FRAME_SEC) - 15)
    # eigene Stimme erkannt, obwohl die anderen weiterreden; deren Echo zählt nicht als eigene Sprache
    assert a["near"][rng][nt[rng]].mean() > 0.9
    echo_only = st & _far_from(nt)
    assert (a["near"] & echo_only).sum() / echo_only.sum() < 0.03


# ------------------------------------------------------------------ Kopfhörer-Fall

def test_kopfhoerer_fall(tmp_path):
    sc = S.scene(echo=False)
    info, a, nt, st = _prepared(tmp_path, sc)
    assert info["headset"] and info["lags_ms"] == [0, 0]
    assert (a["near"] & nt).sum() / nt.sum() > 0.95
    assert (a["near"] & st & _far_from(nt)).sum() == 0
    mic_clean = _mic_part(tmp_path, info)
    near_only = np.repeat(nt & ~st, z.HOP)[: len(mic_clean)]
    keep = 10 * np.log10(_energy(mic_clean, near_only) / _energy(sc.mic, near_only))
    assert abs(keep) < 1.0
    # Mischung = Mikrofon + Systemton, beide hörbar
    mix = z.read_all(tmp_path / "audio.wav")
    sys_only = np.repeat(st & ~nt, z.HOP)[: len(mix)]
    assert _energy(mix, sys_only) > 1e-4 and _energy(mix, np.repeat(nt, z.HOP)[: len(mix)]) > 1e-4


def test_startversatz_der_aufnahmestroeme_wird_ausgeglichen(tmp_path):
    # Systemton-Strom startete 0,3 s später: vorne fehlen ihm 0,3 s; die Aufnahme meldet den Versatz
    sc = S.scene(echo=True, sys_start_offset=0.3)
    info, a, nt, st = _prepared(tmp_path, sc, {"mic": 0.0, "system": 0.3})
    assert abs(info["lags_ms"][0] - 70) <= 1, info
    assert (a["near"] & nt).sum() / nt.sum() > 0.95


def test_taktdrift_zwischen_den_geraeten_wird_nachgefuehrt(tmp_path):
    """Mikrofon und Ausgabe haben verschiedene Takte (hier extrem: 300 ppm, 45 ms in 150 s)."""
    meeting, a, _ = S._load()
    r = 16000
    n = 150 * r
    sysx = np.zeros(n, np.float32)
    near = np.zeros(n, np.float32)
    for k in range(5):
        seg = meeting[(k % 3) * 20 * r:((k % 3) * 20 + 20) * r] * 0.8
        sysx[k * 30 * r:k * 30 * r + len(seg)] += seg
        near[(k * 30 + 22) * r:(k * 30 + 22) * r + len(a)] += a * 0.9
    t = np.arange(n) / r
    echo = np.interp(t - (0.05 + 300e-6 * t), t, np.convolve(sysx, S.room_ir(), mode="full")[:n]) * 0.35
    mic = (near + echo + np.random.default_rng(0).standard_normal(n) * 7e-4).astype(np.float32)
    audio.write_wav(tmp_path / "mic.wav", mic)
    audio.write_wav(tmp_path / "system.wav", sysx)
    info = z.prepare(tmp_path, tmp_path / "audio.wav")
    lags = info["lags_ms"]
    assert lags == sorted(lags) and lags[-1] - lags[0] >= 20, lags
    an = z.load_analysis(tmp_path)
    nt = S.frames(S._active(near), z.HOP, len(an["near"]))
    st = S.frames(S._active(sysx), z.HOP, len(an["near"]))
    echo_only = st & _far_from(nt)
    assert (an["near"] & nt).sum() / nt.sum() > 0.95
    assert (an["near"] & echo_only).sum() / echo_only.sum() < 0.02


def test_vorbereitung_ist_idempotent(tmp_path):
    sc = S.scene(echo=True)
    info, *_ = _prepared(tmp_path, sc)
    before = (tmp_path / "audio.wav").stat().st_mtime_ns
    again = z.prepare(tmp_path, tmp_path / "audio.wav", {"mic": 0, "system": 5})   # Versatz nicht nochmal
    assert again == info and (tmp_path / "audio.wav").stat().st_mtime_ns == before


# ------------------------------------------------------------------ Sprecher zusammenführen

def test_abschnitte_aus_maske_und_gate():
    fs = z.FRAME_SEC
    mask = np.zeros(int(10 / fs), bool)
    mask[int(1 / fs):int(2 / fs)] = True
    mask[int(2.3 / fs):int(3 / fs)] = True        # Lücke 0,3 s: wird überbrückt
    mask[int(6 / fs):int(7 / fs)] = True
    turns = z.mask_turns(mask, fs, 0)
    assert [(round(t.start, 1), round(t.end, 1), t.speaker) for t in turns] == [(1.0, 3.0, 0), (6.0, 7.0, 0)]
    x = np.ones(10 * 16000, np.float32)
    g = z.gate(x, mask, fs)
    assert g[int(1.5 * 16000)] == pytest.approx(1, abs=1e-3) and g[int(4.5 * 16000)] == 0
    assert 0 < g[int(0.8 * 16000)] <= 1      # Rand von 0,25 s mit weichem Übergang


def test_renumber_remote_haelt_ich_bei_null():
    segs = [Segment(3, 0, 1, "a"), Segment(0, 1, 2, "b"), Segment(5, 2, 3, "c"), Segment(3, 3, 4, "d")]
    out, remap = z.renumber_remote(segs)
    assert [g.speaker_id for g in out] == [1, 0, 2, 1] and remap == {0: 0, 3: 1, 5: 2}


# ------------------------------------------------------------------ Verarbeitung mit eigenem Namen

class _Set:
    id, whisper, llm, context, no_think = "test", "parakeet", None, 0, False


def test_verarbeitung_ordnet_mikrofon_dem_eigenen_namen_zu(tmp_path, monkeypatch):
    os.environ["PK_DATA_DIR"] = str(tmp_path / "data")
    sc = S.scene(echo=True, double_talk=True)
    settings = core.SettingsStore(tmp_path)
    settings.update(own_name="Anna Meier", fach_genauer=False)
    lib = core.Library(tmp_path)
    proc = core.Processor(lib, settings, tmp_path / "docs")
    m = lib.create("Online", status="RECORDED")
    folder = lib.dir_for(m.id)
    audio.write_wav(folder / "mic.wav", sc.mic)
    audio.write_wav(folder / "system.wav", sc.system)
    lib.save(m, {"source": "pc-online", "consent": True, "trackOffsets": {"mic": 0.0, "system": 0.0},
                 "tracks": {"mic": str(folder / "mic.wav"), "system": str(folder / "system.wav")}})
    seen = {}

    def fake_diarize(samples, n, cb):
        seen["diarized_system"] = np.allclose(samples, audio.read_mono16k(folder / "system.wav"))
        seen["n"] = n
        # zwei Fernsprecher: erster Abschnitt Sprecher 7, zweiter Sprecher 4
        return [tr.Turn(0.0, 12.0, 7), tr.Turn(22.0, 32.0, 4)]

    def fake_transcribe(samples, chunks, prefix, lang, on_prog, expected, names, words_out=None, gain=None):
        mic_pass = {c.speaker for c in chunks} == {0}
        if mic_pass:   # Mikrofon nur mit eigener Sprache: Ferngespräch (0-12 s) ist stumm geschaltet
            seen["mic_silent_early"] = float(np.abs(samples[16000: 11 * 16000]).max()) == 0.0
            seen["mic_has_me"] = float(np.abs(samples[14 * 16000: 15 * 16000]).max()) > 0.05
        on_prog(1, 1, [])
        words_out.append(tr.Word("w", chunks[0].start, chunks[0].start + 0.2))
        return [Segment(c.speaker, c.start, c.end, f"Satz {i}.") for i, c in enumerate(chunks)]
    monkeypatch.setattr(tr, "diarize", fake_diarize)
    monkeypatch.setattr(tr, "transcribe", fake_transcribe)
    m = lib.update(m.id, lambda x: x.copy(expected_speakers=3))
    proc._transcribe(m.id, _Set())
    m = lib.get(m.id)
    assert seen["diarized_system"] and seen["n"] == 2       # 3 Personen = ich + 2 andere
    assert seen["mic_silent_early"] and seen["mic_has_me"]
    names = {s.id: s.name for s in m.speakers}
    assert names[0] == "Anna Meier"
    assert names[1] == "Person 1" and names[2] == "Person 2"
    # eigene Beiträge (13 s, 26 s, 33 s) gehören „Anna Meier“, Ferngespräch den anderen
    for t0, t1, _ in sc.near_times:
        inside = [g for g in m.segments if g.start < t1 - 0.5 and g.end > t0 + 0.5]
        assert inside and any(g.speaker_id == 0 for g in inside), (t0, inside)
    assert [g.speaker_id for g in m.segments if g.start < 12.5] == [1]
    # Doppelsprechen: Fernbeitrag 22-32 s und eigener Einwurf 26 s stehen beide im Transkript
    assert {g.speaker_id for g in m.segments if 21.5 <= g.start < 31} == {0, 2}
    assert [g.start for g in m.segments] == sorted(g.start for g in m.segments)
    assert Path(m.audio_file).exists()
    ex = lib.extra[m.id]
    assert ex["online"]["lags_ms"][0] == 70
    # Protokollkopf mit Einwilligungshinweis
    md = export.render_markdown(export.build_blocks(m, note="Online-Besprechung, mit Einwilligung aller Teilnehmenden aufgezeichnet."))
    assert "Einwilligung" in md and "Anna Meier" in md


def test_hinweis_im_protokollkopf_auch_englisch():
    from pkpc.english import CONSENT_NOTE
    from pkpc.model import Meeting
    m = Meeting(id="x", title="Call", created_at=1764583200000, audio_file="", status="DONE",
                segments=[Segment(0, 0, 2, "Hello.")], speakers=[Speaker(0, "Anna")])
    de = export.build_blocks(m, note=CONSENT_NOTE)
    assert any(b.kind == "meta" and b.label == "Hinweis" and "Einwilligung" in b.text for b in de)
    en = export.build_blocks(m.copy(language="en"), note=CONSENT_NOTE)
    assert any(b.kind == "meta" and b.label == "Note" and "consent" in b.text for b in en)
    assert not any(b.label == "Hinweis" for b in export.build_blocks(m))


# ------------------------------------------------------------------ Geräte und Erkennung (ohne Hardware)

def test_besprechungsprogramme_werden_erkannt():
    assert online.app_name("MSTeams_8wekyb3d8bbwe") == "Microsoft Teams"
    assert online.app_name(r"C:#Users#a#AppData#Roaming#Zoom#bin#CptHost.exe") == "Zoom"
    assert online.app_name(r"C:#Program Files#Google#Chrome#Application#chrome.exe").startswith("Browser")
    assert online.app_name("microsip.exe").startswith("Telefon")
    assert online.app_name(r"C:#Program Files#Protokoll KI#ProtokollKI.exe") is None
    assert online.app_name("notepad.exe") is None


def test_detect_meeting_bevorzugt_besprechungsprogramm(monkeypatch):
    monkeypatch.setattr(online, "mic_users", lambda: ["chrome", "MSTeams_8wekyb3d8bbwe"])
    assert online.detect_meeting() == "Microsoft Teams"
    monkeypatch.setattr(online, "mic_users", lambda: ["explorer.exe"])
    assert online.detect_meeting() is None


def test_standard_systemton_passt_zum_ausgabegeraet():
    class Spk:
        id, name = "alsa_output.pci.analog-stereo", "Eingebaute Audio Analog Stereo"
    systems = [{"id": "other.monitor", "name": "Ton von HDMI"},
               {"id": "alsa_output.pci.analog-stereo.monitor", "name": "Ton von Eingebaute Audio Analog Stereo"}]
    assert online._default_system_id(systems, Spk()) == "alsa_output.pci.analog-stereo.monitor"

    class WinSpk:
        id, name = "{0.0.0.00000000}.{abc}", "Lautsprecher (Realtek)"
    wsys = [{"id": "{0.0.0.00000000}.{zzz}", "name": "HDMI"}, {"id": "{0.0.0.00000000}.{abc}", "name": "Lautsprecher (Realtek)"}]
    assert online._default_system_id(wsys, WinSpk()) == "{0.0.0.00000000}.{abc}"


def test_einstellungen_abwaertskompatibel(tmp_path):
    (tmp_path / "settings.json").write_text(json.dumps({"language": "de", "organization": "Haus A"}), "utf-8")
    s = core.SettingsStore(tmp_path).value
    assert s.own_name == "" and s.consent_note is True and s.organization == "Haus A"


@pytest.mark.skipif(os.environ.get("PK_LOOPBACK_TEST") != "1", reason="nur mit virtuellem Tongerät (CI)")
def test_aufnahme_mit_virtuellem_geraet(tmp_path):
    """Echte Aufnahme über PulseAudio (CI: Null-Sink als Lautsprecher, Remap-Quelle als Mikrofon)."""
    import subprocess
    import time
    d = online.devices()
    assert d["available"], d
    assert d["defaultSystem"], d
    tone = (0.3 * np.sin(2 * np.pi * 440 * np.arange(16000 * 3) / 16000)).astype(np.float32)
    audio.write_wav(tmp_path / "ton.wav", tone)
    rec = online.OnlineRecorder()
    res = rec.start("m1", tmp_path, d.get("defaultMic") or None, d["defaultSystem"])
    assert "system" in res["tracks"], res
    p = subprocess.Popen(["paplay", str(tmp_path / "ton.wav")])
    levels = []
    for _ in range(30):
        time.sleep(0.1)
        levels.append(rec.state()["levels"]["system"] or 0)
    p.wait(10)
    time.sleep(0.5)
    mid, sec, info = rec.stop()
    assert mid == "m1" and sec > 2.5, (sec, info)
    assert max(levels) > 0.3, levels
    x = audio.read_mono16k(info["files"]["system"])
    spec = np.abs(np.fft.rfft(x))
    peak = np.argmax(spec) * 16000 / (2 * (len(spec) - 1))
    assert abs(peak - 440) < 5, peak
    print("Spuren:", info)
