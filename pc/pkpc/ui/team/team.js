/* Protokoll KI – Web-Ansicht des Teambereichs.
 * Alles wird hier im Browser entschlüsselt (WebCrypto). Der Server bekommt nur Geheimtext; Teamschlüssel und
 * Einladungscode stehen im Link hinter "#" und werden nie an ihn geschickt. Format: pc/pkpc/team.py, docs/team.md.
 */
'use strict';
(function () {
  const API = '/api/v1/team';
  const STORE = 'pk-team-v1';
  const SALT = new TextEncoder().encode('protokollki-team');
  const enc = new TextEncoder();
  const dec = new TextDecoder();
  const $ = (s) => document.querySelector(s);

  // ---------------------------------------------------------------- Speicher im Browser (nur dieses Gerät)
  function loadStore() {
    try { const v = JSON.parse(localStorage.getItem(STORE) || '{}'); return v && typeof v === 'object' ? v : {}; } catch (e) { return {}; }
  }
  function saveStore() { try { localStorage.setItem(STORE, JSON.stringify(store)); } catch (e) { /* privates Fenster */ } }
  const store = loadStore();
  store.teams = store.teams || {};      // teamId -> {key, memberId, token, role, name, myName, pending:[]}
  let current = store.current && store.teams[store.current] ? store.current : Object.keys(store.teams)[0] || null;

  // ---------------------------------------------------------------- Krypto
  function b64uToBytes(s) { s = s.replace(/-/g, '+').replace(/_/g, '/'); while (s.length % 4) s += '='; return b64ToBytes(s); }
  function b64ToBytes(s) { const bin = atob(s); const out = new Uint8Array(bin.length); for (let i = 0; i < bin.length; i++) out[i] = bin.charCodeAt(i); return out; }
  function bytesToB64(b) { let s = ''; for (let i = 0; i < b.length; i += 0x8000) s += String.fromCharCode.apply(null, b.subarray(i, i + 0x8000)); return btoa(s); }
  const keyCache = {};
  async function contentKey(teamId) {
    if (keyCache[teamId]) return keyCache[teamId];
    const raw = b64uToBytes(store.teams[teamId].key);
    const ikm = await crypto.subtle.importKey('raw', raw, 'HKDF', false, ['deriveKey']);
    const k = await crypto.subtle.deriveKey({ name: 'HKDF', hash: 'SHA-256', salt: SALT, info: enc.encode('enc:' + teamId) },
      ikm, { name: 'AES-GCM', length: 256 }, false, ['encrypt', 'decrypt']);
    keyCache[teamId] = k;
    return k;
  }
  async function openRecord(teamId, rid, blob) {
    const raw = b64ToBytes(blob);
    const pt = await crypto.subtle.decrypt({ name: 'AES-GCM', iv: raw.subarray(0, 12), additionalData: enc.encode(teamId + '/' + rid) },
      await contentKey(teamId), raw.subarray(12));
    const o = JSON.parse(dec.decode(pt));
    if (!o || typeof o !== 'object') throw new Error('kein Objekt');
    return o;
  }
  async function sealRecord(teamId, rid, obj) {
    const iv = crypto.getRandomValues(new Uint8Array(12));
    const ct = new Uint8Array(await crypto.subtle.encrypt({ name: 'AES-GCM', iv, additionalData: enc.encode(teamId + '/' + rid) },
      await contentKey(teamId), enc.encode(JSON.stringify(obj))));
    const out = new Uint8Array(12 + ct.length); out.set(iv); out.set(ct, 12);
    return bytesToB64(out);
  }

  // ---------------------------------------------------------------- Server
  async function api(method, path, body, team) {
    const h = {};
    if (team) h['X-Team-Token'] = team.token;
    if (body !== undefined) h['Content-Type'] = 'application/json';
    let r;
    try {
      r = await fetch(API + path, { method, headers: h, body: body === undefined ? undefined : JSON.stringify(body), cache: 'no-store', credentials: 'omit' });
    } catch (e) { const err = new Error('Server nicht erreichbar'); err.offline = true; throw err; }
    let j = {};
    try { j = await r.json(); } catch (e) { /* leer */ }
    if (r.status === 409) return { conflict: true, ...j };
    if (!r.ok) { const err = new Error(j.error || ('Fehler ' + r.status)); err.status = r.status; throw err; }
    return j;
  }

  // ---------------------------------------------------------------- Stand
  const srv = {};          // teamId -> {seq, recs:{id:{seq,obj}}, members, role, memberId}
  function state(tid) { return (srv[tid] = srv[tid] || { seq: 0, recs: {}, members: [], role: 'read', memberId: '' }); }
  function nowMs() { return Date.now(); }
  function applyPatch(base, patch, by, ts) {
    const out = Object.assign({}, base || {}, patch);
    out.v = 1; out.updatedAt = ts; out.updatedBy = by;
    if (!base && !('createdAt' in out)) out.createdAt = ts;
    return out;
  }
  function view(tid, rid) {
    const t = store.teams[tid]; const s = state(tid);
    let v = s.recs[rid] ? s.recs[rid].obj : null;
    for (const op of t.pending || []) if (op.id === rid) v = applyPatch(v, op.patch, t.memberId, op.ts);
    return v;
  }
  function allRecords(tid) {
    const ids = new Set(Object.keys(state(tid).recs));
    for (const op of store.teams[tid].pending || []) ids.add(op.id);
    const out = [];
    ids.forEach((id) => { const v = view(tid, id); if (v) out.push([id, v]); });
    return out;
  }
  function newId(kind) {
    const b = crypto.getRandomValues(new Uint8Array(10));
    return kind[0] + '-' + Array.from(b, (x) => x.toString(16).padStart(2, '0')).join('');
  }
  function change(tid, rid, patch) {
    const t = store.teams[tid];
    t.pending = t.pending || [];
    t.pending.push({ id: rid, patch, ts: nowMs() });
    saveStore();
    render();
    sync(tid);
  }

  let syncing = null;
  async function sync(tid) {
    tid = tid || current;
    if (!tid) return;
    if (syncing) { syncing.again = true; return syncing.p; }
    const job = { again: false };
    job.p = (async () => {
      do {
        job.again = false;
        await syncOnce(tid);
      } while (job.again);
    })();
    syncing = job;
    try { await job.p; } finally { syncing = null; }
  }
  async function syncOnce(tid) {
    const t = store.teams[tid]; const s = state(tid);
    try {
      setStatus('Abgleich …');
      const r = await api('GET', '/' + tid + '/sync?since=' + s.seq, undefined, t);
      for (const rec of r.records) {
        try { s.recs[rec.id] = { seq: rec.seq, obj: await openRecord(tid, rec.id, rec.blob) }; } catch (e) { console.warn('Eintrag nicht lesbar', rec.id); }
      }
      s.seq = Math.max(s.seq, r.seq); s.members = r.members; s.role = r.role; s.memberId = r.memberId; s.inbox = r.inbox !== false;
      if (t.role !== r.role) { t.role = r.role; saveStore(); }
      let tries = 0; let dropped = 0;
      while ((t.pending || []).length) {
        const op = t.pending[0];
        const cur = s.recs[op.id];
        const obj = applyPatch(cur ? cur.obj : null, op.patch, t.memberId, op.ts);
        let res;
        try {
          res = await api('PUT', '/' + tid + '/records/' + op.id, { blob: await sealRecord(tid, op.id, obj), base: cur ? cur.seq : 0 }, t);
        } catch (e) {
          // Team-Postfach zentral abgeschaltet: Nachricht verwerfen, der Zugang bleibt bestehen
          if (e.status === 403 && op.id.startsWith('n-')) { t.pending.shift(); delete s.recs[op.id]; saveStore(); dropped++; continue; }
          throw e;
        }
        if (res.conflict) {
          if (++tries > 20) throw new Error('Zu viele gleichzeitige Änderungen');
          if (res.current) s.recs[op.id] = { seq: res.current.seq, obj: await openRecord(tid, op.id, res.current.blob) };
          continue;
        }
        s.recs[op.id] = { seq: res.seq, obj };
        t.pending.shift();
        saveStore();
      }
      const team = view(tid, 'team');
      if (team && team.name && t.name !== team.name) { t.name = team.name; saveStore(); }
      if (dropped) { setStatus('Das Team-Postfach ist auf dem Hausserver abgeschaltet. Die Nachricht wurde nicht gesendet.', true); render(); return; }
      setStatus('Stand ' + new Date().toLocaleTimeString('de-DE', { hour: '2-digit', minute: '2-digit' }));
    } catch (e) {
      if (e.status === 401 || e.status === 403 || e.status === 404) {
        setStatus('');
        renderGone(tid, e.message);
        return;
      }
      setStatus(e.offline ? 'Offline – Änderungen werden später gesendet' : e.message, true);
    }
    render();
  }

  function setStatus(text, err) { const el = $('#status'); el.textContent = text; el.className = 'status' + (err ? ' err' : ''); }

  // ---------------------------------------------------------------- Einladung annehmen
  function parseHash() {
    if (!location.hash || location.hash.length < 4) return null;
    const q = new URLSearchParams(location.hash.slice(1));
    const t = q.get('t') || ''; const c = q.get('c') || ''; const k = q.get('k') || '';
    if (!/^[a-f0-9]{16}$/.test(t) || !c || b64uToBytes(k).length !== 32) return null;
    return { teamId: t, code: c, key: k, name: q.get('n') || '' };
  }

  function renderJoin(inv) {
    const m = $('#main'); m.textContent = '';
    const c = el('div', 'card');
    c.append(el('h1', '', 'Einladung in den Teambereich'),
      el('p', '', inv.name ? 'Team: ' + inv.name : 'Sie wurden in einen Teambereich von Protokoll KI eingeladen.'),
      el('p', 'muted small', 'Aufgaben und Protokolle werden hier im Browser entschlüsselt. Der Server sieht keine Inhalte. Zugang und Schlüssel werden nur in diesem Browser gespeichert.'));
    const lab = el('label', '', 'Ihr Name (sehen die anderen im Team)');
    const name = el('input'); name.autocomplete = 'name'; name.maxLength = 60; name.value = store.myName || '';
    lab.style.display = 'block'; lab.style.margin = '12px 0 4px';
    const go = el('button', 'b p', 'Beitreten');
    const err = el('p', 'err');
    go.onclick = async () => {
      go.disabled = true; err.textContent = '';
      try {
        const r = await api('POST', '/' + inv.teamId + '/join', { code: inv.code });
        store.teams[inv.teamId] = { key: inv.key, memberId: r.memberId, token: r.token, role: r.role, name: inv.name, pending: [] };
        store.current = current = inv.teamId;
        const n = name.value.trim();
        if (n) store.myName = n;
        saveStore();
        history.replaceState(null, '', location.pathname);
        if (n && r.role !== 'read') change(inv.teamId, 'm-' + r.memberId, { kind: 'member', name: n, device: 'Browser' });
        start();
      } catch (e) { err.textContent = e.message; go.disabled = false; }
    };
    c.append(lab, name, el('div', 'row', null, [go]), err);
    m.append(c);
  }

  function renderGone(tid, msg) {
    const m = $('#main'); m.textContent = '';
    const c = el('div', 'card');
    const forget = el('button', 'b', 'Aus diesem Browser entfernen');
    forget.onclick = () => { delete store.teams[tid]; if (store.current === tid) store.current = null; saveStore(); location.reload(); };
    c.append(el('h1', '', 'Kein Zugang mehr'), el('p', '', msg + '. Bitte in der App eine neue Einladung erstellen lassen.'), forget);
    m.append(c);
  }

  function renderWelcome() {
    $('#tabs').hidden = true;
    const m = $('#main'); m.textContent = '';
    const c = el('div', 'card');
    c.append(el('h1', '', 'Teambereich von Protokoll KI'),
      el('p', '', 'Hier sehen Sie die gemeinsame Aufgabenliste, die geteilten Protokolle und das Postfach Ihres Teams.'),
      el('p', 'muted', 'Öffnen Sie dazu einen Einladungslink für den Browser. Den erstellt jemand aus dem Team in der App (Team bzw. Postfach → Mitglieder → Einladen → „Für den Browser“).'));
    m.append(c);
  }

  // ---------------------------------------------------------------- Oberfläche
  function el(tag, cls, text, kids) {
    const e = document.createElement(tag);
    if (cls) e.className = cls;
    if (text !== undefined && text !== null) e.textContent = text;
    if (kids) e.append.apply(e, kids);
    return e;
  }
  let tab = 'tasks';
  let filter = store.filter || 'open';
  let group = store.group || 'owner';
  let query = '';
  let openProto = null;
  let draft = '';                 // Nachricht im Postfach, bleibt beim automatischen Abgleich erhalten
  const justDone = new Set();     // eben abgehakt: bleibt bis zum Filterwechsel sichtbar (rückgängig machen möglich)

  document.querySelectorAll('#tabs button').forEach((b) => b.addEventListener('click', () => { tab = b.dataset.tab; openProto = null; render(); }));

  function canEdit() { return current && state(current).role !== 'read' && (store.teams[current].role || 'read') !== 'read'; }
  function memberName(tid, mid) {
    const v = view(tid, 'm-' + mid);
    return (v && v.name) || (mid === store.teams[tid].memberId ? (store.myName || 'Ich') : 'Mitglied ' + String(mid).slice(0, 4));
  }

  function parseDue(d) {
    if (!d || d === 'offen') return null;
    const m = /^(\d{4})-(\d{2})-(\d{2})/.exec(d);
    if (m) return new Date(+m[1], +m[2] - 1, +m[3]);
    const g = /^(\d{1,2})\.(\d{1,2})\.(\d{4})/.exec(d);
    if (g) return new Date(+g[3], +g[2] - 1, +g[1]);
    return null;
  }
  function dueLabel(d) {
    const dt = parseDue(d);
    if (!dt) return d && d !== 'offen' ? d : '';
    return dt.toLocaleDateString('de-DE', { weekday: 'short', day: '2-digit', month: '2-digit', year: 'numeric' });
  }
  function isOverdue(t) {
    const dt = parseDue(t.due); if (!dt || t.done) return false;
    const today = new Date(); today.setHours(0, 0, 0, 0);
    return dt < today;
  }

  function render() {
    if (!current) return;
    const t = store.teams[current];
    $('#teamName').textContent = t.name || 'Teambereich';
    document.title = (t.name ? t.name + ' · ' : '') + 'Protokoll KI';
    const pick = $('#teamPick');
    const ids = Object.keys(store.teams);
    pick.hidden = ids.length < 2;
    if (!pick.hidden) {
      pick.textContent = '';
      ids.forEach((id) => { const o = el('option', '', store.teams[id].name || id.slice(0, 8)); o.value = id; o.selected = id === current; pick.append(o); });
    }
    $('#tabs').hidden = false;
    document.querySelectorAll('#tabs button').forEach((b) => b.setAttribute('aria-selected', String(b.dataset.tab === tab)));
    const m = $('#main');
    const keepFocus = document.activeElement && (document.activeElement.id === 'q' || document.activeElement.id === 'msg') ? document.activeElement.id : null;
    m.textContent = '';
    const inboxOn = inboxActive();
    const ib = $('#tabInbox');
    ib.hidden = !inboxOn;
    const unread = inboxOn ? unreadCount() : 0;
    ib.textContent = 'Nachrichten' + (unread ? ' (' + unread + ')' : '');
    if (tab === 'inbox' && !inboxOn) tab = 'tasks';
    if (tab === 'tasks') renderTasks(m);
    else if (tab === 'protocols') renderProtocols(m);
    else if (tab === 'inbox') renderInbox(m);
    else renderMembers(m);
    if (keepFocus) { const q = $('#' + keepFocus); if (q) { q.focus(); q.setSelectionRange(q.value.length, q.value.length); } }
  }
  $('#teamPick').addEventListener('change', (e) => { current = store.current = e.target.value; saveStore(); openProto = null; render(); sync(); });

  function tasks() {
    return allRecords(current).filter(([, v]) => v.kind === 'task' && !v.deleted);
  }

  function renderTasks(m) {
    const all = tasks();
    const top = el('div', 'card noprint');
    const q = el('input'); q.type = 'search'; q.id = 'q'; q.placeholder = 'Suchen (Aufgabe, Person, Besprechung)'; q.value = query;
    q.oninput = () => { query = q.value; render(); };
    const chips = el('div', 'chips');
    const counts = { open: all.filter(([, v]) => !v.done).length, done: all.filter(([, v]) => v.done).length, all: all.length };
    [['open', 'Offen'], ['mine', 'Meine'], ['overdue', 'Überfällig'], ['done', 'Erledigt'], ['all', 'Alle']].forEach(([k, label]) => {
      const b = el('button', 'chip', label + (counts[k] !== undefined ? ' (' + counts[k] + ')' : ''));
      b.setAttribute('aria-pressed', String(filter === k));
      b.onclick = () => { filter = store.filter = k; justDone.clear(); saveStore(); render(); };
      chips.append(b);
    });
    const grp = el('select'); grp.setAttribute('aria-label', 'Gruppieren');
    [['owner', 'Nach Person'], ['due', 'Nach Frist'], ['meeting', 'Nach Besprechung']].forEach(([k, l]) => { const o = el('option', '', l); o.value = k; o.selected = group === k; grp.append(o); });
    grp.onchange = () => { group = store.group = grp.value; saveStore(); render(); };
    const add = el('button', 'b p', '+ Aufgabe'); add.disabled = !canEdit(); add.onclick = () => editTask(null);
    const print = el('button', 'b', 'Drucken / PDF'); print.onclick = () => window.print();
    chips.style.marginTop = '10px';
    top.append(el('div', 'row', null, [q, grp, add, print]), chips);
    m.append(top);

    const me = (store.myName || '').toLowerCase();
    const ql = query.trim().toLowerCase();
    let list = all.filter(([id, v]) => {
      if (filter === 'open' && v.done && !justDone.has(id)) return false;
      if (filter === 'done' && !v.done) return false;
      if (filter === 'overdue' && !isOverdue(v)) return false;
      if (filter === 'mine' && (!me || (v.owner || '').toLowerCase().indexOf(me) < 0)) return false;
      if (ql) {
        const hay = [v.text, v.owner, v.due, v.meetingTitle, v.note].join(' ').toLowerCase();
        if (hay.indexOf(ql) < 0) return false;
      }
      return true;
    });
    const card = el('div', 'card');
    if (filter === 'mine' && !me) card.append(el('p', 'muted', 'Tragen Sie unter „Mitglieder“ Ihren Namen ein, dann zeigt „Meine“ Ihre Aufgaben.'));
    if (!list.length) { card.append(el('div', 'empty', all.length ? 'Keine Aufgaben für diese Auswahl.' : 'Noch keine Aufgaben. In der App ein Protokoll öffnen und „Ins Team geben“ wählen, oder hier „+ Aufgabe“.')); m.append(card); return; }
    const keyOf = (v) => group === 'owner' ? (v.owner && v.owner !== 'offen' ? v.owner : 'Ohne Zuständigkeit')
      : group === 'meeting' ? (v.meetingTitle || 'Ohne Besprechung') : dueGroup(v);
    list.sort((a, b) => {
      const ka = keyOf(a[1]), kb = keyOf(b[1]);
      if (ka !== kb) return group === 'due' ? dueOrder(ka) - dueOrder(kb) : ka.localeCompare(kb, 'de');
      const da = parseDue(a[1].due), db = parseDue(b[1].due);
      if (da && db && +da !== +db) return da - db;
      if (!!da !== !!db) return da ? -1 : 1;
      return (a[1].createdAt || 0) - (b[1].createdAt || 0);
    });
    let last = null;
    for (const [id, v] of list) {
      const k = keyOf(v);
      if (k !== last) { card.append(el('div', 'group', k)); last = k; }
      card.append(taskRow(id, v));
    }
    m.append(card);
  }
  const DUE_GROUPS = ['Überfällig', 'Heute', 'Diese Woche', 'Später', 'Ohne Datum', 'Erledigt'];
  function dueOrder(k) { const i = DUE_GROUPS.indexOf(k); return i < 0 ? 99 : i; }
  function dueGroup(v) {
    if (v.done) return 'Erledigt';
    const dt = parseDue(v.due); if (!dt) return 'Ohne Datum';
    const today = new Date(); today.setHours(0, 0, 0, 0);
    if (dt < today) return 'Überfällig';
    if (+dt === +today) return 'Heute';
    return (dt - today) / 86400000 < 7 ? 'Diese Woche' : 'Später';
  }

  function taskRow(id, v) {
    const row = el('div', 'task' + (v.done ? ' done' : ''));
    const cb = el('input'); cb.type = 'checkbox'; cb.checked = !!v.done; cb.disabled = !canEdit();
    cb.setAttribute('aria-label', 'Erledigt: ' + v.text);
    cb.onchange = () => (cb.checked ? justDone.add(id) : justDone.delete(id), change(current, id, { done: cb.checked, doneAt: cb.checked ? nowMs() : 0, doneBy: cb.checked ? (store.myName || '') : '' }));
    const t = el('div', 't');
    t.append(el('div', 'txt', v.text || '(ohne Text)'));
    const meta = el('div', 'meta');
    if (v.owner && v.owner !== 'offen') meta.append(el('span', '', '👤 ' + v.owner));
    const due = dueLabel(v.due);
    if (due) meta.append(el('span', isOverdue(v) ? 'overdue' : '', '📅 ' + due));
    if (v.meetingTitle) meta.append(el('span', '', '🗒 ' + v.meetingTitle + (v.meetingDate ? ' (' + new Date(v.meetingDate).toLocaleDateString('de-DE') + ')' : '')));
    if (v.done) meta.append(el('span', '', '✓ ' + (v.doneBy ? v.doneBy + ', ' : '') + (v.doneAt ? new Date(v.doneAt).toLocaleDateString('de-DE') : '')));
    if (v.note) meta.append(el('span', '', '💬 ' + v.note));
    t.append(meta);
    row.append(cb, t);
    if (canEdit()) { const e = el('button', 'edit noprint', '✎'); e.title = 'Bearbeiten'; e.setAttribute('aria-label', 'Bearbeiten'); e.onclick = () => editTask(id); row.append(e); }
    return row;
  }

  function dialog(title, fields, onSave, extra) {
    const d = el('dialog');
    const f = el('form'); f.method = 'dialog';
    f.append(el('h2', '', title));
    const inputs = {};
    for (const fd of fields) {
      const l = el('label', '', fd.label); const inp = el(fd.area ? 'textarea' : 'input');
      if (fd.type) inp.type = fd.type;
      inp.value = fd.value || ''; if (fd.max) inp.maxLength = fd.max; if (fd.list) inp.setAttribute('list', fd.list);
      inputs[fd.key] = inp; f.append(l, inp);
    }
    const save = el('button', 'b p', 'Speichern'); save.value = 'save';
    const cancel = el('button', 'b', 'Abbrechen'); cancel.value = 'cancel';
    const row = el('div', 'row', null, [save, cancel]); row.style.marginTop = '16px';
    if (extra) row.append(extra(d));
    f.append(row);
    d.append(f);
    document.body.append(d);
    d.addEventListener('close', () => { if (d.returnValue === 'save') onSave(inputs); d.remove(); });
    d.showModal();
    const first = fields[0] && inputs[fields[0].key]; if (first) first.focus();
  }

  function editTask(id) {
    const v = id ? view(current, id) : {};
    const owners = Array.from(new Set(tasks().map(([, x]) => x.owner).filter((o) => o && o !== 'offen'))).sort();
    let dl = $('#owners'); if (dl) dl.remove();
    dl = el('datalist'); dl.id = 'owners'; owners.forEach((o) => { const opt = el('option'); opt.value = o; dl.append(opt); }); document.body.append(dl);
    const isoDue = (() => { const dt = parseDue(v.due); return dt ? dt.getFullYear() + '-' + String(dt.getMonth() + 1).padStart(2, '0') + '-' + String(dt.getDate()).padStart(2, '0') : ''; })();
    dialog(id ? 'Aufgabe bearbeiten' : 'Neue Aufgabe', [
      { key: 'text', label: 'Aufgabe', value: v.text, max: 500, area: true },
      { key: 'owner', label: 'Verantwortlich', value: v.owner && v.owner !== 'offen' ? v.owner : '', max: 80, list: 'owners' },
      { key: 'due', label: 'Frist', type: 'date', value: isoDue },
      { key: 'note', label: 'Notiz', value: v.note, max: 500 },
    ], (i) => {
      const text = i.text.value.trim(); if (!text) return;
      const due = i.due.value || (isoDue ? 'offen' : (v.due || 'offen'));
      const patch = { text, owner: i.owner.value.trim() || 'offen', due, note: i.note.value.trim() };
      if (id) change(current, id, patch);
      else change(current, newId('task'), Object.assign({ kind: 'task', done: false, createdBy: store.myName || '' }, patch));
    }, id ? (d) => { const del = el('button', 'b d', 'Löschen'); del.type = 'button'; del.onclick = () => { if (confirm('Aufgabe für alle im Team löschen?')) { change(current, id, { deleted: true }); d.close(); } }; return del; } : null);
  }

  function renderProtocols(m) {
    const list = allRecords(current).filter(([, v]) => v.kind === 'protocol' && !v.deleted)
      .sort((a, b) => (b[1].date || 0) - (a[1].date || 0));
    if (openProto && view(current, openProto)) return renderProtocol(m, openProto, view(current, openProto));
    const top = el('div', 'card noprint');
    const q = el('input'); q.type = 'search'; q.id = 'q'; q.placeholder = 'In Protokollen suchen'; q.value = query;
    q.oninput = () => { query = q.value; render(); };
    top.append(el('div', 'row', null, [q]));
    m.append(top);
    const card = el('div', 'card');
    const ql = query.trim().toLowerCase();
    const shown = list.filter(([, v]) => !ql || JSON.stringify([v.title, v.overview, v.topics, v.decisions, v.openPoints, v.participants]).toLowerCase().indexOf(ql) >= 0);
    if (!shown.length) card.append(el('div', 'empty', list.length ? 'Nichts gefunden.' : 'Noch keine Protokolle geteilt. In der App: Protokoll öffnen → Mehr → „Ins Team geben“.'));
    for (const [id, v] of shown) {
      const row = el('div', 'proto'); row.tabIndex = 0;
      row.append(el('div', 'pt', v.title || 'Besprechung'),
        el('div', 'meta', null, [el('span', '', v.date ? new Date(v.date).toLocaleDateString('de-DE', { weekday: 'short', day: '2-digit', month: '2-digit', year: 'numeric' }) : ''),
          el('span', '', v.template || ''), el('span', '', v.sharedBy ? 'geteilt von ' + v.sharedBy : '')]));
      if (v.overview) row.append(el('div', 'muted small', v.overview.length > 220 ? v.overview.slice(0, 220) + ' …' : v.overview));
      row.onclick = row.onkeydown = (e) => { if (e.type === 'keydown' && e.key !== 'Enter') return; openProto = id; render(); window.scrollTo(0, 0); };
      card.append(row);
    }
    m.append(card);
  }

  function renderProtocol(m, id, v) {
    const bar = el('div', 'row noprint');
    const back = el('button', 'b', '← Alle Protokolle'); back.onclick = () => { openProto = null; render(); };
    const print = el('button', 'b', 'Drucken / PDF'); print.onclick = () => window.print();
    bar.append(back, print);
    if (canEdit()) { const del = el('button', 'b d', 'Nicht mehr teilen'); del.onclick = () => { if (confirm('Protokoll aus dem Teambereich entfernen? (Auf dem Gerät, das es geteilt hat, bleibt es erhalten.)')) { change(current, id, { deleted: true }); openProto = null; } }; bar.append(del); }
    bar.style.marginBottom = '12px';
    m.append(bar);
    const c = el('div', 'card');
    c.append(el('h1', '', v.title || 'Besprechung'));
    const meta = [];
    if (v.date) meta.push(new Date(v.date).toLocaleDateString('de-DE', { weekday: 'long', day: '2-digit', month: 'long', year: 'numeric' }));
    if (v.template) meta.push(v.template);
    c.append(el('p', 'muted', meta.join(' · ')));
    if ((v.participants || []).length) c.append(el('p', '', 'Teilnehmende: ' + v.participants.join(', ')));
    if (v.overview) { c.append(el('h3', '', 'Zusammenfassung'), el('p', '', v.overview)); }
    for (const tp of v.topics || []) {
      c.append(el('h3', '', tp.title || ''));
      const ul = el('ul'); (tp.points || []).forEach((p) => ul.append(el('li', '', p))); c.append(ul);
    }
    const listSec = (title, items) => { if (!(items || []).length) return; c.append(el('h3', '', title)); const ul = el('ul'); items.forEach((p) => ul.append(el('li', '', p))); c.append(ul); };
    listSec('Beschlüsse', v.decisions);
    listSec('Offene Punkte', v.openPoints);
    const ts = (v.taskIds || []).map((tid) => [tid, view(current, tid)]).filter(([, t]) => t && !t.deleted);
    if (ts.length) {
      c.append(el('h3', '', 'Aufgaben'));
      const box = el('div'); ts.forEach(([tid, t]) => box.append(taskRow(tid, t))); c.append(box);
    }
    if (v.markdown && !(v.topics || []).length && !v.overview) c.append(el('pre', '', v.markdown));
    c.append(el('p', 'muted small', 'Geteilt' + (v.sharedBy ? ' von ' + v.sharedBy : '') + (v.updatedAt ? ' am ' + new Date(v.updatedAt).toLocaleString('de-DE') : '') + ' · Ende-zu-Ende verschlüsselt'));
    m.append(c);
  }

  function renderMembers(m) {
    const t = store.teams[current]; const s = state(current);
    const me = el('div', 'card');
    me.append(el('h2', '', 'Ich'));
    const name = el('input'); name.value = store.myName || ''; name.maxLength = 60; name.placeholder = 'Ihr Name';
    const save = el('button', 'b', 'Speichern');
    save.onclick = () => { store.myName = name.value.trim(); saveStore(); if (canEdit() && store.myName) change(current, 'm-' + t.memberId, { kind: 'member', name: store.myName, device: 'Browser' }); render(); };
    me.append(el('div', 'row', null, [name, save]), el('p', 'muted small', 'Rolle: ' + roleLabel(s.role) + '. Der Name dient auch für den Filter „Meine“.'));
    m.append(me);

    const list = el('div', 'card');
    list.append(el('h2', '', 'Mitglieder'));
    const isAdmin = s.role === 'admin';
    for (const mb of (s.members || []).filter((x) => !x.revoked)) {
      const prof = view(current, 'm-' + mb.id) || {};
      const row = el('div', 'task');
      const tx = el('div', 't', null, [el('div', 'txt', memberName(current, mb.id) + (mb.id === t.memberId ? ' (ich)' : '')),
        el('div', 'meta', null, [el('span', '', roleLabel(mb.role)), el('span', '', prof.device || ''), el('span', '', 'zuletzt ' + new Date(mb.lastSeen * 1000).toLocaleDateString('de-DE'))])]);
      row.append(tx);
      if (isAdmin && mb.id !== t.memberId) {
        const sel = el('select'); [['read', 'Nur lesen'], ['edit', 'Bearbeiten'], ['admin', 'Verwalten']].forEach(([k, l]) => { const o = el('option', '', l); o.value = k; o.selected = mb.role === k; sel.append(o); });
        sel.onchange = async () => { try { await api('POST', '/' + current + '/members/' + mb.id + '/role', { role: sel.value }, t); sync(); } catch (e) { alert(e.message); } };
        const rm = el('button', 'b d', 'Entfernen');
        rm.onclick = async () => { if (!confirm('Mitglied entfernen? Der Zugang endet sofort.')) return; try { await api('POST', '/' + current + '/members/' + mb.id + '/remove', {}, t); sync(); } catch (e) { alert(e.message); } };
        row.append(el('div', 'row', null, [sel, rm]));
      }
      list.append(row);
    }
    m.append(list);

    const act = el('div', 'card noprint');
    act.append(el('h2', '', 'Einladen'));
    if (s.role === 'read') act.append(el('p', 'muted', 'Mit der Rolle „Nur lesen“ können Sie niemanden einladen.'));
    else {
      const role = el('select'); [['edit', 'Bearbeiten'], ['read', 'Nur lesen']].concat(s.role === 'admin' ? [['admin', 'Verwalten']] : []).forEach(([k, l]) => { const o = el('option', '', l); o.value = k; role.append(o); });
      const btn = el('button', 'b p', 'Einladungslink erstellen');
      const out = el('div');
      btn.onclick = async () => {
        try {
          const r = await api('POST', '/' + current + '/invite', { role: role.value, hours: 72 }, t);
          const frag = new URLSearchParams({ t: current, c: r.code, k: t.key, n: t.name || '' }).toString();
          const link = location.origin + '/team/#' + frag;
          out.textContent = '';
          const box = el('div', 'link', link);
          const copy = el('button', 'b', 'Kopieren'); copy.onclick = () => navigator.clipboard && navigator.clipboard.writeText(link).then(() => { copy.textContent = 'Kopiert'; });
          out.append(el('p', 'small', 'Einmal gültig, 3 Tage lang. Nur persönlich oder über einen sicheren Weg weitergeben: Der Link enthält den Schlüssel des Teams.'), box, copy);
          out.append(el('p', 'muted small', 'Für Handys mit der App: Einladung lieber in der App erstellen (QR-Code).'));
        } catch (e) { out.textContent = e.message; }
      };
      act.append(el('div', 'row', null, [role, btn]), out);
    }
    m.append(act);

    if (s.inbox !== false) {
      const ib = el('div', 'card noprint');
      const lab = el('label'); const cb = el('input'); cb.type = 'checkbox'; cb.checked = !!store.inbox;
      cb.onchange = () => { store.inbox = cb.checked; saveStore(); render(); };
      lab.append(cb, document.createTextNode(' Team-Postfach in diesem Browser anzeigen'));
      ib.append(el('h2', '', 'Team-Postfach'), lab, el('p', 'muted small', 'Kurze Nachrichten im Team, Ende-zu-Ende verschlüsselt. Die Verwaltung des Hausservers kann das Postfach für alle abschalten.'));
      m.append(ib);
    }
    const leave = el('div', 'card noprint');
    const lo = el('button', 'b', 'In diesem Browser abmelden');
    lo.onclick = () => { if (!confirm('Zugang aus diesem Browser entfernen? Zum erneuten Öffnen braucht es eine neue Einladung.')) return; delete store.teams[current]; store.current = null; saveStore(); location.reload(); };
    const exit = el('button', 'b d', 'Team verlassen');
    exit.onclick = async () => { if (!confirm('Team verlassen? Ihr Zugang in diesem Browser endet sofort.')) return; try { await api('POST', '/' + current + '/members/' + t.memberId + '/remove', {}, t); } catch (e) { alert(e.message); return; } delete store.teams[current]; store.current = null; saveStore(); location.reload(); };
    leave.append(el('div', 'row', null, [lo, exit]), el('p', 'muted small', 'Zugang und Schlüssel liegen nur in diesem Browser. Auf gemeinsam genutzten Rechnern nach der Arbeit abmelden.'));
    m.append(leave);
  }
  // ---------------------------------------------------------------- Team-Postfach
  function inboxActive() { return !!(current && store.inbox && state(current).inbox !== false); }
  function messages() {
    const me = store.teams[current].memberId;
    return allRecords(current).filter(([, v]) => v.kind === 'msg' && !v.deleted && (!(v.to || []).length || v.to.indexOf(me) >= 0 || v.from === me))
      .sort((a, b) => (a[1].sentAt || 0) - (b[1].sentAt || 0));
  }
  function unreadCount() {
    const seen = (store.seen || {})[current] || 0; const me = store.teams[current].memberId;
    return messages().filter(([, v]) => (v.sentAt || 0) > seen && v.from !== me).length;
  }
  function renderInbox(m) {
    const t = store.teams[current]; const list = messages();
    const box = el('div', 'card');
    box.append(el('h2', '', 'Nachrichten'));
    if (!list.length) box.append(el('p', 'muted', 'Noch keine Nachrichten. Alles ist Ende-zu-Ende verschlüsselt, der Server kann nichts lesen.'));
    for (const [, v] of list) {
      const mine = v.from === t.memberId;
      const to = (v.to || []).length ? 'an ' + v.to.map((x) => memberName(current, x)).join(', ') : 'an alle';
      const row = el('div', 'task' + (mine ? ' mine' : ''));
      const meta = el('div', 'meta', null, [el('span', '', mine ? 'Ich' : memberName(current, v.from)), el('span', '', to),
        el('span', '', new Date(v.sentAt || 0).toLocaleString('de-DE', { day: '2-digit', month: '2-digit', hour: '2-digit', minute: '2-digit' }))]);
      const kids = [el('div', 'txt', v.text || ''), meta];
      if (v.ref && v.ref.id) {
        const r = view(current, v.ref.id);
        if (r) {
          const a = el('button', 'b', (v.ref.kind === 'protocol' ? 'Protokoll: ' + (r.title || '') : 'Aufgabe: ' + (r.text || '')));
          a.onclick = () => { if (v.ref.kind === 'protocol') { tab = 'protocols'; openProto = v.ref.id; } else { tab = 'tasks'; query = r.text || ''; } render(); };
          kids.push(a);
        }
      }
      row.append(el('div', 't', null, kids));
      box.append(row);
    }
    m.append(box);
    store.seen = store.seen || {};
    const last = list.length ? (list[list.length - 1][1].sentAt || 0) : 0;
    if (last > (store.seen[current] || 0)) { store.seen[current] = last; saveStore(); setTimeout(render, 0); }
    if (!canEdit()) { m.append(el('div', 'card', null, [el('p', 'muted', 'Mit der Rolle „Nur lesen“ können Sie keine Nachrichten schreiben.')])); return; }
    const c = el('div', 'card noprint');
    c.append(el('h2', '', 'Neue Nachricht'));
    const to = el('select'); const all = el('option', '', 'An alle'); all.value = ''; to.append(all);
    for (const mb of (state(current).members || []).filter((x) => !x.revoked && x.id !== t.memberId)) { const o = el('option', '', 'An ' + memberName(current, mb.id)); o.value = mb.id; to.append(o); }
    const text = el('textarea'); text.id = 'msg'; text.maxLength = 2000; text.rows = 3; text.placeholder = 'Kurze Nachricht'; text.value = draft;
    text.oninput = () => { draft = text.value; };
    text.onkeydown = (e) => { if (e.key === 'Enter' && (e.ctrlKey || e.metaKey)) send.click(); };
    const send = el('button', 'b p', 'Senden');
    send.onclick = () => {
      const v = text.value.trim(); if (!v) return;
      draft = '';
      change(current, newId('n'), { kind: 'msg', text: v, to: to.value ? [to.value] : [], from: t.memberId, sentAt: nowMs() });
    };
    c.append(text, el('div', 'row', null, [to, send]));
    m.append(c);
  }

  function roleLabel(r) { return { admin: 'Verwalten', edit: 'Bearbeiten', read: 'Nur lesen' }[r] || r; }

  // ---------------------------------------------------------------- Start
  function start() {
    if (!current) return renderWelcome();
    render();
    sync();
  }
  if (!window.crypto || !crypto.subtle) {
    $('#main').textContent = '';
    $('#main').append(el('div', 'card', null, [el('h1', '', 'Sichere Verbindung nötig'), el('p', '', 'Die Web-Ansicht braucht eine HTTPS-Verbindung (Adresse beginnt mit https://), damit der Browser entschlüsseln darf.')]));
    return;
  }
  const inv = parseHash();
  if (inv && !(store.teams[inv.teamId] && store.teams[inv.teamId].token)) renderJoin(inv);
  else {
    if (inv) { current = store.current = inv.teamId; saveStore(); history.replaceState(null, '', location.pathname); }
    start();
  }
  setInterval(() => { if (current && !document.hidden) sync(); }, 20000);
  document.addEventListener('visibilitychange', () => { if (!document.hidden && current) sync(); });
  window.addEventListener('online', () => current && sync());
})();
