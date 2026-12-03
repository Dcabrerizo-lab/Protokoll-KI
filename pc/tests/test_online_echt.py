"""Online-Besprechung mit echten Modellen: Zwei-Spur-Aufnahme (Echo-Fall) durch Sprechererkennung und Parakeet.

Läuft nur, wenn Sprechererkennung und Parakeet unter PK_MODELS_DIR liegen (CI: pc.yml nach dem
Ende-zu-Ende-Test). Lokal ohne Modelle: übersprungen.
"""
from __future__ import annotations

import os

import pytest

import zweispur_synth as S
from pkpc import audio, catalog, core

NEEDED = [f.name for f in catalog.common_files()] + [f.name for f in catalog.whisper_files("parakeet")]
pytestmark = pytest.mark.skipif(not all(catalog.path(n).exists() for n in NEEDED),
                                reason="Modelle für Sprechererkennung/Parakeet nicht geladen")


class _Set:
    id, whisper, llm, context, no_think = "test", "parakeet", None, 0, False


@pytest.mark.parametrize("echo", [True, False], ids=["lautsprecher", "kopfhoerer"])
def test_online_besprechung_ich_und_andere(tmp_path, echo):
    os.environ.setdefault("PK_DATA_DIR", str(tmp_path / "data"))
    sc = S.scene(echo=echo, double_talk=True)
    settings = core.SettingsStore(tmp_path)
    settings.update(own_name="Anna Meier", fach_genauer=False, branche="ALLGEMEIN")
    lib = core.Library(tmp_path)
    proc = core.Processor(lib, settings, tmp_path / "docs")
    m = lib.create("Online", status="RECORDED")
    folder = lib.dir_for(m.id)
    audio.write_wav(folder / "mic.wav", sc.mic)
    audio.write_wav(folder / "system.wav", sc.system)
    lib.save(m, {"source": "pc-online", "tracks": {"mic": str(folder / "mic.wav"), "system": str(folder / "system.wav")}})
    proc._transcribe(m.id, _Set())
    m = lib.get(m.id)
    for g in m.segments:
        print(f"{g.start:6.1f}-{g.end:6.1f} {m.speaker_name(g.speaker_id)}: {g.text}")
    print("Zwei-Spur:", lib.extra[m.id].get("online"))
    me = [g for g in m.segments if g.speaker_id == 0]
    others = [g for g in m.segments if g.speaker_id != 0]
    assert m.speaker_name(0) == "Anna Meier"
    assert others, "andere Teilnehmende fehlen"
    # Eigene Beiträge (13 s, 26 s, 33 s) gehören Anna; das Ferngespräch 0–12 s niemals
    for t0, t1, _ in sc.near_times:
        assert any(g.start < t1 and g.end > t0 for g in me), (t0, t1)
    assert not any(g.end < 12.3 for g in me)
    me_words = sum(len(g.text.split()) for g in me)
    assert me_words >= 15, me_words
    # Echo-Fall: der Text des Ferngesprächs taucht nicht doppelt (als Echo im Mikrofon) auf
    early = " ".join(g.text for g in others if g.end < 12.5).lower().split()
    later_me = " ".join(g.text for g in me).lower().split()
    common = [w for w in set(early) if len(w) > 5 and w in later_me]
    assert len(common) <= 2, common
