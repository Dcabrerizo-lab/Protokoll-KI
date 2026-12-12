"""Tests für Lücken, die der Mutationstest (scripts/tests/mutation.py) am 12.12.2026 gezeigt hat: absichtlich
eingebaute Fehler, die vorher kein Test bemerkte (Monatsnamen, Grenzwerte, Schwärz-Kennbuchstaben, Paketgrenzen)."""
from __future__ import annotations

import json
import zipfile
from datetime import date

import numpy as np
import pytest

from pkpc import audio as au
from pkpc import dates, package, redact, termin
from pkpc.model import Meeting, MeetingNote, Segment, Summary

D = date(2026, 3, 10)


@pytest.mark.parametrize("raw,monat", [
    ("15. Januar", 1), ("15. Jänner", 1), ("15. Februar", 2), ("15. März", 3), ("15. April", 4), ("15. Mai", 5),
    ("15. Juni", 6), ("15. Juli", 7), ("15. August", 8), ("15. Aug", 8), ("15. September", 9), ("15. Sept", 9),
    ("15. Sep", 9), ("15. Oktober", 10), ("15. Okt", 10), ("15. November", 11), ("15. Nov", 11),
    ("15. Dezember", 12), ("15. Dez", 12)])
def test_alle_monatsnamen(raw, monat):
    assert dates.parse(raw, D).month == monat


@pytest.mark.parametrize("raw,tag", [("in einer Woche", 17), ("in zwei Tagen", 12), ("in drei Tagen", 13),
                                     ("in vier Tagen", 14), ("in fünf Tagen", 15), ("in sechs Tagen", 16),
                                     ("in sieben Tagen", 17), ("in acht Tagen", 18), ("in zehn Tagen", 20)])
def test_zahlwoerter(raw, tag):
    assert dates.parse(raw, D) == date(2026, 3, tag)


def test_wochentag_samstag_und_monatsgrenzen():
    assert dates.parse("Samstag", D) == date(2026, 3, 14)
    assert dates.parse("31.12.", D) == date(2026, 12, 31)
    assert dates.parse("32.12.", D) is None and dates.parse("31.13.", D) is None
    assert dates.parse("in 3660 Tagen", D) == D.fromordinal(D.toordinal() + 3660)
    assert dates.parse("in 3661 Tagen", D) is None


@pytest.mark.parametrize("text,erwartet", [
    ("Die nächste Sitzung ist am 31. Januar.", ("Sitzung", 31, 1)),
    ("Nächste Teamsitzung am 1. Februar", ("Teamsitzung", 1, 2)),
    ("Die nächste Runde am 32. Januar", None),
    ("Nächste Besprechung am zweiten März", ("Besprechung", 2, 3)),
])
def test_naechster_termin_grenzen(text, erwartet):
    assert termin.naechster_termin([text]) == erwartet


def test_naechster_termin_zuletzt_genannter_und_ergaenzung():
    t = ["Nächste Sitzung am 3. Mai.", "Nein, die nächste Sitzung ist am 10. Mai."]
    assert termin.naechster_termin(t) == ("Sitzung", 10, 5)
    s = termin.ergaenze(Summary(overview="Kurz."), t)
    assert s.overview == "Kurz. Nächster Termin: Sitzung am 10. Mai."
    schon = Summary(overview="Wir treffen uns am 10. Mai wieder.")
    assert termin.ergaenze(schon, t) == schon


def test_kennbuchstaben_beim_schwaerzen():
    assert [redact.letters(i) for i in (0, 1, 25, 26, 27, 51, 52, 701, 702)] == \
        ["A", "B", "Z", "AA", "AB", "AZ", "BA", "ZZ", "AAA"]


@pytest.mark.parametrize("name,person", [
    ("Frau Kowalski", True), ("Maria von der Heide", True), ("Herr Dr. Thiel", True),
    ("Anna Maria Paula Sophie Schmidt", False), ("AWO Kreisverband", False), ("Diakonie", False),
    ("anna schmidt", False), ("Station 3", False), ("Müller-Lüdenscheidt", True)])
def test_wer_ist_eine_person(name, person):
    assert redact.looks_like_person(name) is person


def test_schwaerzen_varianten_und_genitiv():
    segs = [Segment(0, 0, 1, "Frau Weiß sagt, Weiss' Antrag und WEISS stehen."),
            Segment(1, 1, 2, "Das ist Frau Weißs Akte.")]
    m = Meeting(id="m", title="T", created_at=1, audio_file="", status="DONE", segments=segs,
                sensitive_terms=["Frau Weiß"])
    out = redact.redact(m)
    text = " ".join(g.text for g in out.segments)
    assert "Wei" not in text and "WEISS" not in text


