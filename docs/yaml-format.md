# YAML formats (rough notes)

> Dump of current state; to be reworked. Working examples: `src/test/resources/`.

Numbers: plain decimal (leading zeros stay decimal, `010` is ten) or `0x` hex; YAML 1.1 octal, `0b101`,
`1_000` and `1:30` are not numbers and get rejected. Byte values: 0..255 (a quoted `"0x1F"` also works for bytes;
a quoted size or bit does not). Duplicate keys anywhere, including a repeated section, are a load error.
Unknown keys inside an entry (register, flag, flag target, micro-op) are a load error too, with a hint for
likely typos (`unknown key 'inti' (did you mean 'init'?)`); other top-level sections are ignored, so one
file may hold `registers:`, `flags:` and `microcode:`.
Errors read `Register load failed: register A: ...`, `Flag load failed: flag Z (#2): ...`,
`Microcode load failed: instruction 8050H, micro-op #1 (IncReg): ...`.

## registers.yaml
```yaml
registers:
  - name: PC
    size: 1          # bytes, 0..1048576 (1 MiB); an unquoted integer
  - name: IR
    size: 0          # IR starts empty and grows during fetch
  - name: A
    size: 2
    init: [0x01, 0x00]   # optional, raw storage order, length must equal size
```

## flags.yaml (optional; load after registers)
```yaml
flags:
  - name: Z_inc
    expr: "!(A.0 | A.1 | A.2 | A.3 | A.4 | A.5 | A.6 | A.7)"
    target: { reg: F, bit: 6 }
```
- Operands: `REG.BIT`, `prev.REG.BIT`, `0`, `1`
- Operators: `!` prefix, `&`, `|`, parentheses. Left to right, no precedence.
  Parentheses nest at most 256 levels; chains and runs of `!` can be any length.
- Quote expressions: an unquoted value starting with `!` is a YAML tag.
- Grammar:
  ```
  expr    := unary (('&' | '|') unary)*
  unary   := '!' unary | '(' expr ')' | operand
  operand := '0' | '1' | REG '.' BIT | 'prev' '.' REG '.' BIT
  ```
- Validated at load: registers exist, bits in range, names unique.
- A register literally named `prev` still works (`prev.3` = its bit 3).

## microcode.yaml
```yaml
microcode:
  []:                # empty IR
    - type: FetchNext
      pc: PC
      ir: IR
  0x80:              # single-byte key
    - type: FetchNext
      pc: PC
      ir: IR
  [0x80, 0x50]:      # multi-byte key
    - type: IncReg
      reg: A
    - type: Flag
      name: Z_inc
    - type: ClearIR
      ir: IR
  0xFF:
    - type: ClearIR
      ir: IR
    - type: End
```

| type | fields |
|---|---|
| `FetchNext` | `pc`, `ir` |
| `ClearIR` | `ir` |
| `IncReg`, `DecReg` | `reg` |
| `AndReg`, `OrReg`, `XorReg` | `r1`, `r2` (result in r1) |
| `Flag` | `name` |
| `End` | — |

`MicroCodeLoader.load(path, flags, registers)` validates flag and register names at load time
(`null` skips that check).
Two keys for the same bytes (`1`, `0x01`, `[1]`, `"0x01"`) are rejected, and `FetchNext` needs different
`pc` and `ir` registers. The instruction register is `IR` unless set with `CPU.setInstructionRegister`.

## Loading order
registers -> flags -> microcode (flags need registers; microcode validation needs flags).
