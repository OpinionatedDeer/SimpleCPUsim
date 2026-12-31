# Intel 8086: the contract between the YAML machine and the reference

Two sides are built independently and must agree on what is written here:
- the **machine**: `tools/gen/gen8086.py` writes `config/8086/machine.yaml` (registers, flags, microcode,
  assembler rules), with example programs in `config/8086/programs/`;
- the **reference**: `src/test/java/sim/ref/I8086.java`, an emulator written from Intel's manuals, and
  `Diff8086Test`, which runs both and compares them.

Neither side reads the other's code. Anything the manuals leave open is decided **here**; if a side finds a gap,
it records its choice in its own notes and the two are reconciled when they are merged.

## 1. Registers (names the diff test uses)
All registers are stored high byte first (`cpu.endianness: BIG`): `AX` holds `[AH, AL]`.

| Register | Size | Notes |
|---|---|---|
| AX BX CX DX SP BP SI DI | 2 | AL/AH etc. are byte 1/byte 0 of AX..DX; no separate byte registers |
| CS DS SS ES | 2 | |
| IP | 2 | |
| FLAGS | 2 | `bits: {11: OF, 10: DF, 9: IF, 8: TF, 7: SF, 6: ZF, 4: AF, 2: PF, 0: CF}` |

- FLAGS bits 15..12 and bit 1 are always 1, bits 5 and 3 always 0, whatever writes FLAGS (POPF, IRET, SAHF,
  arithmetic). The reset value is `F002H`.
- Every other register the machine needs is `hidden: true`, and **no hidden register may carry information from
  one instruction to the next**: the diff test writes the programmer registers above directly before each
  instruction and leaves hidden registers as they are.
- Start state in the machine file: all registers 0 except `IP = 0100H`, `FLAGS = F002H`. (Programs set SP.)

## 2. Memory, I/O and addresses
- `cpu.spaces: {3: Memory, 2: I/O ports}`. Memory addresses are 3 bytes, high byte first, holding the 20-bit
  physical address `(segment * 16 + offset) & 0FFFFFH`; cells are 1 byte. Ports have 2-byte addresses and
  1-byte cells; a word port access uses port `p` (low byte) and `p + 1` (high byte, 16-bit wrap).
- Offsets are 16-bit: a word at offset `FFFFH` takes its high byte from offset `0000H` of the **same** segment.
  IP wraps from `FFFFH` to `0000H` within CS; SP wraps within SS.
