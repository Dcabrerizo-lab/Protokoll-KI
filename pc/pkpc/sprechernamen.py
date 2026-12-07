"""Sprecher automatisch benennen, ohne dass jemand „Person 1“ von Hand umbenennen muss
(wie engine/SpeakerNaming.kt in der App; Prüfung über app/src/test/resources/sprechernamen_paritaet.json).

Hinweise aus dem Gespräch:
 - Selbstvorstellung (stark): „Mein Name ist Anna Becker“, „Ich heiße …“, „Hier spricht Frau Schmidt“,
   „Ich bin Herr Yilmaz“, „Ich bin Anna Becker“ (Vor- und Nachname), „Ich bin die Anna“ (Duzen im Team).
 - Anrede (schwach): „Frau Schmidt, wie sehen Sie das?“ → die nächste andere Stimme ist vermutlich Frau Schmidt;
   „Danke, Herr Kaiser.“ → die vorige andere Stimme war vermutlich Herr Kaiser. Ohne Teilnehmerliste auch mit
   Vornamen („Anna, was meinst du?“), wenn derselbe Vorname mindestens zweimal so fällt und das Wort im
   Gespräch nie kleingeschrieben vorkommt („Also, …“ ist kein Name) und nie mit Artikel („das Ergebnis“).
Wer einen Namen ausspricht, ist selbst nicht diese Person. Ein Name wird nur vergeben, wenn die Hinweise
eindeutig sind (lieber „Person 2“ als ein falscher Name).
"""
from __future__ import annotations

import re
from typing import Sequence

_L = "A-Za-zÄÖÜäöüß"   # Buchstaben (in App und PC gleich, unabhängig von Unicode-Regeln)
_B = rf"(?<![{_L}])"
_N = r"[A-ZÄÖÜ][a-zäöüß]+(?:-[A-ZÄÖÜ][a-zäöüß]+)?"
TITLED = re.compile(rf"{_B}(Frau|Herrn|Herr|Dr\.|Doktor)\s+(?:Dr\.\s+)?({_N})")
INTRO_STRONG = re.compile(
    rf"{_B}(?:[Mm]ein Name ist|[Ii]ch heiße|[Hh]ier spricht)\s+(?:(?:Frau|Herr|Dr\.)\s+)*({_N}(?:\s+{_N})?)")
INTRO_BIN = re.compile(rf"{_B}[Ii]ch bin (?:(Frau|Herr|Dr\.)\s+)?(?:Dr\.\s+)?({_N}(?:\s+{_N})?)")
INTRO_ARTIKEL = re.compile(rf"{_B}[Ii]ch bin (?:die|der) ({_N})(?![{_L}])")
THANKS = re.compile(rf"^[^{_L}]*(?:[Dd]anke(?: schön)?|[Vv]ielen Dank|[Gg]enau|[Rr]ichtig|[Ss]uper),?\s+"
                    rf"(?:(Frau|Herrn|Herr)\s+)?({_N})(?![{_L}])")
# Vorname als Anrede: „Anna, wie siehst du das?“ (am Anfang, danach Komma) oder „…, oder Anna?“ (Frage am Ende)
VOC_START = re.compile(rf"^[^{_L}]*(?:(?:[Uu]nd|[Jj]a|[Aa]lso|[Gg]ut|[Oo]kay)\s+)?({_N}),")
VOC_END = re.compile(rf",\s*(?:oder\s+|und\s+)?({_N})\s*\?\s*$")
_WORD = re.compile(r"[A-Za-zÄÖÜäöüß]+")
# Nomen erkennt man am Artikel („das Ergebnis“, „ein Fakt“); „die Anna“ bleibt erlaubt (Umgangssprache)
_ARTIKEL = re.compile(rf"{_B}(?:das|des|ein|eine|einen|einem|eines|einer|kein|keine|keinen|unser|unsere|unseren)\s+"
                      rf"([A-ZÄÖÜ][a-zäöüß]+)")

