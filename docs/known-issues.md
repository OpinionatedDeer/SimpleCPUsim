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

## config/
- `config/8085/` is stale: uses `NOP`, `LoadRegFromMem`, `StoreRegToMem` which don't exist, and a
  `control_unit_size` key nothing reads. Ignored for now.
