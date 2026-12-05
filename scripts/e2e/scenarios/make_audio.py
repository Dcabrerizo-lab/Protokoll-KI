"""Erzeugt die Test-Audios aller Szenarien mit Offline-TTS (sherpa-onnx + Piper-Stimmen).

Aufruf: python make_audio.py <voices_dir> <out_dir>
Ergebnis je Szenario: <name>.wav (16 kHz mono), <name>.json (Referenz: Sprecher, Zeiten, Text, Erwartungen).
Varianten: *_laerm (Störgeräusch ~10 dB SNR), *_leise (-26 dB), lang (~7 min), stille, kurz.

Stress-Szenarien (werden nicht eingecheckt, siehe scenarios.STRESS):
  python make_audio.py <voices_dir> <out_dir> --stress       Basis + Stress
  python make_audio.py <voices_dir> <out_dir> --nur-stress   nur Stress (Basis wird nur intern erzeugt)
  zusätzlich --marathon: sehr lange Aufnahme (scenarios.MARATHON_MINUTES) nur für den Host-Benchmark

Englische Szenarien (scenarios_en.py, Stimmen vits-piper-en_*):
  python make_audio.py <voices_dir> <out_dir> --en           nur Englisch (en_*.wav, dazu en_three_people_noise)

Sprachnotizen (scenarios.NOTIZEN, eine Stimme):
  python make_audio.py <voices_dir> <out_dir> --notiz        nur notiz_*.wav

Weitere Sprachen (scenarios_ml.py, Stimmen je Szenario):
  python make_audio.py <voices_dir> <out_dir> --ml [name …]   nur diese (Standard: alle)
"""
import json
import os
import sys

import numpy as np
import scipy.signal as ss
import sherpa_onnx
import soundfile as sf

sys.path.insert(0, os.path.dirname(__file__))
from scenarios import LONG_PARTS, SCENARIOS, VOCABULARY, VOICES  # noqa: E402

VOICE_DIR, OUT = sys.argv[1], sys.argv[2]
FLAGS = set(sys.argv[3:])
ONLY_STRESS = "--nur-stress" in FLAGS
WITH_STRESS = ONLY_STRESS or "--stress" in FLAGS
MARATHON = "--marathon" in FLAGS
ENGLISH = "--en" in FLAGS
MULTI = "--ml" in FLAGS
os.makedirs(OUT, exist_ok=True)
rng = np.random.default_rng(42)


def load_voice(name):
    d = f"{VOICE_DIR}/vits-piper-{name}"
    cfg = sherpa_onnx.OfflineTtsConfig(model=sherpa_onnx.OfflineTtsModelConfig(
        vits=sherpa_onnx.OfflineTtsVitsModelConfig(
            model=f"{d}/{name}.onnx", tokens=f"{d}/tokens.txt", data_dir=f"{d}/espeak-ng-data"),
        num_threads=4))
    return sherpa_onnx.OfflineTts(cfg)


SIDS = {}
if MULTI:
    from scenarios_ml import SCENARIOS_ML  # noqa: E402
    wanted = [a for a in sys.argv[3:] if not a.startswith("--")] or list(SCENARIOS_ML)
    tts = {}
elif ENGLISH:
    from scenarios_en import SCENARIOS_EN, VOCABULARY_EN, VOICES_EN  # noqa: E402
    tts = {key: load_voice(v) for key, v in VOICES_EN.items()}
else:
    tts = {key: load_voice(f"de_DE-{v}") for key, v in VOICES.items()}


def synth(lines, speed=1.05):
    out, ref, t = [], [], 0.0
    for spk, text, *lang in lines:
        a = tts[spk].generate(text, sid=SIDS.get(spk, 0), speed=speed)
        s = ss.resample_poly(np.array(a.samples, dtype=np.float32), 16000, a.sample_rate).astype(np.float32)
        s /= max(1e-6, np.abs(s).max()) / 0.6
        ref.append({"spk": spk, "start": round(t, 2), "end": round(t + len(s) / 16000, 2), "text": text,
                    **({"lang": lang[0]} if lang else {})})
        out.append(s)
        t += len(s) / 16000
        gap = float(rng.uniform(0.35, 0.9))
        out.append(np.zeros(int(16000 * gap), dtype=np.float32))
        t += gap
    audio = np.concatenate(out)
    audio += rng.standard_normal(len(audio)).astype(np.float32) * 0.003
    return audio, ref


def write(name, audio, meta):
    if ONLY_STRESS and not name.startswith("stress_"):
        return
    if "vocabulary" not in meta:
        meta = {**meta, "vocabulary": (VOCABULARY_EN if ENGLISH else VOCABULARY).get(name, [])}
    sf.write(f"{OUT}/{name}.wav", np.clip(audio, -1, 1), 16000, subtype="PCM_16")
    json.dump(meta, open(f"{OUT}/{name}.json", "w"), ensure_ascii=False, indent=1)
    print(f"{name}: {len(audio) / 16000:.1f} s")