def _paket(tmp_path, **kw):
    wav = tmp_path / "a.wav"
    au.write_wav(str(wav), np.zeros(1600, dtype=np.float32))
    m = Meeting(id="m-1", title="T", created_at=1, audio_file="", status="DONE", **kw)
    return m, wav


def test_paketgrenzen_genau(tmp_path, monkeypatch):
    m, wav = _paket(tmp_path)
    p = package.write(tmp_path / "x.protokoll", package.Package(m), wav)
    with zipfile.ZipFile(p) as z:
        gesamt = sum(i.file_size for i in z.infolist())
        js = z.getinfo("protokoll.json").file_size
    monkeypatch.setattr(package, "MAX_UNPACKED", gesamt)
    monkeypatch.setattr(package, "MAX_JSON", js)
    package.read(p, None)                                   # genau an der Grenze: geht
    monkeypatch.setattr(package, "MAX_JSON", js - 1)
    with pytest.raises(ValueError, match="zu groß"):
        package.read(p, None)
    monkeypatch.setattr(package, "MAX_JSON", js)
    monkeypatch.setattr(package, "MAX_UNPACKED", gesamt - 1)
    with pytest.raises(ValueError, match="zu groß"):
        package.read(p, None)
    assert package.meeting_id(p) is None and package.templates_of(p) == []


def test_paket_grenzwerte_der_vorgaben():
    import importlib
    importlib.reload(package)
    assert package.MAX_UNPACKED == 4 * 1024 ** 3 and package.MAX_JSON == 64 * 1024 ** 2


def test_paket_fotos_ton_und_einstellungen(tmp_path):
    notes = [MeetingNote(id="n1", text="Foto", image="notes/n1.jpg")]
    m, wav = _paket(tmp_path, notes=notes, folder_id="f1")
    fotos = tmp_path / "quelle"
    (fotos / "notes").mkdir(parents=True)
    (fotos / "notes" / "n1.jpg").write_bytes(b"\xff\xd8bild")
    pkg = package.Package(m, language="en", vocabulary=["SGB XI"], organization="Nord", created_by="android",
                          versions=[{"kind": "leicht"}], keep=True, folder={"id": "f1", "name": "Klient A"},
                          branche="PFLEGE", subareas=["ambulant"])
    p = package.write(tmp_path / "x.protokoll", pkg, wav, photo_dir=fotos)
    ziel = tmp_path / "ziel" / "audio.wav"
    back = package.read(p, ziel)
    assert (tmp_path / "ziel" / "notes" / "n1.jpg").read_bytes() == b"\xff\xd8bild"
    assert ziel.exists() and back.meeting.audio_file == str(ziel)
    assert (back.language, back.vocabulary, back.organization, back.created_by) == ("en", ["SGB XI"], "Nord", "android")
    assert back.versions == [{"kind": "leicht"}] and back.keep is True
    assert back.folder["name"] == "Klient A" and (back.branche, back.subareas) == ("PFLEGE", ["ambulant"])
    assert package.is_package(p) and not package.is_package(wav) and package.meeting_id(p) == "m-1"
    nur = package.read(p, None, photo_dir=tmp_path / "fotos2")      # Fotos ohne Ton
    assert (tmp_path / "fotos2" / "notes" / "n1.jpg").exists() and nur.meeting.audio_file != str(ziel)
    with zipfile.ZipFile(p) as z:
        info = json.loads(z.read("protokoll.json"))
    assert info["meeting"]["keep"] is True and info["settings"]["branche"] == "PFLEGE"


def test_paket_ohne_ordner_wenn_nicht_zugeordnet(tmp_path):
    m, wav = _paket(tmp_path)
    p = package.write(tmp_path / "x.protokoll", package.Package(m, folder={"id": "f1", "name": "X"}), None)
    with zipfile.ZipFile(p) as z:
        info = json.loads(z.read("protokoll.json"))
        assert "folder" not in info and "audio.wav" not in z.namelist() and "keep" not in info["meeting"]
    assert package.read(p, tmp_path / "z" / "audio.wav").meeting.audio_file != str(tmp_path / "z" / "audio.wav")


