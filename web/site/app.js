// SimpleCPUsim web UI. The simulator is sim.js (the Java code compiled by TeaVM);
// every call into it returns plain values or JSON strings (see sim.WebSession).
import * as sim from './sim.js';

const $ = id => document.getElementById(id);
const STORE_KEY = 'simplecpusim.source';
const SPEEDS = [1, 2, 5, 10, 20, 50, 100, 200, 500, 1000];   // micro-ops per second

const els = {
  examples: $('examples'), source: $('source'), gutter: $('gutter'), errLine: $('err-line'),
  load: $('load'), dirty: $('dirty'), loadError: $('load-error'), loadErrorTitle: $('load-error-title'),
  loadErrorText: $('load-error-text'), title: $('machine-title'), desc: $('machine-desc'), stale: $('stale'),
  step: $('step'), stepList: $('step-list'), run: $('run'), speed: $('speed'), speedOut: $('speed-out'),
  undo: $('undo'), reset: $('reset'), steps: $('steps'), cuState: $('cu-state'), status: $('status'),
  registers: $('registers'), now: $('now'), flags: $('flags'), memory: $('memory'), microcode: $('microcode'),
  openFile: $('open-file'), fileInput: $('file-input'), download: $('download'), share: $('share'),
};

let loadedText = null;     // editor text of the machine currently loaded
let lastState = null;      // state shown before the latest change, for change highlights
let shownState = null;     // state currently on screen
let errorLine = null;      // 1-based line of the current load error, if known
const exampleTexts = new Map();

// ---------- numbers ----------

/** Unsigned value of raw storage-order bytes: BIG = first byte most significant, LITTLE = last. */
function toBig(bytes, endianness) {
  const ordered = endianness === 'BIG' ? bytes : [...bytes].reverse();
  let v = 0n;
  for (const b of ordered) v = (v << 8n) | BigInt(b);
  return v;
}

const hexByte = b => b.toString(16).toUpperCase().padStart(2, '0');
const hexBytes = bytes => bytes.map(hexByte).join(' ');
const sameBytes = (a, b) => a.length === b.length && a.every((x, i) => x === b[i]);

function hexValue(bytes, endianness) {
  if (bytes.length === 0) return '';
  return toBig(bytes, endianness).toString(16).toUpperCase().padStart(bytes.length * 2, '0');
}