def noisy(base):
    """Rauschen + Brummen, SNR ~10 dB (wie drei_personen_laerm)."""
    p_sig = np.mean(base ** 2)
    noise = rng.standard_normal(len(base)).astype(np.float32)
    noise = ss.lfilter(*ss.butter(2, [300 / 8000, 3000 / 8000], "band"), noise).astype(np.float32)
    mix = noise + 0.5 * np.sin(2 * np.pi * 50 * np.arange(len(base)) / 16000).astype(np.float32)
    mix *= np.sqrt(p_sig / (10 ** (10 / 10)) / np.mean(mix ** 2))
    return base + mix


if MULTI:
    for name in wanted:
        sc = SCENARIOS_ML[name]
        tts.clear(); SIDS.clear()
        for key, v in sc["voices"].items():
            voice, _, sid = v.partition("#")
            tts[key] = load_voice(voice)
            SIDS[key] = int(sid or 0)
        audio, ref = synth(sc["lines"])
        write(name, audio, {"scenario": name, "template": sc.get("template", "ALLGEMEIN"), "language": sc["language"],
                            "agenda": [], "after": None, "ref": ref, "expect": sc["expect"],
                            "vocabulary": sc.get("vocabulary", [])})
    sys.exit(0)

if ENGLISH:
    for name, sc in SCENARIOS_EN.items():
        audio, ref = synth(sc["lines"])
        meta = {"scenario": name, "template": sc["template"], "language": "en", "agenda": sc.get("agenda", []),
                "after": sc.get("after"), "ref": ref, "expect": sc["expect"]}
        write(name, audio, meta)
        if name == "en_three_people":
            write("en_three_people_noise", noisy(audio), {**meta, "scenario": "en_three_people_noise",
                                                          "expect": {**sc["expect"], "speakers": [2, 4]}})
    sys.exit(0)

if "--notiz" in FLAGS:                   # nur Sprachnotizen (scenarios.NOTIZEN), eine Stimme, etwas ruhiger
    from scenarios import NOTIZEN  # noqa: E402
    for name, sc in NOTIZEN.items():
        audio, ref = synth(sc["lines"], speed=1.0)
        write(name, audio, {"scenario": name, "kind": "note", "branche": sc["branche"], "folder": sc["folder"],
                            "template": "ALLGEMEIN", "agenda": [], "ref": ref, "expect": sc["expect"], "vocabulary": []})
    sys.exit(0)

cache = {}
for name, sc in SCENARIOS.items():
    audio, ref = synth(sc["lines"])
    cache[name] = (audio, ref)
    write(name, audio, {"scenario": name, "template": sc["template"], "agenda": sc.get("agenda", []),
                        "after": sc.get("after"), "ref": ref, "expect": sc["expect"]})

# Störgeräusche: Rauschen + tieffrequentes Brummen + "Stimmengewirr" (gefilterte Rauschbursts), SNR ~10 dB
base, ref = cache["drei_personen"]
p_sig = np.mean(base ** 2)
noise = rng.standard_normal(len(base)).astype(np.float32)
noise = ss.lfilter(*ss.butter(2, [300 / 8000, 3000 / 8000], "band"), noise).astype(np.float32)
hum = 0.5 * np.sin(2 * np.pi * 50 * np.arange(len(base)) / 16000).astype(np.float32)
mix = noise + hum
mix *= np.sqrt(p_sig / (10 ** (10 / 10)) / np.mean(mix ** 2))
sc = SCENARIOS["drei_personen"]
write("drei_personen_laerm", base + mix, {"scenario": "drei_personen_laerm", "template": "ALLGEMEIN", "agenda": [],
                                          "ref": ref, "expect": {**sc["expect"], "speakers": [2, 4]}})
write("drei_personen_leise", base * 0.05, {"scenario": "drei_personen_leise", "template": "ALLGEMEIN", "agenda": [],
                                           "ref": ref, "expect": sc["expect"]})

# Lange Besprechung
parts, refs, off = [], [], 0.0
for p in LONG_PARTS:
    a, r = cache[p]
    parts.append(a)
    refs += [{**x, "start": x["start"] + off, "end": x["end"] + off} for x in r]
    off += len(a) / 16000
long_audio = np.concatenate(parts)
write("lang", long_audio, {"scenario": "lang", "template": "ALLGEMEIN", "agenda": [], "ref": refs,
                           "expect": {"speakers": [3, 8], "keywords": ["Sommerfest", "Tour", "Rollator"],
                                      "task_owners": ["Becker"], "min_tasks": 4, "decisions_any": []}})

# Randfälle
write("stille", rng.standard_normal(16000 * 20).astype(np.float32) * 0.002,
      {"scenario": "stille", "template": "ALLGEMEIN", "agenda": [], "ref": [], "expect": {"error": True}})
write("kurz", cache["zwei_personen"][0][: int(16000 * 0.6)],
      {"scenario": "kurz", "template": "ALLGEMEIN", "agenda": [], "ref": [], "expect": {"error": True}})

if WITH_STRESS or MARATHON:
    import stress_audio  # noqa: E402
    stress_audio.run(VOICE_DIR, tts, cache, write, written=[(n, *cache[n]) for n in SCENARIOS],
                     marathon=MARATHON, out_dir=OUT)
