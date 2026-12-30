// SimpleCPUsim web UI. The simulator is sim.js (the Java code compiled by TeaVM);
// every call into it returns plain values or JSON strings (see sim.WebSession).
import * as sim from './sim.js';

const $ = id => document.getElementById(id);
const STORE_KEY = 'simplecpusim.session.v2';
const INTERNAL_KEY = 'simplecpusim.showInternal';
const SPEEDS = [1, 2, 5, 10, 20, 50, 100, 200, 500, 1000, 2000, 5000, 10000, 20000];   // micro-ops per second

const els = {
  examples: $('examples'), openFile: $('open-file'), fileInput: $('file-input'), download: $('download'), share: $('share'),
  tabProgram: $('tab-program'), tabMachine: $('tab-machine'), paneProgram: $('pane-program'), paneMachine: $('pane-machine'),
  asmNote: $('asm-note'), asmDirty: $('asm-dirty'), assemble: $('assemble'), asmError: $('asm-error'), asmErrorTitle: $('asm-error-title'),
  load: $('load'), dirty: $('dirty'), loadError: $('load-error'), loadErrorTitle: $('load-error-title'), loadErrorText: $('load-error-text'),
  title: $('machine-title'), desc: $('machine-desc'), stale: $('stale'),
  step: $('step'), stepInstr: $('step-instr'), stepList: $('step-list'), run: $('run'), speed: $('speed'), speedOut: $('speed-out'),
  undo: $('undo'), reset: $('reset'), steps: $('steps'), cuState: $('cu-state'), status: $('status'),
  registers: $('registers'), internal: $('internal'), internalRegs: $('internal-regs'), toggleInternal: $('toggle-internal'),
  listingPanel: $('listing-panel'), listing: $('listing'), now: $('now'), flags: $('flags'), memory: $('memory'), microcode: $('microcode'),
};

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
const hexNum = (v, digits) => v.toString(16).toUpperCase().padStart(digits, '0');

function hexValue(bytes, endianness) {
  if (bytes.length === 0) return '';
  return hexNum(toBig(bytes, endianness), bytes.length * 2);
}

