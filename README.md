This is My coolest work in progress project.

# It is an highly configurable *Microcoded CPU Simulator*.

The simulator supports user-defined instruction sets (custom ISA).

---
# Overview/Capabilities :

-Arbitrary-sized address space; memory cell width is defined by the CPU (one or more bytes per address)

-Arbitrary memory size (in bytes)

-Custom register definitions (name + size in bytes)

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

#Images

<img width="274" height="540" alt="image" src="https://github.com/user-attachments/assets/9bdae66b-d4d3-4d87-8711-a7c87c1e75e3" />

<img width="268" height="248" alt="image" src="https://github.com/user-attachments/assets/5a241c34-119d-4dee-831a-a9c7be204dd4" />

<img width="214" height="133" alt="image" src="https://github.com/user-attachments/assets/21be0637-d148-4860-8767-8957ecdd5bd1" />

NOTE: The image for GUI was done as example for college evaluation and it is not final or compatible at the moment.
<img width="741" height="360" alt="image" src="https://github.com/user-attachments/assets/fbc273e5-a17b-4b24-8e54-783a5974bf83" />


---
TODO/WIP

- [X] Implement flags definition

- [X] Implement flags

- ~~[] Implement a working GUI~~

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

- Operands: `REG.BIT` (current value), `prev.REG.BIT` (previous value), constants `0` / `1`
- Operators: `!` (prefix NOT), `&`, `|`, and parentheses for grouping. Whitespace is optional.
- `&` and `|` are evaluated **strictly left to right with no precedence**: `1 | 0 & 0` is `0`.
- Bit 0 is the least significant bit. Which byte holds it follows the CPU endianness
  (`BIG`: last byte, `LITTLE`: first byte).
- Operands are read-only; only the target bit changes.
- Several definitions may target the same bit (e.g. separate Z rules for INC and DEC).

`prev` is the register state before the most recent **non-flag** micro-op. `Flag` micro-ops do not
advance it, so a flag placed after `IncReg` can compare against the value before the increment.

Registers must be loaded before flags (`FlagLoader.load(path, flags, registers)`), which validates
every register and bit index. Pass the same `Flags` to `MicroCodeLoader.load(path, cu, flags)` to catch
undefined flag names at load time. The UI loads `flags.yaml` if it exists.

Endianness applies consistently: `IncReg`, `DecReg`, the PC increment in `FetchNext`, flag bit
numbering and the UI's DEC display all treat the last byte (`BIG`) or first byte (`LITTLE`) as least
significant. Register `init` values and memory addresses are written in storage order.

# Micro-ops

| type | fields | effect |
|---|---|---|
| `FetchNext` | `pc`, `ir` | append the whole cell memory[pc] to IR, pc += 1 |
| `ClearIR` | `ir` | reset to declared size, zeroed (an IR declared `size: 0` becomes empty) |
| `IncReg` / `DecReg` | `reg` | unsigned +1 / -1 with wrap-around |
| `AndReg` / `OrReg` / `XorReg` | `r1`, `r2` | `r1 = r1 op r2` (same size required) |
| `Flag` | `name` | evaluate a flag definition |
| `End` | | halt the CPU |

Execution notes:

- `End` and hardware faults (bad register, missing memory, no microcode for IR) **halt** the CPU
  permanently; `start()` will not resume it. Pausing (`stop()`) is separate and resumable.
- The control unit reports `FETCH` while running a `FetchNext` micro-op, `EXECUTE` for other
  micro-ops, and `HALT` once halted.
- Memory addresses match by exact bytes, so the address width must equal the PC width
  (`[05]` and `[05 00]` are different addresses).
- Byte values in YAML must be 0..255 (decimal or `0x` hex); out-of-range values are rejected.


