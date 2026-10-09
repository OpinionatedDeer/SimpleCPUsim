# YAML formats (rough notes)

> Dump of current state; to be reworked. Working examples: `src/test/resources/`.

Byte values everywhere: 0..255, decimal or `0x` hex. Out of range -> load error.

## registers.yaml
```yaml
registers:
  - name: PC
    size: 1          # bytes; must be an integer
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

Pass `Flags` to `MicroCodeLoader.load(path, cu, flags)` to validate flag names at load time.

## Loading order
registers -> flags -> microcode (flags need registers; microcode validation needs flags).
The UI does this from the working directory: `registers.yaml`, `flags.yaml` (if present), `microcode.yaml`.
