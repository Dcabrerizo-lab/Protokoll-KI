"""Prüft eine Sprachnotiz aus dem Emulator (scripts/e2e/notiz.sh) gegen die Erwartungen des Szenarios.

Aufruf: check_notiz.py <meeting.json> <szenario.json> <folders.json> <sekunden bis fertig>
Ausgabe: PASS/FAIL/INFO-Zeilen wie check.py.
"""
import json
import sys

LIMIT_S = 420          # Emulator ohne GPU; echte Handys sind deutlich schneller (siehe Bericht)


def main() -> int:
    m = json.load(open(sys.argv[1], encoding="utf-8"))
    meta = json.load(open(sys.argv[2], encoding="utf-8"))
    try:
        folders = json.load(open(sys.argv[3], encoding="utf-8"))
    except Exception:  # noqa: BLE001
        folders = []
    secs = float(sys.argv[4] or 0)
    name, exp = meta["scenario"], meta["expect"]
    bad = 0

    def ok(cond, text):
        nonlocal bad
        print(("PASS  " if cond else "FAIL  ") + f"[{name}] {text}")
        bad += 0 if cond else 1

    ok(m.get("status") == "DONE", f"Status {m.get('status')} {m.get('error') or ''}".strip())
    ok(m.get("kind") == "note", f"Art: {m.get('kind')}")
    ok(m.get("customTemplateId") == exp["template"], f"Vorlage: {m.get('customTemplateId')}")
    ok(str(m.get("title", "")).startswith(exp["title"]), f"Titel: {m.get('title')}")
    f = next((x for x in folders if x.get("id") == m.get("folderId")), None)
    ok(f is not None and f.get("name") == meta["folder"], f"Ordner: {f and f.get('name')}")
    speakers = m.get("speakers") or []
    ok(len(speakers) == 1, f"ein Sprecher (ohne Sprechererkennung): {len(speakers)}")
    topics = [t.get("title") for t in (m.get("summary") or {}).get("topics", [])]
    ok(topics[:len(exp["sections"])] == exp["sections"], f"Abschnitte: {topics}")
    text = json.dumps(m.get("summary"), ensure_ascii=False) + " " + json.dumps(m.get("tasks"), ensure_ascii=False)
    for k in exp["keywords"]:
        ok(k.lower() in text.lower(), f"Stichwort „{k}“ im Vermerk")
    tasks = m.get("tasks") or []
    ok(len(tasks) >= exp["min_tasks"], f"Aufgaben/Wiedervorlagen: {len(tasks)} ({'; '.join(t.get('text', '') for t in tasks)})")
    junk = [t.get("text", "") for t in tasks if "verantwortlich" in t.get("text", "").lower()
            or t.get("text", "").lower().startswith(("abgesprochen", "es wurde vereinbart"))]
    ok(not junk, f"Aufgaben ohne Zusätze/Füllphrasen: {junk or 'ja'}")
    generic = [t.get("owner") for t in tasks if str(t.get("owner", "")).lower().startswith(("person ", "sprecher"))]
    ok(not generic, f"keine Platzhalter-Verantwortlichen: {generic or 'ja'}")
    ok(0 < secs <= LIMIT_S, f"fertig {secs:.0f} s nach Ende der Aufnahme (Grenze {LIMIT_S} s)")
    return 1 if bad else 0


if __name__ == "__main__":
    sys.exit(main())