const esc = s => String(s).replace(/[&<>"']/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));

// ---------- simulator calls ----------

const readState = () => JSON.parse(sim.state());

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

// ---------- editors ----------

/** A textarea with a line-number gutter and an error-line marker. */
function makeEditor(textarea, gutter, errLine, onSubmit, onInput) {
  let error = null;

  function lineCount(text) {
    let n = 1;
    for (let i = 0; i < text.length; i++) if (text.charCodeAt(i) === 10) n++;
    return n;
  }

  function sync() {
    gutter.scrollTop = textarea.scrollTop;
    if (error != null) {
      const lh = parseFloat(getComputedStyle(textarea).lineHeight) || 20;
      const top = 8 + (error - 1) * lh - textarea.scrollTop;
      errLine.style.top = `${top}px`;
      errLine.hidden = top < -lh || top > textarea.clientHeight;
    } else {
      errLine.hidden = true;
    }
  }

  function update() {
    const n = lineCount(textarea.value);
    if (gutter.childElementCount !== n || gutter.dataset.err !== String(error)) {
      let html = '';
      for (let i = 1; i <= n; i++) html += i === error ? `<div class="bad">${i}</div>` : `<div>${i}</div>`;
      gutter.innerHTML = html;
      gutter.dataset.err = String(error);
    }
    sync();
  }

  textarea.addEventListener('input', () => { update(); onInput(); });
  textarea.addEventListener('scroll', sync);

  // Tab indents (two spaces) unless Esc was pressed just before, so keyboard users can leave the editor
  let escapeTab = false;
  textarea.addEventListener('keydown', e => {
    if (e.key === 'Escape') { escapeTab = true; return; }
    if (e.key === 'Enter' && (e.ctrlKey || e.metaKey)) {
      e.preventDefault();
      onSubmit();
      return;
    }
    if (e.key === 'Tab' && !escapeTab && !e.altKey && !e.ctrlKey && !e.metaKey) {
      e.preventDefault();
      const { selectionStart: s, selectionEnd: t, value } = textarea;
      if (e.shiftKey) {
        const lineStart = value.lastIndexOf('\n', s - 1) + 1;
        const remove = value.startsWith('  ', lineStart) ? 2 : value.startsWith(' ', lineStart) ? 1 : 0;
        if (remove) {
          textarea.setRangeText('', lineStart, lineStart + remove, 'preserve');
          textarea.setSelectionRange(Math.max(lineStart, s - remove), Math.max(lineStart, t - remove));
        }
      } else {
        textarea.setRangeText('  ', s, t, 'end');
      }
      textarea.dispatchEvent(new Event('input'));
      return;
    }
    escapeTab = false;
  });

  return {
    get value() { return textarea.value; },
    set(text) { textarea.value = text; error = null; textarea.scrollTop = 0; update(); },
    setError(line) {
      error = line;
      update();
      if (line != null) {
        const lh = parseFloat(getComputedStyle(textarea).lineHeight) || 20;
        textarea.scrollTop = Math.max(0, (line - 3) * lh);
        sync();
      }
    },
    refresh: update,
  };
}

const machineEd = makeEditor($('source'), $('gutter'), $('err-line'), () => loadMachine(), () => { updateDirty(); save(); });
const asmEd = makeEditor($('asm-source'), $('asm-gutter'), $('asm-err-line'), () => assembleProgram(), () => { updateDirty(); save(); });

let loadedText = null;      // machine text currently loaded
let assembledText = null;   // program text currently assembled
let info = null;            // sim.info() of the loaded machine
let listing = null;         // {source lines, entries} of the assembled program
let selection = '';         // value of the example picker that the editors came from ('' = own work)

function updateDirty() {
  els.dirty.hidden = loadedText === null || machineEd.value === loadedText;
  els.asmDirty.hidden = assembledText === null || asmEd.value === assembledText;
}

// ---------- tabs ----------

function showTab(name) {
  const program = name === 'program';
  els.tabProgram.setAttribute('aria-selected', String(program));
  els.tabMachine.setAttribute('aria-selected', String(!program));
  els.tabProgram.tabIndex = program ? 0 : -1;
  els.tabMachine.tabIndex = program ? -1 : 0;
  els.paneProgram.hidden = !program;
  els.paneMachine.hidden = program;
  (program ? asmEd : machineEd).refresh();
}

els.tabProgram.addEventListener('click', () => showTab('program'));
els.tabMachine.addEventListener('click', () => showTab('machine'));
for (const tab of [els.tabProgram, els.tabMachine]) {
  tab.addEventListener('keydown', e => {
    if (e.key !== 'ArrowLeft' && e.key !== 'ArrowRight') return;
    const other = tab === els.tabProgram ? els.tabMachine : els.tabProgram;
    showTab(other === els.tabProgram ? 'program' : 'machine');
    other.focus();
  });
}

// ---------- loading and assembling ----------

function showLoadError(message, line) {
  const [title, ...rest] = message.replace(/\s+$/, '').split('\n');
  els.loadErrorTitle.textContent = title;
  els.loadErrorText.textContent = rest.join('\n');
  els.loadErrorText.hidden = rest.length === 0;
  els.loadError.hidden = false;
  machineEd.setError(line);
}

/** Load the machine editor's text; then assemble the program again if the machine has an assembler. */
function loadMachine() {
  stopRun();
  const text = machineEd.value;
  const result = guarded(() => JSON.parse(sim.load(text)));
  if (!result) return;
  if (result.ok) {
    loadedText = text;
    info = JSON.parse(sim.info());
    machineEd.setError(null);
    els.loadError.hidden = true;
    els.stale.hidden = true;
    lastState = null;
    listing = null;
    assembledText = null;
    const st = readState();
    if (st.hasAssembler && asmEd.value.trim() !== '') {
      assembleProgram(true);
    } else {
      els.asmError.hidden = true;
      asmEd.setError(null);
      setStatus('Loaded. Step to run the first micro-op.', '');
    }
  } else {
    showLoadError(result.error, result.line);
    showTab('machine');
    els.stale.hidden = !readState().loaded;
    setStatus('', '');
  }
  updateDirty();
  render();
}

/** Assemble the program editor's text into a fresh copy of the loaded machine. */
function assembleProgram(quiet) {
  stopRun();
  if (loadedText === null || machineEd.value !== loadedText) {
    if (!quiet) { loadMachine(); return; }
  }
  const text = asmEd.value;
  const result = guarded(() => JSON.parse(sim.assemble(text)));
  if (!result) return;
  if (result.ok) {
    assembledText = text;
    listing = { lines: text.split('\n'), entries: result.listing };
    els.asmError.hidden = true;
    asmEd.setError(null);
    lastState = null;
    setStatus('Assembled. Step instruction runs one instruction; Step runs one micro-op.', '');
  } else {
    els.asmErrorTitle.textContent = result.line != null
      ? `Line ${result.line}${result.column ? `, column ${result.column}` : ''}: ${result.error}` : result.error;
    els.asmError.hidden = false;
    asmEd.setError(result.line);
    showTab('program');
    setStatus('', '');
  }
  updateDirty();
  render();
}

els.load.addEventListener('click', loadMachine);
els.assemble.addEventListener('click', () => assembleProgram(false));

// ---------- running ----------

let running = false;
let lastTick = 0;
let carry = 0;

const rate = () => SPEEDS[Number(els.speed.value)];
const updateSpeedLabel = () => { els.speedOut.textContent = `${rate().toLocaleString()}/s`; };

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
    if (guarded(() => sim.step(n)) === null) return;
    const st = render();
    if (st.halted) { stopRun(); announceHalt(st); return; }
  }
  requestAnimationFrame(tick);
}

