This is My coolest work in progress project.

# It is an highly configurable *Microcoded CPU Simulator*.

The simulator supports user-defined instruction sets (custom ISA).

---
# Overview/Capabilities :

-Arbitrary-sized address space; memory cell width is defined by the CPU (one or more bytes per address)

-Arbitrary memory size (in bytes)

-Custom register definitions (name + size in bytes, up to 1 MiB each)

-Configurable endianness (Little / Big endian)

-Hex-based opcode system mapped to user-defined microcode sequences

-Support for both CISC-style and RISC-style instruction design (user-defined)

-Fully microcoded execution model

---
# Design

It does not implement any fix cpu. Instead, it provides a deterministic execution using user defined cpu.

- Instruction behavior is defined entirely by microcode
- CPU architecture is fully user-defined
---
# Web UI

Try it in the browser: https://opinionateddeer.github.io/SimpleCPUsim/

The page works in two steps: choose a **machine** (the Intel 8085, a tutorial machine, or your own .yaml), then a
**program** for it (an example, a blank page, or your own .asm). It opens on the 8085. Assemble, then step through
it one instruction or one micro-op at a time: the front panel shows the programmer's registers and, a row
below, the internal ones the microcode uses (W, Z, TMP, MAR, ...); the listing marks the instruction running;
memory is grouped into its address spaces (memory and I/O ports); undo and reset work at micro-op level.
The 8085 itself is only YAML (`config/8085/machine.yaml`: registers, flag formulas, microcode for all 246
documented opcodes, assembler rules), checked against an independent emulator. So is the 8086
(`config/8086/machine.yaml`: every documented instruction, segments, REP strings, MUL/DIV loops, interrupts;
see `docs/cpu/8086.md`). The tutorial machines in
`config/tutorial/` are small made-up CPUs. The simulator is this Java code compiled to JavaScript with
TeaVM, so it behaves exactly like the Java version (`make parity` checks that).

Run it locally: `make serve`, then open http://127.0.0.1:8000.

A machine is one YAML document (`cpu`, `registers`, `flags`, `microcode`, `memory`, `assembler`); see
`config/`, `docs/yaml-format.md`, `docs/cpu/8085.md` and `docs/cpu/8086.md`. The examples are listed in `config/index.json`.

---

#Images

<img width="274" height="540" alt="image" src="https://github.com/user-attachments/assets/9bdae66b-d4d3-4d87-8711-a7c87c1e75e3" />

<img width="268" height="248" alt="image" src="https://github.com/user-attachments/assets/5a241c34-119d-4dee-831a-a9c7be204dd4" />

<img width="214" height="133" alt="image" src="https://github.com/user-attachments/assets/21be0637-d148-4860-8767-8957ecdd5bd1" />

NOTE: The image for GUI was done as example for college evaluation. That JavaFX GUI has been replaced by the web UI above.
<img width="741" height="360" alt="image" src="https://github.com/user-attachments/assets/fbc273e5-a17b-4b24-8e54-783a5974bf83" />


---
TODO/WIP

- [X] Implement flags definition

- [X] Implement flags

- ~~[] Implement a working GUI~~

- [X] Web UI (runs in the browser, hosted on GitHub Pages)

- [X] Make it useable on other computers with minimal setup

---
# Flags

Flags are user-defined boolean expressions over register bits. Each definition writes its result
to one bit of a register, and is evaluated only when microcode asks for it.

```yaml
# flags.yaml
flags:
  - name: Z_inc
    expr: "!(A.0 | A.1 | A.2 | A.3 | A.4 | A.5 | A.6 | A.7)"
    target: { reg: F, bit: 6 }
  - name: C_inc
    expr: "prev.A.7 & !A.7"
    target: { reg: F, bit: 0 }
```

```yaml
# microcode.yaml
  [0x80, 0x50]:
    - type: IncReg
      reg: A
    - type: Flag
      name: Z_inc
    - type: Flag
      name: C_inc
```

Expression rules:

- `expr` must be a YAML string. Quote it, constants included (`expr: "1"`); an unquoted expression
  starting with `!` is read by YAML as a tag and rejected with a hint to quote it.
- Operands: `REG.BIT` (current value), `prev.REG.BIT` (previous value), constants `0` / `1`
- Operators: `!` (prefix NOT), `&`, `|`, and parentheses for grouping. Whitespace is optional.
  Parentheses nest at most 256 levels deep; chains of `&`/`|` and runs of `!` can be any length.
- `&` and `|` are evaluated **strictly left to right with no precedence**: `1 | 0 & 0` is `0`.
- Bit 0 is the least significant bit. Which byte holds it follows the CPU endianness
  (`BIG`: last byte, `LITTLE`: first byte).
- Operands are read-only; only the target bit changes.
- Several definitions may target the same bit (e.g. separate Z rules for INC and DEC).

`prev` is the register state before the most recent **non-flag** micro-op. `Flag` micro-ops do not
advance it, so a flag placed after `IncReg` can compare against the value before the increment.
(The very first micro-op a CPU runs always takes a snapshot, even a `Flag`, so `prev` is never the live state.)

Each loader returns a new object, and a failed load throws without returning anything:

```java
Registers regs = RegisterLoader.load("registers.yaml");
Flags flags = FlagLoader.load("flags.yaml", regs);            // checks every register and bit index
ControlUnit cu = MicroCodeLoader.load("microcode.yaml", flags, regs);
CPU cpu = new CPU(memory, regs, cu, flags, Endianness.BIG);
```

