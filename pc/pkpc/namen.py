"""Namen einheitlich schreiben, auch ohne Teilnehmerliste (wie engine/NameCanon.kt in der App).

Die Spracherkennung schreibt denselben Namen oft verschieden („Frau Haller“ … „Frau Maller“, „Herr Kraus“ …
„Herr Graus“). Drei Schritte, alle rein textbasiert und für Handy, PC und Hausserver wortgleich
(Prüfung über app/src/test/resources/namen_paritaet.json):

1. Gelernte Namen: Nachnamen aus früheren Besprechungen (Teilnehmende, benannte Sprecher, Zuständige), aus
   Ordnern für Personen („Frau Meier“), Stimmprofilen und der Schreibweisen-Liste ([learned]). Sie ersetzen
   nur einen Namen nach „Frau/Herr“, der genau gleich klingt ([sound]), und dienen bei mehreren Schreibweisen
   als Vorbild. Die App hört solche Stellen zusätzlich akustisch nach (Transcriber.hearNamesAgain).
2. Schreibweisen im Gespräch: Namen nach „Frau/Herr“ und aus Vorstellungen („ich bin …“, „mein Name ist …“)
   werden gezählt; ähnlich klingende Varianten werden auf die häufigste (oder eine bekannte) Schreibweise
   gebracht – in allen Redebeiträgen ([unify]). Zwei Personen mit verschiedener Anrede (Frau/Herr) oder zwei
   gleich häufige Schreibweisen bleiben getrennt.
3. Protokoll: Ein Name nach „Frau/Herr“ oder als Zuständige(r), der im Transkript nicht vorkommt (vom
   Sprachmodell verschrieben oder erfunden), wird auf den klanglich nächsten Namen aus dem Gespräch gebracht;
   gibt es keinen, wird die Zuständigkeit „offen“ ([fix_name_text], [fix_owner]).
"""
from __future__ import annotations

import re

from .vocabulary import PROTECTED, cologne_phonetic, levenshtein, norm, sound

# „Frau Haller“, „Herrn Dr. Kraus“, „Frau Doktor Nowak“, „Frau Müller-Lüdenscheidt“
ADDRESS = re.compile(r"(?<![^\W\d_])(Frau|Herrn?)\s+(?:(?:Dr\.|Doktor|Prof\.|Professor)\s+)?"
                     r"([A-ZÄÖÜ][a-zäöüß]+(?:-[A-ZÄÖÜ][a-zäöüß]+)?)(?![^\W\d_])")
# „ich bin Anna Becker“, „mein Name ist Kraus“, „hier spricht Frau Lorenz“
INTRO = re.compile(r"(?<![^\W\d_])(?:[Ii]ch bin|[Ii]ch heiße|[Mm]ein Name ist|[Hh]ier ist|[Hh]ier spricht)\s+"
                   r"(?:(?:die|der)\s+)?(?:(Frau|Herr)\s+)?([A-ZÄÖÜ][a-zäöüß]+)(?:\s+([A-ZÄÖÜ][a-zäöüß]+))?"
                   r"(?![^\W\d_])")
