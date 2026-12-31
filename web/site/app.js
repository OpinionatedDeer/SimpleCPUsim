// SimpleCPUsim web UI. The simulator is sim.js (the Java code compiled by TeaVM);
// every call into it returns plain values or JSON strings (see sim.WebSession).
//
// The page works in two steps: (1) a machine, from the catalog or a .yaml file, then (2) a program for it,
// from the machine's examples, a blank page or an .asm file. Either can change without the other.
import * as sim from './sim.js';
import './theme.js';

const $ = id => document.getElementById(id);
const STORE_KEY = 'simplecpusim.session.v3';
const INTERNAL_KEY = 'simplecpusim.showInternal';
const SPEEDS = [1, 2, 5, 10, 20, 50, 100, 200, 500, 1000, 2000, 5000, 10000, 20000];   // micro-ops per second
const BLANK = '';           // program picker value for an empty program
const OWN = '#own';         // picker value for the user's own text (from a file or edited)

const els = {
  machinePick: $('machine-pick'), openMachine: $('open-machine'), showDefinition: $('show-definition'), machineFile: $('machine-file'),
  programPick: $('program-pick'), openProgram: $('open-program'), downloadProgram: $('download-program'), programFile: $('program-file'),
  share: $('share'),
  asmNote: $('asm-note'), asmDirty: $('asm-dirty'), assemble: $('assemble'), asmError: $('asm-error'), asmErrorTitle: $('asm-error-title'),
  asmSource: $('asm-source'), asmEditor: $('asm-editor'),
  definition: $('definition'), closeDefinition: $('close-definition'), downloadMachine: $('download-machine'),
  load: $('load'), dirty: $('dirty'), loadError: $('load-error'), loadErrorTitle: $('load-error-title'), loadErrorText: $('load-error-text'),
  title: $('machine-title'), desc: $('machine-desc'), stale: $('stale'),
  step: $('step'), stepInstr: $('step-instr'), run: $('run'), speed: $('speed'), speedOut: $('speed-out'),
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
    if (e.key === 'Tab' && !escapeTab && !e.altKey && !e.ctrlKey && !e.metaKey && !textarea.readOnly) {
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
const asmEd = makeEditor(els.asmSource, $('asm-gutter'), $('asm-err-line'), () => assembleProgram(),
  () => { markOwnProgram(); updateDirty(); save(); });

let loadedText = null;      // machine definition currently loaded
let assembledText = null;   // program currently assembled
let info = null;            // sim.info() of the loaded machine
let listing = null;         // {lines, entries} of the assembled program
let machineSel = '';        // machine picker value: a catalog path, or OWN
let programSel = BLANK;     // program picker value: a catalog path, BLANK, or OWN

function updateDirty() {
  els.dirty.hidden = loadedText === null || machineEd.value === loadedText;
  els.asmDirty.hidden = assembledText === null || asmEd.value === assembledText;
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

/** Load the definition editor's text as the machine; then assemble the program for it, if it has an assembler. */
function loadMachine() {
  stopRun();
  const text = machineEd.value;
  const result = guarded(() => JSON.parse(sim.load(text)));
  if (!result) return false;
  if (!result.ok) {
    showLoadError(result.error, result.line);
    openDefinition();
    els.stale.hidden = !readState().loaded;
    setStatus('The machine definition has an error; the previous machine is still loaded.', '');
    updateDirty();
    render();
    return false;
  }
  loadedText = text;
  info = JSON.parse(sim.info());
  machineEd.setError(null);
  els.loadError.hidden = true;
  els.stale.hidden = true;
  lastState = null;
  listing = null;
  assembledText = null;
  fillProgramPicker();
  const st = readState();
  if (st.hasAssembler && asmEd.value.trim() !== '') {
    assembleProgram();
  } else {
    els.asmError.hidden = true;
    asmEd.setError(null);
    setStatus(st.hasAssembler ? 'Machine loaded. Write or choose a program, then Assemble.'
      : 'Machine loaded. Step to run its first micro-op.', '');
  }
  updateDirty();
  render();
  return true;
}

/** Assemble the program editor's text into a fresh copy of the loaded machine. */
function assembleProgram() {
  stopRun();
  const text = asmEd.value;
  const result = guarded(() => JSON.parse(sim.assemble(text)));
  if (!result) return;
  if (result.ok) {
    assembledText = text;
    listing = { lines: text.split('\n'), entries: result.listing };
    els.asmError.hidden = true;
    asmEd.setError(null);
    lastState = null;
    setStatus('Assembled. Step instruction runs one instruction; Step micro-op runs one micro-op.', '');
  } else {
    els.asmErrorTitle.textContent = result.line != null
      ? `Line ${result.line}${result.column ? `, column ${result.column}` : ''}: ${result.error}` : result.error;
    els.asmError.hidden = false;
    asmEd.setError(result.line);
    setStatus('', '');
  }
  updateDirty();
  render();
}

els.load.addEventListener('click', () => { if (loadMachine()) closeDefinition(); });
els.assemble.addEventListener('click', assembleProgram);

// ---------- the definition dialog ----------

// Not modal: the docs panel beside it stays readable and scrollable while you edit
function openDefinition() {
  if (!els.definition.open) els.definition.show();
  machineEd.refresh();
  $('source').setSelectionRange(0, 0);
  $('source').focus({ preventScroll: true });
}

function closeDefinition() {
  if (els.definition.open) els.definition.close();
}

els.definition.addEventListener('keydown', e => {
  if (e.key === 'Escape' && !e.defaultPrevented) {
    // Esc first lets Tab leave the editor; a second Esc (or Esc outside the editor) closes
    if (e.target === $('source') && !escClose) { escClose = true; return; }
    closeDefinition();
    els.showDefinition.focus();
  } else {
    escClose = false;
  }
});
let escClose = false;

els.showDefinition.addEventListener('click', openDefinition);
els.closeDefinition.addEventListener('click', closeDefinition);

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
  setStatus('Back to the start.', '');
});
els.speed.addEventListener('input', updateSpeedLabel);

// Single-key shortcuts when no text field has focus
document.addEventListener('keydown', e => {
  if (e.key === '?' && !(e.target instanceof HTMLTextAreaElement || e.target instanceof HTMLInputElement)) {
    e.preventDefault();
    toggleDocs();
    return;
  }
  if (e.ctrlKey || e.metaKey || e.altKey || els.definition.open) return;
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
  els.step.disabled = els.stepInstr.disabled = els.run.disabled = !loaded || st.halted;
  els.undo.disabled = !loaded || st.undo === 0;
  els.reset.disabled = !loaded;
  const canAssemble = loaded && st.hasAssembler;
  els.assemble.disabled = !canAssemble;
  els.asmSource.readOnly = loaded && !st.hasAssembler;
  els.asmEditor.classList.toggle('off', loaded && !st.hasAssembler);
  els.asmNote.textContent = !loaded ? 'Choose a machine first.'
    : st.hasAssembler ? `Assembly for the ${st.name || 'loaded machine'}. Assemble puts it in memory and starts again.`
      : `The ${st.name || 'machine'} has no assembler: its program is in the memory section of its definition.`;

  if (!loaded) {
    els.title.textContent = 'Nothing loaded';
    els.desc.textContent = 'Choose a machine above, or open a .yaml file.';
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
  const role = r.name === st.ir ? 'instruction'
    : r.name === st.pc ? 'program counter'
      : info && info.pcs.includes(r.name) ? 'fetch address' : '';
  const size = r.bytes.length;
  // Size only where it says something: wider than a byte, or grown past its declaration (IR)
  const sizeText = r.declared === 0 ? (size ? `holds ${size} byte${size === 1 ? '' : 's'}` : '')
    : size !== r.declared ? `${size} of ${r.declared} bytes` : size !== 1 ? `${size} bytes` : '';
  const sub = [role, sizeText].filter(Boolean).join(', ');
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
    ? `<span class="reg-dec flagtext">${[...names.entries()].sort((a, b) => b[0] - a[0])
      .map(([bit, name]) => `${esc(name)}=${(value >> BigInt(bit)) & 1n}`).join(' ')}</span>` : '';
  const raw = size > 1 ? `<span class="reg-raw">stored ${hexBytes(r.bytes)}</span>` : '';
  const dec = !names.size && size > 0 && size <= 16 ? `<span class="reg-dec">${value.toString()}</span>` : '';
  return `<div class="reg">
    <div class="reg-name">${esc(r.name)}<span class="reg-sub">${esc(sub)}</span></div>
    <div class="lamps" aria-hidden="true">${lamps}</div>
    <div class="reg-val"><span class="reg-hex${changed ? ' changed' : ''}">${size ? hexValue(r.bytes, st.endianness) + 'h' : '—'}</span>${dec}${flagText}${raw}</div>
  </div>`;
}

/** An internal register as a compact cell: name and value, marked when the last step changed it. */
function internalCell(st, r, before) {
  const changed = before && !sameBytes(before.bytes, r.bytes);
  const value = r.bytes.length ? `${hexValue(r.bytes, st.endianness)}h` : 'empty';
  const role = r.name === st.ir ? 'instruction register' : r.name === st.pc ? 'program counter'
    : info && info.pcs.includes(r.name) ? 'fetch address' : '';
  const title = [role, r.bytes.length === 1 ? '1 byte' : `${r.bytes.length} bytes`].filter(Boolean).join(', ');
  return `<div class="cell${changed ? ' changed' : ''}" title="${esc(title)}"><span class="cell-name">${esc(r.name)}</span>`
    + `<span class="cell-val${r.bytes.length ? '' : ' empty-reg'}">${value}</span>`
    + `${changed ? '<span class="visually-hidden"> (changed)</span>' : ''}</div>`;
}

let showInternal = true;
try { showInternal = localStorage.getItem(INTERNAL_KEY) !== 'no'; } catch { /* storage unavailable */ }

function renderRegisters(st) {
  const prevRegs = lastState && lastState.loaded ? new Map(lastState.registers.map(r => [r.name, r])) : new Map();
  let visible = '', hidden = '';
  for (const r of st.registers) {
    if (r.hidden) hidden += internalCell(st, r, prevRegs.get(r.name));
    else visible += registerRow(st, r, prevRegs.get(r.name));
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
    const title = groups.size > 1 ? `${esc(named.get(w) || `${w}-byte addresses`)} ` : '';
    html += `<div class="space"><h4>${title}<span class="space-count">${cells.length} cell${cells.length === 1 ? '' : 's'}</span></h4>`;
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

// ---------- the catalog: machines, then programs ----------

let catalog = { machines: [] };
const texts = new Map();   // config path -> text

async function fetchText(path) {
  if (!texts.has(path)) {
    const r = await fetch(`config/${path}`);
    if (!r.ok) throw new Error(`${path}: HTTP ${r.status}`);
    texts.set(path, await r.text());
  }
  return texts.get(path);
}

const entryOf = path => catalog.machines.find(m => m.machine === path);

async function loadCatalog() {
  try {
    catalog = await (await fetch('config/index.json')).json();
  } catch (e) {
    console.error(e);
    catalog = { machines: [] };
  }
  fillMachinePicker();
}

function fillMachinePicker() {
  els.machinePick.innerHTML = '';
  const groups = new Map();
  for (const m of catalog.machines) {
    if (!groups.has(m.group)) groups.set(m.group, []);
    groups.get(m.group).push(m);
  }
  for (const [name, list] of groups) {
    const og = document.createElement('optgroup');
    og.label = name || 'Machines';
    for (const m of list) og.appendChild(new Option(m.name, m.machine));
    els.machinePick.appendChild(og);
  }
  if (machineSel === OWN) els.machinePick.appendChild(new Option('Your machine', OWN));
  if (catalog.machines.length === 0 && machineSel !== OWN) els.machinePick.appendChild(new Option('No machines found', ''));
  els.machinePick.value = machineSel;
}

function fillProgramPicker() {
  const st = readState();
  els.programPick.innerHTML = '';
  if (!st.loaded || !st.hasAssembler) {
    els.programPick.appendChild(new Option(st.loaded ? 'In the machine’s memory' : '—', BLANK));
    els.programPick.disabled = true;
    els.openProgram.disabled = els.downloadProgram.disabled = true;
    return;
  }
  els.programPick.disabled = false;
  els.openProgram.disabled = els.downloadProgram.disabled = false;
  const entry = machineSel !== OWN ? entryOf(machineSel) : null;
  if (entry && entry.programs && entry.programs.length) {
    const og = document.createElement('optgroup');
    og.label = 'Examples';
    for (const p of entry.programs) og.appendChild(new Option(p.title, p.program));
    els.programPick.appendChild(og);
  }
  els.programPick.appendChild(new Option('Blank program', BLANK));
  if (programSel === OWN) els.programPick.appendChild(new Option('Your program', OWN));
  els.programPick.value = programSel;
  if (els.programPick.value !== programSel) els.programPick.value = BLANK;
}

/** Typing in the program editor makes it the user's own program. */
function markOwnProgram() {
  if (programSel === OWN) return;
  const known = programSel !== BLANK && texts.get(programSel) === asmEd.value;
  if (!known && asmEd.value.trim() !== '') {
    programSel = OWN;
    fillProgramPicker();
  }
}

/** Can the program editor be replaced without asking? */
function programIsDisposable() {
  return programSel !== OWN || asmEd.value.trim() === '';
}

async function chooseMachine(path) {
  if (!path || path === OWN) return;
  let text;
  try {
    text = await fetchText(path);
  } catch (e) {
    setStatus(`Could not fetch the machine: ${e.message}`, 'fault');
    els.machinePick.value = machineSel;
    return;
  }
  machineSel = path;
  fillMachinePicker();
  machineEd.set(text);
  // A new machine gets its first example, unless the user has a program of their own in the editor
  if (programIsDisposable()) {
    const entry = entryOf(path);
    const first = entry && entry.programs && entry.programs[0];
    if (first) {
      try {
        asmEd.set(await fetchText(first.program));
        programSel = first.program;
      } catch {
        asmEd.set('');
        programSel = BLANK;
      }
    } else {
      asmEd.set('');
      programSel = BLANK;
    }
  }
  history.replaceState(null, '', location.pathname + location.search);
  loadMachine();
  save();
}

async function chooseProgram(value) {
  if (value === OWN) return;
  if (!programIsDisposable() && !confirm('Replace your program? Download it first if you want to keep it.')) {
    els.programPick.value = programSel;
    return;
  }
  if (value === BLANK) {
    asmEd.set('');
    programSel = BLANK;
  } else {
    try {
      asmEd.set(await fetchText(value));
    } catch (e) {
      setStatus(`Could not fetch the program: ${e.message}`, 'fault');
      els.programPick.value = programSel;
      return;
    }
    programSel = value;
  }
  fillProgramPicker();
  history.replaceState(null, '', location.pathname + location.search);
  if (asmEd.value.trim() !== '') {
    assembleProgram();
  } else {
    // A blank program: start the machine again with empty memory
    guarded(() => sim.load(loadedText));
    listing = null;
    assembledText = '';
    lastState = null;
    render();
    setStatus('Write a program, then Assemble.', '');
  }
  save();
}

els.machinePick.addEventListener('change', () => chooseMachine(els.machinePick.value));
els.programPick.addEventListener('change', () => chooseProgram(els.programPick.value));

// ---------- files ----------

els.openMachine.addEventListener('click', () => els.machineFile.click());
els.machineFile.addEventListener('change', async () => {
  const file = els.machineFile.files[0];
  els.machineFile.value = '';
  if (!file) return;
  machineEd.set(await file.text());
  machineSel = OWN;
  fillMachinePicker();
  loadMachine();
  save();
});

els.openProgram.addEventListener('click', () => els.programFile.click());
els.programFile.addEventListener('change', async () => {
  const file = els.programFile.files[0];
  els.programFile.value = '';
  if (!file) return;
  if (!programIsDisposable() && !confirm('Replace your program? Download it first if you want to keep it.')) return;
  asmEd.set(await file.text());
  programSel = OWN;
  fillProgramPicker();
  assembleProgram();
  save();
});

function download(text, name) {
  const url = URL.createObjectURL(new Blob([text], { type: 'text/plain' }));
  const a = Object.assign(document.createElement('a'), { href: url, download: name });
  document.body.appendChild(a);
  a.click();
  a.remove();
  setTimeout(() => URL.revokeObjectURL(url), 1000);
}

const slug = s => s.trim().toLowerCase().replace(/[^a-z0-9]+/g, '-').replace(/^-|-$/g, '') || 'file';

els.downloadProgram.addEventListener('click', () => {
  const base = programSel !== OWN && programSel !== BLANK ? programSel.split('/').pop().replace(/\.asm$/, '') : 'program';
  download(asmEd.value, `${slug(base)}.asm`);
});
els.downloadMachine.addEventListener('click', () => {
  download(machineEd.value, `${slug((machineEd.value.match(/^name:\s*(.+)$/m) || [, 'machine'])[1])}.yaml`);
});

// ---------- saving and links ----------

/** What the page holds: each of machine and program by catalog path when unchanged, else as text. */
function snapshot() {
  const s = {};
  if (machineSel !== OWN && texts.get(machineSel) === machineEd.value) s.m = machineSel; else s.y = machineEd.value;
  if (programSel !== OWN && programSel !== BLANK && texts.get(programSel) === asmEd.value) s.p = programSel;
  else s.a = asmEd.value;
  return s;
}

async function restore(s) {
  if (typeof s.m === 'string') {
    try { machineEd.set(await fetchText(s.m)); } catch { return false; }
    machineSel = s.m;
  } else if (typeof s.y === 'string') {
    machineEd.set(s.y);
    machineSel = OWN;
  } else {
    return false;
  }
  if (typeof s.p === 'string') {
    try { asmEd.set(await fetchText(s.p)); programSel = s.p; } catch { asmEd.set(''); programSel = BLANK; }
  } else {
    asmEd.set(typeof s.a === 'string' ? s.a : '');
    programSel = asmEd.value.trim() ? OWN : BLANK;
  }
  fillMachinePicker();
  return true;
}

function save() {
  try { localStorage.setItem(STORE_KEY, JSON.stringify(snapshot())); } catch { /* storage unavailable */ }
}

// Links carry the page in the URL fragment: #z=<deflate-raw JSON, base64url> (or #t=<base64url> without
// CompressionStream). Older links held only a machine's YAML; they still open.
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
    setStatus('Link copied. It holds the machine and the program as they are now.', '');
  } catch (e) {
    setStatus('Could not copy the link; the address bar now holds it instead.', '');
  }
});

// ---------- the docs panel ----------
// docs.html is the single source: its <main class="doc"> is loaded into the panel on first open, with its
// ids prefixed so they can't clash with the simulator's own.

const DOCS_OPEN_KEY = 'simplecpusim.docsOpen';
const DOCS_WIDTH_KEY = 'simplecpusim.docsWidth';
const docsPanel = $('docs-panel'), docsBody = $('docs-body'), docsToggle = $('docs-toggle'), docsJump = $('docs-jump');
let docsLoaded = false;

async function loadDocs() {
  if (docsLoaded) return;
  docsLoaded = true;
  try {
    const html = await (await fetch('docs.html')).text();
    const doc = new DOMParser().parseFromString(html, 'text/html');
    const main = doc.querySelector('main.doc');
    for (const el of main.querySelectorAll('[id]')) el.id = `doc-${el.id}`;
    for (const a of main.querySelectorAll('a[href^="#"]')) a.setAttribute('href', `#doc-${a.getAttribute('href').slice(1)}`);
    for (const h of main.querySelectorAll('h2')) h.outerHTML = `<h3 class="doc-h">${h.innerHTML}</h3>`;
    docsBody.replaceChildren(...main.childNodes);
    for (const sec of docsBody.querySelectorAll('section[id]')) {
      const title = sec.querySelector('.doc-h');
      if (title) docsJump.appendChild(new Option(title.textContent, sec.id));
    }
  } catch (e) {
    docsLoaded = false;
    docsBody.innerHTML = '<p class="placeholder">The docs could not be loaded. Open them in their own tab instead.</p>';
    console.error(e);
  }
}

function showDocsSection(id) {
  const target = id && document.getElementById(id);
  if (target && docsBody.contains(target)) docsBody.scrollTop = target.offsetTop - docsBody.offsetTop - 8;
}

function setDocsOpen(open) {
  docsPanel.hidden = !open;
  document.body.classList.toggle('docs-open', open);
  docsToggle.setAttribute('aria-expanded', String(open));
  docsToggle.setAttribute('aria-pressed', String(open));
  try { localStorage.setItem(DOCS_OPEN_KEY, open ? 'yes' : 'no'); } catch { /* storage unavailable */ }
  if (open) loadDocs();
  // The editors' gutters line up with their text again at the new width
  asmEd.refresh();
  machineEd.refresh();
}

function toggleDocs() {
  setDocsOpen(docsPanel.hidden);
  if (!docsPanel.hidden) $('docs-close').focus();
}

docsToggle.addEventListener('click', toggleDocs);
$('docs-close').addEventListener('click', () => { setDocsOpen(false); docsToggle.focus(); });
docsJump.addEventListener('change', () => { showDocsSection(docsJump.value); docsJump.value = ''; });
docsBody.addEventListener('click', e => {
  const a = e.target.closest('a[href^="#doc-"]');
  if (!a) return;
  e.preventDefault();
  showDocsSection(a.getAttribute('href').slice(1));
});
docsPanel.addEventListener('keydown', e => {
  if (e.key === 'Escape') { setDocsOpen(false); docsToggle.focus(); }
});

// Width: drag the left edge, or use the arrow keys on it; remembered between visits
function setDocsWidth(px) {
  const w = Math.round(Math.min(Math.max(px, 300), window.innerWidth * 0.7));
  document.documentElement.style.setProperty('--docs-w', `${w}px`);
  try { localStorage.setItem(DOCS_WIDTH_KEY, String(w)); } catch { /* storage unavailable */ }
}

const resizer = $('docs-resize');
resizer.addEventListener('pointerdown', e => {
  e.preventDefault();
  resizer.setPointerCapture(e.pointerId);
  const move = ev => setDocsWidth(window.innerWidth - ev.clientX);
  const up = () => {
    resizer.removeEventListener('pointermove', move);
    resizer.removeEventListener('pointerup', up);
    asmEd.refresh();
    machineEd.refresh();
  };
  resizer.addEventListener('pointermove', move);
  resizer.addEventListener('pointerup', up);
});
resizer.addEventListener('keydown', e => {
  const w = docsPanel.getBoundingClientRect().width;
  if (e.key === 'ArrowLeft') { e.preventDefault(); setDocsWidth(w + 32); }
  if (e.key === 'ArrowRight') { e.preventDefault(); setDocsWidth(w - 32); }
});

try {
  const w = Number(localStorage.getItem(DOCS_WIDTH_KEY));
  if (w) setDocsWidth(w);
  if (localStorage.getItem(DOCS_OPEN_KEY) === 'yes') setDocsOpen(true);
} catch { /* storage unavailable */ }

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
  if (catalog.machines.length) await chooseMachine(catalog.machines[0].machine);
  else { fillProgramPicker(); render(); }
}

start();