def test_paket_fremdes_format_und_neuere_version(tmp_path):
    for info, msg in [({"format": "x", "meeting": {"id": "a"}}, "Keine Datei"),
                      ({"format": "protokoll-ki", "version": 2, "meeting": {"id": "a"}}, "neueren Version")]:
        p = tmp_path / "f.protokoll"
        with zipfile.ZipFile(p, "w") as z:
            z.writestr("protokoll.json", json.dumps(info))
        with pytest.raises(ValueError, match=msg):
            package.read(p, None)


@pytest.mark.parametrize("satz,aufgabe", [
    ("Ich sammle die Spenden für das Sommerfest.", "Die Spenden für das Sommerfest sammeln"),
    ("Ich telefoniere mit dem Jugendamt.", "Mit dem Jugendamt telefonieren"),
    ("Ich kümmere mich um die Raumbuchung.", "Sich um die Raumbuchung kümmern"),
    ("Ich wechsle die Batterien im Rauchmelder.", "Die Batterien im Rauchmelder wechseln"),
    ("Ich schreibe den Bericht und schicke ihn an Frau Graf.", "Den Bericht schreiben und ihn an Frau Graf schicken"),
    ("Schreiben Sie bitte den Bericht und schicken Sie ihn an Frau Graf.",
     "Den Bericht schreiben und ihn an Frau Graf schicken"),
])
def test_aufgabe_aus_zusage_formulieren(satz, aufgabe):
    from pkpc import transkriptregeln as T
    assert T.phrase_task(satz) == aufgabe


def test_zahlwoerter_und_belegsatz():
    from pkpc import transkriptregeln as T
    assert [T.number(w) for w in ["zwölf", "Zwanzig", "neunzehn", "elf", "eins", "999", "1000", "-1"]] == \
        [12, 20, 19, 11, 1, 999, None, None]
    assert T._sentence_for("Bericht schreiben", "Guten Morgen. Ich schreibe den Bericht. Danke.") == \
        "Ich schreibe den Bericht."
    assert T._sentence_for("Bericht schreiben", "Guten Morgen. Danke.") == "Guten Morgen. Danke."
    assert T._sentence_for("", "Guten Morgen. Danke.") == "Guten Morgen. Danke."


def test_dauer_und_zeitstempel_grenzen():
    from pkpc import export as E
    assert [E.format_duration(s) for s in (-5, float("nan"), 59.4, 60, 3599, 3600, 3661, 7322)] == \
        ["0 Sek.", "0 Sek.", "59 Sek.", "1 Min.", "59 Min.", "1 Std. 0 Min.", "1 Std. 1 Min.", "2 Std. 2 Min."]
    assert [E.format_timestamp(s) for s in (-1, 59.9, 61, 3599, 3600, 3725)] == \
        ["00:00", "00:59", "01:01", "59:59", "1:00:00", "1:02:05"]


def test_dateiname_byte_grenze_und_leer():
    from pkpc import export as E
    name = E.sanitize_file_name("😀" * 80)               # 320 Bytes → auf 180 Bytes gekürzt
    assert len(name.encode("utf-8")) <= 180 and len((name + "x").encode()) > 177 and name == "😀" * 45
    assert E.sanitize_file_name("a" * 180) == "a" * 80
    assert E.sanitize_file_name("NUL.txt") == "NUL.txt_" and E.sanitize_file_name("._ ") == "Protokoll"


def test_teilnehmende_in_redereihenfolge_ohne_leere():
    from pkpc import export as E
    from pkpc.model import Speaker
    m = Meeting(id="m", title="T", created_at=1, audio_file="", status="DONE",
                segments=[Segment(2, 0, 1, "a"), Segment(0, 1, 2, "b"), Segment(2, 2, 3, "c")],
                speakers=[Speaker(0, "Frau A"), Speaker(2, "Herr B")])
    assert E.participants(m) == ["Herr B", "Frau A"]
    leer = Meeting(id="m", title="T", created_at=1, audio_file="", status="DONE",
                   speakers=[Speaker(0, "Frau A"), Speaker(1, " ")])
    assert E.participants(leer) == ["Frau A"]


def test_schwaerzen_von_mustern_mit_vorschau_und_ausnahme():
    seen = []
    out = redact.apply_patterns("Ruf 0171 2345678 an, geboren am 03.04.1980.", sink=lambda a, b: seen.append((a, b)))
    assert "2345678" not in out and "1980" not in out and len(seen) >= 2
    keep = frozenset({redact.normalize("0171 2345678")})
    assert "0171 2345678" in redact.apply_patterns("Ruf 0171 2345678 an.", keep=keep)
    assert redact.fold_sz("Weiß") == "Weiss"
