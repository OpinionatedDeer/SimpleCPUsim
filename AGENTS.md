# AGENTS.md

Guidance for AI coding agents working in this repo. Longer notes live in `docs/` (rough, to be reworked).

## Project
Configurable microcoded CPU simulator in Java 21 (Gradle, SnakeYAML), with a web UI.
A CPU is defined entirely by YAML: registers, microcode (opcode -> micro-op list), flags and memory,
usually as one machine document (`MachineLoader`; examples in `config/`).
Single package `sim` under `src/main/java/sim/`. The web UI is the `web/` subproject: TeaVM compiles the
core to JS, `web/site/` is a static page, deployed to GitHub Pages by `.github/workflows/pages.yml`.

## Commands
- Build: `./gradlew build` (or `make`)
- All tests: `make test` (runs every `*Test.java` main class via the `runTest` task;
  keeps going after a failing suite and lists the failing ones at the end)
- One test: `./gradlew runFlagTest` / `make runFlagTest` (each test has a `runXTest` task)
- Web: `make site` (build into `web/build/site`), `make serve` (build and serve on http://127.0.0.1:8000),
  `make parity` (JVM vs TeaVM trace diff; needs `node`)
- Generated CPUs: `make gen` rewrites `config/<cpu>/machine.yaml` from `tools/gen/gen<cpu>.py` (Python 3,
  stdlib only); `make checkGenerated` fails if the committed YAML is stale. Never hand-edit a generated file.

## Tests
- No JUnit. Each test is a class with `main`, using `sim.Check` (`check`, `knownBug`, `throwsOn`, `errorOf`,
  `thrown`, `buf`, `finish`). `finish` exits non-zero on failure. Print `PASS`/`FAIL` lines.
- Confirmed, unfixed bugs use `knownBug("[Bn] ...", correctBehaviour)`: prints `XFAIL` while the bug exists,
  `XPASS` (a failure) once fixed — then change it to `check`. Bug ids are in `docs/known-issues.md`.
- New test class: add a `runXTest` task in `build.gradle` and a target in `Makefile`.
- YAML fixtures: `src/test/resources/<TestName>/`. Loader error cases use temp files (`LoaderTest`).
- Test paths are relative to the repo root.
- `config/index.json` is the UI's catalog: `machines`, each with `name`, `group`, `machine` (YAML) and optional `programs` (.asm).
  `ProgramTest` runs every program and checks its `;!` lines (`A=3DH`, `[2000H]=3CH`, `[02H]@1=05H`, `halted`);
  `config/tutorial/*.yaml` are also checked by `ExampleTest` (listed in `config/tutorial/index.json`).
  Change web-facing behaviour -> run `make parity`.
- Real CPUs: `sim.ref.*` in the test tree are independent reference emulators (the only CPU-specific Java);
  `Diff<cpu>Test` compares the YAML machine with them. Project rules where the manuals leave a choice are in
  `docs/cpu/<cpu>.md`, and both sides follow them.

## Code conventions
- Micro-ops: package-private classes in `MicroOp.java`; register new types in the `switch` in
  `MicroCodeLoader.buildOp` *and* their fields in `MicroCodeLoader.FIELDS` (a type missing from `FIELDS`
  is rejected as unknown), override `registers()` if the op names registers, and document them in the
  README micro-op table.
- YAML parsing: use `YamlUtil` (`parseByte`, `requireString`, `requireInt`, `rejectUnknownKeys`) and include
  context (which register / instruction / micro-op) in error messages. Every YAML entry rejects unknown
  keys. Open files with try-with-resources.
- `Registers.read` returns a copy; modify the copy and `write` it back.
- Throw `RuntimeException` with a descriptive message; loaders wrap errors as "X load failed: ...".
- Web: the page talks only to `WebMain`'s `@JSExport` methods, which delegate to `WebSession` (plain Java, JSON
  strings out; build JSON with `Json`). Code the web build reaches must avoid reflection and class names
  (`getClass().getSimpleName()`), since TeaVM renames classes; don't rely on HashMap order for display.
- Loaders return a new object (`RegisterLoader.load(path)`, `FlagLoader.load(path, regs)`,
  `MicroCodeLoader.load(path, flags, regs)`) and never fill a caller's object, so a failed load leaves nothing behind.

## Semantics that are easy to break
- **Endianness** is a CPU setting. `MicroOp.addOne` (Inc/Dec/PC increment) and `Buffer.getBit/setBit`
  use it. BIG: last byte is LSB. LITTLE: first byte is LSB.
  Register `init` and memory addresses are raw storage order.
- **Flags**: expressions evaluate strictly left to right (`1 | 0 & 0` == 0). `prev.REG.BIT` reads the
  snapshot taken before the most recent *non-Flag* micro-op (`ControlUnit.step`). Flag ops must not
  snapshot, or carry detection breaks — except the very first op ever run (`CPU.hasPrevSnapshot()`).
  Operator chains are flat and evaluated iteratively; parenthesis nesting is capped at 256.
- **Halt** is sticky (`End`, faults -> `cpu.halt()`, which also sets the CU to HALT); `start()` won't resume.
  Only halt blocks `step()`: it works without `start()` and after `stop()`. `start()`/`stop()` only control
  the `run()` loop (`isRunning()` = between them). Any Throwable in `ControlUnit.step` halts. Faults are thrown
  as `CpuFault` with a kind: DECODE ("CPU decode fault: ...", IR unreadable or no microcode for it) or EXECUTE
  ("CPU execution fault: ...", a micro-op threw; the original is the cause). Errors are rethrown unchanged.
- **Registers** remember their declared size; `clearReg` resets to it. IR is declared `size: 0` and grows
  via `appendToReg` during fetch. Sizes (declared or grown) are capped at `Registers.MAX_SIZE` (1 MiB).
  The instruction register name is set per CPU (`setInstructionRegister`, default `"IR"`).
- **Memory** cells may be multi-byte (CPU-defined) but not empty; `FetchNext` appends the whole cell.
  Addresses match by exact bytes, so address width must equal PC width.
- **Threading**: single-threaded, not thread-safe. The (future) UI calls `step()` from a button or timer on
  its own thread; `run()` has no step limit by design.
- `CPU.copy()` is meant for undo history: it must deep-copy registers, memory, CU position, prev
  snapshot, halted state and the instruction register name (flag definitions are shared, immutable).
- **YAML numbers** go through `YamlUtil.loadSection`: only decimal (`010` is ten) and `0x` hex are ints,
  duplicate keys are rejected. Load every file through it.

## Out of scope for now
- The old JavaFX UI (`CpuSimulatorUI`) is gone (git history); the web UI replaced it. UI notes and limits are
  in `docs/known-issues.md`.
