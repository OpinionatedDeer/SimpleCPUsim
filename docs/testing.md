# Testing (rough notes)

> Dump of current state; to be reworked.

- `make test` runs every `src/test/java/**/*Test.java` main class (Gradle `runTest` task).
  A failing suite doesn't stop the run; the failing classes are listed at the end and the build fails.
- Individual: `./gradlew runXTest` (Buffer, Memory, Registers, Yaml, YamlUtil, MicroOp, ControlUnit, CPU, Flag,
  Loader, E2E, MachineLoader, Example, WebSession).
- `make parity` (`./gradlew :web:parity`, needs `node`): runs the exported web API on the JVM (`web/src/test/java/sim/WebTrace`)
  and from the TeaVM build in Node (`web/parity.mjs`) over every example and truncated copies of them (load errors),
  and fails on the first differing line of the state trace. The Pages workflow runs it before deploying.
- Helper: `sim.Check` — `check(name, cond)`, `knownBug(name, cond)`, `throwsOn(runnable)`, `errorOf(runnable)`,
  `thrown(runnable)` (any `Throwable`, for escaping `Error`s), `buf(int...)`, `finish(suite)`.
- `knownBug` is a strict expected failure: `cond` is the correct behaviour of a confirmed bug (id `[Bn]`,
  listed in `known-issues.md`). `XFAIL` while the bug exists; `XPASS` fails the suite once it's fixed, so the line
  gets turned into a `check`. Conditions accept any reasonable fix. B1-B18 are fixed; none are open.
- Randomized tests use fixed seeds. Every suite runs in a few seconds at most.
- `YamlTest` only prints (library smoke test).

| Test | Covers |
|---|---|
| `BufferTest` | bounds in both endiannesses with no side effects, getBit/setBit vs a BigInteger reference, copy/no-aliasing, hex/bin strings, equals/hashCode |
| `YamlUtilTest` | parseByte accepted forms and errors with context, requireString/requireInt, loadSection (decimal/0x-only ints, duplicate keys, missing file, non-map top level) |
| `MemoryTest` | multi-byte cells, address width, copies in/out, overwrite, copy independence, random writes vs a reference map |
| `RegistersTest` | copy semantics, clearReg to declared size, IR growth, transfer bounds and overlap (vs System.arraycopy) |
| `MicroOpTest` | exhaustive 16-bit Inc/Dec both endiannesses, 3-4 byte carry chains, PC wrap, And/Or/Xor vs BigInteger, self-aliasing, multi-byte fetch |
| `ControlUnitTest` | FETCH/EXECUTE/HALT, every fault path halts, no partial fetch, End mid-list, lookup at list start, prefix chains, pause/resume, prev snapshot timing |
| `CPUTest` | YAML INC/DEC program end state, run()/step()/stop()/start(), onStepComplete, copy() independence and undo replay |
| `FlagTest` | parser semantics/errors/columns, ~4000 random expressions vs a left-to-right reference, prev semantics, validation, endianness, full CPU run, copy |
| `LoaderTest` | register/microcode/flag YAML error cases with context, byte range checks, op dispatch, YAML 1.1 and duplicate-key pitfalls |
| `MachineLoaderTest` | `memory` blocks (consecutive endian-aware addresses, wrap, overlap, errors), whole-machine load: `cpu` section, defaults, optional sections, IR and address-width checks, error prefixes |
| `ExampleTest` | every `config/tutorial/*.yaml` runs to its documented final state; `index.json` lists them all |
| `DataOpTest` | Store/Load/Copy/Set/Append/Add/Sub/Shl/Shr, their loader checks, hidden registers and bit names, `cpu.spaces`/`cpu.pc`, stepInstruction and instrAt |
| `AssemblerTest` | the rule-driven assembler: classes, alternatives with tails and prefixes, number forms, directives, label passes and short/long relaxation, errors, assembling into a session |
| `Ref8085Test` | the 8085 reference emulator alone, on worked examples from Intel's manual |
| `Diff8085Test` | `config/8085/machine.yaml` vs the reference: every opcode from random states, long random streams, assembler encodings |
| `ProgramTest` | every program in `config/index.json` assembles, halts and meets its `;!` expectations |
| `WebSessionTest` | web session: load errors with YAML line, step/stepList/undo/reset, faults and undoing them, history cap, state JSON, memory order |
| `E2ETest` | 16-bit ISA from YAML (3-byte opcodes, Z/C/S/P flags) BIG and LITTLE, 1- and 2-byte cells, crossing 00FF->0100, random programs vs a reference interpreter, undo replay |
