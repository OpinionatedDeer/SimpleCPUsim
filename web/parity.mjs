// Prints the same trace as web/src/test/java/sim/WebTrace.java, from the TeaVM build.
// Usage: node web/parity.mjs <sim.js> <examples dir>
import { readFileSync } from 'node:fs';
import { pathToFileURL } from 'node:url';
import { resolve } from 'node:path';

const [simPath, dir] = process.argv.slice(2);
const sim = await import(pathToFileURL(resolve(simPath)).href);
const files = JSON.parse(readFileSync(resolve(dir, 'index.json'), 'utf8'));

let out = '';
function trace(label, text) {
  out += `== ${label}\n`;
  out += `load ${sim.load(text)}\n`;
  sim.reset();
  out += sim.state() + '\n';
  for (let i = 0; i < 300; i++) {
    if (sim.step(1) === 0) break;
    out += sim.state() + '\n';
  }
  sim.reset();
  let lists = 'lists';
  for (let i = 0; i < 300; i++) {
    const ran = sim.stepList();
    if (ran === 0) break;
    lists += ' ' + ran;
  }
  out += lists + '\n';
  let undone = 0;
  while (sim.undo()) undone++;
  out += `undone ${undone} ${sim.state()}\n`;
}

for (const f of files) {
  const text = readFileSync(resolve(dir, f), 'utf8');
  const lines = text.split('\n');
  trace(f, text);
  for (let part = 1; part <= 2; part++) {
    const n = Math.floor(lines.length * part / 3);
    trace(`${f} cut ${part}/3`, lines.slice(0, n).join('\n') + '\n');
  }
}
process.stdout.write(out);
