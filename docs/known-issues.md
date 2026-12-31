# Known issues / TODO (rough notes)

> Dump of current state; to be reworked.

## UI
The JavaFX `CpuSimulatorUI` was replaced by a web UI (`web/`, TeaVM; see `architecture.md`). Notes:
- Values are shown in numeric order per endianness (hex, decimal, lamps MSB first) with the raw storage bytes
  under multi-byte registers; memory is sorted numerically.
- Threading (decided 2026-12-04): the page calls `step()` from buttons or an animation-frame timer; the
  simulator stays single-threaded and `run()` is never called from the UI.
- Undo keeps up to 10000 `CPU.copy()` snapshots. Each copies every register and memory cell, so a machine with
  very large registers (up to 1 MiB) or memory would use a lot of memory; fine for the examples.
- The state JSON includes every register byte and memory cell on each render; a 1 MiB register would make
  rendering slow. Lamps show at most the low 64 bits of a register.
- "Finish list" runs to the end of the current micro-op list, which for prefix opcodes is a fetch-only list,
  not the whole instruction. A true "next instruction" needs a notion of instruction boundaries.

## Backend
- Memory addresses match by exact bytes: `[05]` != `[05 00]`. Deliberate for now (address width = PC width);
  error message reports address and width. Could normalise numerically if needed (Memory would need endianness).
- `Registers.transfer` mutates the stored buffer in place and has no endianness notion (byte copy);
  a transfer within one register behaves like memmove.
- No arithmetic beyond +/-1 (no ADD/SUB between registers), no memory store/load micro-ops, no jumps/branches,
  no conditional micro-ops on flags yet.
- `CPU.run()` loops until halt or `stop()`, with no step limit (by design): a program that never halts
  never returns. The UI drives `step()` instead.

## Fixed bugs
B1-B18 from the 2026-10-09 audit are fixed; their tests are now plain `check`s. No confirmed bugs are open.
Fixed in the 2026-12-04 review:
- B19: micro-op register names were not checked at load (now `MicroCodeLoader.load(path, flags, registers)`).
- B20: flag expressions read non-ASCII digits (e.g. `A.٣`) as bit indices.
- B21: flag validation used a register's current (possibly grown) size instead of its declared size.
- B22: non-string `expr` values (`true`, `1`, lists) were stringified, giving misleading parse errors;
  `expr` must now be a string.
- B23: an unquoted `expr: !A.0` failed with SnakeYAML's "could not determine a constructor for the tag";
  unknown tags now name the tag and say to quote the value.
- B24: `Memory.getMemoryMap()` and `Registers.getRegisterNames()` returned live views: changing a returned
  address corrupted the memory map, `put` bypassed `write()` checks, and `remove` dropped a register.

New confirmed bugs get the next id (B25, ...) and a `knownBug("[B25] ...")` test until fixed.

## Design decisions (2026-12-04)
- A step that faults is not counted in `getIteration()` and does not fire `onStepComplete`: the counter
  shows completed steps only, and the thrown `CpuFault` is the signal.
- Loaders return new objects, so a failed load never leaves a partly filled one behind.
- Unknown keys inside YAML entries are rejected; other top-level sections are ignored.

## Postponed
- Flag expressions can't read IR bits (IR is declared size 0, so validation rejects them). Revisit with
  conditional micro-ops / branches, which are what would act on instruction bits.
- Performance: flag bit reads copy the whole register per reference, and `snapshotPrev()` copies every
  register before each non-Flag micro-op. Leave until a real configuration is measurably slow.

## Open questions (design, not bugs)
- `CPU.copy()` carries over `onStepComplete`. Harmless if the callback reads whichever CPU the UI currently
  holds, wrong if it captures a specific CPU. The web UI doesn't use the callback (it renders after its own
  `step()` calls), so this no longer blocks the UI; still open for other callers.

## config/
- `config/8085/` is stale: uses `NOP`, `LoadRegFromMem`, `StoreRegToMem` which don't exist, and a
  `control_unit_size` key nothing reads. Ignored for now.