# Wörter nach „Frau/Herr“, die keine Namen sind
NOT_NAMES = {
    "doktor", "professor", "kollegin", "kollege", "kollegen", "vorsitzende", "vorsitzender", "bürgermeister",
    "bürgermeisterin", "pfarrer", "pfarrerin", "direktor", "direktorin", "präsident", "präsidentin", "minister",
    "ministerin", "rechtsanwalt", "rechtsanwältin", "anwalt", "anwältin", "nachbar", "nachbarin", "kommissar",
    "oberarzt", "oberärztin", "chefarzt", "chefärztin", "geschäftsführer", "geschäftsführerin", "ober",
    "und", "oder", "bitte", "danke", "sie", "ihr", "ihre", "mit", "von", "aus", "die", "der", "das", "den",
    "person", "sprecher", "sprecherin", "teilnehmer", "teilnehmerin",
}
# Rollen und Platzhalter, die als Zuständige nicht geprüft werden
# Verbreitete Nachnamen in Deutschland (normiert wie [norm]): entscheiden bei gleich häufigen Schreibweisen;
# eine solche Schreibweise wird nie von einer anderen überstimmt (Meier/Meyer), nur bekannte Namen entscheiden
COMMON = frozenset("""
müller schmidt schneider fischer weber meyer wagner becker schulz hoffmann schäfer koch bauer richter klein wolf
schröder neumann schwarz zimmermann braun krüger hofmann hartmann lange schmitt werner schmitz krause meier lehmann
schmid schulze maier köhler herrmann könig walter mayer huber kaiser fuchs peters lang scholz möller weiss jung hahn
schubert vogel friedrich keller günther frank berger winkler roth beck lorenz baumann franke albrecht schuster simon
ludwig böhm winter kraus martin schumacher krämer vogt stein jäger otto sommer gross seidel heinrich brandt haas
schreiber graf schulte dietrich ziegler kuhn kühn pohl engel horn busch bergmann thomas voigt sauer arnold wolff
pfeiffer lindner bauer ernst kaya yilmaz demir şahin sahin çelik celik yildiz yıldız öztürk ozturk aydin aydın
özdemir ozdemir arslan doğan dogan kılıç kilic nowak kowalski wiśniewski wisniewski lewandowski kaminski kamiński
jankowski petrović petrovic popović popovic jovanović jovanovic ivanov schwab peter
hesse kremer nolte brinkmann böttcher kruse gerlach hansen
petersen jensen nielsen fiedler marx funk dittrich mertens kern heinz heinze stephan busch hübner kunz kunze
riedel behrens stahl hein michel bock ebert krug martens wendt seifert götz kirchner sander frey ritter wenzel
paul lenz herzog heller beyer schütz kraft schreiner hermann
schultz wegner naumann schröter kayser schaefer schäffer krauss
""".split())
_PLACEHOLDER = re.compile(r"^(offen|alle|team|niemand|unklar|person \d+|sprecher(in)? \d+|speaker \d+|open|all)$", re.I)
_WORD = re.compile(r"[A-ZÄÖÜ][a-zäöüß]+(?:-[A-ZÄÖÜ][a-zäöüß]+)?")


def _ok(name: str) -> bool:
    n = norm(name)
    return len(n) >= 3 and n not in NOT_NAMES and n not in PROTECTED


def mentions(text: str) -> list[tuple[str, str]]:
    """(Anrede "F"/"H"/"", Nachname) für jede Nennung im Text: nach „Frau/Herr“ und aus Vorstellungen."""
    out: list[tuple[str, str, int]] = []
    for m in ADDRESS.finditer(text):
        if _ok(m.group(2)):
            out.append(("F" if m.group(1) == "Frau" else "H", m.group(2), m.start(2)))
    taken = {p for _, _, p in out}
    for m in INTRO.finditer(text):
        last = m.group(3) or m.group(2)
        pos = m.start(3) if m.group(3) else m.start(2)
        if pos in taken or not _ok(last):
            continue
        title = m.group(1) or ""
        out.append(("F" if title == "Frau" else "H" if title == "Herr" else "", last, pos))
    out.sort(key=lambda x: x[2])
    return [(t, n) for t, n, _ in out]


def similar(a: str, b: str) -> bool:
    """Zwei Schreibweisen desselben Namens? Gleicher Klang ([sound]) oder ein Laut Unterschied ab 5 Lauten,
    zwei ab 8 („Haller“/„Maller“, „Kraus“/„Graus“, „Jansen“/„Janssen“), siehe unten."""
    if norm(a) == norm(b):
        return False
    sa, sb = sound(a), sound(b)
    if sa == sb:
        return True
    n = max(len(sa), len(sb))
    if abs(len(sa) - len(sb)) > 2:
        return False
    d = levenshtein(sa, sb)
    if (d == 1 and n >= 5) or (d == 2 and n >= 8):
        return True
    # zwei Laute ab 5 Lauten nur bei gleichem Anlaut und gleicher Kölner Phonetik („Barand“/„Brandt“,
    # „Samar“/„Sommer“; nicht „Sommer“/„Sauer“)
    return d == 2 and n >= 5 and sa[0] == sb[0] and cologne_phonetic(a) == cologne_phonetic(b)


def surname(entry: str) -> str:
    """Nachname aus „Frau Dr. Anna Becker“, „Becker, Anna“, „Herr Wagner (Leitung)“; "" wenn keiner."""
    e = re.sub(r"\(.*?\)", " ", entry or "").strip()
    if "," in e:
        e = e.split(",", 1)[0]
    words = [w for w in _WORD.findall(e) if norm(w) not in {"frau", "herr", "herrn", "dr", "prof"}]
    if not words:
        return ""
    last = words[-1]
    return last if _ok(last) and not _PLACEHOLDER.match(e.strip()) else ""


def learned(entries: list[str], limit: int = 400) -> list[str]:
    """Gelernte Nachnamen (eindeutig, Reihenfolge bleibt: zuerst genannt = Vorrang) aus beliebigen Einträgen."""
    out: list[str] = []
    seen: set[str] = set()
    for e in entries:
        s = surname(e)
        if s and norm(s) not in seen:
            seen.add(norm(s))
            out.append(s)
            if len(out) >= limit:
                break
    return out


