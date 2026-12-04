# Known issues / TODO (rough notes)

> Dump of current state; to be reworked.

## UI — removed pending a rewrite
The JavaFX `CpuSimulatorUI` (and `CPUGUITest`) were removed; they are in git history. Notes for the rewrite:
- The old memory list sorted by formatted string (DEC put `10` before `9`; LITTLE multi-byte addresses sorted by raw bytes).
- Show values in numeric order per endianness (old HEX/BIN showed raw storage order), and show flags.
- `Registers.getRegisterNames()` is in declaration order (a read-only snapshot); `Memory.getMemoryMap()` is a
  read-only copy and unordered, so sort addresses numerically for display.
- Threading (decided 2026-12-04): the UI calls `step()` itself, from a step button or a timer, on the UI
  thread. The simulator stays single-threaded and not thread-safe; don't call `run()` from the UI thread.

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
  holds, wrong if it captures a specific CPU. Decide with the UI.

## config/
- `config/8085/` is stale: uses `NOP`, `LoadRegFromMem`, `StoreRegToMem` which don't exist, and a
  `control_unit_size` key nothing reads. Ignored for now.
