# Testing (rough notes)

> Dump of current state; to be reworked.

- `make test` runs every `src/test/java/**/*Test.java` main class (Gradle `runTest` task).
- Individual: `./gradlew runXTest` (Buffer, Memory, Registers, Yaml, MicroOp, ControlUnit, CPU, CPUGUI, Flag, Loader).
- Helper: `sim.Check` — `check(name, cond)`, `throwsOn(runnable)`, `errorOf(runnable)`, `buf(int...)`, `finish(suite)`.
- `CPUGUITest` launches the JavaFX UI with a sample program (manual test).
- `BufferTest`, `YamlTest` only print (no assertions yet).

| Test | Covers |
|---|---|
| `MicroOpTest` | Inc/Dec carry+borrow both endiannesses, wrap, multi-byte PC fetch, multi-byte memory cell fetch, And/Or/Xor (direct + YAML) |
| `ControlUnitTest` | FETCH/EXECUTE state, pause vs halt, sticky halt, fault halts without re-running, no-microcode message |
| `RegistersTest` | copy semantics, clearReg to declared size, IR growth, copy keeps declared size |
| `MemoryTest` | multi-byte cells, address-width error message |
| `FlagTest` | parser semantics + errors, validation, bit indexing, multi-byte flag vs arithmetic, full CPU run with Z/C flags, copy |
| `LoaderTest` | register/microcode YAML error cases with contextual messages, byte range checks |
| `CPUTest` | end-to-end INC/DEC program from YAML, asserts final A |