- Memory and ports that were never written fault when read (the simulator's general rule). The diff test fills
  them on demand with the same deterministic background values on both sides (see 6), so this does not show there.

## 3. Instructions
- **One instruction** = from one instruction boundary to the next, where a boundary is a micro-op list starting
  with IR empty (see docs/yaml-format.md). Prefixes (segment override, REP/REPE/REPNE, LOCK) belong to the
  instruction they prefix: a prefix must **not** produce a boundary. A REP string instruction runs all its
  repetitions as one instruction (nothing can interrupt it).
- The fetch list `[]` must compute the physical fetch address from CS and IP itself (the diff test writes CS and
  IP directly). `cpu.pc` names a 3-byte register that equals `CS * 16 + IP` (20-bit) at every boundary, for the
  UI's listing.
- **Documented opcodes only.** These have no microcode (a decode fault) and make the reference throw
  `BadOpcode`: `0F`, `60`-`6F`, `C0`, `C1`, `C8`, `C9`, `D6`, `F1`; and these ModR/M forms: `8C`/`8E` with
  reg >= 4, `8E` with reg = 1 (MOV CS), `8F` with reg != 0, `C6`/`C7` with reg != 0, `D0`-`D3` with reg = 6,
  `F6`/`F7` with reg = 1, `FE` with reg >= 2, `FF` with reg = 7, `FF` /3 and /5 with mod = 11, `C4`/`C5`/`8D`
  with mod = 11. `82` is documented (same as `80`). `D4`/`D5` accept any second byte as the base.
  A fault at an undocumented form may happen after some micro-ops of the instruction ran; the diff test only
  compares that both sides fault.
- `HLT` halts for good (End). `WAIT` and `LOCK` do nothing. `ESC` (D8-DF) decodes its ModR/M and displacement and
  does nothing else (no memory access). TF has no effect (no single-step trap). Nothing outside the CPU raises
  interrupts.
- Software interrupts (`INT n`, `INT 3`, `INTO` when OF = 1, divide error): push FLAGS, CS, IP (in that order),
  clear IF and TF, then IP = word at `n * 4`, CS = word at `n * 4 + 2` (physical, segment 0).
- **Divide error** (DIV/IDIV by 0, quotient too big, AAM with base 0) is `INT 0`, and the IP pushed is the address
  **after** the dividing instruction (8086 behaviour). IDIV quotients must be in -127..127 (byte) or
  -32767..32767 (word); -128 / -32768 is a divide error on the 8086. On a divide error the destination
  registers keep their old values.
- `PUSH SP` pushes the value of SP **after** the decrement (8086 behaviour), in both forms (`54` and `FF /6`
  with SP as the operand). `POP SP` loads the popped word.
- Shifts and rotates by CL use the whole CL (no masking); a count of 0 changes nothing, flags included.
- Segment overrides apply to the memory operand and to the source of string instructions (DS:SI); ES:DI in
  string instructions can't be overridden. A BP-based address defaults to SS.
- **Flags the manual calls undefined** are not compared: the reference lists, per instruction, a mask of the flags
  the manual leaves undefined, and the diff test ignores them. Every other flag must match exactly.

## 3a. Decided after the first run (2026-12-31)
Both sides were built from sections 1-3; these choices were added when they were compared:
- DAA/DAS test the **original** AL (> 99H, or CF) for the 60H correction. AAA/AAS adjust AL by 6 and AH by 1
  separately (8086 form), then AL &= 0FH.
- REPNE/REPNZ before MOVS/STOS/LODS repeats like REP; only CMPS/SCAS look at ZF.
- HLT leaves IP pointing after the HLT.
- The arithmetic flags in the FLAGS copy a divide error pushes are not compared.
- `cpu.pc` equals CS*16+IP at the end of every instruction (jumps, INT, IRET, far transfers, divide error).
- Diff-test text: displacements are written `[BX-02H]` / `[BX+05H]`; word immediates have 4 digits; XCHG and
  TEST with a memory operand put it first (`XCHG [BX], AL`).
- The 1979 manual marks 82/83 with reg /1 /4 /6 and FF /0 /1 /6 with a register operand as "not used"; this
  project keeps them documented, as section 3 says.

## 4. Assembler syntax (the machine's `assembler:` section must accept this; the diff test round-trips it)
Case-insensitive; spaces don't matter. Numbers in the diff test's text are always hex with an `H` suffix and a
leading digit (`0FFH`, `03H`); the assembler also accepts the general number forms.
- Registers: `AX BX CX DX SP BP SI DI`, `AL CL DL BL AH CH DH BH`, `ES CS SS DS`.
- Memory operands: `[BX+SI]`, `[BX+DI]`, `[BP+SI]`, `[BP+DI]`, `[SI]`, `[DI]`, `[BP]`, `[BX]`, each with an
  optional `+d` or `-d` displacement (any expression; the assembler picks disp8 when the value fits a signed
  byte, else disp16), and direct `[1234H]`. A zero displacement is written without `+0` (`[BP]` encodes as
  BP + disp8 0). Segment override inside the operand: `ES:[BX+SI+2]`.
- `BYTE PTR` / `WORD PTR` / `DWORD PTR` precede a memory operand when no register operand gives the size
  (immediate to memory, INC/DEC/NOT/NEG/MUL/IMUL/DIV/IDIV/shifts of memory, PUSH/POP of memory, indirect
  JMP/CALL: `WORD PTR` near, `DWORD PTR` far). `LDS`/`LES` take a plain memory operand: `LDS SI, [BX]`.
- Jumps and calls: `JMP 0105H` lets the assembler choose; `JMP SHORT 0105H` forces EB, `JMP NEAR 0105H` forces
  E9; `CALL 0105H` (E8); far direct `JMP 1234H:0005H`, `CALL 1234H:0005H`; indirect `JMP BX`,
  `JMP WORD PTR [BX]`, `JMP DWORD PTR [BX]` (same for CALL). The target is an address in the assembler's address
  units; relative displacements are `target - $next`, so programs and tests use CS = 0 (offset = physical address).
- Conditional jumps (short only): `JO JNO JB JNB JZ JNZ JBE JA JS JNS JP JNP JL JGE JLE JG` (aliases such as
  `JE`, `JC`, `JAE`, `JNE` may also be accepted), `LOOP LOOPZ LOOPNZ JCXZ`.
- `RET`, `RET n`, `RETF`, `RETF n`; `INT 3` (CC) and `INT n` (CD n; so `INT 03H` is CD 03); `INTO`; `IRET`.
- Strings: `MOVSB MOVSW CMPSB CMPSW STOSB STOSW LODSB LODSW SCASB SCASW`, with `REP`, `REPE`/`REPZ`,
  `REPNE`/`REPNZ` written before them on the same line (`REP MOVSB`).
- Shifts/rotates: `SHL AX, 1`, `SHL AX, CL` (`ROL ROR RCL RCR SHL SHR SAR`; `SAL` may be accepted).
- I/O: `IN AL, 12H`, `IN AX, DX`, `OUT 12H, AL`, `OUT DX, AX`.
- Others: `NOP` (90), `XCHG`, `XLAT`, `LEA BX, [SI+4]`, `LAHF SAHF PUSHF POPF CBW CWD CLC STC CMC CLI STI CLD STD`,
  `AAA AAS DAA DAS`, `AAM`/`AAD` (base 0AH), `WAIT`, `HLT`, `LOCK` (prefix, on its own line or before an
  instruction), `ESC n, operand` is not required.
- Directives as for every machine: labels, `ORG`, `DB`, `DW`, `DS`, `EQU`, `SPACE` (`SPACE 2` for ports).

## 5. Encodings are free
Where several encodings exist (`ADD AX, imm` as 05 / 81 / 83, `MOV AX, BX` as 89 / 8B, disp8 vs disp16),
the assembler may choose any of them. The diff test checks text, not bytes: for every documented form it
disassembles bytes to text, assembles that text, disassembles the result, and requires the same text.

## 6. The diff test
- Per vector: random programmer registers, a random instruction at CS:IP, run one instruction on both sides,
  compare the registers of section 1 (FLAGS masked by the undefined flags of section 3), the halted state, and
  every memory cell and port either side wrote. Both faulting at an undocumented form also matches.
- Memory and ports the CPU reads before anything wrote them get a deterministic background value,
  the same function of the address on both sides (the simulator side does it in a Memory subclass).
- REP string instructions get small CX values so a vector stays short.
