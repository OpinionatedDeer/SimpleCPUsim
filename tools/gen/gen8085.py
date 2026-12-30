#!/usr/bin/env python3
"""Generate config/8085/machine.yaml: the Intel 8085 as SimpleCPUsim registers, flags, microcode and assembler.

The output is committed; edit this file, then run `make gen` (or: python3 tools/gen/gen8085.py).
`make checkGenerated` fails if the committed YAML is not what this script writes.
Python 3 standard library only.

Design (docs/cpu/8085.md has the details and the project rules):
- Registers are stored big-endian (byte 0 = high byte); the 8085's little-endian memory order is
  done by the microcode, byte by byte.
- Memory has 2-byte addresses and I/O ports 1-byte addresses, so they are two address spaces.
- Hidden registers are the 8085's internal ones (W, Z, TMP, ACT) plus a few the simulator needs (MAR, PORT,
  TA/TB for 16-bit sums, COND for branching, IE/MASK/SOD for the interrupt control bits).
- Every flag is a Flag micro-op over `prev` (the registers before the last data op) and the result.
- A conditional instruction branches by putting a key in IR: Set IR [0x01] then Append IR, COND gives
  [01 00] or [01 01], and the next step runs that list.
"""

import os
import sys

OUT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "..", "config", "8085", "machine.yaml")

# --------------------------------------------------------------------------- micro-ops (YAML flow maps)


def op(type_, **fields):
    parts = ["type: " + type_]
    for k, v in fields.items():
        if isinstance(v, list):
            v = "[" + ", ".join("0x%02X" % x for x in v) + "]"
        parts.append("%s: %s" % (k, v))
    return "{" + ", ".join(parts) + "}"


def copy(dst, src, dstAt=None, srcAt=None, n=None):
    f = {"dst": dst, "src": src}
    if dstAt is not None:
        f["dstAt"] = dstAt
    if srcAt is not None:
        f["srcAt"] = srcAt
    if n is not None:
        f["bytes"] = n
    return op("Copy", **f)


def load(addr, dst): return op("Load", addr=addr, dst=dst)
def store(addr, src): return op("Store", addr=addr, src=src)
def inc(r): return op("IncReg", reg=r)
def dec(r): return op("DecReg", reg=r)
def flag(name): return op("Flag", name=name)
def setr(r, v): return op("Set", reg=r, value=v)
def append(r, src): return op("Append", reg=r, src=src)


def add(r1, r2, cin=None):
    return op("Add", r1=r1, r2=r2, cin=cin) if cin else op("Add", r1=r1, r2=r2)


def sub(r1, r2, cin=None):
    return op("Sub", r1=r1, r2=r2, cin=cin) if cin else op("Sub", r1=r1, r2=r2)


FETCH = op("FetchNext", pc="PC", ir="IR")
CLEAR = op("ClearIR", ir="IR")
END = op("End")

# --------------------------------------------------------------------------- flags

FLAGS = []          # (name, expr, reg, bit, comment)
_flag_names = set()

F_BIT = {"S": 7, "Z": 6, "AC": 4, "P": 2, "CY": 0}


def defflag(name, expr, reg, bit, comment=""):
    if name not in _flag_names:
        _flag_names.add(name)
        FLAGS.append((name, expr, reg, bit, comment))
    return flag(name)


def xor(a, b):
    return "((%s & !%s) | (!%s & %s))" % (a, b, a, b)


def parity_even(r):
    terms = ["%s.%d" % (r, i) for i in range(8)]
    while len(terms) > 1:
        terms = [xor(terms[i], terms[i + 1]) for i in range(0, len(terms), 2)]
    return "!" + terms[0]


def szp(r):
    """Sign, zero and parity of an 8-bit register into F."""
    return [
        defflag("S_" + r, "%s.7" % r, "F", 7, "sign of " + r),
        defflag("Z_" + r, "!(" + " | ".join("%s.%d" % (r, i) for i in range(8)) + ")", "F", 6, r + " is zero"),
        defflag("P_" + r, parity_even(r), "F", 2, r + " has an even number of 1 bits"),
    ]


