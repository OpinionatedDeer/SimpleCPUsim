# AGENTS.md

Guidance for AI coding agents working in this repo. Longer notes live in `docs/` (rough, to be reworked).

## Project
Configurable microcoded CPU simulator in Java 21 (Gradle, SnakeYAML, JavaFX UI).
A CPU is defined entirely by YAML: registers, microcode (opcode -> micro-op list), and flags.
Single package `sim` under `src/main/java/sim/`.

## Commands
- Build: `./gradlew build` (or `make`)
- All tests: `make test` (runs every `*Test.java` main class except `CPUGUITest` via the `runTest` task;
  keeps going after a failing suite and lists the failing ones at the end)
- One test: `./gradlew runFlagTest` / `make runFlagTest` (each test has a `runXTest` task)
- UI: `./gradlew run` — loads `registers.yaml`, `flags.yaml` (optional), `microcode.yaml` from the working dir
- `CPUGUITest` opens a JavaFX window; it is excluded from `make test` (run it with `runCPUGUITest`).

## Tests
- No JUnit. Each test is a class with `main`, using `sim.Check` (`check`, `knownBug`, `throwsOn`, `errorOf`,
  `thrown`, `buf`, `finish`). `finish` exits non-zero on failure. Print `PASS`/`FAIL` lines.
- Confirmed, unfixed bugs use `knownBug("[Bn] ...", correctBehaviour)`: prints `XFAIL` while the bug exists,
  `XPASS` (a failure) once fixed — then change it to `check`. Bug ids are in `docs/known-issues.md`.
- New test class: add a `runXTest` task in `build.gradle` and a target in `Makefile`.
- YAML fixtures: `src/test/resources/<TestName>/`. Loader error cases use temp files (`LoaderTest`).
- Test paths are relative to the repo root.

## Code conventions
- Micro-ops: package-private classes in `MicroOp.java`; register new types in the `switch` in
  `MicroCodeLoader.parseOp` and document them in the README micro-op table.
- YAML parsing: use `YamlUtil` (`parseByte`, `requireString`, `requireInt`) and include context
  (which register / instruction / micro-op) in error messages. Open files with try-with-resources.
- `Registers.read` returns a copy; modify the copy and `write` it back.
- Throw `RuntimeException` with a descriptive message; loaders wrap errors as "X load failed: ...".

## Semantics that are easy to break
- **Endianness** is a CPU setting. `MicroOp.addOne` (Inc/Dec/PC increment), `Buffer.getBit/setBit`,
  and the UI DEC display all use it. BIG: last byte is LSB. LITTLE: first byte is LSB.
  Register `init` and memory addresses are raw storage order.
- **Flags**: expressions evaluate strictly left to right (`1 | 0 & 0` == 0). `prev.REG.BIT` reads the
  snapshot taken before the most recent *non-Flag* micro-op (`ControlUnit.step`). Flag ops must not
  snapshot, or carry detection breaks.
- **Halt** is sticky (`End`, faults -> `cpu.halt()`); `start()` won't resume. `stop()` is a resumable pause.
- **Registers** remember their declared size; `clearReg` resets to it. IR is declared `size: 0` and grows
  via `appendToReg` during fetch.
- **Memory** cells may be multi-byte (CPU-defined); `FetchNext` appends the whole cell. Addresses match by
  exact bytes, so address width must equal PC width.
- `CPU.copy()` is used for UI undo history: it must deep-copy registers, memory, CU position, prev
  snapshot, and halted state (flag definitions are shared, immutable).

## Out of scope for now
- `config/` (8085 example) is stale and uses micro-ops that don't exist. Don't fix unless asked.
- GUI (`CpuSimulatorUI`) is due for a rewrite; avoid UI changes beyond what backend changes require.
  Known GUI issues are listed in `docs/known-issues.md`.
