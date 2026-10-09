# Known issues / TODO (rough notes)

> Dump of current state; to be reworked.

## GUI (`CpuSimulatorUI`) — deferred until UI rework
- Memory list is sorted by formatted string: DEC mode sorts `10` before `9`; multi-byte LITTLE addresses sort by raw bytes.
- HEX/BIN show raw storage byte order (DEC respects endianness).
- Halt is now sticky: after `End`, Play/Step do nothing until Reset. The step-forward guard
  (`HALT && !history.isEmpty()`) predates this and may be redundant.
- `./gradlew run` without an injected CPU loads `registers.yaml` / `microcode.yaml` from the working dir;
  none exist at repo root, so it prints a load error and shows an empty machine. Use `CPUGUITest` for a demo.
- No flag display in the UI.
- `Registers.getRegisterNames()` is a HashMap key set, so register display order is arbitrary.

## Backend
- Memory addresses match by exact bytes: `[05]` != `[05 00]`. Deliberate for now (address width = PC width);
  error message reports address and width. Could normalise numerically if needed (Memory would need endianness).
- `Registers.transfer` mutates the stored buffer in place and has no endianness notion (byte copy).
- No arithmetic beyond +/-1 (no ADD/SUB between registers), no memory store/load micro-ops, no jumps/branches,
  no conditional micro-ops on flags yet.
- `CPU.run()` loops until halt with no step limit.

## Confirmed bugs (tested with `knownBug("[Bn] ...")`)
Found by an audit on 2026-10-09; each is reproduced by an `XFAIL` line in the test suites.
- B1: `ControlUnit.step` reads the IR outside its try/catch: with no `IR` register it throws but doesn't halt
  (`CPU.step()` also hardcodes the name `"IR"`).
- B2: only `Exception` is caught in `ControlUnit.step`; a `java.lang.Error` (e.g. `StackOverflowError` from a very
  long flag expression) doesn't halt, and the next step skips the failed op.
- B3: after an external `cpu.halt()`, `CPU.step()` returns early, so the CU never reports `HALT`.
- B4: before the first non-Flag op, `getPrevRegisters()` is the live register set, so Flag ops see their own writes via `prev`.
- B5: `FetchNext` with `pc == ir` grows PC before the size-checked write faults.
- B6: And/Or/Xor size-mismatch fault doesn't name the registers.
- B7: `Memory.write` accepts a 0-byte cell; `FetchNext` on it silently advances PC.
- B8: `Registers.transfer` smears on forward overlap within one register; `length` overflow passes the bounds check.
- B9: YAML 1.1 ints: unquoted `010` loads as octal 8 (init, size, opcode keys, flag bit); docs say decimal or `0x`.
- B10: duplicate opcodes (`0x01` and `[0x01]`, `1` and `0x01`, a repeated key or `microcode:` section) load silently, last wins.
- B11: negative register size error doesn't name the register.
- B12: `size: 2147483647` escapes RegisterLoader as a raw `OutOfMemoryError`.
- B13: a top-level YAML list/scalar gives a raw `ClassCastException` message (all three loaders).
- B14: FlagLoader entry errors have no index; a non-string target `reg` is reported as missing.
- B15: microcode error context prints opcodes in decimal (`[128, 80]` for `[0x80, 0x50]`).
- B16: a missing file's error is just the path (all three loaders).
- B17: flag bit index beyond int range gives a raw `NumberFormatException` message (no column).
- B18: deeply nested / very long flag expressions throw `StackOverflowError` out of the parser and FlagLoader.

Not tested (minor): loader error prefixes are "Register loading failed" / "Flag loading failed", not the
"X load failed" form AGENTS.md describes; bit counts overflow `int` for registers of 256 MiB or more.

## config/
- `config/8085/` is stale: uses `NOP`, `LoadRegFromMem`, `StoreRegToMem` which don't exist, and a
  `control_unit_size` key nothing reads. Ignored for now.
