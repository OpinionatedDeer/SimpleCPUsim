# Intel 8086: the reference emulator and the diff test

The checking side of [8086-contract.md](8086-contract.md). It was written without looking at the YAML machine.
- `src/test/java/sim/ref/I8086.java`: a plain Java 8086 emulator. One `step()` runs one whole instruction, with
  its prefixes and every REP repetition. It throws `BadOpcode` at the undocumented forms of contract section 3
  (and leaves the state as it was). It also disassembles into the contract's section 4 syntax (`decode`, `disasm`, `length`).
- `src/test/java/sim/Ref8086Test.java`: the reference on its own, against hand-worked cases.
- `src/test/java/sim/Diff8086Test.java`: `config/8086/machine.yaml` against the reference (contract section 6).
  Args `[vectors per opcode] [stream length] [seed]` (default `64 20000 8086`; ModR/M opcodes always get at least 256
  vectors, one per ModR/M byte). Use `./gradlew runDiff8086Test -PdiffArgs="64 20000 8086"`, and
  `-Ddiff8086.machine=path` to test another file.

## Sources
- Intel, *The 8086 Family User's Manual*, 9800722-03, October 1979 (the bitsavers scan). I read its text from a
  `pdftotext` dump of the scan, so the OCR may be wrong in places. I used:
  - chapter 2, instruction descriptions (pp. 2-30 to 2-48): flags per instruction, IDIV limits, shift/rotate OF, CMPS/SCAS,
    REP, LOOP, INT/INTO/IRET, ESC, LOCK, LAHF/SAHF;
  - table 2-21, *Instruction Set Reference Data* (pp. 2-51 to 2-68): the ODITSZAPC flag rows (U = undefined);
  - the interrupt section (pp. 2-24 to 2-26): type 0 comes "immediately following" DIV/IDIV, and CS and IP of the
    next instruction are pushed after the flags;
  - table 4-13, *Machine Instruction Decoding Guide*: opcode map, "(not used)" entries, operand bytes.
- I did not have the *iAPX 86/88 User's Manual* or Intel's later manuals. The DAA, DAS and AAA algorithms (below)
  are from my own knowledge of those later manuals, not from a document I could check here.

### Confirmed in the 1979 manual
Flag effects of every instruction (the table below). IDIV quotient limits of 127/-127 and 32767/-32767 ("-127 (81H)",
"-32,767 (8001H)"). The IDIV remainder has the sign of the dividend. DIV/IDIV overflow and division by 0 give a
type 0 interrupt, and the IP pushed is that of the next instruction. INT pushes FLAGS, then clears TF and IF,
then pushes CS and IP. IRET pops IP, CS, FLAGS. LOOP/LOOPZ/LOOPNZ/JCXZ conditions. Conditional jump conditions
(table 2-15). REP/REPE/REPNE and ZF termination. A segment override changes the string source (DS:SI) but not
ES:DI. Shift counts are up to 255 (CL as a whole). Single-bit shifts and rotates set OF "if the sign bit changed".
SAHF/LAHF bit positions. The opcode map and its "(not used)" entries.

### Not confirmed (from memory)
- The DAA/DAS algorithms (the 1979 manual describes them only in words). I use the form in Intel's later manuals:
  DAA adds 6 if `(AL & 0FH) > 9` or AF (then AF = 1). It adds 60H if the **original** AL `> 99H` or the original
  CF (then CF = 1, else CF = 0). DAS is the same with subtraction, and its CF is also set by a borrow from the first
  subtraction. Some descriptions test the *adjusted* AL against 9FH instead. That gives a different answer only
  for AL = FAH..FFH with the low-nibble adjustment and CF = 0.
- AAA/AAS on the 8086 add/subtract 6 to **AL only**, and 1 to/from AH, with no carry from AL into AH (the 80286
  and later add 106H to AX). That gives a different answer only for AL >= FAH (AAA) or AL < 6 (AAS).
- `PUSH SP` pushes the decremented SP (as the contract says; the manual is silent). The reference does the same for
  `FF /6` with SP (`FF F4`). `POP SP` (and `8F C4`) loads the popped word. The manual's wording ("transfers ...
  then increments SP") would give popped + 2, but I believe the hardware gives the popped value. The contract is silent.