# Wörter, die kein Name sind (großgeschriebene Nomen nach „ich bin …“, Satzanfänge vor einem Komma usw.)
NOT_NAMES = {
    "Meinung", "Ansicht", "Auffassung", "Überzeugung", "Pflegekraft", "Leitung", "Teamleitung", "Leiterin", "Leiter",
    "Mitglied", "Kassenwart", "Vorsitzende", "Vorsitzender", "Sozialarbeiterin", "Sozialarbeiter",
    "Ärztin", "Arzt", "Praktikantin", "Praktikant", "Ich", "Wir", "Sie", "Die", "Der", "Das", "Und",
    "Also", "Ja", "Nein", "Gut", "Danke", "Okay", "Hallo", "Morgen", "Tag", "Abend",
    "Neue", "Neuer", "Erste", "Erster", "Letzte", "Letzter", "Einzige", "Vertretung", "Ansprechpartnerin",
    "Ansprechpartner", "Kollegin", "Kollege", "Kollegen", "Chef", "Chefin", "Protokollantin", "Protokollant",
    "Genau", "Richtig", "Super", "Prima", "Klar", "Stimmt", "Moment", "Ach", "Achso", "Na", "Naja", "Tja", "Leute",
    "Alle", "Frage", "Schön", "Toll", "Sorry", "Entschuldigung", "Bitte", "Übrigens", "Dann", "Aber", "Oder",
    "Sonst", "Doch", "Eben", "Wobei", "Vielleicht", "Natürlich", "Sicher", "Perfekt", "Wunderbar", "Gerne",
    "Herzlich", "Willkommen", "Liebe", "Lieber", "Punkt", "Thema", "Erstens", "Zweitens", "Drittens", "Kurz",
    "Ehrlich", "Wirklich", "Insgesamt", "Zusammengefasst", "Jedenfalls", "Trotzdem", "Allerdings", "Außerdem",
    "Hm", "Äh", "Ähm", "Ok", "Oh", "Mensch", "Gott", "Hey", "Tschüss", "Station", "Team", "Gruppe",
    "Montag", "Dienstag", "Mittwoch", "Donnerstag", "Freitag", "Samstag", "Sonntag", "Wochenende", "Urlaub",
    "Vormittag", "Nachmittag", "Mittag", "Heute", "Morgens", "Abends", "Hier", "Dort", "Da", "Noch", "Jetzt",
    "Kinder", "Freunde", "Mädels", "Jungs", "Zusammen", "Damen", "Herren", "Ihr", "Du", "Mama", "Papa", "Schatz",
}
_NOUN_END = ("ung", "heit", "keit", "schaft", "ion", "tät", "nis", "ismus", "kraft", "leitung", "dienst")
_TITLES = {"frau", "herr", "herrn", "dr", "prof", "doktor"}


def surname(name: str) -> str:
    """„Frau Dr. Anna Becker“ → „Becker“ (Schlüssel zum Vergleichen)."""
    parts = [p.strip().rstrip(".,") for p in name.replace(" ", " ").split(" ")]
    parts = [p for p in parts if p and p.lower() not in _TITLES]
    return parts[-1] if parts else ""


def _plausible(word: str) -> bool:
    """Wort kann ein Name sein (kein bekanntes Nomen/Füllwort, keine typische Nomen-Endung)."""
    return word not in NOT_NAMES and not word.lower().endswith(_NOUN_END)


def _vocative(text: str, start: int, end: int) -> bool:
    """Name steht als Anrede: direkt gefolgt von Komma/Fragezeichen oder am Ende des Beitrags."""
    after = text[end:].lstrip()
    return not after or after[0] in ",?!" or (after.startswith(".") and len(after) <= 1)


# „… Zimmer zwei. Kraus, wie ist der Stand?“: bekannter Name ohne Titel mitten im Beitrag vor einer Frage/Bitte
_SELBST = r"[Ii]ch bin|[Hh]ier spricht|[Nn]ame ist|[Ii]ch heiße"
_OHNE_TITEL = r"(?<!Frau )(?<!Herr )(?<!Herrn )(?<!Dr\. )"
_FRAGE = rf"(?:wie|was|wann|wer|wo|können|könnten|würden|haben|hast|sind|bist|bitte|machen|übernehmen)(?![{_L}])"
_ICH = re.compile(rf"{_B}(?:ich|wir)(?![{_L}])")
_AN_JEMAND = re.compile(rf"{_B}(?:[Bb]itte|Sie|du|dir|dich|euch|ihr|Ihr)(?![{_L}])")