let lastState = null;      // state shown before the latest change, for change highlights
let shownState = null;     // state currently on screen

/** Keep what is on screen as the "before" for the next render's change highlights. */
function remember() { lastState = shownState; }

function doStep(fn) {
  stopRun();
  remember();
  if (guarded(fn) === null) return;
  const st = render();
  if (st.halted) announceHalt(st);
  else setStatus('', '');
}

const faultTitle = f => ({ DECODE: 'Decode fault', EXECUTE: 'Execution fault' }[f.kind] || 'Simulator error');
const stripFaultPrefix = m => m.replace(/^CPU (decode|execution) fault: /, '');

function announceHalt(st) {
  if (st.fault) setStatus(`${faultTitle(st.fault)}: ${stripFaultPrefix(st.fault.message)}`, 'fault');
  else setStatus('Halted. Reset to run it again, or Undo to step back.', 'halt');
}

function setStatus(text, kind) {
  els.status.textContent = text;
  els.status.className = `status ${kind}`;
}

els.step.addEventListener('click', () => doStep(() => sim.step(1)));
els.stepInstr.addEventListener('click', () => doStep(() => sim.stepInstruction()));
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
  setStatus('Reset to the start of the program.', '');
});
els.speed.addEventListener('input', updateSpeedLabel);

// Single-key shortcuts when no text field has focus
document.addEventListener('keydown', e => {
  if (e.ctrlKey || e.metaKey || e.altKey) return;
  const t = e.target;
  if (t instanceof HTMLTextAreaElement || t instanceof HTMLInputElement || t instanceof HTMLSelectElement) return;
  const button = { s: els.step, i: els.stepInstr, u: els.undo }[e.key.toLowerCase()];
  if (button && !button.disabled) { e.preventDefault(); button.click(); }
});

// ---------- rendering ----------

function render() {
  const st = readState();
  shownState = st;
  const loaded = st.loaded;
  els.step.disabled = els.stepInstr.disabled = els.stepList.disabled = els.run.disabled = !loaded || st.halted;
  els.undo.disabled = !loaded || st.undo === 0;
  els.reset.disabled = !loaded;
  els.assemble.disabled = !loaded || !st.hasAssembler;
  els.asmNote.textContent = !loaded ? 'Load a machine first.'
    : st.hasAssembler ? `Assembly for the ${st.name || 'loaded machine'}.`
      : 'This machine has no assembler section; put its program in the machine’s memory: section.';

  if (!loaded) {
    els.title.textContent = 'Nothing loaded';
    els.desc.textContent = 'Pick an example, or write a machine and load it.';
    els.steps.textContent = '0';
    els.cuState.textContent = '';
    for (const k of ['registers', 'internalRegs', 'now', 'flags', 'memory', 'microcode', 'listing']) els[k].innerHTML = '';
    els.internal.hidden = true;
    els.listingPanel.hidden = true;
    return st;
  }

  els.title.textContent = st.name || 'Untitled machine';
  els.desc.textContent = st.description || '';
  els.steps.textContent = Number(st.steps).toLocaleString();
  els.cuState.textContent = cuLabel(st);

  renderRegisters(st);
  renderListing(st);
  renderNow(st);
  renderFlags(st);
  renderMemory(st);
  renderMicrocode(st);
  return st;
}