## Undefined flags (the reference's `undefined` mask; the diff test ignores these bits)
| Instruction | Undefined |
|---|---|
| AND, OR, XOR, TEST (all forms) | AF |
| SHL/SAL, SHR, SAR, count >= 1 | AF; also OF when count > 1 |
| ROL, ROR, RCL, RCR, count > 1 | OF |
| any shift/rotate with count 0 | none (nothing changes) |
| MUL, IMUL | SF ZF AF PF |
| DIV, IDIV | OF SF ZF AF PF CF |
| AAA, AAS | OF SF ZF PF |
| AAM, AAD | OF AF CF |
| DAA, DAS | OF |
| divide error (DIV, IDIV, AAM 0) | OF SF ZF AF PF CF, in FLAGS **and** in the FLAGS word it pushes (the diff test masks those bits of the two stack bytes) |
All other flags are compared exactly, including the fixed bits (15..12 and 1 set, 5 and 3 clear).
In the reference, an undefined flag keeps its old value, except that logic instructions clear AF and multi-bit
shifts and rotates still compute OF by the single-bit rule.
Table 2-21's DAA row shows OF as "X" (changed), but the text says OF is undefined after DAA. I follow the text.

## Where the contract decides against my reading of the manual
- `82 /1, /4, /6` and `83 /1, /4, /6` (OR/AND/XOR with a sign-extended or `82` immediate) are "(not used)" in
  table 4-13. The contract makes every form of 82 and 83 documented.
- `FF /0, /1, /6` (INC, DEC, PUSH) are listed for MEM16 only, and `8E` with reg = 1 (MOV CS) is in the decoding
  guide. The contract allows mod = 11 for FF /0 /1 /6, and makes MOV CS fault.
- LAHF: the manual leaves AH bits 5, 3 and 1 undefined. With the contract's fixed FLAGS bits, LAHF gives bit 1 = 1
  and bits 5, 3 = 0.
- The INT instruction description says CS is replaced *before* IP is pushed. The contract (and the general
  interrupt section, p. 2-26) pushes FLAGS, CS and IP first, then loads IP and CS. This only matters when the stack
  overlaps the vector table.
- ESC with a memory operand: the manual says the CPU reads the operand and throws it away. The contract says no
  memory access. Nothing observable differs.
- The manual's CMPS text says it "subtracts the destination ... from the source", then describes JG as if it were
  the other way round. The reference computes `[SI] - [DI]` (source - destination). SCAS computes AL/AX - `[DI]`.

## Choices where the contract is silent (the machine has to agree, or the contract is extended)
- REP before a non-string instruction: the reference ignores it and sets `unspecified`. The diff test then skips
  the comparison (and counts it). Random streams avoid such instructions.
- REPNE (F2) before MOVS/STOS/LODS repeats like REP. ZF only ends CMPS/SCAS. If there are several prefixes, the last
  segment override and the last REP prefix count. LOCK does nothing, before any instruction.
- HLT leaves IP after the HLT. A segment override before an instruction with no memory operand does nothing.
- CALL far `[mem]` and PUSH `[mem]` read their operand before pushing.
- MUL/IMUL/DIV leave undefined flags unchanged; the machine may set them to anything.

## How the diff test checks itself
Without `config/8086/machine.yaml` the comparison prints SKIPPED. The harness still runs against
`src/test/resources/Diff8086Test/mini.yaml`, a seven-opcode machine (NOP, HLT, MOV AL imm, MOV AL [moffs],
MOV [moffs] AL, IN AL DX, OUT DX AL) with the contract's registers, address spaces and fetch from CS:IP. It must
match the reference with no mismatches (and agree on faulting at 0F, 63, C1, F1). Five broken copies must each be
caught by the comparison they exercise: a register, a memory cell, a port, a missing opcode, and a HLT that
doesn't halt. So must a wrong `cpu.pc` and a wrong assembler rule. I also dry-ran the full-machine generators on the
reference alone: 14.5k round-trip forms with no undefined text, all opcodes and prefixes, and streams that reach
213 distinct opcodes.

## Assembler text (round trip)
The disassembler prints the same text for every encoding of an instruction, so the assembler can pick any encoding:
- A displacement that fits a signed byte is printed as `+05H`/`-02H`, even when it was encoded as disp16. Otherwise
  it is printed unsigned, as `+1234H` / `+0FF7FH`. A zero displacement is not printed.
- Word immediates always have 4 digits, including `83`'s sign-extended byte (`ADD AX, 0FFFEH`).
- XCHG and TEST with two registers print the lower register code first (`XCHG CX, BX`). With memory they print
  `XCHG [mem], reg` / `TEST [mem], reg`, so the assembler must accept the memory operand first.
- Left out of the round trip: ESC, AAM/AAD with a base other than 0AH, `XCHG AX, AX` (87 C0, which may become NOP),
  redundant overrides (`DS:` on a non-BP address, `SS:` on a BP address), and overrides on string instructions and XLAT
  (no syntax in the contract). Jumps are placed so that their targets don't wrap around 64K.