def _reply(text: str) -> bool:
    """Beitrag ist eine Antwort/Feststellung in der Ich-Form (keine Frage, keine Bitte, niemand mit Sie/du angesprochen):
    „Frau Albers, ich habe zwei Angebote eingeholt.“ richtet sich an die vorige Stimme."""
    return "?" not in text and not _AN_JEMAND.search(text) and bool(_ICH.search(text))


def _snap(key: str, known: dict) -> str:
    """Verhörter Name auf die Teilnehmerliste bringen („Zelig“ → „Celik“, „Tini“/„Team“ → „Thiel“): klanglich
    nächster Name oder eindeutig gleicher bzw. um einen Laut abweichender Kölner Code."""
    if not known or key in known:
        return key
    from .namen import _closest
    from .vocabulary import cologne_phonetic, levenshtein
    c = _closest(key, list(known))
    if c:
        return c
    code = cologne_phonetic(key)
    cands = [k for k in known if code and (cologne_phonetic(k) == code or (
        len(code) >= 2 and cologne_phonetic(k)[:1] == code[:1] and levenshtein(cologne_phonetic(k), code) <= 1))]
    return cands[0] if len(cands) == 1 else key


# „Herr T, bitte.“: Name bis auf den Anfangsbuchstaben verschluckt
_INITIAL = re.compile(rf"{_B}(Frau|Herr)\s+([A-ZÄÖÜ])(?=\s*[,?!.]|\s*$)")


def _initials(text: str, known: dict) -> str:
    """„Herr T, bitte.“ → „Herr Thiel, bitte.“, wenn genau eine Person der Teilnehmerliste mit diesem Titel so
    anfängt (nur mit Titel in der Liste)."""
    def repl(m: re.Match) -> str:
        cands = [k for k, p in known.items() if k[:1] == m.group(2) and p.split()[0] == m.group(1)]
        return f"{m.group(1)} {cands[0]}" if len(cands) == 1 else m.group(0)
    return _INITIAL.sub(repl, text) if known else text