def carry_add(r, t, bit, name, target_bit, comment):
    # Carry out of `bit` in r + t (+ any carry in): both top bits set, or either set and the result bit clear
    e = "(prev.{r}.{b} & prev.{t}.{b}) | ((prev.{r}.{b} | prev.{t}.{b}) & !{r}.{b})".format(r=r, t=t, b=bit)
    return defflag(name, e, "F", target_bit, comment)


def borrow_sub(r, t, bit):
    return "(!prev.{r}.{b} & prev.{t}.{b}) | ((!prev.{r}.{b} | prev.{t}.{b}) & {r}.{b})".format(r=r, t=t, b=bit)


def flags_add(r, t):
    return [carry_add(r, t, 7, "CY_add_" + r, 0, "carry out of %s + %s" % (r, t)),
            carry_add(r, t, 3, "AC_add_" + r, 4, "carry out of bit 3 of %s + %s" % (r, t))] + szp(r)


def flags_sub(r, t):
    return [defflag("CY_sub_" + r, borrow_sub(r, t, 7), "F", 0, "borrow out of %s - %s" % (r, t)),
            defflag("AC_sub_" + r, "!(" + borrow_sub(r, t, 3) + ")", "F", 4,
                    "no borrow out of bit 3 of %s - %s (project rule)" % (r, t))] + szp(r)


CY0 = None
AC0 = None
AC1 = None


def const_flags():
    global CY0, AC0, AC1
    CY0 = defflag("CY_0", "0", "F", 0, "clear CY")
    AC0 = defflag("AC_0", "0", "F", 4, "clear AC")
    AC1 = defflag("AC_1", "1", "F", 4, "set AC (ANA on the 8085)")


const_flags()

COND = {
    0: ("NZ", "!F.6", "not zero"), 1: ("Z", "F.6", "zero"),
    2: ("NC", "!F.0", "no carry"), 3: ("C", "F.0", "carry"),
    4: ("PO", "!F.2", "parity odd"), 5: ("PE", "F.2", "parity even"),
    6: ("P", "!F.7", "plus"), 7: ("M", "F.7", "minus"),
}


def cond_flag(cc):
    name, expr, comment = COND[cc]
    return defflag("cc_" + name, expr, "COND", 0, "COND = condition " + name + " (" + comment + ")")

# --------------------------------------------------------------------------- building blocks


REG = ["B", "C", "D", "E", "H", "L", "M", "A"]
PAIR = [("B", "C"), ("D", "E"), ("H", "L"), None]      # None = SP
PAIR_NAME = ["B", "D", "H", "SP"]
ALU = ["ADD", "ADC", "SUB", "SBB", "ANA", "XRA", "ORA", "CMP"]
ALU_IMM = ["ADI", "ACI", "SUI", "SBI", "ANI", "XRI", "ORI", "CPI"]


def mar_from(hi, lo):
    return [copy("MAR", hi, dstAt=0), copy("MAR", lo, dstAt=1)]


def mar_hl():
    return mar_from("H", "L")


def imm8(dst):
    return [load("PC", dst), inc("PC")]


def imm16_wz():
    """Read a 16-bit operand (low byte first) into W (high) and Z (low)."""
    return imm8("Z") + imm8("W")


def push_byte(src):
    return [dec("SP"), store("SP", src)]


def push_pc():
    return ([dec("SP"), copy("TMP", "PC", srcAt=0, n=1), store("SP", "TMP"),
             dec("SP"), copy("TMP", "PC", srcAt=1), store("SP", "TMP")])


def pop_byte(dst):
    return [load("SP", dst), inc("SP")]


def pc_from_wz():
    return [copy("PC", "W", dstAt=0), copy("PC", "Z", dstAt=1)]


def alu(n):
    """ALU operation n (ADD..CMP) of A with TMP."""
    if n == 0:
        return [add("A", "TMP")] + flags_add("A", "TMP")
    if n == 1:
        return [add("A", "TMP", "F.0")] + flags_add("A", "TMP")
    if n == 2:
        return [sub("A", "TMP")] + flags_sub("A", "TMP")
    if n == 3:
        return [sub("A", "TMP", "F.0")] + flags_sub("A", "TMP")
    if n == 4:
        return [op("AndReg", r1="A", r2="TMP"), CY0, AC1] + szp("A")
    if n == 5:
        return [op("XorReg", r1="A", r2="TMP"), CY0, AC0] + szp("A")
    if n == 6:
        return [op("OrReg", r1="A", r2="TMP"), CY0, AC0] + szp("A")
    return [copy("ACT", "A"), sub("ACT", "TMP")] + flags_sub("ACT", "TMP")


