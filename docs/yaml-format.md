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
  - name: TMP
    size: 1
    hidden: true         # optional: internal, not part of the programmer's model (shown dimmed in the UI)
  - name: F
    size: 1
    bits: {7: S, 6: Z, 0: CY}   # optional, display only: names of single bits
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
| `Store` | `addr`, `src` |
| `Load` | `addr`, `dst` |
| `Copy` | `dst`, `src`, optional `dstAt`, `srcAt`, `bytes` |
| `Set` | `reg`, `value` (a byte or a list; `[]` empties a size-0 register) |
| `Append` | `reg`, `src` |
| `Add`, `Sub` | `r1`, `r2`, optional `cin: REG.BIT` (carry / borrow in) |
| `Shl`, `Shr` | `reg` |

Flags of the data ops are flag definitions over `prev` and the result, e.g. the carry out of `Add A, B`
is `prev.A.7 & prev.B.7 | (prev.A.7 | prev.B.7) & !A.7` (also right with a carry in), written with
parentheses since `&` and `|` have no precedence.

An **instruction boundary** is a point where the next step starts a micro-op list with an empty IR. The web
UI's "Step instruction" runs to the next one. Microcode can move to another list without passing a boundary
by setting IR to a non-empty key (`Set IR [0xF0]`, optionally `Append IR, X` to branch on X).

`MicroCodeLoader.load(path, flags, registers)` validates flag and register names at load time
(`null` skips that check).
Two keys for the same bytes (`1`, `0x01`, `[1]`, `"0x01"`) are rejected, and `FetchNext` needs different
`pc` and `ir` registers. The instruction register is `IR` unless set with `CPU.setInstructionRegister`.

## memory (optional)
```yaml
memory:
  - at: 0x00                      # first address; a list ([0x00, 0x10]) for wider addresses, raw storage order
    cells: [0x01, [0xED, 0x10]]   # one entry per address; a list is one multi-byte cell
  - at: 0x80                      # more blocks may follow; overlapping addresses are rejected
    cells: [0xFF]
```
Each next address is the previous one plus one, the way `FetchNext` advances the PC (endian-aware,
wrapping), so a block is laid out in the order the CPU will fetch it. `MemoryLoader.load(path, endianness)`.

## Machine file (what the web UI edits)
One document holding everything; `MachineLoader.load(path)` / `loadText(yaml)` returns a ready `CPU`.
```yaml
name: Counter               # optional, shown in the UI
description: ...            # optional
cpu:                        # optional
  endianness: BIG           # BIG (default) or LITTLE, any case
  ir: IR                    # instruction register (default IR); must be declared
  pc: PC                    # optional, display: the register holding the current instruction's address
  spaces: {2: Memory, 1: I/O ports}   # optional: address widths (bytes) and their names
registers: [...]            # required
flags: [...]                # optional
microcode: {...}            # required
memory: [...]               # optional
assembler: {...}            # optional, see below
```
Unknown top-level keys are rejected here (with a typo hint), unlike the single-section loaders.
Without `spaces`, every memory address must be as wide as each register a `FetchNext`, `Load` or `Store` takes
its address from. With `spaces`, each such register and each address must have one of the declared widths: memory
matches addresses by exact bytes, so each width is a separate address space (e.g. 1-byte I/O ports next to 2-byte
memory). Errors keep each loader's prefix;
cross-section and YAML syntax errors read `Machine load failed: ...`. Working examples: `config/tutorial/`.

Every loader also has `loadText(yaml, ...)`, taking YAML text instead of a path (same checks and messages).

## Loading order
registers -> flags -> microcode (flags need registers; microcode validation needs flags) -> memory.

## assembler (optional, in a machine file)
A table-driven assembler: the Java side knows no CPU, every instruction is a rule here.
```yaml
assembler:
  space: 2                  # address width (bytes) of the memory programs go to; one of cpu.spaces if given
  cell: 1                   # bytes per memory cell (default 1)
  case: insensitive         # default; or sensitive
  classes:
    r: {B: 0, C: 1, D: 2, E: 3, H: 4, L: 5, M: 6, A: 7}       # a name class: one word -> its number
    mem:                                                      # an alternative class, tried in order
      - {match: "{s:sreg}:[{m:base}]", fields: {mod: m.mod, rm: m.rm}, tail: "m.tail", prefix: "0b001 s`2 0b110"}
      - {match: "[BX+{d}]", fields: {mod: 1, rm: 7}, tail: "d`8s"}
  rules:                                                      # "pattern => encoding", tried in order
    - "MOV {d:r},{s:r} => 0b01 d`3 s`3"
    - "LXI {p:rp},{n} => 0b00 p`2 0b0001 le(n`16)"
    - "JR {a} => 0xEB (a - $next)`8s"                          # short form first ...
    - "JR {a} => 0xE9 le((a - $next)`16)"                      # ... long form when it doesn't fit
```
- Patterns: literal words and punctuation, `{name}` (any expression: numbers, labels, `$`, `+ - * / % & | ^ ~ << >>`,
  parentheses) and `{name:class}`. Words used in patterns or name classes are reserved: they can't be labels, and an
  expression containing one doesn't match (so `[BX+SI]` doesn't match `[BX+{d}]`).
- Encodings: items separated by spaces, most significant bit first, whole bytes in total. `0b0101` and `0xC3`
  constants (width = digits), ``expr`N`` (N bits; ``N s`` signed, ``N u`` unsigned, plain `N` either), `le(...)`
  (byte-reverse), `name.tail` (the tail of the alternative bound to `name`). `name.field` reads a field of an
  alternative. `$` is the line's address, `$next` the address after the instruction.
- The first candidate whose values fit is used. Labels are resolved by repeated passes, and a line never goes back to
  an earlier candidate, so a jump that had to grow stays long.
- Source: `label:` and `;` comments; numbers `10`, `0x1F`, `1FH`, `101B`, `17Q`, `'A'`. Directives: `ORG addr`,
  `DB` (numbers, strings), `DW` (16-bit little-endian), `DS n` (n zero cells), `NAME EQU expr`, `SPACE width` (switch to
  another address space, e.g. 1-byte I/O ports, starting at address 0), `END`.
- The web UI's **Assemble** puts the program in a fresh copy of the machine as loaded.
