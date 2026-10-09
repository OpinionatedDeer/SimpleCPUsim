# Testing (rough notes)

> Dump of current state; to be reworked.

- `make test` runs every `src/test/java/**/*Test.java` main class except `CPUGUITest` (Gradle `runTest` task).
  A failing suite doesn't stop the run; the failing classes are listed at the end and the build fails.
- Individual: `./gradlew runXTest` (Buffer, Memory, Registers, Yaml, YamlUtil, MicroOp, ControlUnit, CPU, CPUGUI,
  Flag, Loader, E2E).
- Helper: `sim.Check` — `check(name, cond)`, `knownBug(name, cond)`, `throwsOn(runnable)`, `errorOf(runnable)`,
  `thrown(runnable)` (any `Throwable`, for escaping `Error`s), `buf(int...)`, `finish(suite)`.
- `knownBug` is a strict expected failure: `cond` is the correct behaviour of a confirmed bug (ids `[B1]`..`[B18]`
  in `known-issues.md`). `XFAIL` while the bug exists; `XPASS` fails the suite once it's fixed, so the line gets
  turned into a `check`. Conditions accept any reasonable fix (e.g. "load throws OR value is decimal").
- Randomized tests use fixed seeds. Every suite runs in about a second.
- `CPUGUITest` launches the JavaFX UI with a sample program (manual test). `YamlTest` only prints (library smoke test).

| Test | Covers |
|---|---|
| `BufferTest` | bounds in both endiannesses with no side effects, getBit/setBit vs a BigInteger reference, copy/no-aliasing, hex/bin strings, equals/hashCode |
| `YamlUtilTest` | parseByte accepted forms and errors with context, requireString/requireInt |
| `MemoryTest` | multi-byte cells, address width, copies in/out, overwrite, copy independence, random writes vs a reference map |
| `RegistersTest` | copy semantics, clearReg to declared size, IR growth, transfer bounds and overlap (vs System.arraycopy) |
| `MicroOpTest` | exhaustive 16-bit Inc/Dec both endiannesses, 3-4 byte carry chains, PC wrap, And/Or/Xor vs BigInteger, self-aliasing, multi-byte fetch |
| `ControlUnitTest` | FETCH/EXECUTE/HALT, every fault path halts, no partial fetch, End mid-list, lookup at list start, prefix chains, pause/resume, prev snapshot timing |
| `CPUTest` | YAML INC/DEC program end state, run()/step()/stop()/start(), onStepComplete, copy() independence and undo replay |
| `FlagTest` | parser semantics/errors/columns, ~4000 random expressions vs a left-to-right reference, prev semantics, validation, endianness, full CPU run, copy |
| `LoaderTest` | register/microcode/flag YAML error cases with context, byte range checks, op dispatch, YAML 1.1 and duplicate-key pitfalls |
| `E2ETest` | 16-bit ISA from YAML (3-byte opcodes, Z/C/S/P flags) BIG and LITTLE, 1- and 2-byte cells, crossing 00FF->0100, random programs vs a reference interpreter, undo replay |