def operand_to_tmp(code):
    if code == 6:
        return mar_hl() + [load("MAR", "TMP")]
    return [copy("TMP", REG[code])]


def branch(routine, cc):
    """End this list by branching on condition cc: the next list is [routine, 0] or [routine, 1]."""
    return [cond_flag(cc), setr("IR", [routine]), append("IR", "COND")]

# --------------------------------------------------------------------------- microcode


MICRO = {}       # key (tuple of bytes) -> (comment, [ops])
ORDER = []


def mc(key, comment, ops, section=None):
    key = tuple(key)
    assert key not in MICRO, key
    MICRO[key] = (comment, ops, section)
    ORDER.append(key)


R_JCC, R_CCC, R_RCC = 0x01, 0x02, 0x03

mc((), "fetch: the next opcode into IR (IR is empty between instructions)", [FETCH], "Fetch")

# ---- data transfer
first = True
for d in range(8):
    for s in range(8):
        opc = 0x40 | (d << 3) | s
        if opc == 0x76:
            continue
        text = "MOV %s,%s" % (REG[d], REG[s])
        if d == 6:
            ops = mar_hl() + [store("MAR", REG[s])]
        elif s == 6:
            ops = mar_hl() + [load("MAR", REG[d])]
        else:
            ops = [copy(REG[d], REG[s])]
        mc([opc], text, ops + [CLEAR], "Data transfer: MOV r,r / MOV r,M / MOV M,r" if first else None)
        first = False

for d in range(8):
    opc = 0x06 | (d << 3)
    if d == 6:
        ops = imm8("TMP") + mar_hl() + [store("MAR", "TMP")]
    else:
        ops = imm8(REG[d])
    mc([opc], "MVI %s,d8" % REG[d], ops + [CLEAR], "MVI: load an immediate byte" if d == 0 else None)

for p in range(4):
    opc = 0x01 | (p << 4)
    if PAIR[p]:
        hi, lo = PAIR[p]
        ops = imm8(lo) + imm8(hi)
    else:
        ops = imm16_wz() + [copy("SP", "W", dstAt=0), copy("SP", "Z", dstAt=1)]
    mc([opc], "LXI %s,d16" % PAIR_NAME[p], ops + [CLEAR], "LXI: load a register pair (low byte first)" if p == 0 else None)

mc([0x3A], "LDA a16", imm16_wz() + mar_from("W", "Z") + [load("MAR", "A"), CLEAR], "Direct and indirect loads and stores")
mc([0x32], "STA a16", imm16_wz() + mar_from("W", "Z") + [store("MAR", "A"), CLEAR])
mc([0x2A], "LHLD a16", imm16_wz() + mar_from("W", "Z") + [load("MAR", "L"), inc("MAR"), load("MAR", "H"), CLEAR])
mc([0x22], "SHLD a16", imm16_wz() + mar_from("W", "Z") + [store("MAR", "L"), inc("MAR"), store("MAR", "H"), CLEAR])
mc([0x0A], "LDAX B", mar_from("B", "C") + [load("MAR", "A"), CLEAR])
mc([0x1A], "LDAX D", mar_from("D", "E") + [load("MAR", "A"), CLEAR])
mc([0x02], "STAX B", mar_from("B", "C") + [store("MAR", "A"), CLEAR])
mc([0x12], "STAX D", mar_from("D", "E") + [store("MAR", "A"), CLEAR])
mc([0xEB], "XCHG", [copy("TMP", "H"), copy("H", "D"), copy("D", "TMP"),
                    copy("TMP", "L"), copy("L", "E"), copy("E", "TMP"), CLEAR])

# ---- arithmetic and logic
for n in range(8):
    for s in range(8):
        opc = 0x80 | (n << 3) | s
        mc([opc], "%s %s" % (ALU[n], REG[s]), operand_to_tmp(s) + alu(n) + [CLEAR],
           "Arithmetic and logic with a register or M: the operand goes to TMP" if (n, s) == (0, 0) else None)

