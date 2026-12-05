"""Prüft ein Verarbeitungsergebnis (meeting.json) gegen die Erwartungen eines Szenarios.
Aufruf: python check.py <meeting.json> <szenario.json> <sekunden> [<alle_meetings_dir>]
Gibt PASS/FAIL-Zeilen aus."""
import json, re, sys

m = json.load(open(sys.argv[1])); sc = json.load(open(sys.argv[2])); secs = sys.argv[3]
exp = sc["expect"]; name = sc["scenario"]
out = []
# „soft“: bekannte Schwächen eines Szenarios (z. B. Spracherkennung beim Sprachwechsel) als WARN statt FAIL
soft = set(exp.get("soft", []))
def ok(c, msg, cat=None): out.append(("PASS" if c else "WARN" if cat in soft else "FAIL") + f"  [{name}] {msg}")

if exp.get("error"):
    ok(m["status"] == "ERROR" and bool(m.get("error")), f"sauberer Fehler statt Absturz: {m.get('error')!r}")
else:
    ok(m["status"] == "DONE" and not m.get("error"), f"Status DONE in {secs} s (Fehler: {m.get('error')})")
    segs = m.get("segments", []); n = len(segs)
    spk = {s["s"] for s in segs}
    lo, hi = exp["speakers"]
    ok(lo <= len(spk) <= hi, f"Sprecher erkannt: {len(spk)} (erwartet {lo}–{hi})")
    text = " ".join(s["t"] for s in segs).lower()
    for kw in exp.get("keywords", []):
        stem = kw.lower()[: max(4, len(kw) - 2)]
        ok(stem in text, f"Transkript enthält „{kw}“", "keywords")
    starts = [s["a"] for s in segs]
    ok(starts == sorted(starts), "Segmente zeitlich geordnet")
    dup = sum(1 for a, b in zip(segs, segs[1:]) if a["t"].strip() and a["t"].strip() == b["t"].strip())
    ok(dup == 0, f"keine doppelten Folgesegmente ({dup})")
    tasks = m.get("tasks", [])
    ok(len(tasks) >= exp.get("min_tasks", 0), f"Aufgaben: {len(tasks)} (mind. {exp.get('min_tasks', 0)})", "min_tasks")
    for t in tasks:
        out.append(f"INFO  [{name}] Aufgabe: {t.get('text')!r} · {t.get('owner')!r} · {t.get('due')!r} · Beleg {t.get('ref')}")
    # Ganzes Transkript ins Log (Artefakte sind nicht überall abrufbar): trennt Fehler der Spracherkennung
    # von Fehlern des Protokolls
    for i, sg in enumerate(segs):
        out.append(f"INFO  [{name}] #{i} S{sg['s']} {sg['a']:.1f}s: {sg['t']}")
    sm0 = m.get("summary", {})
    out.append(f"INFO  [{name}] Beschlüsse: {sm0.get('decisions', [])}")
    out.append(f"INFO  [{name}] Themen: {[t.get('title') for t in sm0.get('topics', [])]}")
    owners = " ".join(t.get("owner", "") for t in tasks).lower()
    for o in exp.get("task_owners", []):
        ok(o.lower()[:5] in owners, f"Aufgabe für {o} zugeordnet", "task_owners")
    refs_ok = all(-1 <= t.get("ref", -1) < n for t in tasks)
    sm = m.get("summary", {})
    for tp in sm.get("topics", []):
        refs_ok &= all(-1 <= r < n for r in tp.get("refs", []))
    refs_ok &= all(-1 <= r < n for r in sm.get("decisionRefs", []) + sm.get("openPointRefs", []))
    ok(refs_ok, "alle Quellenangaben zeigen auf gültige Stellen")
    with_ref = sum(1 for t in tasks if t.get("ref", -1) >= 0) + sum(1 for tp in sm.get("topics", []) for r in tp.get("refs", []) if r >= 0)
    out.append(f"INFO  [{name}] Quellen gesetzt: {with_ref}")
    if sc["template"] != "WORT":
        ok(bool(sm.get("overview", "").strip()), "Zusammenfassung vorhanden")
        ok(len(sm.get("topics", [])) >= 1, f"Themen: {len(sm.get('topics', []))}")
    dec = " ".join(sm.get("decisions", [])).lower()
    if exp.get("decisions_any"):
        ok(any(d.lower() in dec for d in exp["decisions_any"]), f"Beschluss erkannt ({exp['decisions_any']})")
    if exp.get("vote_format"):
        ok(bool(re.search(r"angenommen|abgelehnt|carried|rejected", dec)), "Abstimmungsergebnis im Beschluss")
    if exp.get("agenda_topics"):
        ok(any(t["title"].startswith(("TOP", "Item")) for t in sm.get("topics", [])), "Themen nach Tagesordnung (TOP/Item …)")
    if exp.get("topic_prefix"):
        ok(any(t["title"].startswith(exp["topic_prefix"]) for t in sm.get("topics", [])), f"Vorlagen-Gliederung „{exp['topic_prefix']}: …“")
    if exp.get("sensitive_any"):
        sens = " ".join(m.get("sensitiveTerms", [])).lower()
        ok(any(s.lower() in sens for s in exp["sensitive_any"]), f"sensible Daten erkannt: {m.get('sensitiveTerms')}")
    if exp.get("completed_tasks_min"):
        done = [f for f in m.get("followUps", []) if f.get("done")]
        ok(len(done) >= exp["completed_tasks_min"], f"erledigte Aufgaben aus Vorsitzung erkannt: {len(done)}")
    ok(m.get("template") == sc["template"], f"Vorlage gespeichert: {m.get('template')}")
    prose = " ".join([sm.get("overview", "")] + [t.get("title", "") for t in sm.get("topics", [])]).lower()
    if sc.get("language", "de") == "en":
        ok(m.get("language") == sc["language"], f"Besprechungssprache gespeichert: {m.get('language')}")
        # Protokoll in der Besprechungssprache: keine deutschen Platzhalter oder Überschriften
        ok(not re.search(r"\b(und|der|die|das|wird|wurde|besprechung)\b", prose), "Protokoll auf Englisch")
    elif sc.get("language", "de") not in ("de", "auto"):
        # weitere Sprachen: Transkript in der Originalsprache, Protokoll auf Deutsch (Standardeinstellung)
        ok(m.get("language") == sc["language"], f"Besprechungssprache gespeichert: {m.get('language')}")
        ok(m.get("protocolLanguage") == "de", f"Protokollsprache Deutsch: {m.get('protocolLanguage')!r}")
        ok(bool(re.search(r"\b(und|der|die|das|wird|wurde|ist|für)\b", prose)), "Protokoll auf Deutsch")
    if exp.get("guest"):
        # Kurzfassung für Gäste in ihrer Sprache (GuestSummary): aus dem deutschen Protokoll, mit allen Namen
        # der Verantwortlichen und Daten der Fristen aus den Aufgaben
        g = exp["guest"]
        ok(g in m.get("spokenLanguages", []), f"Sprachwechsel erkannt: {m.get('spokenLanguages')}")
        vs = [v for v in m.get("versions", []) if v.get("kind") == "gaeste" and v.get("lang") == g]
        out.append(f"INFO  [{name}] Überblick: {sm0.get('overview', '')!r}")
        for tp in sm0.get("topics", []):
            out.append(f"INFO  [{name}] Punkte {tp.get('title')!r}: {tp.get('points', [])}")
        # ohne Aufgaben und Beschlüsse muss nichts zwingend zu den Gästen: fehlt die Kurzfassung (keine Zeile hat die
        # Prüfung bestanden), ist das eine Warnung; mit Aufgaben entsteht sie immer (Aufgabenliste aus dem Protokoll)
        must = bool(tasks or sm0.get("decisions"))
        ok(bool(vs), f"Kurzfassung für Gäste auf {g} vorhanden (Fassungen: {[(v.get('kind'), v.get('lang')) for v in m.get('versions', [])]})",
           None if must else "guest_optional")
        if vs:
            gt = vs[0].get("text", "")
            for line in gt.splitlines():
                out.append(f"INFO  [{name}] Kurzfassung {g}: {line}")
            low = gt.lower()
            ok(bool(re.search(r"^## ", gt, re.M)), "Kurzfassung gegliedert (Abschnitte in der Sprache der Gäste)")
            ok("Maschinell übersetzt – vor Weitergabe bitte prüfen" in gt, "Hinweis „Maschinell übersetzt“ vorhanden")
            # Kernpunkte und Beschlüsse nicht auf Deutsch geblieben (Aufgabentexte dürfen notfalls deutsch sein)
            german = {"und", "der", "das", "ist", "sind", "wird", "werden", "wurde", "wurden", "nicht", "fehlen", "fehlt",
                      "für", "mit", "auf", "dem", "eine", "einen", "einer", "sich", "auch", "zum", "zur", "noch", "aus"}
            de_lines = []
            for line in gt.splitlines():
                if line.startswith("- ") and "–" not in line:   # Aufgaben: „Text – sorumlu: …“
                    if sum(1 for w in re.findall(r"[^\W\d_]+", line.lower()) if w in german) >= 2:
                        de_lines.append(line)
            ok(not de_lines, f"Kernpunkte und Beschlüsse in der Sprache der Gäste (deutsch geblieben: {de_lines})")
            skip = {"frau", "herr", "herrn", "pani", "pan", "pana", "bey", "hanım", "hanim", "mr", "mrs", "ms", "dr", "prof",
                    "offen", "person", "alle", "team", "gemeinsam", "all", "everyone", "sprecher", "sprecherin", "unklar",
                    "unbekannt", "niemand"}   # wie GuestSummary.NOT_NAME
            for t in tasks:
                for w in re.findall(r"[^\W\d_]{3,}", t.get("owner", "")):
                    if w.lower() not in skip:
                        ok(w.lower() in low, f"Kurzfassung nennt Verantwortliche(n) {w}")
                for d in re.findall(r"\d{1,2}\.\d{1,2}\.\d{4}", t.get("due", "")):
                    ok(d in gt, f"Kurzfassung nennt Frist {d}")
    if sc.get("agenda"):
        ok(m.get("agenda") == sc["agenda"], "Tagesordnung gespeichert")
print("\n".join(out))
