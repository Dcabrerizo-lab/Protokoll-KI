"""Großer fehlerfreier Normaltext für den Fehlkorrekturtest: deutsche Europarl-Reden (NLTK-Daten,
europarl_raw.zip von github.com/nltk/nltk_data), ca. 20 000 Sätze / 550 000 Wörter gesprochene,
förmliche Sprache – nah an Besprechungen und Gremiensitzungen.

Holen: curl -fsSL -o europarl_raw.zip https://raw.githubusercontent.com/nltk/nltk_data/gh-pages/packages/corpora/europarl_raw.zip
"""
import re
import zipfile


def _detok(s):
    s = re.sub(r" ([,.;:!?)%])", r"\1", s)
    s = re.sub(r"([(„]) ", r"\1", s)
    s = re.sub(r'" (.*?) "', r'"\1"', s)
    return s.strip()


def europarl(path):
    """Sätze (detokenisiert) aus europarl_raw.zip."""
    z = zipfile.ZipFile(path)
    out = []
    for name in sorted(z.namelist()):
        if "/german/" not in name or name.endswith("/"):
            continue
        for ln in z.read(name).decode("utf-8", "replace").splitlines():
            ln = ln.strip()
            if len(ln.split()) >= 4 and not ln.startswith("<"):
                out.append(_detok(ln))
    return out