const esc = s => String(s).replace(/[&<>"']/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));

// ---------- simulator calls ----------

function readState() {
  return JSON.parse(sim.state());
}

/** Run fn against the simulator; a Java exception that escapes is shown instead of breaking the page. */
function guarded(fn) {
  try {
    return fn();
  } catch (e) {
    stopRun();
    setStatus(`The simulator threw an unexpected error: ${e && e.message ? e.message : e}`, 'fault');
    console.error(e);
    return null;
  }
}

// ---------- editor ----------

function lineCount(text) {
  let n = 1;
  for (let i = 0; i < text.length; i++) if (text.charCodeAt(i) === 10) n++;
  return n;
}

function updateGutter() {
  const n = lineCount(els.source.value);
  if (els.gutter.childElementCount !== n || els.gutter.dataset.err !== String(errorLine)) {
    let html = '';
    for (let i = 1; i <= n; i++) html += i === errorLine ? `<div class="bad">${i}</div>` : `<div>${i}</div>`;
    els.gutter.innerHTML = html;
    els.gutter.dataset.err = String(errorLine);
  }
  syncScroll();
}

function syncScroll() {
  els.gutter.scrollTop = els.source.scrollTop;
  if (errorLine != null) {
    const lh = parseFloat(getComputedStyle(els.source).lineHeight) || 20;
    const top = 8 + (errorLine - 1) * lh - els.source.scrollTop;
    els.errLine.style.top = `${top}px`;
    els.errLine.hidden = top < -lh || top > els.source.clientHeight;
  } else {
    els.errLine.hidden = true;
  }
}

function updateDirty() {
  els.dirty.hidden = loadedText === null || els.source.value === loadedText;
}

function setSource(text) {
  els.source.value = text;
  errorLine = null;
  updateGutter();
  updateDirty();
}

function scrollToLine(line) {
  const lh = parseFloat(getComputedStyle(els.source).lineHeight) || 20;
  els.source.scrollTop = Math.max(0, (line - 3) * lh);
  syncScroll();
}

els.source.addEventListener('input', () => {
  updateGutter();
  updateDirty();
  try { localStorage.setItem(STORE_KEY, els.source.value); } catch { /* storage unavailable */ }
});
els.source.addEventListener('scroll', syncScroll);

// Tab indents (two spaces) unless Esc was pressed just before, so keyboard users can leave the editor
let escapeTab = false;
els.source.addEventListener('keydown', e => {
  if (e.key === 'Escape') { escapeTab = true; return; }
  if (e.key === 'Enter' && (e.ctrlKey || e.metaKey)) {
    e.preventDefault();
    loadMachine();
    return;
  }
  if (e.key === 'Tab' && !escapeTab && !e.altKey && !e.ctrlKey && !e.metaKey) {
    e.preventDefault();
    const { selectionStart: s, selectionEnd: t, value } = els.source;
    if (e.shiftKey) {
      // Outdent the current line by up to two spaces
      const lineStart = value.lastIndexOf('\n', s - 1) + 1;
      const remove = value.startsWith('  ', lineStart) ? 2 : value.startsWith(' ', lineStart) ? 1 : 0;
      if (remove) {
        els.source.setRangeText('', lineStart, lineStart + remove, 'preserve');
        els.source.setSelectionRange(Math.max(lineStart, s - remove), Math.max(lineStart, t - remove));
      }
    } else {
      els.source.setRangeText('  ', s, t, 'end');
    }
    els.source.dispatchEvent(new Event('input'));
    return;
  }
  escapeTab = false;
});

// ---------- loading ----------

function loadMachine() {
  stopRun();
  const text = els.source.value;
  const result = guarded(() => JSON.parse(sim.load(text)));
  if (!result) return;
  if (result.ok) {
    loadedText = text;
    errorLine = null;
    els.loadError.hidden = true;
    els.stale.hidden = true;
    lastState = null;
    setStatus('Loaded. Step to run the first micro-op.', '');
  } else {
    errorLine = result.line;
    const [title, ...rest] = splitError(result.error);
    els.loadErrorTitle.textContent = title;
    els.loadErrorText.textContent = rest.join('\n');
    els.loadErrorText.hidden = rest.length === 0;
    els.loadError.hidden = false;
    if (errorLine != null) scrollToLine(errorLine);
    els.stale.hidden = !readState().loaded;
    setStatus('', '');
  }
  updateGutter();
  updateDirty();
  render();
}

/** "Register load failed: register A: ..." -> first line as the title, the rest (YAML context) below. */
function splitError(message) {
  return message.replace(/\s+$/, '').split('\n');
}

// ---------- running ----------

let running = false;
let lastTick = 0;
let carry = 0;

function rate() { return SPEEDS[Number(els.speed.value)]; }

function updateSpeedLabel() {
  els.speedOut.textContent = `${rate()}/s`;
}

function startRun() {
  const st = readState();
  if (!st.loaded || st.halted) return;
  running = true;
  carry = 1;   // first micro-op right away
  lastTick = performance.now();
  els.run.setAttribute('aria-pressed', 'true');
  els.run.textContent = 'Pause';
  requestAnimationFrame(tick);
}

function stopRun() {
  if (!running) return;
  running = false;
  els.run.setAttribute('aria-pressed', 'false');
  els.run.textContent = 'Run';
}

function tick(now) {
  if (!running) return;
  carry += ((now - lastTick) / 1000) * rate();
  lastTick = now;
  const n = Math.min(Math.floor(carry), 5000);
  if (n > 0) {
    carry -= n;
    remember();
    const ran = guarded(() => sim.step(n));
    if (ran === null) return;
    const st = render();
    if (st.halted) { stopRun(); announceHalt(st); return; }
  }
  requestAnimationFrame(tick);
}

/** Keep what is on screen as the "before" for the next render's change highlights. */
function remember() {
  lastState = shownState;
}

function doStep(fn) {
  stopRun();
  remember();
  if (guarded(fn) === null) return;
  const st = render();
  if (st.halted) announceHalt(st);
  else setStatus('', '');
}

const faultTitle = f => ({ DECODE: 'Decode fault', EXECUTE: 'Execution fault' }[f.kind] || 'Simulator error');

function announceHalt(st) {
  if (st.fault) setStatus(`${faultTitle(st.fault)}: ${stripFaultPrefix(st.fault.message)}`, 'fault');
  else setStatus('Halted by End. Reset to run it again, or Undo to step back.', 'halt');
}

const stripFaultPrefix = m => m.replace(/^CPU (decode|execution) fault: /, '');

function setStatus(text, kind) {
  els.status.textContent = text;
  els.status.className = `status ${kind}`;
}

els.load.addEventListener('click', loadMachine);
els.step.addEventListener('click', () => doStep(() => sim.step(1)));
els.stepList.addEventListener('click', () => doStep(() => sim.stepList()));
els.run.addEventListener('click', () => (running ? stopRun() : startRun()));
els.undo.addEventListener('click', () => {
  stopRun();
  remember();
  guarded(() => sim.undo());
  render();
  setStatus('', '');
});
els.reset.addEventListener('click', () => {
  stopRun();
  lastState = null;
  guarded(() => sim.reset());
  render();
  setStatus('Reset to the loaded state.', '');
});
els.speed.addEventListener('input', updateSpeedLabel);

// ---------- rendering ----------

function render() {
  const st = readState();
  shownState = st;
  const loaded = st.loaded;
  els.step.disabled = els.stepList.disabled = els.run.disabled = !loaded || st.halted;
  els.undo.disabled = !loaded || st.undo === 0;
  els.reset.disabled = !loaded;

  if (!loaded) {
    els.title.textContent = 'Nothing loaded';
    els.desc.textContent = 'Pick an example or write a machine, then load it.';
    els.steps.textContent = '0';
    els.cuState.textContent = '';
    for (const k of ['registers', 'now', 'flags', 'memory', 'microcode']) els[k].innerHTML = '';
    return st;
  }

  els.title.textContent = st.name || 'Untitled machine';
  els.desc.textContent = st.description || '';
  els.steps.textContent = Number(st.steps).toLocaleString();
  els.cuState.textContent = `${st.endianness === 'BIG' ? 'big' : 'little'}-endian, ${cuLabel(st)}`;

  renderRegisters(st);
  renderNow(st);
  renderFlags(st);
  renderMemory(st);
  renderMicrocode(st);
  return st;
}

function cuLabel(st) {
  if (st.halted) return st.fault ? 'faulted' : 'halted';
  return st.cuState === 'FETCH' ? 'fetching' : 'executing';
}

const LAMP_LIMIT = 8;   // bytes of lamps per register; wider registers show their low bytes

function renderRegisters(st) {
  const prevRegs = lastState && lastState.loaded ? new Map(lastState.registers.map(r => [r.name, r])) : new Map();
  let html = '';
  for (const r of st.registers) {
    const before = prevRegs.get(r.name);
    const value = toBig(r.bytes, st.endianness);
    const beforeValue = before ? toBig(before.bytes, st.endianness) : value;
    const changed = before && !sameBytes(before.bytes, r.bytes);
    const role = r.name === st.ir ? 'instruction register' : st.pcs.includes(r.name) ? 'program counter' : '';
    const size = r.bytes.length;
    const sub = [role, `${size} byte${size === 1 ? '' : 's'}${size !== r.declared ? ` (declared ${r.declared})` : ''}`]
      .filter(Boolean).join(', ');

    let lamps = '';
    if (size === 0) {
      lamps = '<span class="empty-reg">empty</span>';
    } else {
      const shown = Math.min(size, LAMP_LIMIT);
      for (let byte = shown - 1; byte >= 0; byte--) {
        lamps += '<span class="byte">';
        for (let bit = 7; bit >= 0; bit--) {
          const i = BigInt(byte * 8 + bit);
          const on = (value >> i) & 1n;
          const was = (beforeValue >> i) & 1n;
          lamps += `<span class="lamp${on ? ' on' : ''}${changed && on !== was ? ' changed' : ''}"></span>`;
        }
        lamps += '</span>';
      }
      if (size > LAMP_LIMIT) lamps += `<span class="reg-sub">low ${LAMP_LIMIT * 8} bits shown</span>`;
    }

    const raw = size > 1 ? `<span class="reg-raw">stored ${hexBytes(r.bytes)}</span>` : '';
    const dec = size > 0 && size <= 16 ? `<span class="reg-dec">${value.toString()}</span>` : '';
    html += `<div class="reg">
      <div class="reg-name">${esc(r.name)}<span class="reg-sub">${esc(sub)}</span></div>
      <div class="lamps" aria-hidden="true">${lamps}</div>
      <div class="reg-val"><span class="reg-hex${changed ? ' changed' : ''}">${size ? hexValue(r.bytes, st.endianness) + 'h' : '—'}</span>${dec}${raw}</div>
    </div>`;
  }
  els.registers.innerHTML = html;
}

function keyLabel(bytes) {
  return bytes.length === 0 ? '[] empty IR' : hexBytes(bytes);
}

function renderNow(st) {
  const irReg = st.registers.find(r => r.name === st.ir);
  let html = '';
  if (st.current) {
    html += `<p>Instruction <span class="now-key">${esc(keyLabel(st.current.instruction))}</span>, micro-op ${Math.min(st.current.next + 1, st.current.ops.length)} of ${st.current.ops.length}</p>`;
    html += '<ol class="oplist">';
    st.current.ops.forEach((op, i) => {
      const cls = i < st.current.next ? 'done' : i === st.current.next ? 'next' : '';
      const mark = i < st.current.next ? '✓' : i === st.current.next ? '▸' : '';
      html += `<li class="${cls}"><span aria-hidden="true">${mark}</span><span>${esc(op)}${i === st.current.next ? '<span class="visually-hidden"> (next)</span>' : ''}</span></li>`;
    });
    html += '</ol>';
  } else if (st.fault) {
    html += `<div class="fault-box"><strong>${faultTitle(st.fault)}</strong><span>${esc(stripFaultPrefix(st.fault.message))}</span>
      <span class="note">Undo steps back to before it; or fix the machine and load it again.</span></div>`;
    if (st.lastOp) html += `<p class="note">Last micro-op that ran: <span class="mono">${esc(st.lastOp)}</span></p>`;
  } else if (st.halted) {
    html += `<p>Halted by End. Reset to run it again.</p>`;
  } else if (irReg) {
    const match = st.microcode.find(m => sameBytes(m.key, irReg.bytes));
    const ir = keyLabel(irReg.bytes);
    if (match) {
      html += `<p>Between lists. ${esc(st.ir)} holds <span class="now-key">${esc(ir)}</span>, so the next step starts this list:</p><ol class="oplist">`;
      match.ops.forEach((op, i) => { html += `<li class="${i === 0 ? 'next' : ''}"><span aria-hidden="true">${i === 0 ? '▸' : ''}</span><span>${esc(op)}</span></li>`; });
      html += '</ol>';
    } else {
      html += `<p class="note bad">No microcode for ${esc(st.ir)} = <span class="now-key">${esc(ir)}</span>. The next step will fault.</p>`;
    }
    if (st.lastOp) html += `<p class="note">Last micro-op: <span class="mono">${esc(st.lastOp)}</span></p>`;
  }
  els.now.innerHTML = html;
}

function renderFlags(st) {
  if (st.flags.length === 0) {
    els.flags.innerHTML = '<p class="placeholder">No flags defined.</p>';
    return;
  }
  let html = '<table class="tbl"><thead><tr><th scope="col">Flag</th><th scope="col">Target</th><th scope="col">Expression</th></tr></thead><tbody>';
  for (const f of st.flags) {
    html += `<tr><td class="flag-name"><span class="flag-lamp${f.value ? ' on' : ''}" aria-hidden="true"></span>${esc(f.name)}<span class="visually-hidden"> ${f.value ? 'set' : 'clear'}</span></td>
      <td class="mono">${esc(f.reg)}.${f.bit}</td><td class="mono flag-expr">${esc(f.expr.replace(/\s+/g, ' '))}</td></tr>`;
  }
  els.flags.innerHTML = html + '</tbody></table>';
}

function renderMemory(st) {
  if (st.memory.length === 0) {
    els.memory.innerHTML = '<p class="placeholder">Memory is empty. Add a <code>memory:</code> section to give the CPU a program.</p>';
    return;
  }
  const pcRegs = st.registers.filter(r => st.pcs.includes(r.name));
  let html = '<table class="tbl"><thead><tr><th scope="col">Address</th><th scope="col">Cell</th></tr></thead><tbody>';
  let hereRow = -1;
  st.memory.forEach(([addr, data], i) => {
    const at = pcRegs.filter(r => sameBytes(r.bytes, addr)).map(r => r.name);
    if (at.length && hereRow < 0) hereRow = i;
    html += `<tr${at.length ? ' class="here"' : ''}><td class="mono">${hexValue(addr, st.endianness)}h${at.map(n => `<span class="tag">${esc(n)}</span>`).join('')}</td><td class="mono">${hexBytes(data)}</td></tr>`;
  });
  els.memory.innerHTML = html + '</tbody></table>';
  keepVisible(els.memory, hereRow);
}

function renderMicrocode(st) {
  const cur = st.current ? st.current.instruction : null;
  let html = '<table class="tbl"><thead><tr><th scope="col">IR</th><th scope="col">Micro-ops</th></tr></thead><tbody>';
  let hereRow = -1;
  st.microcode.forEach((m, i) => {
    const here = cur && sameBytes(cur, m.key);
    if (here) hereRow = i;
    html += `<tr${here ? ' class="here"' : ''}><td class="mc-key">${esc(keyLabel(m.key))}</td><td class="mc-ops">${m.ops.map(esc).join('<br>')}</td></tr>`;
  });
  els.microcode.innerHTML = html + '</tbody></table>';
  keepVisible(els.microcode, hereRow);
}

/** Scroll a table container so row i (0-based body row) is in view, without moving the page. */
function keepVisible(container, i) {
  if (i < 0) return;
  const row = container.querySelectorAll('tbody tr')[i];
  if (!row) return;
  const top = row.offsetTop, bottom = top + row.offsetHeight;
  const head = container.querySelector('thead')?.offsetHeight || 0;
  if (top - head < container.scrollTop) container.scrollTop = top - head;
  else if (bottom > container.scrollTop + container.clientHeight) container.scrollTop = bottom - container.clientHeight;
}

// ---------- examples, files and links ----------

async function loadExamples() {
  try {
    const files = await (await fetch('config/tutorial/index.json')).json();
    const texts = await Promise.all(files.map(f => fetch(`config/tutorial/${f}`).then(r => r.text())));
    els.examples.innerHTML = '<option value="">Choose an example…</option>';
    files.forEach((f, i) => {
      exampleTexts.set(f, texts[i]);
      const name = (texts[i].match(/^name:\s*(.+)$/m) || [, f])[1].trim();
      const opt = document.createElement('option');
      opt.value = f;
      opt.textContent = name;
      els.examples.appendChild(opt);
    });
    return files;
  } catch (e) {
    els.examples.innerHTML = '<option value="">Examples unavailable</option>';
    console.error(e);
    return [];
  }
}

/** Replacing an unchanged example (or nothing) needs no question; anything else might be someone's work. */
function confirmReplace() {
  const t = els.source.value;
  return t.trim() === '' || [...exampleTexts.values()].includes(t) ||
    confirm('Replace the machine in the editor? Download it first if you want to keep it.');
}

els.examples.addEventListener('change', () => {
  const f = els.examples.value;
  if (!f) return;
  if (!confirmReplace()) { els.examples.value = ''; return; }
  setSource(exampleTexts.get(f));
  try { localStorage.setItem(STORE_KEY, els.source.value); } catch { /* storage unavailable */ }
  history.replaceState(null, '', location.pathname + location.search);
  loadMachine();
});

els.openFile.addEventListener('click', () => els.fileInput.click());
els.fileInput.addEventListener('change', async () => {
  const file = els.fileInput.files[0];
  els.fileInput.value = '';
  if (!file || !confirmReplace()) return;
  setSource(await file.text());
  els.examples.value = '';
  loadMachine();
});

els.download.addEventListener('click', () => {
  const name = (els.source.value.match(/^name:\s*(.+)$/m) || [, 'machine'])[1]
    .trim().toLowerCase().replace(/[^a-z0-9]+/g, '-').replace(/^-|-$/g, '') || 'machine';
  const url = URL.createObjectURL(new Blob([els.source.value], { type: 'text/yaml' }));
  const a = Object.assign(document.createElement('a'), { href: url, download: `${name}.yaml` });
  document.body.appendChild(a);
  a.click();
  a.remove();
  setTimeout(() => URL.revokeObjectURL(url), 1000);
});

// Links carry the machine in the URL fragment: #z=<deflate-raw, base64url> (or #t=<base64url> without CompressionStream)
const b64url = bytes => btoa(String.fromCharCode(...bytes)).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
const unb64url = s => Uint8Array.from(atob(s.replace(/-/g, '+').replace(/_/g, '/')), c => c.charCodeAt(0));

async function pipe(bytes, stream) {
  return new Uint8Array(await new Response(new Blob([bytes]).stream().pipeThrough(stream)).arrayBuffer());
}

async function encodeLink(text) {
  const bytes = new TextEncoder().encode(text);
  if ('CompressionStream' in window) return `z=${b64url(await pipe(bytes, new CompressionStream('deflate-raw')))}`;
  return `t=${b64url(bytes)}`;
}

async function decodeLink(hash) {
  const m = hash.match(/^#([zt])=(.+)$/);
  if (!m) return null;
  let bytes = unb64url(m[2]);
  if (m[1] === 'z') bytes = await pipe(bytes, new DecompressionStream('deflate-raw'));
  return new TextDecoder().decode(bytes);
}

els.share.addEventListener('click', async () => {
  try {
    const frag = await encodeLink(els.source.value);
    const url = `${location.origin}${location.pathname}#${frag}`;
    history.replaceState(null, '', `#${frag}`);
    await navigator.clipboard.writeText(url);
    setStatus('Link copied. It contains the whole machine as written in the editor.', '');
  } catch (e) {
    setStatus('Could not copy the link; the address bar now holds it instead.', '');
  }
});

// ---------- start ----------

async function start() {
  updateSpeedLabel();
  const files = await loadExamples();
  let text = null;
  try { text = await decodeLink(location.hash); } catch { setStatus('The link in the address bar could not be read.', 'fault'); }
  if (text == null) {
    try { text = localStorage.getItem(STORE_KEY); } catch { /* storage unavailable */ }
  }
  if (text == null && files.length) {
    text = exampleTexts.get(files[0]);
    els.examples.value = files[0];
  }
  if (text != null) {
    const match = [...exampleTexts.entries()].find(([, t]) => t === text);
    if (match) els.examples.value = match[0];
    setSource(text);
    loadMachine();
  } else {
    render();
  }
}

start();
