// Protokoll KI Meeting-Bot: nimmt auf, was ein Mensch in der Besprechung hören würde.
// Läuft vor allen Skripten der Seite (Playwright add_init_script) und greift den Ton an den Ausgängen ab:
//  1. hörbare <audio>/<video>-Elemente mit MediaStream (WebRTC-Ton von Teams und Meet),
//  2. alles, was eine Seite über Web Audio an die Lautsprecher schickt (z. B. Zoom-Webclient).
// Stummgeschaltete Elemente zählen nicht (sie dienen oft nur als Träger), so wird nichts doppelt aufgenommen.
// Mischung in 16 kHz mono, als 16-Bit-PCM (Base64) alle ~250 ms an den Server-Prozess (window.__pkAudio).
(() => {
  if (window.__pkCap) return;
  const RATE = 16000;
  const AC = window.AudioContext || window.webkitAudioContext;
  if (!AC) return;
  const cap = { ctx: null, mix: null, started: false, samples: 0, streams: new Set(), taps: new WeakMap(),
                elems: new WeakSet(), sources: 0 };
  window.__pkCap = cap;
  const send = (name, arg) => { try { const f = window[name]; if (f) f(arg); } catch (e) { /* Bot beendet */ } };

  function ensure() {
    if (cap.ctx) return cap.ctx;
    cap.ctx = new AC({ sampleRate: RATE });
    cap.mix = cap.ctx.createGain();
    const proc = cap.ctx.createScriptProcessor(4096, 1, 1);
    const sink = cap.ctx.createGain();
    sink.gain.value = 0;                     // nichts hörbar ausgeben, nur abgreifen
    cap.mix.connect(proc);
    proc.connect(sink);
    sink.connect(cap.ctx.destination);
    proc.onaudioprocess = (e) => {
      if (!cap.started) return;
      const f = e.inputBuffer.getChannelData(0);
      const out = new Int16Array(f.length);
      for (let i = 0; i < f.length; i++) {
        const v = Math.max(-1, Math.min(1, f[i]));
        out[i] = v < 0 ? v * 0x8000 : v * 0x7fff;
      }
      cap.samples += f.length;
      const b = new Uint8Array(out.buffer);
      let s = '';
      for (let i = 0; i < b.length; i += 0x8000) s += String.fromCharCode.apply(null, b.subarray(i, i + 0x8000));
      send('__pkAudio', btoa(s));
    };
    const resume = () => { if (cap.ctx.state !== 'running') cap.ctx.resume().catch(() => {}); };
    setInterval(resume, 1000);
    resume();
    return cap.ctx;
  }

  function addStream(stream, why) {
    if (!stream || cap.streams.has(stream.id)) return;
    const tracks = stream.getAudioTracks ? stream.getAudioTracks() : [];
    if (!tracks.length) return;
    cap.streams.add(stream.id);
    const ctx = ensure();
    try {
      const src = ctx.createMediaStreamSource(stream);
      src.connect(cap.mix);
      cap.sources++;
      send('__pkEvent', { type: 'source', why, n: cap.sources });
    } catch (e) {
      send('__pkEvent', { type: 'log', text: 'Quelle nicht nutzbar: ' + e });
    }
  }

  // ---- 1. Medien-Elemente
  function audible(el) { return !el.muted && el.volume > 0; }
  function checkElement(el) {
    if (!el || !(el instanceof HTMLMediaElement)) return;
    const s = el.srcObject;
    if (s && typeof s.getAudioTracks === 'function' && audible(el)) addStream(s, el.tagName.toLowerCase());
  }
  const desc = Object.getOwnPropertyDescriptor(HTMLMediaElement.prototype, 'srcObject');
  if (desc && desc.set) {
    Object.defineProperty(HTMLMediaElement.prototype, 'srcObject', {
      configurable: true, enumerable: desc.enumerable,
      get() { return desc.get.call(this); },
      set(v) { desc.set.call(this, v); cap.elems.add(this); setTimeout(() => checkElement(this), 50); },
    });
  }
  const origPlay = HTMLMediaElement.prototype.play;
  HTMLMediaElement.prototype.play = function () { cap.elems.add(this); setTimeout(() => checkElement(this), 50);
    return origPlay.apply(this, arguments); };
  setInterval(() => {
    document.querySelectorAll('audio,video').forEach(checkElement);
  }, 1000);
  // auch nach dem Entstummen nachprüfen
  ['volumechange', 'playing'].forEach((ev) => document.addEventListener(ev, (e) => checkElement(e.target), true));

  // ---- 2. Web Audio an den Lautsprecher
  const origConnect = AudioNode.prototype.connect;
  AudioNode.prototype.connect = function (dest) {
    const r = origConnect.apply(this, arguments);
    try {
      if (dest instanceof AudioDestinationNode && this.context !== cap.ctx) {
        let tap = cap.taps.get(this.context);
        if (!tap) {
          tap = this.context.createMediaStreamDestination();
          cap.taps.set(this.context, tap);
          addStream(tap.stream, 'webaudio');
        }
        origConnect.call(this, tap);
      }
    } catch (e) { /* nie die Seite stören */ }
    return r;
  };

  // ---- Wer spricht (Namen aus der Oberfläche, Zeit in Sekunden der Aufnahme)
  function texts(sels) {
    const out = [];
    for (const sel of sels || []) {
      let nodes = [];
      try { nodes = document.querySelectorAll(sel); } catch (e) { continue; }
      nodes.forEach((n) => {
        const t = (n.getAttribute('data-self-name') || n.getAttribute('aria-label') || n.textContent || '').trim();
        if (t && t.length < 80) out.push(t);
      });
      if (out.length) break;
    }
    return [...new Set(out)];
  }
  let lastSpeakers = '';
  setInterval(() => {
    const p = window.__pkProfile;
    if (!cap.started || !p) return;
    const sp = texts(p.speaker);
    const key = sp.join('|');
    if (key !== lastSpeakers) {
      lastSpeakers = key;
      send('__pkEvent', { type: 'speaker', names: sp, t: cap.samples / RATE });
    }
  }, 400);
  setInterval(() => {
    const p = window.__pkProfile;
    if (!cap.started || !p) return;
    const ps = texts(p.participants);
    if (ps.length) send('__pkEvent', { type: 'participants', names: ps });
  }, 15000);

  window.__pkStart = () => { ensure(); cap.started = true; document.querySelectorAll('audio,video').forEach(checkElement);
    return cap.sources; };
  window.__pkStop = () => { cap.started = false; return cap.samples; };
})();