function cuLabel(st) {
  if (st.halted) return st.fault ? 'faulted' : 'halted';
  if (st.atBoundary) return 'between instructions';
  return st.cuState === 'FETCH' ? 'fetching' : 'executing';
}

const LAMP_LIMIT = 8;   // bytes of lamps per register; wider registers show their low bytes

function registerRow(st, r, before) {
  const value = toBig(r.bytes, st.endianness);
  const beforeValue = before ? toBig(before.bytes, st.endianness) : value;
  const changed = before && !sameBytes(before.bytes, r.bytes);
  const role = r.name === st.ir ? 'instruction register'
    : r.name === st.pc ? 'program counter'
      : info && info.pcs.includes(r.name) ? 'fetch address' : '';
  const size = r.bytes.length;
  const sub = [role, `${size} byte${size === 1 ? '' : 's'}${size !== r.declared ? ` (declared ${r.declared})` : ''}`]
    .filter(Boolean).join(', ');
  const names = new Map((r.bits || []).map(b => [b.bit, b.name]));

  let lamps = '';
  if (size === 0) {
    lamps = '<span class="empty-reg">empty</span>';
  } else {
    const shown = Math.min(size, LAMP_LIMIT);
    for (let byte = shown - 1; byte >= 0; byte--) {
      lamps += `<span class="byte${names.size ? ' named' : ''}">`;
      for (let bit = 7; bit >= 0; bit--) {
        const n = byte * 8 + bit;
        const i = BigInt(n);
        const on = (value >> i) & 1n;
        const was = (beforeValue >> i) & 1n;
        const lamp = `<span class="lamp${on ? ' on' : ''}${changed && on !== was ? ' changed' : ''}"></span>`;
        lamps += names.size ? `<span class="bitcell">${lamp}<span class="bitname">${esc(names.get(n) || '')}</span></span>` : lamp;
      }
      lamps += '</span>';
    }
    if (size > LAMP_LIMIT) lamps += `<span class="reg-sub">low ${LAMP_LIMIT * 8} bits shown</span>`;
  }

  const flagText = names.size
    ? `<span class="reg-dec">${[...names.entries()].sort((a, b) => b[0] - a[0])
      .map(([bit, name]) => `${esc(name)}=${(value >> BigInt(bit)) & 1n}`).join(' ')}</span>` : '';
  const raw = size > 1 ? `<span class="reg-raw">stored ${hexBytes(r.bytes)}</span>` : '';
  const dec = !names.size && size > 0 && size <= 16 ? `<span class="reg-dec">${value.toString()}</span>` : '';
  return `<div class="reg">
    <div class="reg-name">${esc(r.name)}<span class="reg-sub">${esc(sub)}</span></div>
    <div class="lamps" aria-hidden="true">${lamps}</div>
    <div class="reg-val"><span class="reg-hex${changed ? ' changed' : ''}">${size ? hexValue(r.bytes, st.endianness) + 'h' : '—'}</span>${dec}${flagText}${raw}</div>
  </div>`;
}

let showInternal = true;
try { showInternal = localStorage.getItem(INTERNAL_KEY) !== 'no'; } catch { /* storage unavailable */ }

function renderRegisters(st) {
  const prevRegs = lastState && lastState.loaded ? new Map(lastState.registers.map(r => [r.name, r])) : new Map();
  let visible = '', hidden = '';
  for (const r of st.registers) {
    const row = registerRow(st, r, prevRegs.get(r.name));
    if (r.hidden) hidden += row; else visible += row;
  }
  els.registers.innerHTML = visible;
  els.internal.hidden = hidden === '';
  els.internalRegs.hidden = !showInternal;
  els.internalRegs.innerHTML = showInternal ? hidden : '';
  els.toggleInternal.textContent = showInternal ? 'Hide' : 'Show';
  els.toggleInternal.setAttribute('aria-expanded', String(showInternal));
}

