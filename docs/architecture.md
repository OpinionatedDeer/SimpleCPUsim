# Architecture (rough notes)

> Dump of current state; to be reworked.

## Classes (all in `sim`)
| Class | Role |
|---|---|
| `Buffer` | Byte array value type. `equals`/`hashCode` by content (used as map keys for memory addresses and opcodes). Bit access via `getBit/setBit(bit, Endianness)`. |
| `Registers` | Name -> `Buffer`, in declaration order. Tracks declared size per register. `read` returns copies. `appendToReg` grows (used for IR). |
| `Memory` | `Map<Buffer, Buffer>`: address bytes -> cell bytes. Sparse; reading an unwritten address throws. |
| `MicroOp` (+ subclasses in `MicroOp.java`) | One atomic action: `FetchNext`, `ClearIR`, `IncReg`, `DecReg`, `AndReg`, `OrReg`, `XorReg`, `FlagOp`, `End`. Shared helper `addOne` for endian-aware +/-1. |
| `CpuFault` | Thrown by `ControlUnit.step` after halting; kind `DECODE` (IR unreadable / no microcode) or `EXECUTE` (a micro-op threw). |
| `ControlUnit` | Maps IR contents -> micro-op list. `step()` runs exactly one micro-op. Tracks position in the current list and `CUState` (FETCH / EXECUTE / HALT). |
| `CPU` | Holds `reg`, `memory`, `cu`, `flags`, endianness, running/halted, iteration count, prev-register snapshot. `copy()` for undo. |
| `Flags`, `FlagDefinition`, `FlagExpr*`, `FlagExprParser` | Flag definitions and the expression parser/evaluator (all in `Flags.java`). |
| `RegisterLoader`, `MicroCodeLoader`, `FlagLoader`, `MemoryLoader` | YAML (a path, or text via `loadText`) -> a new object per call (nothing partly filled on failure). `YamlUtil` holds shared parsing helpers. |
| `MachineLoader` | One document (`cpu`, `registers`, `flags`, `microcode`, `memory`) -> a ready `CPU`; cross-section checks (IR declared, address width = PC width). |
| `WebSession`, `Json` | The web UI's session: load / step / stepList / undo (CPU copies, capped) / reset, and the whole visible state as JSON. Plain Java, tested on the JVM. |

## Execution model
1. IR starts empty. Microcode for `[]` (empty IR) is typically `FetchNext`, which appends memory[PC] to IR and increments PC.
2. Each `ControlUnit.step` looks up the micro-op list for the current IR bytes (only when starting a new list),
   then runs the next micro-op.
3. Multi-byte opcodes are built by registering microcode for each prefix: e.g. `[]` -> fetch, `[0x80]` -> fetch,
   `[0x80, 0x50]` -> the real instruction, which ends with `ClearIR`.
4. Missing instruction register or no microcode for the current IR -> `CpuFault` DECODE; any exception in a
   micro-op -> `CpuFault` EXECUTE (an `Error` is rethrown as is). Either way the CPU halts first.
   The instruction register is `IR` unless set with `CPU.setInstructionRegister`.
5. `End` halts. Faults halt. Halt is permanent until a fresh CPU/copy is used.

## History / prev
- `ControlUnit.step` calls `cpu.snapshotPrev()` before every non-Flag micro-op, and before the very first
  micro-op even if it is a Flag op (so prev never aliases the live registers).
- `prev.REG.BIT` in flag expressions reads that snapshot.
- Before the first step, prev == current.

## Endianness
- Set per CPU (`Endianness.LITTLE` / `BIG`).
- BIG: byte index `size-1` is least significant. LITTLE: byte 0 is least significant.
- Used by: `MicroOp.addOne`, `Buffer.getBit/setBit`, flag bit numbering.
- Not used by: bitwise ops (byte-wise), memory address matching (raw bytes), YAML init (raw bytes).

## Web UI (`web/`)
- `web/` is a Gradle subproject. TeaVM compiles `sim.WebMain` (in `web/src/main/java`) plus the core and SnakeYAML
  to an ES module, `web/build/generated/teavm/js/sim.js`. `WebMain`'s `@JSExport` methods delegate to one
  `WebSession`; structured results are JSON strings, so the page needs no Java objects.
- `web/site/` is the static page (`index.html`, `style.css`, `app.js`; no build step). `./gradlew :web:site`
  copies it, `sim.js` and `examples/` into `web/build/site`, which the Pages workflow publishes.
- The page calls `step(n)` from buttons and a `requestAnimationFrame` timer; it never calls `CPU.run()`.
- TeaVM supports a subset of the JDK and renames classes: avoid reflection and `getClass().getSimpleName()`
  in code the web build reaches. HashMap iteration order may differ from the JVM, so anything shown in order
  is sorted or insertion-ordered (`make parity` catches differences).