for n in range(8):
    opc = 0xC6 | (n << 3)
    mc([opc], "%s d8" % ALU_IMM[n], imm8("TMP") + alu(n) + [CLEAR],
       "Arithmetic and logic with an immediate byte" if n == 0 else None)

for d in range(8):
    for down in (False, True):
        opc = (0x05 if down else 0x04) | (d << 3)
        ac = (defflag("AC_dcr", "!(TMP.0 & TMP.1 & TMP.2 & TMP.3)", "F", 4,
                      "DCR: no borrow out of bit 3 (low nibble of the result is not F)") if down else
              defflag("AC_inr", "!(TMP.0 | TMP.1 | TMP.2 | TMP.3)", "F", 4,
                      "INR: carry out of bit 3 (low nibble of the result is 0)"))
        core = [dec("TMP") if down else inc("TMP"), ac] + szp("TMP")
        if d == 6:
            ops = mar_hl() + [load("MAR", "TMP")] + core + [store("MAR", "TMP")]
        else:
            ops = [copy("TMP", REG[d])] + core + [copy(REG[d], "TMP")]
        mc([opc], "%s %s" % ("DCR" if down else "INR", REG[d]), ops + [CLEAR],
           "INR / DCR: through TMP; CY is not affected" if (d, down) == (0, False) else None)

for p in range(4):
    for down in (False, True):
        opc = (0x0B if down else 0x03) | (p << 4)
        name = "%s %s" % ("DCX" if down else "INX", PAIR_NAME[p])
        if PAIR[p]:
            hi, lo = PAIR[p]
            ops = [copy("TA", hi, dstAt=0), copy("TA", lo, dstAt=1), dec("TA") if down else inc("TA"),
                   copy(hi, "TA", srcAt=0, n=1), copy(lo, "TA", srcAt=1)]
        else:
            ops = [dec("SP") if down else inc("SP")]
        mc([opc], name, ops + [CLEAR], "INX / DCX: 16-bit, no flags" if (p, down) == (0, False) else None)

for p in range(4):
    opc = 0x09 | (p << 4)
    if PAIR[p]:
        hi, lo = PAIR[p]
        tb = [copy("TB", hi, dstAt=0), copy("TB", lo, dstAt=1)]
    else:
        tb = [copy("TB", "SP")]
    cy = defflag("CY_dad", "(prev.TA.15 & prev.TB.15) | ((prev.TA.15 | prev.TB.15) & !TA.15)", "F", 0,
                 "DAD: carry out of the 16-bit sum")
    ops = ([copy("TA", "H", dstAt=0), copy("TA", "L", dstAt=1)] + tb + [add("TA", "TB"), cy,
           copy("H", "TA", srcAt=0, n=1), copy("L", "TA", srcAt=1)])
    mc([opc], "DAD %s" % PAIR_NAME[p], ops + [CLEAR], "DAD: HL = HL + pair, only CY" if p == 0 else None)

lo_expr = "(A.3 & (A.2 | A.1)) | F.4"
hi_expr = "F.0 | (A.7 & (A.6 | A.5)) | (A.7 & !A.6 & !A.5 & A.4 & A.3 & (A.2 | A.1))"
mc([0x27], "DAA", [setr("TMP", [0]),
                   defflag("DAA_lo1", lo_expr, "TMP", 1, "DAA: low nibble > 9 or AC -> correction 06"),
                   defflag("DAA_lo2", lo_expr, "TMP", 2, "(second bit of 06)"),
                   defflag("DAA_hi5", hi_expr, "TMP", 5, "DAA: A > 99H or CY -> correction 60"),
                   defflag("DAA_hi6", hi_expr, "TMP", 6, "(second bit of 60)"),
                   defflag("DAA_cy", hi_expr, "F", 0, "DAA: CY = 1 when 60 is added"),
                   add("A", "TMP"),
                   carry_add("A", "TMP", 3, "AC_add_A", 4, "carry out of bit 3 of A + TMP")] + szp("A") + [CLEAR],
   "Decimal adjust, complement, carry")
mc([0x2F], "CMA", [setr("TMP", [0xFF]), op("XorReg", r1="A", r2="TMP"), CLEAR])
mc([0x37], "STC", [defflag("CY_1", "1", "F", 0, "set CY"), CLEAR])
mc([0x3F], "CMC", [defflag("CY_not", "!F.0", "F", 0, "complement CY"), CLEAR])