def canon_map(texts: list[str], known: list[str] | None = None) -> dict[str, str]:
    """Schreibweise → einheitliche Schreibweise für Namen im Gespräch ([texts]); [known] = Teilnehmende und
    gelernte Namen (Vorbild bei mehreren Schreibweisen, gleich klingend ersetzt)."""
    known_by_norm = {norm(k): k for k in (known or []) if _ok(k)}
    known_by_sound: dict[str, list[str]] = {}
    for k in known_by_norm.values():
        known_by_sound.setdefault(sound(k), []).append(k)
    count: dict[str, int] = {}
    titles: dict[str, set[str]] = {}
    order: list[str] = []
    for t in texts:
        for title, name in mentions(t):
            if name not in count:
                order.append(name)
            count[name] = count.get(name, 0) + 1
            if title:
                titles.setdefault(name, set()).add(title)
    # Genitiv („Herrn Wageners Auto“) zählt zum Namen ohne -s
    for name in list(order):
        if name.endswith("s") and name[-2:-1] not in ("s", "ß", "z", "x") and name[:-1] in count:
            count[name[:-1]] += count.pop(name)
            titles.setdefault(name[:-1], set()).update(titles.pop(name, set()))
            order.remove(name)
    out: dict[str, str] = {}
    # 1. gleich klingender bekannter Name („Meier“ → „Meyer“, wenn Meyer schon bekannt ist)
    for name in order:
        if norm(name) in known_by_norm:
            if known_by_norm[norm(name)] != name:     # „Krauss“ → bekannte Schreibweise „Krauß“
                out[name] = known_by_norm[norm(name)]
            continue
        same = known_by_sound.get(sound(name), [])
        if len(same) == 1:
            out[name] = same[0]
    # 2. Varianten im Gespräch zusammenfassen
    names = [n for n in order if n not in out]

    def weight(n: str) -> tuple[int, int, int, int]:
        return (1 if norm(n) in known_by_norm else 0, count[n], 1 if norm(n) in COMMON else 0, -order.index(n))

    for v in sorted(names, key=weight):
        cands = [c for c in names if c != v and c not in out and similar(c, v)
                 and not (titles.get(c) and titles.get(v) and not (titles[c] & titles[v]))]
        if not cands:
            continue
        best = max(cands, key=weight)
        if norm(v) in known_by_norm and norm(best) not in known_by_norm:
            continue
        if norm(v) in known_by_norm and norm(best) in known_by_norm:
            continue                                   # zwei bekannte Namen = zwei Personen
        if norm(best) not in known_by_norm:
            # nur deutlich seltenere Schreibweisen (mind. halb so oft; sonst zwei Personen oder unentscheidbar),
            # gleich häufig nur zu einem verbreiteten Nachnamen („Barand“ → „Brandt“); ein verbreiteter
            # Nachname bleibt stehen (Meier gegen Meyer entscheidet nur die Teilnehmerliste)
            more = count[best] >= 2 * count[v] or (count[best] == count[v] and norm(best) in COMMON
                                                   and norm(v) not in COMMON)
            if norm(v) in COMMON or not (more and count[v] <= 2):
                continue
        out[v] = best
    # Ketten auflösen (a → b → c)
    for k in list(out):
        seen = {k}
        while out[k] in out and out[k] not in seen:
            seen.add(out[k])
            out[k] = out[out[k]]
    return {k: v for k, v in out.items() if k != v}


def apply(text: str, mapping: dict[str, str]) -> str:
    """Ersetzt jede Schreibweise aus [mapping] als ganzes Wort (auch mit Genitiv-s)."""
    if not mapping or not text:
        return text
    pat = re.compile(r"(?<![^\W\d_])(" + "|".join(re.escape(k) for k in sorted(mapping, key=len, reverse=True))
                     + r")(s?)(?![^\W\d_])")

    def repl(m: re.Match) -> str:
        if m.group(2) and m.group(1).endswith("s"):
            return m.group(0)
        return mapping[m.group(1)] + m.group(2)
    return pat.sub(repl, text)


def unify(texts: list[str], known: list[str] | None = None) -> tuple[list[str], dict[str, str]]:
    """Redebeiträge mit einheitlich geschriebenen Namen und die angewandte Zuordnung."""
    mapping = canon_map(texts, known)
    return [apply(t, mapping) for t in texts], mapping