els.toggleInternal.addEventListener('click', () => {
  showInternal = !showInternal;
  try { localStorage.setItem(INTERNAL_KEY, showInternal ? 'yes' : 'no'); } catch { /* storage unavailable */ }
  if (shownState && shownState.loaded) renderRegisters(shownState);
});

/** The address (BigInt) and width of the instruction to highlight, or null. */
function currentInstruction(st) {
  if (!st.pc) return null;
  const pc = st.registers.find(r => r.name === st.pc);
  if (!pc) return null;
  if (st.atBoundary || st.instrAt == null) return { at: toBig(pc.bytes, st.endianness), width: pc.bytes.length, next: true };
  return { at: toBig(st.instrAt, st.endianness), width: st.instrAt.length, next: false };
}

function renderListing(st) {
  els.listingPanel.hidden = !listing;
  if (!listing) { els.listing.innerHTML = ''; return; }
  const byLine = new Map(listing.entries.map(e => [e.line, e]));
  const cur = currentInstruction(st);
  let html = '<table class="tbl"><thead><tr><th scope="col">Address</th><th scope="col">Bytes</th><th scope="col">Source</th></tr></thead><tbody>';
  let hereRow = -1;
  listing.lines.forEach((text, i) => {
    const e = byLine.get(i + 1);
    const here = e && cur && e.space === cur.width && BigInt(e.address) === cur.at && !st.halted;
    if (here) hereRow = i;
    const cls = here ? (cur.next ? ' class="here next"' : ' class="here"') : '';
    const bytes = e ? (e.bytes.length > 6 ? hexBytes(e.bytes.slice(0, 6)) + ' …' : hexBytes(e.bytes)) : '';
    const mark = here ? `<span class="pc-lamp" aria-hidden="true"></span><span class="visually-hidden">${cur.next ? 'next' : 'running'}: </span>` : '';
    html += `<tr${cls}><td class="mono addr">${mark}${e ? hexNum(BigInt(e.address), e.space * 2) : ''}</td><td class="mono bytes">${bytes}</td><td class="mono src">${esc(text) || '&nbsp;'}</td></tr>`;
  });
  els.listing.innerHTML = html + '</tbody></table>';
  keepVisible(els.listing, hereRow);
}

const keyLabel = bytes => (bytes.length === 0 ? '[] empty IR' : hexBytes(bytes));

/** The source text of a microcode key, from the YAML comment after it (e.g. "# MOV A,B"). */
function keyComment(key) {
  if (!loadedText) return '';
  const k = key.length === 0 ? '\\[\\]' : key.length === 1 ? `0x${hexByte(key[0])}`
    : `\\[${key.map(b => `0x${hexByte(b)}`).join(', ')}\\]`;
  const m = loadedText.match(new RegExp(`^\\s*${k}:\\s*#\\s*(.+)$`, 'mi'));
  return m ? m[1].trim() : '';
}