mc([0x07], "RLC", [op("Shl", reg="A"), defflag("RLC_a0", "prev.A.7", "A", 0, "RLC: bit 7 comes round to bit 0"),
                   defflag("CY_a7", "prev.A.7", "F", 0, "CY = the bit shifted out of bit 7"), CLEAR],
   "Rotates: only CY changes")
mc([0x0F], "RRC", [op("Shr", reg="A"), defflag("RRC_a7", "prev.A.0", "A", 7, "RRC: bit 0 comes round to bit 7"),
                   defflag("CY_a0", "prev.A.0", "F", 0, "CY = the bit shifted out of bit 0"), CLEAR])
mc([0x17], "RAL", [op("Shl", reg="A"), defflag("RAL_a0", "F.0", "A", 0, "RAL: old CY into bit 0"),
                   flag("CY_a7"), CLEAR])
mc([0x1F], "RAR", [op("Shr", reg="A"), defflag("RAR_a7", "F.0", "A", 7, "RAR: old CY into bit 7"),
                   flag("CY_a0"), CLEAR])

# ---- branches
mc([0xC3], "JMP a16", imm16_wz() + pc_from_wz() + [CLEAR], "Jumps, calls and returns")
for cc in range(8):
    mc([0xC2 | (cc << 3)], "J%s a16" % COND[cc][0], imm16_wz() + branch(R_JCC, cc))
mc([R_JCC, 0], "(Jcc not taken)", [CLEAR])
mc([R_JCC, 1], "(Jcc taken: PC = WZ)", pc_from_wz() + [CLEAR])

mc([0xCD], "CALL a16", imm16_wz() + push_pc() + pc_from_wz() + [CLEAR])
for cc in range(8):
    mc([0xC4 | (cc << 3)], "C%s a16" % COND[cc][0], imm16_wz() + branch(R_CCC, cc))
mc([R_CCC, 0], "(Ccc not taken)", [CLEAR])
mc([R_CCC, 1], "(Ccc taken: push PC, PC = WZ)", push_pc() + pc_from_wz() + [CLEAR])

RET_OPS = pop_byte("Z") + pop_byte("W") + pc_from_wz()
mc([0xC9], "RET", RET_OPS + [CLEAR])
for cc in range(8):
    mc([0xC0 | (cc << 3)], "R%s" % COND[cc][0], branch(R_RCC, cc))
mc([R_RCC, 0], "(Rcc not taken)", [CLEAR])
mc([R_RCC, 1], "(Rcc taken: pop PC)", RET_OPS + [CLEAR])

for n in range(8):
    mc([0xC7 | (n << 3)], "RST %d" % n, push_pc() + [setr("PC", [0, n * 8]), CLEAR])
mc([0xE9], "PCHL", [copy("PC", "H", dstAt=0), copy("PC", "L", dstAt=1), CLEAR])

# ---- stack
for p in range(4):
    hi, lo = PAIR[p] if PAIR[p] else ("A", "F")
    name = PAIR_NAME[p] if PAIR[p] else "PSW"
    mc([0xC5 | (p << 4)], "PUSH %s" % name, push_byte(hi) + push_byte(lo) + [CLEAR], "Stack" if p == 0 else None)
    mc([0xC1 | (p << 4)], "POP %s" % name, pop_byte(lo) + pop_byte(hi) + [CLEAR])
mc([0xE3], "XTHL", [copy("MAR", "SP"), load("MAR", "Z"), inc("MAR"), load("MAR", "W"),
                    store("MAR", "H"), store("SP", "L"), copy("L", "Z"), copy("H", "W"), CLEAR])
mc([0xF9], "SPHL", [copy("SP", "H", dstAt=0), copy("SP", "L", dstAt=1), CLEAR])