def guess(segments: Sequence, participants: Sequence[str] = ()) -> dict[int, str]:
    """Sprecher-Nr. → Name, nur wo die Hinweise eindeutig sind. segments: Objekte mit speaker_id und text."""
    known = {surname(p): p for p in participants if surname(p)}
    score: dict[int, dict[str, int]] = {}
    sayers: dict[str, set[int]] = {}
    titles: dict[str, str] = {}
    full_names: dict[str, str] = {}

    def vote(spk: int, raw: str, w: int) -> None:
        key = surname(raw)
        if not key or key in NOT_NAMES:
            return
        key = _snap(key, known)
        d = score.setdefault(spk, {})
        d[key] = d.get(key, 0) + w

    def say(key: str, spk: int) -> None:
        sayers.setdefault(_snap(key, known), set()).add(spk)

    def next_other(i: int, spk: int):
        return next((g for g in segments[i + 1:] if g.speaker_id != spk), None)

    def prev_other(i: int, spk: int):
        return next((g for g in reversed(segments[:i]) if g.speaker_id != spk), None)

    # Vornamen als Anrede nur, wenn das Wort nie kleingeschrieben vorkommt und mind. zweimal als Anrede fällt
    lower_words = {w for g in segments for w in _WORD.findall(g.text) if w[0].islower()}
    lower_words |= {w.lower() for g in segments for w in _ARTIKEL.findall(g.text)}
    first_to_full: dict[str, str] = {}   # „Anna“ → „Becker“ aus „Ich bin Anna Becker“

    def first_ok(w: str) -> bool:
        return _plausible(w) and w.lower() not in lower_words

    for g in segments:
        for m in list(INTRO_STRONG.finditer(g.text)) + list(INTRO_BIN.finditer(g.text)):
            name = m.group(m.lastindex)
            parts = name.split()
            if len(parts) == 2 and all(_plausible(p) for p in parts):
                first_to_full.setdefault(parts[0], parts[1])
    voc_count: dict[str, int] = {}
    for g in segments:
        t = THANKS.search(g.text)
        hits = [rx.search(g.text) for rx in (VOC_START, VOC_END)]
        names = [h.group(1) for h in hits if h] + ([t.group(2)] if t and not t.group(1) else [])
        for w in names:
            if first_ok(w) and w not in known:
                voc_count[w] = voc_count.get(w, 0) + 1

    def first_key(w: str) -> str:
        """Vorname → Schlüssel: Nachname aus einer Vorstellung mit vollem Namen, sonst der Vorname selbst."""
        return first_to_full.get(w, w)

    for i, g in enumerate(segments):
        text, spk = _initials(g.text, known), g.speaker_id
        for m in INTRO_STRONG.finditer(text):
            vote(spk, m.group(1), 3)
            if " " in m.group(1):
                full_names[surname(m.group(1))] = m.group(1)
        for m in INTRO_BIN.finditer(text):
            name, title = m.group(2), m.group(1)
            parts = name.split()
            # „Ich bin Becker“ nur mit Titel, mit Vor- und Nachnamen oder wenn der Name auf der Teilnehmerliste steht
            if title or surname(name) in known or (len(parts) == 2 and all(first_ok(p) for p in parts)):
                vote(spk, name, 3)
                if title:
                    titles[surname(name)] = title
                if " " in name:
                    full_names[surname(name)] = name
        for m in INTRO_ARTIKEL.finditer(text):   # „Ich bin die Anna“
            if first_ok(m.group(1)):
                vote(spk, first_key(m.group(1)), 3)
        titled = list(TITLED.finditer(text))
        for j, m in enumerate(titled):
            key = surname(m.group(2))
            titles.setdefault(key, m.group(1))
            before = text[:m.start()].lower()
            if before.endswith(("ich bin ", "hier spricht ", "name ist ")):
                continue
            say(key, spk)
            if m.group(1) == "Herrn":   # „Antrag von Herrn Engel, dass …“: Herrn ist nie eine Anrede
                continue
            sentence = re.split(r"[.?!]", before)[-1]   # nur der eigene Satz („Danke, Frau X. Herr Y, …“)
            if (m.start() >= 3 and "dank" in sentence or m.start() < 3 and _reply(text) and i > 0) \
                    and _vocative(text, m.start(), m.end()):
                t = THANKS.search(text)
                if t and t.start(2) == m.start(2):   # „Danke, Frau X“ zählt schon unten (nicht doppelt)
                    continue
                # „Danke für die Übergabe, Frau Peters.“ / „Frau Albers, ich habe …“ → die vorige andere Stimme
                prv = prev_other(i, spk)
                if prv is not None:
                    vote(prv.speaker_id, key, 1)
                continue
            # die nächste Stimme antwortet nicht, wenn in einem späteren Satz noch jemand genannt wird
            # („Frau Sommer, Sie schreiben die Mail. Herr Vogt können Sie …“)
            end = re.search(r"[.?!]", text[m.end():])
            end_at = m.end() + end.start() if end else len(text)
            later = any(o.start() > end_at for o in titled[j + 1:])
            nxt = None if later else next_other(i, spk)
            # nur echte Anrede (Komma/Fragezeichen danach): „Frau Schmidt beantragt …“ spricht über sie, nicht mit ihr
            # spricht danach erst dieselbe Stimme weiter, ist die Antwort unsicher (oft falsch zugeordneter Beitrag
            # der angesprochenen Person: „Herr Thiel, Sie legen mir … vor.“ / „Das schaffe ich.“ bei der Moderation)
            own_next = i + 1 < len(segments) and segments[i + 1].speaker_id == spk
            if nxt is not None and _vocative(text, m.start(), m.end()):
                if not own_next:
                    vote(nxt.speaker_id, key, 1)
            elif nxt is None and not later and m.start() >= 3 and _vocative(text, m.start(), m.end()):
                # Anrede am Ende, danach spricht niemand mehr („Alles klar, (D)anke für die Übergabe, Frau Peters.“):
                # gemeint ist die vorige andere Stimme
                prv = prev_other(i, spk)
                if prv is not None:
                    vote(prv.speaker_id, key, 1)
        m = THANKS.search(text)
        if m:
            key = surname(m.group(2))
            if not m.group(1) and key not in known and voc_count.get(key, 0) >= 2:
                key = first_key(key)   # „Danke, Anna.“
                ok = True
            else:
                ok = bool(m.group(1)) or key in known
            say(key, spk)
            prv = prev_other(i, spk)
            if prv is not None and ok:
                vote(prv.speaker_id, key, 1)
        for key in known:
            k = re.escape(key)
            # wer einen Namen der Liste nennt (ohne sich damit vorzustellen), ist nicht diese Person
            n_all = len(re.findall(rf"{_B}{k}(?![{_L}])", text))
            n_self = len(re.findall(rf"(?:{_SELBST})\s+(?:(?:Frau|Herr|Dr\.)\s+)*(?:[A-ZÄÖÜ][a-zäöüß]+(?:-[A-ZÄÖÜ][a-zäöüß]+)?\s+)?{k}(?![{_L}])|{_B}{k}\s+hier(?![{_L}])", text))
            if n_all > n_self:
                say(key, spk)
            if re.search(rf"(^[^{_L}]*{k},|,\s*{k}\s*[?!.]?\s*$|{_OHNE_TITEL}{_B}{k},\s*{_FRAGE})", text):
                say(key, spk)
                nxt = next_other(i, spk)
                if nxt is not None:
                    vote(nxt.speaker_id, key, 1)
        # Vorname als Anrede (ohne Teilnehmerliste)
        for rx in (VOC_START, VOC_END):
            m = rx.search(text)
            if m and voc_count.get(m.group(1), 0) >= 2:
                key = first_key(m.group(1))
                say(key, spk)
                nxt = next_other(i, spk)
                if nxt is not None:
                    vote(nxt.speaker_id, key, 1)
    # Wer einen Namen anspricht, ist nicht diese Person
    for key, spks in sayers.items():
        for s in spks:
            if s in score:
                score[s].pop(key, None)

    def display(key: str) -> str:
        if key in known:
            return known[key]
        if key in full_names:
            return full_names[key]
        t = titles.get(key)
        if t is None:
            return key
        t = t[:-1] if t.endswith("n") else t
        return f"{'Dr.' if t == 'Doktor' else t} {key}"

    # Eindeutig vergeben: höchste Punktzahl zuerst, klarer Abstand zum Zweitbesten. Ein einzelner Hinweis reicht,
    # wenn kein anderer Sprecher denselben Namen als Hinweis hat (Vergleichsaufnahmen: 4 Namen richtig, keiner falsch;
    # mit „mind. 2 Hinweise“ nur einer). Umstrittene Namen brauchen mind. 2 Punkte.
    # Mehrere Runden: ist ein Name vergeben, zählen seine Hinweise bei den übrigen Stimmen nicht mehr („Frau Sommer,
    # Sie schreiben …“ traf eine verhörte Anrede an Herrn Vogt; Frau Sommer ist schon klar, also bleibt Herr Vogt).
    out: dict[int, str] = {}
    used: set[str] = set()
    while True:
        rest = {s: {k: v for k, v in d.items() if k not in used} for s, d in score.items() if s not in out}
        holders: dict[str, int] = {}
        for d in rest.values():
            for k in d:
                holders[k] = holders.get(k, 0) + 1
        cands = []
        for s, d in rest.items():
            ranked = sorted(d.items(), key=lambda kv: -kv[1])   # stabil: bei Gleichstand erste Nennung zuerst
            if not ranked:
                continue
            best, second = ranked[0], (ranked[1][1] if len(ranked) > 1 else 0)
            if best[1] >= (1 if holders[best[0]] == 1 else 2) and best[1] >= 2 * second:
                cands.append((s, best[0], best[1]))
        cands.sort(key=lambda c: (-c[2], c[0]))
        added = False
        for s, key, _ in cands:
            if s in out or key in used:
                continue
            out[s] = display(key)
            used.add(key)
            added = True
        if not added:
            # Gleichstand auflösen: hat genau eine Stimme einen umstrittenen Namen als einzigen Hinweis und haben alle
            # anderen Stimmen mit diesem Namen einen ebenso starken anderen, bekommt sie ihn („Frau Sommer, wie ist
            # der Stand?“ traf sie; die verhörte Anrede bei Herrn Vogt zählt dann nicht mehr)
            for k in sorted(holders):
                if holders[k] < 2:
                    continue
                own = [s for s, d in rest.items() if list(d) == [k]]
                others = [d for s, d in rest.items() if k in d and list(d) != [k]]
                if len(own) == 1 and len(others) == holders[k] - 1 \
                        and all(any(v >= d[k] for x, v in d.items() if x != k) for d in others):
                    out[own[0]] = display(k)
                    used.add(k)
                    added = True
                    break
        if not added:
            break
    # Teilnehmerliste: bleibt genau eine Person und genau eine Stimme übrig (oft die Moderation, die alle anderen
    # anspricht), gehören sie zusammen, außer diese Stimme hat den Namen selbst ausgesprochen
    rest_names = [k for k in known if k not in used]
    # eine Stimme mit verhörtem Namen außerhalb der Liste („Frau Rührig“) belegt den einzigen offenen Platz mit
    # gleichem Titel („Frau Ulrich“): übrig bleibt die Moderation („Herr Richter“)
    for k in sorted(used):
        t = (titles.get(k) or "").removesuffix("n")
        same = [r for r in rest_names if known[r].split()[0].removesuffix("n") == t]
        if k not in known and t in ("Frau", "Herr") and len(same) == 1:
            rest_names.remove(same[0])
            # die Liste sagt, wer da ist: die Stimme heißt dann so wie dieser Platz
            for s, n in out.items():
                if n == display(k):
                    out[s] = known[same[0]]
    rest_spk = sorted({g.speaker_id for g in segments} - set(out))
    if len(known) >= 2 and out and len(rest_names) == 1 and len(rest_spk) == 1 \
            and rest_spk[0] not in sayers.get(rest_names[0], set()):
        out[rest_spk[0]] = known[rest_names[0]]
    # genau zwei Stimmen und zwei Personen auf der Liste, keine benannt: wer den einen Namen nennt („Danke für die
    # Übergabe, (Frau) Peters“), ist die andere Person
    elif len(known) >= 2 and len(rest_spk) == 2 and len(rest_names) == 2:
        a, b = rest_names
        # verhörte Anrede in Kleinschrift („Frau übrig.“ für Frau Ulrich) zählt für den einzigen offenen Platz mit
        # diesem Titel: wer sie ausspricht, ist nicht diese Person
        ext = {k: set(sayers.get(k, set())) for k in rest_names}
        for g in segments:
            for m in _VERHOERT.finditer(g.text):
                same = [r for r in rest_names if known[r].split()[0].removesuffix("n") == m.group(1)]
                if len(same) == 1 and m.group(2) not in _KEIN_NAME:
                    ext[same[0]].add(g.speaker_id)
        for x, y in ((a, b), (b, a)):
            sx = ext[x] & set(rest_spk)
            sy = ext[y] & set(rest_spk)
            if len(sx) == 1 and not (sy & sx) and not (sy - sx):
                s1 = next(iter(sx))
                s2 = next(s for s in rest_spk if s != s1)
                out[s1], out[s2] = known[y], known[x]
                break
    return out