Or load a whole machine from one document: `CPU cpu = MachineLoader.load("machine.yaml");`
(see `config/tutorial/`).

Registers must be loaded first. `FlagLoader` validates every register and bit index against the register's
declared size. `MicroCodeLoader` rejects undefined flag names and unknown register names; pass `null` for
`flags` or `registers` to skip that check (`MicroCodeLoader.load(path)` skips both). One file may hold
all three sections.
Digits in expressions are ASCII `0`-`9` only.

Endianness applies consistently: `IncReg`, `DecReg`, the PC increment in `FetchNext`, and flag bit
numbering all treat the last byte (`BIG`) or first byte (`LITTLE`) as least
significant. Register `init` values and memory addresses are written in storage order.

# Micro-ops

| type | fields | effect |
|---|---|---|
| `FetchNext` | `pc`, `ir` | append the whole cell memory[pc] to IR, pc += 1 (`pc` and `ir` must differ) |
| `ClearIR` | `ir` | reset to declared size, zeroed (an IR declared `size: 0` becomes empty) |
| `IncReg` / `DecReg` | `reg` | unsigned +1 / -1 with wrap-around |
| `AndReg` / `OrReg` / `XorReg` | `r1`, `r2` | `r1 = r1 op r2` (same size required) |
| `Flag` | `name` | evaluate a flag definition |
| `End` | | halt the CPU |
| `Store` | `addr`, `src` | memory[addr] = src (the cell is src's bytes) |
| `Load` | `addr`, `dst` | dst = memory[addr]; the cell must be as wide as dst |
| `Copy` | `dst`, `src`, optional `dstAt`, `srcAt`, `bytes` | copy bytes in storage order; without offsets the sizes must match. With offsets, `bytes` (default: the rest of src) bytes go from src[srcAt] to dst[dstAt], e.g. H and L into a 2-byte address register |
| `Set` | `reg`, `value` | reg = a constant (a byte or a list of bytes, length = declared size; a `size: 0` register such as IR takes any length) |
| `Append` | `reg`, `src` | append src's bytes to reg, e.g. `Set IR` then `Append IR` to dispatch on a value |
| `Add` / `Sub` | `r1`, `r2`, optional `cin` | r1 = r1 + r2 (+ cin) / r1 - r2 (- cin), unsigned, wrapping, same sizes; `cin` is a bit, `F.0` |
| `Shl` / `Shr` | `reg` | shift by one bit, shifting in 0 |

Execution notes:

- `End` and faults **halt** the CPU permanently; `start()` will not resume it. Faults are thrown as
  `CpuFault`, whose `getKind()` is `DECODE` (missing instruction register, no microcode for IR:
  `CPU decode fault: ...`) or `EXECUTE` (bad register, missing memory, or any exception in a micro-op:
  `CPU execution fault: ...`). `getDetail()` is the message without that prefix. A Java `Error` also
  halts and is rethrown as is.
- `step()` runs one micro-op and needs no `start()`; only a halt stops it. `run()` steps until halt or
  `stop()` (e.g. called from `onStepComplete`), and can be called again to resume.
- The instruction register is `IR` unless set with `cpu.setInstructionRegister("NAME")` (kept by `copy()`).
- The control unit reports `FETCH` while running a `FetchNext` micro-op, `EXECUTE` for other
  micro-ops, and `HALT` once halted (including right after an external `cpu.halt()`).
- A memory cell is one or more bytes; writing an empty cell is rejected.
- Memory addresses match by exact bytes, so the address width must equal the PC width
  (`[05]` and `[05 00]` are different addresses).
- YAML numbers are decimal (leading zeros stay decimal: `010` is ten) or `0x` hex. YAML 1.1 forms such as
  `0b101`, `1_000` and `1:30` are rejected. Byte values must be 0..255; register sizes 0..1048576.
- Duplicate YAML keys are load errors, including two opcode keys for the same bytes (`1` and `[0x01]`).
- Unknown keys inside an entry are load errors, with a hint for typos: `unknown key 'inti' (did you mean 'init'?)`.

## How this was built
- I designed and built the simulator's core (buffers, memory, registers, the microcoded control unit and
  YAML loading) in my 3rd semester; its execution model worked by
  [commit c76058b](https://github.com/OpinionatedDeer/SimpleCPUsim/tree/c76058beca96d850191a1c2a40c9430be34eae54).
  Later AI-assisted work fixed some bugs in it (endianness of INC/DEC and the PC increment, register clearing,
  halt after a fault, edge cases B1–B24) and added tooling and tests.
- The first (JavaFX) GUI was added by [Utkarsh Pant](https://github.com/Utkarsh-Pant) to display in college ; it was later removed as major changes were made to the logic.
- I designed the flag system; AI (Claude) implemented and tested it, then audited the code for bugs.
- Then , under my direction: the web UI, a few generic micro-ops (Store, Load, Copy, Set, Append, Add, Sub,
  Shl, Shr), hidden registers and address spaces, a table-driven assembler, and the Intel 8085 and 8086 written
  as YAML (generated by scripts), checked against independent reference emulators. 
- Now for me this project is complete there are lot of things that can be added but I will pause development on it for now.