# ---- I/O and machine control
mc([0xDB], "IN p8", imm8("PORT") + [load("PORT", "A"), CLEAR], "Input/output (1-byte port addresses) and machine control")
mc([0xD3], "OUT p8", imm8("PORT") + [store("PORT", "A"), CLEAR])
mc([0xFB], "EI", [setr("IE", [1]), CLEAR])
mc([0xF3], "DI", [setr("IE", [0]), CLEAR])
mc([0x20], "RIM", [copy("A", "MASK"), defflag("RIM_ie", "IE.0", "A", 3, "RIM: bit 3 = interrupts enabled"), CLEAR])
mc([0x30], "SIM", [defflag("SIM_m%d" % i, "(A.3 & A.%d) | (!A.3 & MASK.%d)" % (i, i), "MASK", i,
                           "SIM: mask bit %d from A when MSE (A.3)" % i) for i in range(3)]
   + [defflag("SIM_sod", "(A.6 & A.7) | (!A.6 & SOD.0)", "SOD", 0, "SIM: SOD = A.7 when SDE (A.6)"), CLEAR])
mc([0x00], "NOP", [CLEAR])
mc([0x76], "HLT", [CLEAR, END])

# --------------------------------------------------------------------------- assembler rules

ASM_CLASSES = """\
    r: {B: 0, C: 1, D: 2, E: 3, H: 4, L: 5, M: 6, A: 7}
    rp: {B: 0, D: 1, H: 2, SP: 3}
    rpsw: {B: 0, D: 1, H: 2, PSW: 3}
    rbd: {B: 0, D: 1}
"""

ASM_RULES = [
    "MOV {d:r},{s:r} => 0b01 d`3 s`3",
    "MVI {d:r},{n} => 0b00 d`3 0b110 n`8",
    "LXI {p:rp},{n} => 0b00 p`2 0b0001 le(n`16)",
    "LDA {a} => 0x3A le(a`16)",
    "STA {a} => 0x32 le(a`16)",
    "LHLD {a} => 0x2A le(a`16)",
    "SHLD {a} => 0x22 le(a`16)",
    "LDAX {p:rbd} => 0b000 p`1 0b1010",
    "STAX {p:rbd} => 0b000 p`1 0b0010",
    "XCHG => 0xEB",
]
for n in range(8):
    ASM_RULES.append("%s {s:r} => 0b10 0b%s s`3" % (ALU[n], format(n, "03b")))
for n in range(8):
    ASM_RULES.append("%s {n} => 0x%02X n`8" % (ALU_IMM[n], 0xC6 | (n << 3)))
ASM_RULES += [
    "INR {d:r} => 0b00 d`3 0b100",
    "DCR {d:r} => 0b00 d`3 0b101",
    "INX {p:rp} => 0b00 p`2 0b0011",
    "DCX {p:rp} => 0b00 p`2 0b1011",
    "DAD {p:rp} => 0b00 p`2 0b1001",
    "DAA => 0x27", "CMA => 0x2F", "STC => 0x37", "CMC => 0x3F",
    "RLC => 0x07", "RRC => 0x0F", "RAL => 0x17", "RAR => 0x1F",
    "JMP {a} => 0xC3 le(a`16)",
]
for cc in range(8):
    ASM_RULES.append("J%s {a} => 0x%02X le(a`16)" % (COND[cc][0], 0xC2 | (cc << 3)))
ASM_RULES.append("CALL {a} => 0xCD le(a`16)")
for cc in range(8):
    ASM_RULES.append("C%s {a} => 0x%02X le(a`16)" % (COND[cc][0], 0xC4 | (cc << 3)))
ASM_RULES.append("RET => 0xC9")
for cc in range(8):
    ASM_RULES.append("R%s => 0x%02X" % (COND[cc][0], 0xC0 | (cc << 3)))
ASM_RULES += [
    "RST {n} => 0b11 n`3u 0b111",
    "PCHL => 0xE9",
    "PUSH {p:rpsw} => 0b11 p`2 0b0101",
    "POP {p:rpsw} => 0b11 p`2 0b0001",
    "XTHL => 0xE3", "SPHL => 0xF9",
    "IN {p} => 0xDB p`8u", "OUT {p} => 0xD3 p`8u",
    "EI => 0xFB", "DI => 0xF3", "RIM => 0x20", "SIM => 0x30", "NOP => 0x00", "HLT => 0x76",
]

# --------------------------------------------------------------------------- registers