_VERHOERT = re.compile(r"(?<![^\W\d_])(Frau|Herr)\s+([a-zäöüß]{3,})\s*[.,?!]")
_KEIN_NAME = {"und", "oder", "aber", "auch", "doch", "noch", "schon", "nicht", "ist", "sind", "war", "hat", "wird",
              "kann", "soll", "muss", "bitte", "danke", "selbst", "dabei", "dazu", "dort", "hier", "da", "so"}


def name_speakers(segments: Sequence, speakers: Sequence, participants: Sequence[str] = (),
                  lang: str = "de", note: bool = False) -> list:
    """Unbenannte Sprecher („Person 2“, ohne Stimmprofil) mit Namen aus dem Gespräch (wie nameSpeakers in der App)."""
    guessed: dict[int, str] = {}
    if not note and lang in ("de", "en"):
        try:
            if lang == "en":
                from .english import speaker_names
                guessed = speaker_names(list(segments))
            else:
                guessed = guess(segments, participants)
        except Exception:   # Namen raten darf nie die Verarbeitung abbrechen
            guessed = {}
    out = []
    for s in speakers:
        g = guessed.get(s.id)
        if g and not s.profile_id and s.name.startswith("Person "):
            s = type(s)(s.id, g, s.profile_id)
        out.append(s)
    return out
