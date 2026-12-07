"""Arbeitsfeld des Handys im Paket: der Hausserver nimmt dessen Fachwortschatz (nicht seine eigene Einstellung)."""
from __future__ import annotations

from pkpc import branchen, package
from pkpc.model import Meeting


def test_paket_traegt_arbeitsfeld(tmp_path):
    f = tmp_path / "x.protokoll"
    package.write(f, package.Package(Meeting(id="m1", title="T", created_at=1), branche="SOZIAL",
                                     subareas=["JUGENDHILFE"]), None)
    back = package.read(f, tmp_path / "out" / "audio.wav")
    assert (back.branche, back.subareas) == ("SOZIAL", ["JUGENDHILFE"])
    package.write(f, package.Package(Meeting(id="m2", title="T", created_at=1)), None)
    back = package.read(f, tmp_path / "out" / "audio.wav")
    assert (back.branche, back.subareas) == ("", [])


def test_domain_je_besprechung():
    from pkpc import core

    class Lib:
        extra = {"a": {"branche": "SOZIAL", "subareas": ["JUGENDHILFE"]}, "b": {"branche": "Unsinn"}}

    p = core.Processor.__new__(core.Processor)
    p.lib = Lib()
    p.settings = type("S", (), {"value": core.Settings(branche="MITBESTIMMUNG")})()
    assert p.domain("a") == branchen.terms("SOZIAL", ["JUGENDHILFE"])
    assert p.domain("b") == p.domain() == branchen.terms("MITBESTIMMUNG", [])