REGISTERS = [
    ("A", 1, False, None, "accumulator"),
    ("F", 1, False, "{7: S, 6: Z, 4: AC, 2: P, 0: CY}", "flags: sign, zero, auxiliary carry, parity, carry"),
    ("B", 1, False, None, None), ("C", 1, False, None, None),
    ("D", 1, False, None, None), ("E", 1, False, None, None),
    ("H", 1, False, None, None), ("L", 1, False, None, "HL addresses memory operand M"),
    ("SP", 2, False, None, "stack pointer"),
    ("PC", 2, False, None, "program counter"),
    ("IR", 0, True, None, "instruction register: the opcode, or a branch key such as [01 01]"),
    ("W", 1, True, None, "high byte of a 16-bit operand"),
    ("Z", 1, True, None, "low byte of a 16-bit operand"),
    ("TMP", 1, True, None, "ALU operand"),
    ("ACT", 1, True, None, "accumulator latch, for CMP"),
    ("MAR", 2, True, None, "address of a memory operand (from HL, BC, DE or WZ)"),
    ("PORT", 1, True, None, "I/O port address"),
    ("TA", 2, True, None, "16-bit temporary (DAD, INX, DCX)"),
    ("TB", 2, True, None, "16-bit temporary (DAD)"),
    ("COND", 1, True, None, "condition bit to branch on"),
    ("IE", 1, True, None, "interrupt enable (EI/DI)"),
    ("MASK", 1, True, None, "RST 7.5/6.5/5.5 masks (SIM/RIM), bits 2..0"),
    ("SOD", 1, True, None, "serial output latch (SIM)"),
]

# --------------------------------------------------------------------------- output


def hexkey(key):
    if len(key) == 0:
        return "[]"
    if len(key) == 1:
        return "0x%02X" % key[0]
    return "[" + ", ".join("0x%02X" % k for k in key) + "]"


def render():
    o = []
    w = o.append
    w("# GENERATED by tools/gen/gen8085.py -- edit the generator, then run `make gen`.")
    w("# The Intel 8085 as a SimpleCPUsim machine: every documented instruction, run as micro-ops.")
    w("# Notes and project rules: docs/cpu/8085.md")
    w("name: Intel 8085")
    w("description: >-")
    w("  The Intel 8085 (1976), all 246 documented opcodes. Hidden registers (W, Z, TMP, ACT, MAR, ...)")
    w("  are the internal ones the microcode works with. Memory has 2-byte addresses and I/O ports 1-byte")
    w("  addresses. Each instruction is a fetch list ([]) followed by the list for its opcode.")
    w("")
    w("cpu:")
    w("  endianness: BIG          # registers hold the high byte first; memory order is up to the microcode")
    w("  ir: IR")
    w("  pc: PC")
    w("  spaces: {2: Memory, 1: I/O ports}")
    w("")
    w("registers:")
    for name, size, hidden, bits, comment in REGISTERS:
        parts = ["name: " + name, "size: %d" % size]
        if hidden:
            parts.append("hidden: true")
        if bits:
            parts.append("bits: " + bits)
        line = "  - {" + ", ".join(parts) + "}"
        if comment:
            line = line.ljust(44) + " # " + comment
        w(line)
    w("")
    w("flags:")
    w("  # prev.R.n is bit n of R before the last data micro-op; & and | go strictly left to right.")
    for name, expr, reg, bit, comment in FLAGS:
        w("  - name: " + name + ("   # " + comment if comment else ""))
        w('    expr: "' + expr + '"')
        w("    target: {reg: %s, bit: %d}" % (reg, bit))
    w("")
    w("microcode:")
    for key in ORDER:
        comment, ops, section = MICRO[key]
        if section:
            w("")
            w("  # ---- " + section)
        w("  " + (hexkey(key) + ":").ljust(14) + "# " + comment)
        for o_ in ops:
            w("    - " + o_)
    w("")
    w("assembler:")
    w("  space: 2")
    w("  classes:")
    o.extend(ASM_CLASSES.rstrip("\n").split("\n"))
    w("  rules:")
    for r in ASM_RULES:
        w('    - "' + r + '"')
    return "\n".join(o) + "\n"


def main():
    text = render()
    if len(sys.argv) > 1 and sys.argv[1] == "--stdout":
        sys.stdout.write(text)
        return
    os.makedirs(os.path.dirname(OUT), exist_ok=True)
    with open(OUT, "w", newline="\n") as f:
        f.write(text)
    print("wrote %s: %d opcode lists, %d flags" % (os.path.relpath(OUT), len(MICRO), len(FLAGS)))


if __name__ == "__main__":
    main()