function renderNow(st) {
  const irReg = st.registers.find(r => r.name === st.ir);
  let html = '';
  if (st.current) {
    const what = keyComment(st.current.instruction);
    html += `<p>List <span class="now-key">${esc(keyLabel(st.current.instruction))}</span>${what ? ` <span class="now-what">${esc(what)}</span>` : ''}, micro-op ${Math.min(st.current.next + 1, st.current.ops.length)} of ${st.current.ops.length}</p>`;
    html += '<ol class="oplist">';
    st.current.ops.forEach((op, i) => {
      const cls = i < st.current.next ? 'done' : i === st.current.next ? 'next' : '';
      const mark = i < st.current.next ? '✓' : i === st.current.next ? '▸' : '';
      html += `<li class="${cls}"><span aria-hidden="true">${mark}</span><span>${esc(op)}${i === st.current.next ? '<span class="visually-hidden"> (next)</span>' : ''}</span></li>`;
    });
    html += '</ol>';
  } else if (st.fault) {
    html += `<div class="fault-box"><strong>${faultTitle(st.fault)}</strong><span>${esc(stripFaultPrefix(st.fault.message))}</span>
      <span class="note">Undo steps back to before it; or fix the program or machine and try again.</span></div>`;
    if (st.lastOp) html += `<p class="note">Last micro-op that ran: <span class="mono">${esc(st.lastOp)}</span></p>`;
  } else if (st.halted) {
    html += '<p>Halted. Reset to run it again.</p>';
  } else if (irReg && info) {
    const match = info.microcode.find(m => sameBytes(m.key, irReg.bytes));
    const ir = keyLabel(irReg.bytes);
    if (match) {
      const what = keyComment(match.key);
      html += `<p>${st.atBoundary ? 'Between instructions' : 'Between lists'}. ${esc(st.ir)} holds <span class="now-key">${esc(ir)}</span>${what ? ` <span class="now-what">${esc(what)}</span>` : ''}, so the next step starts this list:</p><ol class="oplist">`;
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
  if (!info || info.flags.length === 0) {
    els.flags.innerHTML = '<p class="placeholder">No flags defined.</p>';
    return;
  }
  let html = '<table class="tbl"><thead><tr><th scope="col">Formula</th><th scope="col">Writes</th><th scope="col">Expression</th></tr></thead><tbody>';
  info.flags.forEach((f, i) => {
    const on = st.flags[i];
    html += `<tr><td class="flag-name"><span class="flag-lamp${on ? ' on' : ''}" aria-hidden="true"></span>${esc(f.name)}<span class="visually-hidden"> ${on ? 'set' : 'clear'}</span></td>
      <td class="mono">${esc(f.reg)}.${f.bit}</td><td class="mono flag-expr">${esc(f.expr.replace(/\s+/g, ' '))}</td></tr>`;
  });
  els.flags.innerHTML = html + '</tbody></table>';
}

function renderMemory(st) {
  if (st.memory.length === 0) {
    els.memory.innerHTML = st.hasAssembler
      ? '<p class="placeholder">Memory is empty. Assemble a program to fill it.</p>'
      : '<p class="placeholder">Memory is empty. Add a <code>memory:</code> section to give the CPU a program.</p>';
    return;
  }
  const before = new Map();
  if (lastState && lastState.loaded) for (const [a, d] of lastState.memory) before.set(a.join(','), d);
  const fetchRegs = st.registers.filter(r => info && info.pcs.includes(r.name));
  const groups = new Map();
  for (const cell of st.memory) {
    const w = cell[0].length;
    if (!groups.has(w)) groups.set(w, []);
    groups.get(w).push(cell);
  }
  const named = new Map((st.spaces || []).map(s => [s.width, s.name]));
  let html = '';
  for (const [w, cells] of [...groups.entries()].sort((a, b) => b[0] - a[0])) {
    const title = named.get(w) || `${w}-byte addresses`;
    html += `<div class="space"><h4>${esc(title)} <span class="space-count">${cells.length} cell${cells.length === 1 ? '' : 's'}</span></h4>`;
    html += '<div class="scroll mem-scroll"><table class="tbl"><thead><tr><th scope="col">Address</th><th scope="col">Cell</th></tr></thead><tbody>';
    let hereRow = -1;
    cells.forEach(([addr, data], i) => {
      const at = fetchRegs.filter(r => sameBytes(r.bytes, addr)).map(r => r.name);
      if (at.length && hereRow < 0) hereRow = i;
      const old = before.get(addr.join(','));
      const changed = lastState && lastState.loaded && (!old || !sameBytes(old, data));
      const cls = [at.length ? 'here' : '', changed ? 'written' : ''].filter(Boolean).join(' ');
      html += `<tr${cls ? ` class="${cls}"` : ''}><td class="mono">${hexValue(addr, st.endianness)}h${at.map(n => `<span class="tag">${esc(n)}</span>`).join('')}</td><td class="mono">${hexBytes(data)}${changed ? '<span class="visually-hidden"> (just written)</span>' : ''}</td></tr>`;
    });
    html += `</tbody></table></div></div>`;
  }
  els.memory.innerHTML = html;
  els.memory.querySelectorAll('.mem-scroll').forEach(box => {
    const row = box.querySelector('tr.here') || box.querySelector('tr.written');
    if (row) keepVisible(box, [...box.querySelectorAll('tbody tr')].indexOf(row));
  });
}

function renderMicrocode(st) {
  if (!info) { els.microcode.innerHTML = ''; return; }
  const cur = st.current ? st.current.instruction : null;
  if (els.microcode.dataset.machine !== loadedText) {
    // The table only changes on load; build it once and move the highlight afterwards
    let html = '<table class="tbl"><thead><tr><th scope="col">IR</th><th scope="col">Micro-ops</th></tr></thead><tbody>';
    for (const m of info.microcode) {
      const what = keyComment(m.key);
      html += `<tr><td class="mc-key">${esc(keyLabel(m.key))}${what ? `<span class="mc-what">${esc(what)}</span>` : ''}</td><td class="mc-ops">${m.ops.map(esc).join('<br>')}</td></tr>`;
    }
    els.microcode.innerHTML = html + '</tbody></table>';
    els.microcode.dataset.machine = loadedText;
  }
  const rows = els.microcode.querySelectorAll('tbody tr');
  let hereRow = -1;
  info.microcode.forEach((m, i) => {
    const here = !!cur && sameBytes(cur, m.key);
    rows[i].classList.toggle('here', here);
    if (here) hereRow = i;
  });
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

let catalog = { groups: [] };
const texts = new Map();   // config path -> text

async function fetchText(path) {
  if (!texts.has(path)) {
    const r = await fetch(`config/${path}`);
    if (!r.ok) throw new Error(`${path}: ${r.status}`);
    texts.set(path, await r.text());
  }
  return texts.get(path);
}

async function loadCatalog() {
  try {
    catalog = await (await fetch('config/index.json')).json();
    const machines = catalog.groups.flatMap(g => g.machines || []);
    await Promise.all(machines.map(fetchText));
    els.examples.innerHTML = '<option value="">Choose an example…</option>';
    for (const g of catalog.groups) {
      const og = document.createElement('optgroup');
      og.label = g.name;
      for (const p of g.programs || []) og.appendChild(new Option(p.title, `p:${p.file}`));
      for (const m of g.machines || []) {
        const name = (texts.get(m).match(/^name:\s*(.+)$/m) || [, m])[1].trim();
        og.appendChild(new Option(name, `m:${m}`));
      }
      els.examples.appendChild(og);
    }
  } catch (e) {
    els.examples.innerHTML = '<option value="">Examples unavailable</option>';
    console.error(e);
  }
}

const groupOf = programFile => catalog.groups.find(g => (g.programs || []).some(p => p.file === programFile));

/** Are the editors' texts something we can replace without asking? */
function pristine() {
  const known = new Set(texts.values());
  const m = machineEd.value, a = asmEd.value;
  return (m.trim() === '' || known.has(m)) && (a.trim() === '' || known.has(a));
}

async function choose(value, ask) {
  if (!value) return;
  if (ask && !pristine() && !confirm('Replace what is in the editors? Download your work first if you want to keep it.')) {
    els.examples.value = selection;
    return;
  }
  try {
    if (value.startsWith('p:')) {
      const file = value.slice(2);
      const g = groupOf(file);
      const [machine, program] = await Promise.all([fetchText(g.machine), fetchText(file)]);
      machineEd.set(machine);
      asmEd.set(program);
      selection = value;
      els.examples.value = value;
      showTab('program');
    } else {
      machineEd.set(await fetchText(value.slice(2)));
      asmEd.set('');
      selection = value;
      els.examples.value = value;
      showTab('machine');
    }
  } catch (e) {
    setStatus(`Could not fetch the example: ${e.message}`, 'fault');
    return;
  }
  history.replaceState(null, '', location.pathname + location.search);
  save();
  loadMachine();
}

els.examples.addEventListener('change', () => choose(els.examples.value, true));

els.openFile.addEventListener('click', () => els.fileInput.click());
els.fileInput.addEventListener('change', async () => {
  const file = els.fileInput.files[0];
  els.fileInput.value = '';
  if (!file) return;
  const text = await file.text();
  if (/\.ya?ml$/i.test(file.name)) {
    machineEd.set(text);
    showTab('machine');
    selection = '';
    els.examples.value = '';
    loadMachine();
  } else {
    asmEd.set(text);
    showTab('program');
    selection = '';
    els.examples.value = '';
    assembleProgram(false);
  }
  save();
});

els.download.addEventListener('click', () => {
  const program = !els.paneProgram.hidden;
  const text = program ? asmEd.value : machineEd.value;
  let base = program ? (selection.startsWith('p:') ? selection.slice(2).split('/').pop().replace(/\.asm$/, '') : 'program')
    : (machineEd.value.match(/^name:\s*(.+)$/m) || [, 'machine'])[1];
  base = base.trim().toLowerCase().replace(/[^a-z0-9]+/g, '-').replace(/^-|-$/g, '') || 'file';
  const url = URL.createObjectURL(new Blob([text], { type: 'text/plain' }));
  const a = Object.assign(document.createElement('a'), { href: url, download: `${base}.${program ? 'asm' : 'yaml'}` });
  document.body.appendChild(a);
  a.click();
  a.remove();
  setTimeout(() => URL.revokeObjectURL(url), 1000);
});

/** What the page holds: the machine (by catalog path when unchanged) and the program. */
function snapshot() {
  const machinePath = selection.startsWith('p:') ? groupOf(selection.slice(2))?.machine
    : selection.startsWith('m:') ? selection.slice(2) : null;
  const m = machinePath && texts.get(machinePath) === machineEd.value ? { m: machinePath } : { y: machineEd.value };
  return { ...m, a: asmEd.value, sel: selection };
}

async function restore(s) {
  if (s.m) {
    try { machineEd.set(await fetchText(s.m)); } catch { return false; }
  } else if (typeof s.y === 'string') {
    machineEd.set(s.y);
  } else {
    return false;
  }
  asmEd.set(typeof s.a === 'string' ? s.a : '');
  selection = typeof s.sel === 'string' ? s.sel : '';
  // Know the example's own text, so an unchanged example can be replaced without asking
  if (selection.startsWith('p:')) { try { await fetchText(selection.slice(2)); } catch { /* listed but missing */ } }
  els.examples.value = selection;
  if (els.examples.value !== selection) { selection = ''; els.examples.value = ''; }
  showTab(asmEd.value.trim() ? 'program' : 'machine');
  return true;
}

function save() {
  try { localStorage.setItem(STORE_KEY, JSON.stringify(snapshot())); } catch { /* storage unavailable */ }
}

// Links carry the page in the URL fragment: #z=<deflate-raw JSON, base64url> (or #t=<base64url> without CompressionStream).
// Older links held only a machine's YAML; they still open.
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
  const text = new TextDecoder().decode(bytes);
  try {
    const s = JSON.parse(text);
    if (s && typeof s === 'object' && ('m' in s || 'y' in s)) return s;
  } catch { /* an old link: the machine's YAML */ }
  return { y: text, a: '' };
}

els.share.addEventListener('click', async () => {
  try {
    const frag = await encodeLink(JSON.stringify(snapshot()));
    const url = `${location.origin}${location.pathname}#${frag}`;
    history.replaceState(null, '', `#${frag}`);
    await navigator.clipboard.writeText(url);
    setStatus('Link copied. It holds the program and the machine as they are in the editors.', '');
  } catch (e) {
    setStatus('Could not copy the link; the address bar now holds it instead.', '');
  }
});

// ---------- start ----------

async function start() {
  updateSpeedLabel();
  await loadCatalog();
  let restored = false;
  try {
    const fromLink = await decodeLink(location.hash);
    if (fromLink) restored = await restore(fromLink);
  } catch {
    setStatus('The link in the address bar could not be read.', 'fault');
  }
  if (!restored) {
    try {
      const saved = JSON.parse(localStorage.getItem(STORE_KEY) || 'null');
      if (saved) restored = await restore(saved);
    } catch { /* storage unavailable or unreadable */ }
  }
  if (restored) {
    loadMachine();
    return;
  }
  const first = catalog.groups.find(g => g.programs && g.programs.length);
  if (first) await choose(`p:${first.programs[0].file}`, false);
  else render();
}

start();