def transcript_names(texts: list[str], extra: list[str] | None = None) -> list[str]:
    """Namen, die im Gespräch genannt werden (nach Anrede/Vorstellung), dazu [extra] (Teilnehmende, Sprecher)."""
    out: list[str] = []
    for t in texts:
        for _, n in mentions(t):
            if n not in out:
                out.append(n)
    for e in extra or []:
        s = surname(e)
        if s and s not in out:
            out.append(s)
    return out


def _closest(name: str, names: list[str]) -> str | None:
    """Klanglich eindeutig nächster Name (höchstens 2 Laute und 35 % Abweichung, kein Gleichstand)."""
    h = sound(name)
    scored = sorted(((levenshtein(h, sound(n)), n) for n in names), key=lambda x: x[0])
    if not scored:
        return None
    d, best = scored[0]
    if d == 0:
        return best
    second = scored[1][0] if len(scored) > 1 else 1 << 30
    if d <= 2 and d / max(len(h), len(sound(best))) <= 0.35 and second > d:
        return best
    return None


def _present(name: str, transcript_low: str) -> bool:
    return re.search(r"(?<![^\W\d_])" + re.escape(name.lower()), transcript_low) is not None


def fix_name_text(text: str, names: list[str], transcript_low: str) -> str:
    """Protokolltext: „Frau/Herr X“ mit X nicht im Transkript → klanglich nächster Name aus [names]."""
    if not text or not names:
        return text

    def repl(m: re.Match) -> str:
        x = m.group(2)
        if not _ok(x) or _present(x, transcript_low):
            return m.group(0)
        best = _closest(x, names)
        return m.group(0)[: m.start(2) - m.start(0)] + best if best else m.group(0)
    return ADDRESS.sub(repl, text)


def fix_owner(owner: str, names: list[str], transcript_low: str, speakers: list[str] | None = None) -> str:
    """Zuständige(r): Platzhalter, Sprechernamen und im Transkript vorkommende Namen bleiben; ein verschriebener
    Name wird auf den klanglich nächsten Namen gebracht, ein erfundener wird „offen“."""
    o = (owner or "").strip()
    if not o or _PLACEHOLDER.match(o):
        return owner
    if any(o.lower() == (s or "").strip().lower() for s in speakers or []):
        return owner
    parts = [p.strip() for p in re.split(r"\s*(?:,|;| und | & | / )\s*", o) if p.strip()]
    fixed = []
    for p in parts:
        if _PLACEHOLDER.match(p) or any(p.lower() == (s or "").strip().lower() for s in speakers or []):
            fixed.append(p)
            continue
        # nur Personen mit Anrede („Frau Maller“); Rollen („Hausarzt“, „PDL“) und Vornamen bleiben
        last = surname(p) if ADDRESS.fullmatch(p) else ""
        if not last or _present(last, transcript_low):
            fixed.append(p)
            continue
        best = _closest(last, names)
        if best:
            fixed.append(p[: p.rfind(last)] + best + p[p.rfind(last) + len(last):])
        # sonst: Name kommt im Gespräch nicht vor -> weglassen
    if not fixed:
        return "offen"
    return ", ".join(fixed) if len(fixed) > 1 else fixed[0]


def fix_protocol(summary, tasks, texts: list[str], extra: list[str] | None = None,
                 speakers: list[str] | None = None, sensitive: list[str] | None = None):
    """Protokoll (Summary, Aufgaben, sensible Begriffe) gegen die Namen des Transkripts prüfen (Schritt 3).
    [texts] = Redebeiträge (nach [unify]), [extra] = Teilnehmende/Sprechernamen. Rückgabe (summary, tasks,
    sensitive, Zahl der Änderungen)."""
    from dataclasses import replace
    names = transcript_names(texts, list(extra or []) + list(speakers or []))
    low = "\n".join(texts + list(extra or []) + list(speakers or [])).lower()
    changed = 0

    def fx(t: str) -> str:
        nonlocal changed
        n = fix_name_text(t, names, low)
        changed += n != t
        return n
    topics = [replace(tp, title=fx(tp.title), points=[fx(p) for p in tp.points]) for tp in summary.topics]
    summary = replace(summary, overview=fx(summary.overview), topics=topics,
                      decisions=[fx(d) for d in summary.decisions], open_points=[fx(p) for p in summary.open_points])
    out_tasks = []
    for t in tasks:
        owner = fix_owner(t.owner, names, low, speakers)
        text = fx(t.text)
        changed += owner != t.owner
        out_tasks.append(replace(t, owner=owner, text=text))
    sens = [fx(s) for s in (sensitive or [])]
    return summary, out_tasks, sens, changed
