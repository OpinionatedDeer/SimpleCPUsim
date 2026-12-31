#!/usr/bin/env python3
"""Generate config/8086/machine.yaml: the Intel 8086 as SimpleCPUsim registers, flags, microcode and assembler.

The output is committed; edit this file, then run `make gen` (or: python3 tools/gen/gen8086.py).
`make checkGenerated` fails if the committed YAML is not what this script writes.
Python 3 standard library only.

Design (docs/cpu/8086.md has the details, docs/cpu/8086-contract.md the rules both sides follow):
- Registers are stored big-endian (byte 0 = high byte); the 8086's little-endian memory order is done by
  the microcode, byte by byte. AL..BH are byte 1 / byte 0 of AX..DX.
- Memory has 3-byte addresses (the 20-bit physical address), I/O ports 2-byte addresses.
- Every instruction byte is read from CS * 16 + IP, computed from CS and IP (so writing CS or IP directly
  works); PC holds CS * 16 + IP at every instruction boundary, for the listing.
- Opcode lists are short: they call shared routines through IR dispatch. A call puts the continuation key
  in RETK and a routine key in IR (`Set IR [routine]`, `Append IR, X`); the routine ends with `Copy IR <- RETK`.
  Routine keys start with bytes the 8086 doesn't use as opcodes (60..6E), so a lone 60 is still a decode fault.
- Prefixes (segment override, REP, LOCK) set hidden state and fetch the next byte into IR in the same
  list, so the prefixed instruction is one instruction. The fetch list `[]` resets that state.
"""

import os
import sys

OUT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "..", "config", "8086", "machine.yaml")

# --------------------------------------------------------------------------- micro-ops (YAML flow maps)


def op(type_, **fields):
    parts = ["type: " + type_]
    for k, v in fields.items():
        if isinstance(v, (list, tuple)):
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
def setr(r, v): return op("Set", reg=r, value=v)
def append(r, src): return op("Append", reg=r, src=src)
def andr(a, b): return op("AndReg", r1=a, r2=b)
def orr(a, b): return op("OrReg", r1=a, r2=b)
def xorr(a, b): return op("XorReg", r1=a, r2=b)
def shl(r): return op("Shl", reg=r)
def shr(r): return op("Shr", reg=r)
def flag(name): return op("Flag", name=name)


def add(r1, r2, cin=None):
    return op("Add", r1=r1, r2=r2, cin=cin) if cin else op("Add", r1=r1, r2=r2)


def sub(r1, r2, cin=None):
    return op("Sub", r1=r1, r2=r2, cin=cin) if cin else op("Sub", r1=r1, r2=r2)


CLEAR = op("ClearIR", ir="IR")
END = op("End")

# --------------------------------------------------------------------------- flags

FLAGS = []          # (name, expr, reg, bit, comment)
_flag_defs = {}

CF, PF, AF, ZF, SF, TF, IF, DF, OF = 0, 2, 4, 6, 7, 8, 9, 10, 11


def defflag(name, expr, reg, bit, comment=""):
    if name in _flag_defs:
        assert _flag_defs[name] == (expr, reg, bit), name
    else:
        _flag_defs[name] = (expr, reg, bit)
        FLAGS.append((name, expr, reg, bit, comment))
    return flag(name)


def xor(a, b):
    return "((%s & !%s) | (!%s & %s))" % (a, b, a, b)


def any_bit(r, n, lo=0):
    return "(" + " | ".join("%s.%d" % (r, i) for i in range(lo, lo + n)) + ")"


def parity_even(r):
    terms = ["%s.%d" % (r, i) for i in range(8)]
    while len(terms) > 1:
        terms = [xor(terms[i], terms[i + 1]) for i in range(0, len(terms), 2)]
    return "!" + terms[0]


def szp(x, w):
    """SF, ZF and PF of a w-bit result in register x (PF looks at the low byte only)."""
    return [
        defflag("SF_" + x, "%s.%d" % (x, w - 1), "FLAGS", SF, "sign of " + x),
        defflag("ZF_" + x, "!" + any_bit(x, w), "FLAGS", ZF, x + " is zero"),
        defflag("PF_" + x, parity_even(x), "FLAGS", PF, "low byte of " + x + " has an even number of 1 bits"),
    ]


def carry(x, y, b):
    # Carry out of bit b of x + y (+ carry in): both set, or either set and the result bit clear
    return "(prev.{x}.{b} & prev.{y}.{b}) | ((prev.{x}.{b} | prev.{y}.{b}) & !{x}.{b})".format(x=x, y=y, b=b)


def borrow(x, y, b):
    # Borrow out of bit b of x - y (- borrow in)
    return "(!prev.{x}.{b} & prev.{y}.{b}) | ((!prev.{x}.{b} | prev.{y}.{b}) & {x}.{b})".format(x=x, y=y, b=b)


def flags_add(x, y, w):
    m = w - 1
    return [
        defflag("CF_add_" + x, carry(x, y, m), "FLAGS", CF, "carry out of %s + %s" % (x, y)),
        defflag("AF_add_" + x, carry(x, y, 3), "FLAGS", AF, "carry out of bit 3 of %s + %s" % (x, y)),
        defflag("OF_add_" + x, "((prev.{x}.{m} & prev.{y}.{m}) & !{x}.{m}) | ((!prev.{x}.{m} & !prev.{y}.{m}) & {x}.{m})"
                .format(x=x, y=y, m=m), "FLAGS", OF, "signed overflow of %s + %s" % (x, y)),
    ] + szp(x, w)


def flags_sub(x, y, w):
    m = w - 1
    return [
        defflag("CF_sub_" + x, borrow(x, y, m), "FLAGS", CF, "borrow out of %s - %s" % (x, y)),
        defflag("AF_sub_" + x, borrow(x, y, 3), "FLAGS", AF, "borrow out of bit 3 of %s - %s" % (x, y)),
        defflag("OF_sub_" + x, "((prev.{x}.{m} & !prev.{y}.{m}) & !{x}.{m}) | ((!prev.{x}.{m} & prev.{y}.{m}) & {x}.{m})"
                .format(x=x, y=y, m=m), "FLAGS", OF, "signed overflow of %s - %s" % (x, y)),
    ] + szp(x, w)


def const_flag(bit, value, fname):
    return defflag("%s_%d" % (fname, value), str(value), "FLAGS", bit, ("set " if value else "clear ") + fname)


def flags_logic(x, w):
    return [const_flag(CF, 0, "CF"), const_flag(OF, 0, "OF"), const_flag(AF, 0, "AF")] + szp(x, w)


def wrap20(r):
    """Physical addresses are 20 bits: an address register's bit 20 is the only one a sum can set."""
    return defflag("wrap_" + r, "0", r, 20, r + " is a 20-bit address (clear the carry into bit 20)")


def cond0(name, expr, comment):
    return defflag("c_" + name, expr, "COND", 0, "COND = " + comment)


# --------------------------------------------------------------------------- registers and building blocks

REG16 = ["AX", "CX", "DX", "BX", "SP", "BP", "SI", "DI"]
REG8 = [("AX", 1), ("CX", 1), ("DX", 1), ("BX", 1), ("AX", 0), ("CX", 0), ("DX", 0), ("BX", 0)]
REG8_NAME = ["AL", "CL", "DL", "BL", "AH", "CH", "DH", "BH"]
SREG = ["ES", "CS", "SS", "DS"]
ALU = ["ADD", "OR", "ADC", "SBB", "AND", "SUB", "XOR", "CMP"]

# Routine keys: [R_x, argument]. The bytes are opcodes the 8086 doesn't have, so [R_x] alone is a decode fault.
R_EA, R_RG, R_RDB, R_RDW, R_WRB, R_WRW, R_WGB, R_WGW = 0x60, 0x61, 0x62, 0x63, 0x64, 0x65, 0x66, 0x67
R_FIN, R_STK, R_INT, R_MUL, R_DIV, R_MEM, R_SEG = 0x68, 0x69, 0x6A, 0x6B, 0x6C, 0x6D, 0x6E
FIN_KEY = (R_FIN, 0)
PUSH_KEY = (R_STK, 0)
POP_KEY = (R_STK, 1)
INT_KEY = (R_INT, 0)


def get8(dst, r):
    reg, at = REG8[r]
    return copy(dst, reg, srcAt=at, n=1)


def put8(r, src):
    reg, at = REG8[r]
    return copy(reg, src, dstAt=at)


AL_TO = lambda dst: get8(dst, 0)       # noqa: E731
AH_TO = lambda dst: get8(dst, 4)       # noqa: E731


def goto(key):
    return setr("IR", list(key))


FIN = goto(FIN_KEY)
RET = copy("IR", "RETK")


def call(routine, arg, ret):
    """Run routine [routine, arg] (arg is a register holding the second key byte), then continue at ret."""
    return [setr("RETK", list(ret)), setr("IR", [routine]), append("IR", arg)]


def call_key(key, ret):
    return [setr("RETK", list(ret)), goto(key)]


def branch(key, ):
    """End the list by dispatching on COND (bit 0): the next list is key + [0] or key + [1]."""
    return [setr("IR", list(key)), append("IR", "COND")]


def ib(dst):
    """The next instruction byte (at CS * 16 + IP) into dst; IP += 1 (wrapping within CS)."""
    return [copy("O3", "IP", dstAt=1), copy("FA", "CSB"), add("FA", "O3"), wrap20("FA"), load("FA", dst), inc("IP")]


def iw(dst):
    """The next instruction word (low byte first) into the 2-byte register dst."""
    return ib("T8") + [copy(dst, "T8", dstAt=1)] + ib("T8") + [copy(dst, "T8", dstAt=0)]


def segbase(dst, seg):
    """dst (3 bytes) = seg * 16."""
    return [setr(dst, [0, 0, 0]), copy(dst, seg, dstAt=1), shl(dst), shl(dst), shl(dst), shl(dst)]


def phys(off, base):
    """PA = base + off: the 20-bit address of offset off in the segment whose base is in base."""
    return [copy("O3", off, dstAt=1), copy("PA", base), add("PA", "O3"), wrap20("PA")]


def rd8(off, base, dst):
    return phys(off, base) + [load("PA", dst)]


def wr8(off, base, src):
    return phys(off, base) + [store("PA", src)]


def next_off(off):
    """OFS = off + 1 (16-bit: a word at offset FFFF takes its high byte from offset 0 of the same segment)."""
    return ([] if off == "OFS" else [copy("OFS", off)]) + [inc("OFS")]


def rd16(off, base, dst):
    return (phys(off, base) + [load("PA", "T8"), copy(dst, "T8", dstAt=1)] + next_off(off)
            + phys("OFS", base) + [load("PA", "T8"), copy(dst, "T8", dstAt=0)])


def wr16(off, base, src):
    return (phys(off, base) + [copy("T8", src, srcAt=1, n=1), store("PA", "T8")] + next_off(off)
            + phys("OFS", base) + [copy("T8", src, srcAt=0, n=1), store("PA", "T8")])


def dseg(default):
    """SEG = the default segment, or the override prefix's; SB = SEG * 16."""
    return [copy("SEG", default), andr("SEG", "NOVR"), orr("SEG", "OVR")] + segbase("SB", "SEG")


def sx8(dst, src):
    """dst (2 bytes) = src (1 byte) sign-extended. K8 = 0 - 0 - sign = 00 or FF."""
    return [sub("K8", "K8", cin=src + ".7"), copy(dst, "K8", dstAt=0), copy(dst, src, dstAt=1)]


def cneg(reg, tmp, bit):
    """reg = -reg if bit is set: tmp = 0 - 0 - bit (0 or all ones), reg = (reg XOR tmp) - tmp."""
    return [sub(tmp, tmp, cin=bit), xorr(reg, tmp), sub(reg, tmp)]


def modrm(key, ret):
    """Fetch the ModRM byte, split it (MRM = mod and r/m, RGF = reg field * 8) and run the EA routine,
    which also reads the reg-field register into RW / RB; then continue at ret."""
    return (ib("MODRM") + [copy("MRM", "MODRM"), setr("K8", [0xC7]), andr("MRM", "K8"),
                           copy("RGF", "MODRM"), setr("K8", [0x38]), andr("RGF", "K8")]
            + call(R_EA, "MRM", ret))


def group(op_):
    """Dispatch a group opcode on its reg field: [op, reg*8]."""
    return [setr("IR", [op_]), append("IR", "RGF")]


def int_vec(n):
    return [setr("VEC", [n]), goto(INT_KEY)]


DIV_ERROR = int_vec(0)


def finish_pc():
    return [copy("O3", "IP", dstAt=1), copy("PC", "CSB"), add("PC", "O3"), wrap20("PC")]


# --------------------------------------------------------------------------- microcode

MICRO = {}       # key (tuple of bytes) -> (comment, [ops], section)
ORDER = []


def mc(key, comment, ops, section=None):
    key = tuple(key)
    assert key not in MICRO, key
    assert ops, key
    MICRO[key] = (comment, ops, section)
    ORDER.append(key)


# ---- fetch and prefixes
FETCH_OPS = ([setr("OVR", [0, 0]), setr("NOVR", [0xFF, 0xFF]), setr("REPM", [0])]
             + segbase("CSB", "CS")
             + [copy("O3", "IP", dstAt=1), copy("FA", "CSB"), add("FA", "O3"), wrap20("FA"), copy("PC", "FA"),
                op("FetchNext", pc="FA", ir="IR"), inc("IP")])
mc((), "fetch: clear the prefix state, CSB = CS*16, opcode at CSB + IP into IR, IP += 1", FETCH_OPS,
   "Fetch. Every instruction starts here (IR empty); PC = CS*16 + IP is the instruction's address")

NEXT_BYTE = [copy("O3", "IP", dstAt=1), copy("FA", "CSB"), add("FA", "O3"), wrap20("FA"),
             setr("IR", []), op("FetchNext", pc="FA", ir="IR"), inc("IP")]
first = True
for s in range(4):
    mc([0x26 | (s << 3)], "%s: (segment override prefix)" % SREG[s],
       [copy("OVR", SREG[s]), setr("NOVR", [0, 0])] + NEXT_BYTE,
       "Prefixes: set hidden state, then fetch the next byte into IR in the same list (no boundary)" if first else None)
    first = False
mc([0xF0], "LOCK (prefix; nothing to lock here)", NEXT_BYTE)
mc([0xF2], "REPNE / REPNZ (prefix)", [setr("REPM", [2])] + NEXT_BYTE)
mc([0xF3], "REP / REPE / REPZ (prefix)", [setr("REPM", [1])] + NEXT_BYTE)

# ---- routines
mc(FIN_KEY, "routine FINISH: PC = CS*16 + IP (the next instruction), end the instruction",
   finish_pc() + [CLEAR], "Shared routines (keys start with bytes that are not 8086 opcodes)")
mc((R_FIN, 1), "routine HALT: finish, then halt for good", finish_pc() + [CLEAR, END])

EA_BASE = [("BX", "SI"), ("BX", "DI"), ("BP", "SI"), ("BP", "DI"), ("SI",), ("DI",), ("BP",), ("BX",)]
EA_TEXT = ["BX+SI", "BX+DI", "BP+SI", "BP+DI", "SI", "DI", "BP", "BX"]
TO_RG = [setr("IR", [R_RG]), append("IR", "RGF")]
for mod in range(4):
    for rm in range(8):
        key = (R_EA, (mod << 6) | rm)
        if mod == 3:
            mc(key, "routine EA, mod 11 r/m %d: the operand is register %s / %s (SEL = %d)"
               % (rm, REG16[rm], REG8_NAME[rm], rm), [setr("SEL", [rm])] + TO_RG)
            continue
        if mod == 0 and rm == 6:
            ops = iw("EA")
            text = "[disp16]"
            ss = False
        else:
            regs = EA_BASE[rm]
            ops = []
            if mod == 1:
                ops += ib("T8") + sx8("DISP", "T8")
            elif mod == 2:
                ops += iw("DISP")
            ops.append(copy("EA", regs[0]))
            if len(regs) > 1:
                ops.append(add("EA", regs[1]))
            if mod:
                ops.append(add("EA", "DISP"))
            text = "[" + EA_TEXT[rm] + ["", "+disp8", "+disp16"][mod] + "]"
            ss = "BP" in regs
        ops.append(goto((R_SEG, 1 if ss else 0)))
        mc(key, "routine EA, mod %d%d r/m %d: EA = %s, then segment %s"
           % (mod >> 1, mod & 1, rm, text, "SS" if ss else "DS"), ops,
           "EA [60 mod|rm]: fetch the displacement, EA = offset; [6E 00/01]: SEG = DS/SS or the override, "
           "SB = SEG*16, SEL = 8 (memory). Then RG [61 reg*8]: RW/RB = the reg-field register; back to RETK"
           if key == (R_EA, 0) else None)
for k, seg in ((0, "DS"), (1, "SS")):
    mc((R_SEG, k), "routine EA: memory operand in %s (or the override segment), SEL = 8" % seg,
       dseg(seg) + [setr("SEL", [8])] + TO_RG)

for r in range(8):
    mc((R_RG, r << 3), "routine RG, reg %d: RW = %s, RB = %s" % (r, REG16[r], REG8_NAME[r]),
       [copy("RW", REG16[r]), get8("RB", r), RET])

for s in range(9):
    if s < 8:
        mc((R_RDB, s), "routine RDB: RMB = %s" % REG8_NAME[s], [get8("RMB", s), RET],
           "RDB/RDW/WRB/WRW [62..65 SEL]: read or write the r/m operand (a register, or memory at SB:EA)"
           if s == 0 else None)
    else:
        mc((R_RDB, s), "routine RDB: RMB = byte at SB:EA", rd8("EA", "SB", "RMB") + [RET])
for s in range(9):
    mc((R_RDW, s), "routine RDW: RMW = " + (REG16[s] if s < 8 else "word at SB:EA (low byte first)"),
       ([copy("RMW", REG16[s])] if s < 8 else rd16("EA", "SB", "RMW")) + [RET])
for s in range(9):
    mc((R_WRB, s), "routine WRB: " + (REG8_NAME[s] if s < 8 else "byte at SB:EA") + " = RMB",
       ([put8(s, "RMB")] if s < 8 else wr8("EA", "SB", "RMB")) + [RET])
for s in range(9):
    mc((R_WRW, s), "routine WRW: " + (REG16[s] if s < 8 else "word at SB:EA") + " = RMW",
       ([copy(REG16[s], "RMW")] if s < 8 else wr16("EA", "SB", "RMW")) + [RET])
for r in range(8):
    mc((R_WGB, r << 3), "routine WGB: %s = RB" % REG8_NAME[r], [put8(r, "RB"), RET],
       "WGB/WGW [66/67 reg*8]: write RB / RW to the reg-field register" if r == 0 else None)
for r in range(8):
    mc((R_WGW, r << 3), "routine WGW: %s = RW" % REG16[r], [copy(REG16[r], "RW"), RET])
mc((R_MEM, 8), "routine MEMONLY: the operand is memory (SEL = 8); a register operand has no list (decode fault)",
   [RET])

mc(PUSH_KEY, "routine PUSH: SP -= 2, word at SS:SP = PV",
   [dec("SP"), dec("SP")] + segbase("SSB", "SS") + wr16("SP", "SSB", "PV") + [RET], "Stack and interrupts")
mc(POP_KEY, "routine POP: PV = word at SS:SP, SP += 2",
   segbase("SSB", "SS") + rd16("SP", "SSB", "PV") + [inc("SP"), inc("SP"), RET])

IF0 = const_flag(IF, 0, "IF")
TF0 = const_flag(TF, 0, "TF")
mc(INT_KEY, "routine INT (VEC = type): push FLAGS", [copy("PV", "FLAGS")] + call_key(PUSH_KEY, (R_INT, 1)))
mc((R_INT, 1), "routine INT: clear IF and TF, push CS", [IF0, TF0, copy("PV", "CS")] + call_key(PUSH_KEY, (R_INT, 2)))
mc((R_INT, 2), "routine INT: push IP", [copy("PV", "IP")] + call_key(PUSH_KEY, (R_INT, 3)))
mc((R_INT, 3), "routine INT: IP = word at VEC*4, CS = word at VEC*4 + 2 (physical, from the vector table)",
   [setr("VA", [0, 0, 0]), copy("VA", "VEC", dstAt=2), shl("VA"), shl("VA"),
    load("VA", "T8"), copy("IP", "T8", dstAt=1), inc("VA"), load("VA", "T8"), copy("IP", "T8", dstAt=0), inc("VA"),
    load("VA", "T8"), copy("CS", "T8", dstAt=1), inc("VA"), load("VA", "T8"), copy("CS", "T8", dstAt=0)]
   + segbase("CSB", "CS") + [FIN])

# Multiply: MP += MA for each set bit of MQ (low bit first), MA doubling; CNT bits.
LC0_MQ = defflag("lc0_MQ0", "MQ.0", "LCOND", 0, "LCOND bit 0 = the next multiplier bit")
LC1_CNT = defflag("lc1_CNT0", "!" + any_bit("CNT", 8), "LCOND", 1, "LCOND bit 1 = CNT is zero (loop done)")
MUL_STEP = [shl("MA"), shr("MQ"), dec("CNT"), LC0_MQ, LC1_CNT, setr("IR", [R_MUL]), append("IR", "LCOND")]
mc((R_MUL, 0), "routine MUL loop: bit 0 -> no add; MA <<= 1, MQ >>= 1, CNT -= 1", MUL_STEP,
   "Multiply [6B LCOND] and divide [6C LCOND] loops (shift and add / shift and subtract)")
mc((R_MUL, 1), "routine MUL loop: bit 1 -> MP += MA; MA <<= 1, MQ >>= 1, CNT -= 1", [add("MP", "MA")] + MUL_STEP)
mc((R_MUL, 2), "routine MUL loop: done", [RET])
mc((R_MUL, 3), "routine MUL loop: done", [RET])


def mul_start(ret):
    return [LC0_MQ, LC1_CNT] + call(R_MUL, "LCOND", ret)


# Divide: DN = [remainder (24 bits) | quotient bits]; each step shifts DN left, tries DN.hi - DD.
LC0_DT = defflag("lc0_noborrow_DT", "!DT.23", "LCOND", 0, "LCOND bit 0 = the trial subtraction did not go negative")
DIV_STEP = [shl("DN"), copy("DT", "DN", srcAt=0, n=3), sub("DT", "DD"), LC0_DT, dec("CNT"), LC1_CNT,
            setr("IR", [R_DIV]), append("IR", "LCOND")]
DIV_KEEP = [copy("DN", "DT", dstAt=0), defflag("q1_DN0", "1", "DN", 0, "quotient bit = 1")]
mc((R_DIV, 0), "routine DIV loop: shift DN left, trial DT = remainder - DD", DIV_STEP)
mc((R_DIV, 1), "routine DIV loop: it fits: remainder = DT, quotient bit 1; next step", DIV_KEEP + DIV_STEP)
mc((R_DIV, 2), "routine DIV loop: done", [RET])
mc((R_DIV, 3), "routine DIV loop: it fits; done", DIV_KEEP + [RET])


def div_start(ret):
    return call_key((R_DIV, 0), ret)


def ge_flag(x, y, w):
    return defflag("c_ge_%s_%s" % (x, y), "!(" + borrow(x, y, w - 1) + ")", "COND", 0,
                   "COND = %s >= %s (no borrow out of %s - %s)" % ("prev." + x, "prev." + y, x, y))


# ---- ALU helpers
def alu(n, w):
    x, y = ("X8", "Y8") if w == 8 else ("X16", "Y16")
    if n == 0:
        return [add(x, y)] + flags_add(x, y, w)
    if n == 2:
        return [add(x, y, "FLAGS.0")] + flags_add(x, y, w)
    if n in (5, 7):
        return [sub(x, y)] + flags_sub(x, y, w)
    if n == 3:
        return [sub(x, y, "FLAGS.0")] + flags_sub(x, y, w)
    bit = {1: orr, 4: andr, 6: xorr}[n]
    return [bit(x, y)] + flags_logic(x, w)


def inc_dec(down, x, w):
    m = w - 1
    if down:
        return [dec(x),
                defflag("OF_dec_" + x, "prev.%s.%d & !%s.%d" % (x, m, x, m), "FLAGS", OF, "DEC: 80..00 -> 7F..FF"),
                defflag("AF_dec_" + x, "%s.0 & %s.1 & %s.2 & %s.3" % (x, x, x, x), "FLAGS", AF,
                        "DEC: borrow out of bit 3 (low nibble of the result is F)")] + szp(x, w)
    return [inc(x),
            defflag("OF_inc_" + x, "!prev.%s.%d & %s.%d" % (x, m, x, m), "FLAGS", OF, "INC: 7F..FF -> 80..00"),
            defflag("AF_inc_" + x, "!(%s.0 | %s.1 | %s.2 | %s.3)" % (x, x, x, x), "FLAGS", AF,
                    "INC: carry out of bit 3 (low nibble of the result is 0)")] + szp(x, w)


W = {8: dict(X="X8", Y="Y8", RM="RMB", R="RB", RD=R_RDB, WR=R_WRB, WG=R_WGB, K="K8", t="8"),
     16: dict(X="X16", Y="Y16", RM="RMW", R="RW", RD=R_RDW, WR=R_WRW, WG=R_WGW, K="K16", t="16")}

# ---- arithmetic and logic, 00..3D
for n in range(8):
    b = n << 3
    for w, d in ((8, 0), (16, 0), (8, 1), (16, 1)):
        v = W[w]
        opc = b | (1 if w == 16 else 0) | (2 if d else 0)
        text = ("%s r/m%d, r%d" if not d else "%s r%d, r/m%d") % (ALU[n], w, w)
        sect = "Arithmetic and logic: the operation number is opcode bits 5..3 (ADD OR ADC SBB AND SUB XOR CMP)" \
            if opc == 0 else None
        mc([opc], text, modrm(opc, (opc, 1)), sect)
        mc((opc, 1), text + ": read r/m", call(v["RD"], "SEL", (opc, 2)))
        dst, src = (v["RM"], v["R"]) if not d else (v["R"], v["RM"])
        ops = [copy(v["X"], dst), copy(v["Y"], src)] + alu(n, w)
        if n == 7:
            ops.append(FIN)
        elif not d:
            ops += [copy(v["RM"], v["X"])] + call(v["WR"], "SEL", FIN_KEY)
        else:
            ops += [copy(v["R"], v["X"])] + call(v["WG"], "RGF", FIN_KEY)
        mc((opc, 2), text + ": " + ALU[n] + ("" if n == 7 else ", write the result back"), ops)
    mc([b | 4], "%s AL, imm8" % ALU[n],
       ib("Y8") + [AL_TO("X8")] + alu(n, 8) + ([] if n == 7 else [put8(0, "X8")]) + [FIN])
    mc([b | 5], "%s AX, imm16" % ALU[n],
       iw("Y16") + [copy("X16", "AX")] + alu(n, 16) + ([] if n == 7 else [copy("AX", "X16")]) + [FIN])

# ---- group 80..83: ALU r/m, immediate. The group list fetches the immediate into Y and reads r/m, then
# dispatches on the reg field; 82 uses the member lists of 80, and 83 those of 81.
for opc in (0x80, 0x81, 0x82, 0x83):
    w = 8 if opc in (0x80, 0x82) else 16
    v = W[w]
    imm_text = {0x80: "imm8", 0x81: "imm16", 0x82: "imm8", 0x83: "imm8 (sign-extended)"}[opc]
    if opc == 0x81:
        imm = iw("Y16")
    elif opc == 0x83:
        imm = ib("T8") + sx8("Y16", "T8")
    else:
        imm = ib("Y8")
    members = 0x80 if w == 8 else 0x81
    mc([opc], "group %02X: ALU r/m%d, %s (reg field = operation)" % (opc, w, imm_text), modrm(opc, (opc, 0x40)),
       "ALU with an immediate: 80 r/m8,imm8; 81 r/m16,imm16; 82 = 80; 83 r/m16,imm8 sign-extended. "
       "82 and 83 continue in the member lists of 80 and 81" if opc == 0x80 else None)
    mc((opc, 0x40), "group %02X: Y = %s, read r/m" % (opc, imm_text), imm + call(v["RD"], "SEL", (opc, 0x41)))
    mc((opc, 0x41), "group %02X: X = r/m, dispatch on the reg field%s" % (
        opc, "" if members == opc else " into the lists of %02X" % members),
       [copy(v["X"], v["RM"]), setr("IR", [members]), append("IR", "RGF")])
    if members != opc:
        continue
    for n in range(8):
        text = "%s r/m%d, imm" % (ALU[n], w)
        ops = alu(n, w)
        if n == 7:
            ops.append(FIN)
        else:
            ops += [copy(v["RM"], v["X"])] + call(v["WR"], "SEL", FIN_KEY)
        mc((opc, n << 3), text + ("" if n == 7 else ", write r/m"), ops)

# ---- segment push/pop, BCD adjust
for s in range(4):
    mc([0x06 | (s << 3)], "PUSH %s" % SREG[s], [copy("PV", SREG[s])] + call_key(PUSH_KEY, FIN_KEY),
       "PUSH / POP segment registers (POP CS, 0F, is not an 8086 instruction)" if s == 0 else None)
    if s != 1:
        mc([0x07 | (s << 3)], "POP %s" % SREG[s], call_key(POP_KEY, (0x07 | (s << 3), 1)))
        mc((0x07 | (s << 3), 1), "POP %s: %s = PV" % (SREG[s], SREG[s]), [copy(SREG[s], "PV"), FIN])

LO_ADJ = "((X8.3 & (X8.2 | X8.1)) | FLAGS.4)"                   # low nibble > 9 or AF
HI_ADJ = "(FLAGS.0 | (X8.7 & (X8.6 | X8.5 | (X8.4 & X8.3 & (X8.2 | X8.1)))))"   # CF or AL > 99H
TC_OPS = [setr("TC", [0]),
          defflag("adj_lo1", LO_ADJ, "TC", 1, "decimal adjust: low nibble > 9 or AF -> correction 06"),
          defflag("adj_lo2", LO_ADJ, "TC", 2, "(second bit of 06)"),
          defflag("adj_hi5", HI_ADJ, "TC", 5, "decimal adjust: AL > 99H or CF -> correction 60"),
          defflag("adj_hi6", HI_ADJ, "TC", 6, "(second bit of 60)")]
AF_ADJ = defflag("AF_adj", LO_ADJ, "FLAGS", AF, "AF = the low nibble was adjusted")
mc([0x27], "DAA", [AL_TO("X8")] + TC_OPS + [AF_ADJ, defflag("CF_daa", HI_ADJ, "FLAGS", CF, "DAA: CF = 60 was added"),
                                            add("X8", "TC")] + szp("X8", 8) + [put8(0, "X8"), FIN],
   "Decimal adjust (old AL and flags decide, as in Intel's pseudocode)")
mc([0x2F], "DAS", [AL_TO("X8")] + TC_OPS + [
    AF_ADJ, defflag("CF_das", "(" + HI_ADJ + " | (" + LO_ADJ + " & (!X8.7 & !X8.6 & !X8.5 & !X8.4 & !X8.3 & !(X8.2 & X8.1))))",
                    "FLAGS", CF, "DAS: CF = 60 subtracted, or 06 subtracted from AL < 6"),
    sub("X8", "TC")] + szp("X8", 8) + [put8(0, "X8"), FIN])
AAX = [AL_TO("X8"), AH_TO("Y8"), setr("TC", [0]),
       defflag("adj_lo1", LO_ADJ, "TC", 1, ""), defflag("adj_lo2", LO_ADJ, "TC", 2, ""),
       setr("K8", [0]), defflag("aaa_ah1", LO_ADJ, "K8", 0, "AAA/AAS: AH changes by 1 when the low nibble is adjusted"),
       AF_ADJ, defflag("CF_aaa", LO_ADJ, "FLAGS", CF, "AAA/AAS: CF = AF")]
AAX_END = [setr("K8", [0x0F]), andr("X8", "K8"), put8(0, "X8"), put8(4, "Y8"), FIN]
mc([0x37], "AAA", AAX + [add("X8", "TC"), add("Y8", "K8")] + AAX_END)
mc([0x3F], "AAS", AAX + [sub("X8", "TC"), sub("Y8", "K8")] + AAX_END)

# ---- INC / DEC / PUSH / POP r16
for r in range(8):
    mc([0x40 | r], "INC %s" % REG16[r], [copy("X16", REG16[r])] + inc_dec(False, "X16", 16) + [copy(REG16[r], "X16"), FIN],
       "INC / DEC r16 (CF unchanged), PUSH / POP r16" if r == 0 else None)
for r in range(8):
    mc([0x48 | r], "DEC %s" % REG16[r], [copy("X16", REG16[r])] + inc_dec(True, "X16", 16) + [copy(REG16[r], "X16"), FIN])
for r in range(8):
    if r == 4:
        ops = [dec("SP"), dec("SP"), copy("PV", "SP"), inc("SP"), inc("SP")]   # the value after the decrement
        text = "PUSH SP (pushes SP after the decrement, as the 8086 does)"
    else:
        ops = [copy("PV", REG16[r])]
        text = "PUSH %s" % REG16[r]
    mc([0x50 | r], text, ops + call_key(PUSH_KEY, FIN_KEY))
for r in range(8):
    mc([0x58 | r], "POP %s" % REG16[r], call_key(POP_KEY, (0x58 | r, 1)))
    mc((0x58 | r, 1), "POP %s: %s = PV" % (REG16[r], REG16[r]), [copy(REG16[r], "PV"), FIN])

# ---- conditional jumps
xs = xor("FLAGS.7", "FLAGS.11")
JCC = [("O", "FLAGS.11", "OF"), ("NO", "!FLAGS.11", "not OF"), ("B", "FLAGS.0", "CF"), ("NB", "!FLAGS.0", "not CF"),
       ("Z", "FLAGS.6", "ZF"), ("NZ", "!FLAGS.6", "not ZF"), ("BE", "FLAGS.0 | FLAGS.6", "CF or ZF"),
       ("A", "!(FLAGS.0 | FLAGS.6)", "neither CF nor ZF"), ("S", "FLAGS.7", "SF"), ("NS", "!FLAGS.7", "not SF"),
       ("P", "FLAGS.2", "PF"), ("NP", "!FLAGS.2", "not PF"), ("L", xs, "SF != OF"), ("GE", "!" + xs, "SF = OF"),
       ("LE", "FLAGS.6 | " + xs, "ZF or SF != OF"), ("G", "!(FLAGS.6 | " + xs + ")", "not ZF and SF = OF")]
TAKE = sx8("DISP", "T8") + [add("IP", "DISP"), FIN]
for c, (name, expr, desc) in enumerate(JCC):
    opc = 0x70 | c
    mc([opc], "J%s rel8 (jump if %s)" % (name, desc), ib("T8") + [cond0(name, expr, desc)] + branch([opc]),
       "Conditional jumps: COND = condition, then [op 00] (not taken) or [op 01] (taken: IP += rel8)" if c == 0 else None)
    mc((opc, 0), "J%s: not taken" % name, [FIN])
    mc((opc, 1), "J%s: taken, IP += rel8" % name, TAKE)

# ---- TEST, XCHG, MOV with ModRM
for w in (8, 16):
    v = W[w]
    opc = 0x84 if w == 8 else 0x85
    mc([opc], "TEST r/m%d, r%d" % (w, w), modrm(opc, (opc, 1)), "TEST, XCHG and MOV with a ModRM byte" if w == 8 else None)
    mc((opc, 1), "TEST: read r/m", call(v["RD"], "SEL", (opc, 2)))
    mc((opc, 2), "TEST: AND without writing", [copy(v["X"], v["RM"]), copy(v["Y"], v["R"])] + alu(4, w) + [FIN])
for w in (8, 16):
    v = W[w]
    opc = 0x86 if w == 8 else 0x87
    mc([opc], "XCHG r/m%d, r%d" % (w, w), modrm(opc, (opc, 1)))
    mc((opc, 1), "XCHG: read r/m", call(v["RD"], "SEL", (opc, 2)))
    mc((opc, 2), "XCHG: swap RM and R, write r/m",
       [copy(v["X"], v["RM"]), copy(v["RM"], v["R"]), copy(v["R"], v["X"])] + call(v["WR"], "SEL", (opc, 3)))
    mc((opc, 3), "XCHG: write the reg-field register", call(v["WG"], "RGF", FIN_KEY))
for w in (8, 16):
    v = W[w]
    opc = 0x88 if w == 8 else 0x89
    mc([opc], "MOV r/m%d, r%d" % (w, w), modrm(opc, (opc, 1)))
    mc((opc, 1), "MOV r/m, r: write r/m", [copy(v["RM"], v["R"])] + call(v["WR"], "SEL", FIN_KEY))
for w in (8, 16):
    v = W[w]
    opc = 0x8A if w == 8 else 0x8B
    mc([opc], "MOV r%d, r/m%d" % (w, w), modrm(opc, (opc, 1)))
    mc((opc, 1), "MOV r, r/m: read r/m", call(v["RD"], "SEL", (opc, 2)))
    mc((opc, 2), "MOV r, r/m: write the reg-field register", [copy(v["R"], v["RM"])] + call(v["WG"], "RGF", FIN_KEY))
mc([0x8C], "MOV r/m16, sreg", modrm(0x8C, (0x8C, 0x40)))
mc((0x8C, 0x40), "MOV r/m16, sreg: dispatch on the segment register (reg 4..7 are not 8086 forms)", group(0x8C))
for s in range(4):
    mc((0x8C, s << 3), "MOV r/m16, %s" % SREG[s], [copy("RMW", SREG[s])] + call(R_WRW, "SEL", FIN_KEY))
mc([0x8D], "LEA r16, m", modrm(0x8D, (0x8D, 1)))
mc((0x8D, 1), "LEA: the operand must be memory", call(R_MEM, "SEL", (0x8D, 2)))
mc((0x8D, 2), "LEA: RW = EA (no memory access)", [copy("RW", "EA")] + call(R_WGW, "RGF", FIN_KEY))
mc([0x8E], "MOV sreg, r/m16", modrm(0x8E, (0x8E, 0x40)))
mc((0x8E, 0x40), "MOV sreg, r/m16: dispatch (MOV CS and reg 4..7 are not 8086 forms)", group(0x8E))
for s in (0, 2, 3):
    mc((0x8E, s << 3), "MOV %s, r/m16: read r/m" % SREG[s], call(R_RDW, "SEL", (0x8E, (s << 3) | 1)))
    mc((0x8E, (s << 3) | 1), "MOV %s, r/m16: %s = RMW" % (SREG[s], SREG[s]), [copy(SREG[s], "RMW"), FIN])
mc([0x8F], "POP r/m16", modrm(0x8F, (0x8F, 0x40)))
mc((0x8F, 0x40), "POP r/m16: dispatch (only reg 0 is an 8086 form)", group(0x8F))
mc((0x8F, 0), "POP r/m16: pop", call_key(POP_KEY, (0x8F, 1)))
mc((0x8F, 1), "POP r/m16: write r/m", [copy("RMW", "PV")] + call(R_WRW, "SEL", FIN_KEY))

# ---- 90..9F
mc([0x90], "NOP (XCHG AX, AX)", [FIN], "Exchange with AX, conversions, flags register")
for r in range(1, 8):
    mc([0x90 | r], "XCHG AX, %s" % REG16[r], [copy("W1", "AX"), copy("AX", REG16[r]), copy(REG16[r], "W1"), FIN])
mc([0x98], "CBW (AH = sign of AL)", [sub("K8", "K8", cin="AX.7"), copy("AX", "K8", dstAt=0), FIN])
mc([0x99], "CWD (DX = sign of AX)", [sub("K16", "K16", cin="AX.15"), copy("DX", "K16"), FIN])
mc([0x9A], "CALL far seg:off", iw("W1") + iw("W2") + [copy("PV", "CS")] + call_key(PUSH_KEY, (0x9A, 1)))
mc((0x9A, 1), "CALL far: push IP", [copy("PV", "IP")] + call_key(PUSH_KEY, (0x9A, 2)))
mc((0x9A, 2), "CALL far: CS:IP = W2:W1", [copy("IP", "W1"), copy("CS", "W2")] + segbase("CSB", "CS") + [FIN])
mc([0x9B], "WAIT (nothing to wait for)", [FIN])
mc([0x9C], "PUSHF", [copy("PV", "FLAGS")] + call_key(PUSH_KEY, FIN_KEY))
FIX_FLAGS = [setr("K16", [0xF0, 0x02]), orr("FLAGS", "K16"), setr("K16", [0xFF, 0xD7]), andr("FLAGS", "K16")]
mc([0x9D], "POPF", call_key(POP_KEY, (0x9D, 1)))
mc((0x9D, 1), "POPF: FLAGS = PV, bits 15..12 and 1 set, 5 and 3 clear", [copy("FLAGS", "PV")] + FIX_FLAGS + [FIN])
mc([0x9E], "SAHF (SF ZF AF PF CF = AH bits 7 6 4 2 0)",
   [copy("FLAGS", "AX", dstAt=1, srcAt=0, n=1), defflag("F1_1", "1", "FLAGS", 1, "FLAGS bit 1 is always 1"),
    defflag("F3_0", "0", "FLAGS", 3, "FLAGS bit 3 is always 0"), defflag("F5_0", "0", "FLAGS", 5, "FLAGS bit 5 is always 0"),
    FIN])
mc([0x9F], "LAHF (AH = low byte of FLAGS)", [copy("AX", "FLAGS", dstAt=0, srcAt=1, n=1), FIN])

# ---- A0..AF
mc([0xA0], "MOV AL, [addr]", iw("EA") + dseg("DS") + rd8("EA", "SB", "T8") + [put8(0, "T8"), FIN],
   "MOV with a direct address (default DS, overridable)")
mc([0xA1], "MOV AX, [addr]", iw("EA") + dseg("DS") + rd16("EA", "SB", "AX") + [FIN])
mc([0xA2], "MOV [addr], AL", iw("EA") + dseg("DS") + [AL_TO("T8")] + wr8("EA", "SB", "T8") + [FIN])
mc([0xA3], "MOV [addr], AX", iw("EA") + dseg("DS") + wr16("EA", "SB", "AX") + [FIN])
mc([0xA8], "TEST AL, imm8", ib("Y8") + [AL_TO("X8")] + alu(4, 8) + [FIN])
mc([0xA9], "TEST AX, imm16", iw("Y16") + [copy("X16", "AX")] + alu(4, 16) + [FIN])

# String instructions. Setup: DLT = +-1 / +-2 from DF, SB = source segment (DS or override), ESB = ES * 16.
# [op 00] once; [op 01] REP / REPE and [op 02] REPNE check CX, then loop in [op 10 c] / [op 20 c] (c = stop).
CX0 = "!" + any_bit("CX", 16)
STOP_CX = cond0("CX0", CX0, "CX is zero")
STOP_E = cond0("CX0_or_NZ", "(" + CX0 + ") | !FLAGS.6", "CX is zero or ZF = 0 (REPE stops)")
STOP_NE = cond0("CX0_or_Z", "(" + CX0 + ") | FLAGS.6", "CX is zero or ZF = 1 (REPNE stops)")
STRINGS = {
    0xA4: ("MOVSB", 8, True, True), 0xA5: ("MOVSW", 16, True, True),
    0xA6: ("CMPSB", 8, True, True), 0xA7: ("CMPSW", 16, True, True),
    0xAA: ("STOSB", 8, False, True), 0xAB: ("STOSW", 16, False, True),
    0xAC: ("LODSB", 8, True, False), 0xAD: ("LODSW", 16, True, False),
    0xAE: ("SCASB", 8, False, True), 0xAF: ("SCASW", 16, False, True),
}
first = True
for opc, (name, w, uses_si, uses_di) in sorted(STRINGS.items()):
    setup = [sub("DLT", "DLT", cin="FLAGS.10")]          # 0000 or FFFF
    if w == 16:
        setup += [shl("DLT"), setr("K16", [0, 2])]
    else:
        setup += [setr("K16", [0, 1])]
    setup.append(orr("DLT", "K16"))                       # +-1 or +-2
    if uses_si:
        setup += dseg("DS")
    if uses_di:
        setup += segbase("ESB", "ES")
    mc([opc], "%s: DLT = %s by DF, segment bases; dispatch on the REP prefix" % (name, "+-1" if w == 8 else "+-2"),
       setup + [setr("IR", [opc]), append("IR", "REPM")],
       "String instructions: [op 00] once, [op 01] REP/REPE, [op 02] REPNE; the repeat loop is "
       "[op 10 stop] (REP, REPE) or [op 20 stop] (REPNE of CMPS/SCAS), all one instruction" if first else None)
    first = False
    rd = rd8 if w == 8 else rd16
    wr = wr8 if w == 8 else wr16
    x, y = ("X8", "Y8") if w == 8 else ("X16", "Y16")
    if name.startswith("MOVS"):
        body = rd("SI", "SB", x) + wr("DI", "ESB", x) + [add("SI", "DLT"), add("DI", "DLT")]
        what = "[ES:DI] = [SB:SI]"
    elif name.startswith("CMPS"):
        body = rd("SI", "SB", x) + rd("DI", "ESB", y) + alu(7, w) + [add("SI", "DLT"), add("DI", "DLT")]
        what = "compare [SB:SI] - [ES:DI]"
    elif name.startswith("STOS"):
        body = ([AL_TO("X8")] if w == 8 else [copy("X16", "AX")]) + wr("DI", "ESB", x) + [add("DI", "DLT")]
        what = "[ES:DI] = " + ("AL" if w == 8 else "AX")
    elif name.startswith("LODS"):
        body = rd("SI", "SB", x) + ([put8(0, "X8")] if w == 8 else [copy("AX", "X16")]) + [add("SI", "DLT")]
        what = ("AL" if w == 8 else "AX") + " = [SB:SI]"
    else:
        body = ([AL_TO("X8")] if w == 8 else [copy("X16", "AX")]) + rd("DI", "ESB", y) + alu(7, w) + [add("DI", "DLT")]
        what = "compare " + ("AL" if w == 8 else "AX") + " - [ES:DI]"
    compares = name.startswith("CMPS") or name.startswith("SCAS")
    mc((opc, 0), "%s once: %s, step the index registers" % (name, what), body + [FIN])
    for repm, loop in ((1, 0x10), (2, 0x20)):
        stop = STOP_CX if not compares else (STOP_E if repm == 1 else STOP_NE)
        pre = "REP" if not compares else ("REPE" if repm == 1 else "REPNE")
        if not compares and repm == 2:
            mc((opc, repm), "REPNE %s = REP %s: stop at once if CX is zero" % (name, name),
               [STOP_CX] + branch((opc, 0x10)))
            continue
        mc((opc, repm), "%s %s: stop at once if CX is zero" % (pre, name), [STOP_CX] + branch((opc, loop)))
        mc((opc, loop, 0), "%s %s: one step, CX -= 1, stop if %s" % (pre, name, "CX = 0" if not compares else
                                                                       ("CX = 0 or ZF = 0" if repm == 1 else
                                                                        "CX = 0 or ZF = 1")),
           body + [dec("CX"), stop] + branch((opc, loop)))
        mc((opc, loop, 1), "%s %s: done" % (pre, name), [FIN])

# ---- MOV r, imm
for r in range(8):
    mc([0xB0 | r], "MOV %s, imm8" % REG8_NAME[r], ib("T8") + [put8(r, "T8"), FIN],
       "MOV register, immediate" if r == 0 else None)
for r in range(8):
    mc([0xB8 | r], "MOV %s, imm16" % REG16[r], iw(REG16[r]) + [FIN])

# ---- returns, LES/LDS, MOV r/m imm, INT
mc([0xC2], "RET imm16 (near, then SP += imm16)", iw("W1") + call_key(POP_KEY, (0xC2, 1)), "Returns")
mc((0xC2, 1), "RET imm16: IP = PV, SP += W1", [copy("IP", "PV"), add("SP", "W1"), FIN])
mc([0xC3], "RET (near)", call_key(POP_KEY, (0xC3, 1)))
mc((0xC3, 1), "RET: IP = PV", [copy("IP", "PV"), FIN])
for opc, sreg in ((0xC4, "ES"), (0xC5, "DS")):
    name = "LES" if sreg == "ES" else "LDS"
    mc([opc], "%s r16, m16:16" % name, modrm(opc, (opc, 1)))
    mc((opc, 1), "%s: the operand must be memory" % name, call(R_MEM, "SEL", (opc, 2)))
    mc((opc, 2), "%s: RW = word at EA, %s = word at EA + 2" % (name, sreg),
       rd16("EA", "SB", "W1") + [copy("OFS", "EA"), inc("OFS"), inc("OFS")] + rd16("OFS", "SB", "W2")
       + [copy("RW", "W1"), copy(sreg, "W2")] + call(R_WGW, "RGF", FIN_KEY))
for w in (8, 16):
    v = W[w]
    opc = 0xC6 if w == 8 else 0xC7
    mc([opc], "MOV r/m%d, imm%d" % (w, w), modrm(opc, (opc, 0x40)))
    mc((opc, 0x40), "MOV r/m, imm: dispatch (only reg 0 is an 8086 form)", group(opc))
    mc((opc, 0), "MOV r/m%d, imm%d: fetch the immediate, write r/m" % (w, w),
       (ib("RMB") if w == 8 else iw("RMW")) + call(v["WR"], "SEL", FIN_KEY))
mc([0xCA], "RETF imm16 (far, then SP += imm16)", iw("W1") + call_key(POP_KEY, (0xCA, 1)))
mc((0xCA, 1), "RETF imm16: IP = PV, pop CS", [copy("IP", "PV")] + call_key(POP_KEY, (0xCA, 2)))
mc((0xCA, 2), "RETF imm16: CS = PV, SP += W1", [copy("CS", "PV"), add("SP", "W1")] + segbase("CSB", "CS") + [FIN])
mc([0xCB], "RETF (far)", call_key(POP_KEY, (0xCB, 1)))
mc((0xCB, 1), "RETF: IP = PV, pop CS", [copy("IP", "PV")] + call_key(POP_KEY, (0xCB, 2)))
mc((0xCB, 2), "RETF: CS = PV", [copy("CS", "PV")] + segbase("CSB", "CS") + [FIN])
mc([0xCC], "INT 3", int_vec(3), "Software interrupts (routine INT [6A ..])")
mc([0xCD], "INT imm8", ib("VEC") + [goto(INT_KEY)])
mc([0xCE], "INTO (INT 4 if OF)", [cond0("O", "FLAGS.11", "OF")] + branch([0xCE]))
mc((0xCE, 0), "INTO: OF clear, nothing", [FIN])
mc((0xCE, 1), "INTO: OF set, INT 4", int_vec(4))
mc([0xCF], "IRET", call_key(POP_KEY, (0xCF, 1)))
mc((0xCF, 1), "IRET: IP = PV, pop CS", [copy("IP", "PV")] + call_key(POP_KEY, (0xCF, 2)))
mc((0xCF, 2), "IRET: CS = PV, pop FLAGS", [copy("CS", "PV")] + call_key(POP_KEY, (0xCF, 3)))
mc((0xCF, 3), "IRET: FLAGS = PV (fixed bits forced)", [copy("FLAGS", "PV")] + FIX_FLAGS + segbase("CSB", "CS") + [FIN])

# ---- shifts and rotates D0..D3. D2/D3 loop CL times in [op, reg*8+2, stop]; D0/D1 run that loop with CNT = 1.
SHIFT = ["ROL", "ROR", "RCL", "RCR", "SHL", "SHR", None, "SAR"]


def shift_ops(n, x, w):
    m = w - 1
    msb, nxt = "%s.%d" % (x, m), "%s.%d" % (x, m - 1)
    pm, p0 = "prev." + msb, "prev.%s.0" % x
    cf_hi = defflag("CF_out_hi_" + x, pm, "FLAGS", CF, "CF = the bit shifted out of the top of " + x)
    cf_lo = defflag("CF_out_lo_" + x, p0, "FLAGS", CF, "CF = the bit shifted out of bit 0 of " + x)
    of_left = defflag("OF_left_" + x, xor(pm, msb), "FLAGS", OF, "OF = new CF xor new top bit")
    of_right = defflag("OF_right_" + x, xor(msb, nxt), "FLAGS", OF, "OF = xor of the two top bits of the result")
    if n == 0:
        return [shl(x), defflag("rol_" + x, pm, x, 0, "ROL: the top bit comes round to bit 0"), cf_hi, of_left]
    if n == 1:
        return [shr(x), defflag("ror_" + x, p0, x, m, "ROR: bit 0 comes round to the top"), cf_lo, of_right]
    if n == 2:
        return [shl(x), defflag("rcl_" + x, "FLAGS.0", x, 0, "RCL: CF into bit 0"), cf_hi, of_left]
    if n == 3:
        return [shr(x), defflag("rcr_" + x, "FLAGS.0", x, m, "RCR: CF into the top bit"), cf_lo, of_right]
    if n == 4:
        return [shl(x), cf_hi, of_left] + szp(x, w)
    if n == 5:
        return [shr(x), cf_lo, defflag("OF_shr_" + x, pm, "FLAGS", OF, "SHR: OF = the old top bit")] + szp(x, w)
    return [shr(x), defflag("sar_" + x, pm, x, m, "SAR: the sign bit stays"), cf_lo, const_flag(OF, 0, "OF")] + szp(x, w)


CNT0 = cond0("CNT0", "!" + any_bit("CNT", 8), "the shift count CNT is zero")
for w in (8, 16):
    v = W[w]
    one, bycl = (0xD0, 0xD2) if w == 8 else (0xD1, 0xD3)
    for opc in (one, bycl):
        mc([opc], "group %02X: shift/rotate r/m%d, %s" % (opc, w, "1" if opc == one else "CL"), modrm(opc, (opc, 0x40)),
           "Shifts and rotates: D0/D1 by 1 run the D2/D3 loop with CNT = 1. CL is used whole; "
           "a count of 0 changes nothing" if opc == 0xD0 else None)
        mc((opc, 0x40), "group %02X: dispatch on the reg field (reg 6 is not an 8086 form)" % opc, group(opc))
    for n in range(8):
        if SHIFT[n] is None:
            continue
        g = n << 3
        mc((one, g), "%s r/m%d, 1: read r/m" % (SHIFT[n], w), call(v["RD"], "SEL", (one, g | 1)))
        mc((one, g | 1), "%s r/m%d, 1: CNT = 1, run the loop of %02X" % (SHIFT[n], w, bycl),
           [copy(v["X"], v["RM"]), setr("CNT", [1]), goto((bycl, g | 2, 0))])
        mc((bycl, g), "%s r/m%d, CL: read r/m" % (SHIFT[n], w), call(v["RD"], "SEL", (bycl, g | 1)))
        mc((bycl, g | 1), "%s r/m%d, CL: CNT = CL; a count of 0 does nothing" % (SHIFT[n], w),
           [copy(v["X"], v["RM"]), copy("CNT", "CX", srcAt=1, n=1), CNT0] + branch((bycl, g | 3)))
        mc((bycl, g | 3, 1), "%s r/m%d, CL: count 0" % (SHIFT[n], w), [FIN])
        mc((bycl, g | 3, 0), "%s r/m%d, CL: start the loop" % (SHIFT[n], w), [goto((bycl, g | 2, 0))])
        mc((bycl, g | 2, 0), "%s r/m%d: shift once, CNT -= 1" % (SHIFT[n], w),
           shift_ops(n, v["X"], w) + [dec("CNT"), CNT0] + branch((bycl, g | 2)))
        mc((bycl, g | 2, 1), "%s r/m%d: write the result" % (SHIFT[n], w),
           [copy(v["RM"], v["X"])] + call(v["WR"], "SEL", FIN_KEY))

# ---- D4..D7
ZERO_Y8 = cond0("Y8_0", "!" + any_bit("Y8", 8), "Y8 (the base) is zero")
mc([0xD4], "AAM imm8 (AH = AL / base, AL = AL mod base)", ib("Y8") + [ZERO_Y8] + branch([0xD4]),
   "AAM / AAD (any base byte), XLAT")
mc((0xD4, 1), "AAM: base 0 is a divide error", DIV_ERROR)
mc((0xD4, 0), "AAM: divide AL by the base",
   [setr("DN", [0] * 5), copy("DN", "AX", dstAt=3, srcAt=1, n=1), setr("DD", [0, 0, 0]), copy("DD", "Y8", dstAt=2),
    setr("CNT", [8])] + div_start((0xD4, 2)))
mc((0xD4, 2), "AAM: AH = quotient, AL = remainder",
   [copy("AX", "DN", dstAt=0, srcAt=4, n=1), copy("X8", "DN", srcAt=2, n=1)] + szp("X8", 8) + [put8(0, "X8"), FIN])
mc([0xD5], "AAD imm8 (AL = AH * base + AL, AH = 0)",
   ib("Y8") + [setr("MA", [0] * 4), copy("MA", "Y8", dstAt=3), setr("MQ", [0, 0]), copy("MQ", "AX", dstAt=1, srcAt=0, n=1),
               setr("MP", [0] * 4), setr("CNT", [8])] + mul_start((0xD5, 1)))
mc((0xD5, 1), "AAD: AL = low byte of the product + AL, AH = 0",
   [copy("X8", "MP", srcAt=3), AL_TO("Y8"), add("X8", "Y8")] + szp("X8", 8)
   + [put8(0, "X8"), setr("K8", [0]), put8(4, "K8"), FIN])
mc([0xD7], "XLAT (AL = byte at DS:BX + AL)",
   [copy("EA", "BX"), setr("K16", [0, 0]), copy("K16", "AX", dstAt=1, srcAt=1, n=1), add("EA", "K16")]
   + dseg("DS") + rd8("EA", "SB", "T8") + [put8(0, "T8"), FIN])
for e in range(8):
    mc([0xD8 | e], "ESC %d (coprocessor escape: decode the operand, do nothing)" % e, modrm(0xD8 | e, FIN_KEY),
       "ESC: no coprocessor" if e == 0 else None)

# ---- loops, I/O, jumps and calls E0..EF
LOOPS = [(0xE0, "LOOPNZ", True, "(" + any_bit("CX", 16) + ") & !FLAGS.6", "CX != 0 and ZF = 0"),
         (0xE1, "LOOPZ", True, "(" + any_bit("CX", 16) + ") & FLAGS.6", "CX != 0 and ZF = 1"),
         (0xE2, "LOOP", True, any_bit("CX", 16), "CX != 0"),
         (0xE3, "JCXZ", False, CX0, "CX is zero")]
for opc, name, dcx, expr, desc in LOOPS:
    mc([opc], "%s rel8 (%sjump if %s)" % (name, "CX -= 1, " if dcx else "", desc),
       ib("T8") + ([dec("CX")] if dcx else []) + [cond0(name, expr, desc)] + branch([opc]),
       "LOOP / JCXZ (CX is decremented first; flags unchanged)" if opc == 0xE0 else None)
    mc((opc, 0), "%s: not taken" % name, [FIN])
    mc((opc, 1), "%s: taken, IP += rel8" % name, TAKE)

PORT8 = ib("T8") + [setr("PORT", [0, 0]), copy("PORT", "T8", dstAt=1)]
mc([0xE4], "IN AL, imm8", PORT8 + [load("PORT", "T8"), put8(0, "T8"), FIN], "Input / output (2-byte port addresses)")
mc([0xE5], "IN AX, imm8", PORT8 + [load("PORT", "T8"), put8(0, "T8"), inc("PORT"), load("PORT", "T8"), put8(4, "T8"), FIN])
mc([0xE6], "OUT imm8, AL", PORT8 + [AL_TO("T8"), store("PORT", "T8"), FIN])
mc([0xE7], "OUT imm8, AX", PORT8 + [AL_TO("T8"), store("PORT", "T8"), inc("PORT"), AH_TO("T8"), store("PORT", "T8"), FIN])
mc([0xEC], "IN AL, DX", [copy("PORT", "DX"), load("PORT", "T8"), put8(0, "T8"), FIN])
mc([0xED], "IN AX, DX", [copy("PORT", "DX"), load("PORT", "T8"), put8(0, "T8"), inc("PORT"), load("PORT", "T8"),
                         put8(4, "T8"), FIN])
mc([0xEE], "OUT DX, AL", [copy("PORT", "DX"), AL_TO("T8"), store("PORT", "T8"), FIN])
mc([0xEF], "OUT DX, AX", [copy("PORT", "DX"), AL_TO("T8"), store("PORT", "T8"), inc("PORT"), AH_TO("T8"),
                          store("PORT", "T8"), FIN])

mc([0xE8], "CALL rel16 (near)", iw("DISP") + [copy("PV", "IP")] + call_key(PUSH_KEY, (0xE8, 1)), "Jumps and calls")
mc((0xE8, 1), "CALL rel16: IP += rel16", [add("IP", "DISP"), FIN])
mc([0xE9], "JMP rel16 (near)", iw("DISP") + [add("IP", "DISP"), FIN])
mc([0xEA], "JMP far seg:off", iw("W1") + iw("W2") + [copy("IP", "W1"), copy("CS", "W2")] + segbase("CSB", "CS") + [FIN])
mc([0xEB], "JMP rel8 (short)", ib("T8") + TAKE)

# ---- F4..FF
mc([0xF4], "HLT (halts for good)", [goto((R_FIN, 1))], "Processor control")
mc([0xF5], "CMC", [defflag("CF_not", "!FLAGS.0", "FLAGS", CF, "complement CF"), FIN])
mc([0xF8], "CLC", [const_flag(CF, 0, "CF"), FIN])
mc([0xF9], "STC", [const_flag(CF, 1, "CF"), FIN])
mc([0xFA], "CLI", [IF0, FIN])
mc([0xFB], "STI", [const_flag(IF, 1, "IF"), FIN])
mc([0xFC], "CLD", [const_flag(DF, 0, "DF"), FIN])
mc([0xFD], "STD", [const_flag(DF, 1, "DF"), FIN])

# Group F6/F7: TEST imm, NOT, NEG, MUL, IMUL, DIV, IDIV
for w in (8, 16):
    v = W[w]
    opc = 0xF6 if w == 8 else 0xF7
    x, y, rm, k = v["X"], v["Y"], v["RM"], v["K"]
    mc([opc], "group %02X: TEST/NOT/NEG/MUL/IMUL/DIV/IDIV r/m%d" % (opc, w), modrm(opc, (opc, 0x40)),
       "Group F6/F7 (reg 1 is not an 8086 form). MUL/IMUL/DIV/IDIV run the loops of [6B]/[6C]" if w == 8 else None)
    mc((opc, 0x40), "group %02X: dispatch on the reg field" % opc, group(opc))
    for n in (0, 2, 3, 4, 5, 6, 7):
        g = n << 3
        mc((opc, g), "%s r/m%d: read r/m" % (["TEST", None, "NOT", "NEG", "MUL", "IMUL", "DIV", "IDIV"][n], w),
           call(v["RD"], "SEL", (opc, g | 1)))
    mc((opc, 0x01), "TEST r/m%d, imm%d" % (w, w),
       (ib(y) if w == 8 else iw(y)) + [copy(x, rm)] + alu(4, w) + [FIN])
    mc((opc, 0x11), "NOT r/m%d (no flags)" % w,
       [setr(k, [0xFF] * (w // 8)), xorr(rm, k)] + call(v["WR"], "SEL", FIN_KEY))
    mc((opc, 0x19), "NEG r/m%d: 0 - operand" % w,
       [copy(y, rm), setr(x, [0] * (w // 8)), sub(x, y)] + flags_sub(x, y, w)
       + [copy(rm, x)] + call(v["WR"], "SEL", FIN_KEY))
    cf_k = defflag("CF_nz_" + k, any_bit(k, w), "FLAGS", CF, "CF = %s is not zero" % k)
    of_k = defflag("OF_nz_" + k, any_bit(k, w), "FLAGS", OF, "OF = %s is not zero" % k)
    if w == 8:
        mc((opc, 0x21), "MUL r/m8: AX = AL * r/m8",
           [setr("MA", [0] * 4), copy("MA", "RMB", dstAt=3), setr("MQ", [0, 0]), copy("MQ", "AX", dstAt=1, srcAt=1, n=1),
            setr("MP", [0] * 4), setr("CNT", [8])] + mul_start((opc, 0x22)))
        mc((opc, 0x22), "MUL r/m8: AX = product, CF = OF = (AH != 0)",
           [copy("AX", "MP", srcAt=2), AH_TO("K8"), cf_k, of_k, FIN])
        mc((opc, 0x29), "IMUL r/m8: MA = r/m8 sign-extended, MQ = AL",
           [setr("MA", [0] * 4), copy("MA", "RMB", dstAt=3), sub("K32", "K32", cin="RMB.7"),
            copy("MA", "K32", dstAt=0, srcAt=0, n=3), setr("MQ", [0, 0]), copy("MQ", "AX", dstAt=1, srcAt=1, n=1),
            setr("MP", [0] * 4), setr("CNT", [8])] + mul_start((opc, 0x2A)))
        mc((opc, 0x2A), "IMUL r/m8: if AL < 0, MP -= MA (now r/m8 * 256); AX = product, CF = OF = (AH != sign of AL)",
           [sub("K32", "K32", cin="AX.7"), andr("K32", "MA"), sub("MP", "K32"), copy("AX", "MP", srcAt=2),
            sub("K8", "K8", cin="AX.7"), AH_TO("Y8"), xorr("K8", "Y8"), cf_k, of_k, FIN])
        mc((opc, 0x31), "DIV r/m8: divide error if AH >= r/m8 (also r/m8 = 0)",
           [AH_TO("X8"), sub("X8", "RMB"), ge_flag("X8", "RMB", 8)] + branch((opc, 0x32)))
        mc((opc, 0x32, 1), "DIV r/m8: divide error (INT 0)", DIV_ERROR)
        mc((opc, 0x32, 0), "DIV r/m8: DN = AH:AL, DD = r/m8, 8 steps",
           [setr("DN", [0] * 5), copy("DN", "AX", dstAt=2), setr("DD", [0, 0, 0]), copy("DD", "RMB", dstAt=2),
            setr("CNT", [8])] + div_start((opc, 0x33)))
        mc((opc, 0x33), "DIV r/m8: AL = quotient, AH = remainder",
           [copy("AX", "DN", dstAt=1, srcAt=4, n=1), copy("AX", "DN", dstAt=0, srcAt=2, n=1), FIN])
        mc((opc, 0x39), "IDIV r/m8: signs, magnitudes |AX| in W1 and |r/m8| in Y8; error if |AH part| >= |r/m8|",
           [setr("SGN", [0]), defflag("sgn0_AX", "AX.15", "SGN", 0, "SGN bit 0 = sign of the dividend"),
            defflag("sgn1_RMB", "RMB.7", "SGN", 1, "SGN bit 1 = sign of the divisor"),
            defflag("sgn2_AX_RMB", xor("AX.15", "RMB.7"), "SGN", 2, "SGN bit 2 = sign of the quotient"),
            copy("W1", "AX")] + cneg("W1", "K16", "SGN.0") + [copy("Y8", "RMB")] + cneg("Y8", "K8", "SGN.1")
           + [copy("X8", "W1", srcAt=0, n=1), sub("X8", "Y8"), ge_flag("X8", "Y8", 8)] + branch((opc, 0x3A)))
        mc((opc, 0x3A, 1), "IDIV r/m8: divide error (INT 0)", DIV_ERROR)
        mc((opc, 0x3A, 0), "IDIV r/m8: unsigned divide of the magnitudes",
           [setr("DN", [0] * 5), copy("DN", "W1", dstAt=2), setr("DD", [0, 0, 0]), copy("DD", "Y8", dstAt=2),
            setr("CNT", [8])] + div_start((opc, 0x3B)))
        mc((opc, 0x3B), "IDIV r/m8: a quotient magnitude above 127 is a divide error",
           [copy("X8", "DN", srcAt=4), cond0("X8_7", "X8.7", "X8 > 127")] + branch((opc, 0x3C)))
        mc((opc, 0x3C, 1), "IDIV r/m8: divide error (INT 0)", DIV_ERROR)
        mc((opc, 0x3C, 0), "IDIV r/m8: AL = signed quotient, AH = remainder with the dividend's sign",
           cneg("X8", "K8", "SGN.2") + [copy("Y8", "DN", srcAt=2, n=1)] + cneg("Y8", "K8", "SGN.0")
           + [put8(0, "X8"), put8(4, "Y8"), FIN])
    else:
        mc((opc, 0x21), "MUL r/m16: DX:AX = AX * r/m16",
           [setr("MA", [0] * 4), copy("MA", "RMW", dstAt=2), copy("MQ", "AX"), setr("MP", [0] * 4), setr("CNT", [16])]
           + mul_start((opc, 0x22)))
        mc((opc, 0x22), "MUL r/m16: DX:AX = product, CF = OF = (DX != 0)",
           [copy("DX", "MP", srcAt=0, n=2), copy("AX", "MP", srcAt=2), copy("K16", "DX"), cf_k, of_k, FIN])
        mc((opc, 0x29), "IMUL r/m16: MA = r/m16 sign-extended, MQ = AX",
           [setr("MA", [0] * 4), copy("MA", "RMW", dstAt=2), sub("K16", "K16", cin="RMW.15"), copy("MA", "K16", dstAt=0),
            copy("MQ", "AX"), setr("MP", [0] * 4), setr("CNT", [16])] + mul_start((opc, 0x2A)))
        mc((opc, 0x2A), "IMUL r/m16: if AX < 0, MP -= MA (now r/m16 * 65536); DX:AX = product, "
                        "CF = OF = (DX != sign of AX)",
           [sub("K32", "K32", cin="AX.15"), andr("K32", "MA"), sub("MP", "K32"), copy("DX", "MP", srcAt=0, n=2),
            copy("AX", "MP", srcAt=2), sub("K16", "K16", cin="AX.15"), xorr("K16", "DX"), cf_k, of_k, FIN])
        mc((opc, 0x31), "DIV r/m16: divide error if DX >= r/m16 (also r/m16 = 0)",
           [copy("W1", "DX"), sub("W1", "RMW"), ge_flag("W1", "RMW", 16)] + branch((opc, 0x32)))
        mc((opc, 0x32, 1), "DIV r/m16: divide error (INT 0)", DIV_ERROR)
        mc((opc, 0x32, 0), "DIV r/m16: DN = DX:AX, DD = r/m16, 16 steps",
           [setr("DN", [0] * 5), copy("DN", "DX", dstAt=1), copy("DN", "AX", dstAt=3), setr("DD", [0, 0, 0]),
            copy("DD", "RMW", dstAt=1), setr("CNT", [16])] + div_start((opc, 0x33)))
        mc((opc, 0x33), "DIV r/m16: AX = quotient, DX = remainder",
           [copy("AX", "DN", srcAt=3), copy("DX", "DN", srcAt=1, n=2), FIN])
        mc((opc, 0x39), "IDIV r/m16: signs, magnitudes |DX:AX| in MA and |r/m16| in W2; error if |DX part| >= |r/m16|",
           [setr("SGN", [0]), defflag("sgn0_DX", "DX.15", "SGN", 0, "SGN bit 0 = sign of the dividend"),
            defflag("sgn1_RMW", "RMW.15", "SGN", 1, "SGN bit 1 = sign of the divisor"),
            defflag("sgn2_DX_RMW", xor("DX.15", "RMW.15"), "SGN", 2, "SGN bit 2 = sign of the quotient"),
            copy("MA", "DX", dstAt=0), copy("MA", "AX", dstAt=2)] + cneg("MA", "K32", "SGN.0")
           + [copy("W2", "RMW")] + cneg("W2", "K16", "SGN.1")
           + [copy("W1", "MA", srcAt=0, n=2), sub("W1", "W2"), ge_flag("W1", "W2", 16)] + branch((opc, 0x3A)))
        mc((opc, 0x3A, 1), "IDIV r/m16: divide error (INT 0)", DIV_ERROR)
        mc((opc, 0x3A, 0), "IDIV r/m16: unsigned divide of the magnitudes",
           [setr("DN", [0] * 5), copy("DN", "MA", dstAt=1), setr("DD", [0, 0, 0]), copy("DD", "W2", dstAt=1),
            setr("CNT", [16])] + div_start((opc, 0x3B)))
        mc((opc, 0x3B), "IDIV r/m16: a quotient magnitude above 32767 is a divide error",
           [copy("W1", "DN", srcAt=3), cond0("W1_15", "W1.15", "W1 > 32767")] + branch((opc, 0x3C)))
        mc((opc, 0x3C, 1), "IDIV r/m16: divide error (INT 0)", DIV_ERROR)
        mc((opc, 0x3C, 0), "IDIV r/m16: AX = signed quotient, DX = remainder with the dividend's sign",
           cneg("W1", "K16", "SGN.2") + [copy("W2", "DN", srcAt=1, n=2)] + cneg("W2", "K16", "SGN.0")
           + [copy("AX", "W1"), copy("DX", "W2"), FIN])

# Group FE/FF: INC, DEC (FE: only these), CALL, CALL far, JMP, JMP far, PUSH
for w in (8, 16):
    v = W[w]
    opc = 0xFE if w == 8 else 0xFF
    mc([opc], "group %02X: INC/DEC r/m%d%s" % (opc, w, "" if w == 8 else ", CALL/JMP (near, far), PUSH r/m16"),
       modrm(opc, (opc, 0x40)), "Group FE/FF" if w == 8 else None)
    mc((opc, 0x40), "group %02X: dispatch on the reg field" % opc, group(opc))
    for n, down in ((0, False), (1, True)):
        name = "DEC" if down else "INC"
        g = n << 3
        mc((opc, g), "%s r/m%d: read r/m" % (name, w), call(v["RD"], "SEL", (opc, g | 1)))
        mc((opc, g | 1), "%s r/m%d (CF unchanged)" % (name, w),
           [copy(v["X"], v["RM"])] + inc_dec(down, v["X"], w) + [copy(v["RM"], v["X"])] + call(v["WR"], "SEL", FIN_KEY))
mc((0xFF, 0x10), "CALL r/m16 (near indirect): read r/m", call(R_RDW, "SEL", (0xFF, 0x11)))
mc((0xFF, 0x11), "CALL r/m16: push IP", [copy("W1", "RMW"), copy("PV", "IP")] + call_key(PUSH_KEY, (0xFF, 0x12)))
mc((0xFF, 0x12), "CALL r/m16: IP = target", [copy("IP", "W1"), FIN])
FAR_PTR = (rd16("EA", "SB", "W1") + [copy("OFS", "EA"), inc("OFS"), inc("OFS")] + rd16("OFS", "SB", "W2"))
mc((0xFF, 0x18), "CALL m16:16 (far indirect): the operand must be memory", call(R_MEM, "SEL", (0xFF, 0x19)))
mc((0xFF, 0x19), "CALL m16:16: W1 = offset, W2 = segment; push CS", FAR_PTR + [copy("PV", "CS")]
   + call_key(PUSH_KEY, (0xFF, 0x1A)))
mc((0xFF, 0x1A), "CALL m16:16: push IP", [copy("PV", "IP")] + call_key(PUSH_KEY, (0xFF, 0x1B)))
mc((0xFF, 0x1B), "CALL m16:16: CS:IP = W2:W1", [copy("IP", "W1"), copy("CS", "W2")] + segbase("CSB", "CS") + [FIN])
mc((0xFF, 0x20), "JMP r/m16 (near indirect): read r/m", call(R_RDW, "SEL", (0xFF, 0x21)))
mc((0xFF, 0x21), "JMP r/m16: IP = target", [copy("IP", "RMW"), FIN])
mc((0xFF, 0x28), "JMP m16:16 (far indirect): the operand must be memory", call(R_MEM, "SEL", (0xFF, 0x29)))
mc((0xFF, 0x29), "JMP m16:16: CS:IP = word at EA + 2 : word at EA",
   FAR_PTR + [copy("IP", "W1"), copy("CS", "W2")] + segbase("CSB", "CS") + [FIN])
mc((0xFF, 0x30), "PUSH r/m16: read r/m", call(R_RDW, "SEL", (0xFF, 0x31)))
mc((0xFF, 0x31), "PUSH r/m16: branch on the operand (SEL), since PUSH SP is special",
   [setr("IR", [0xFF, 0x32]), op("Append", reg="IR", src="SEL")])
for sel in range(9):
    if sel == 4:
        # FF /6 with SP, like PUSH SP (54): pushes SP after the decrement, as the 8086 does
        ops = [dec("SP"), dec("SP"), copy("PV", "SP"), inc("SP"), inc("SP")]
        text = "PUSH SP (r/m form): push SP after the decrement"
    else:
        ops = [copy("PV", "RMW")]
        text = "PUSH r/m16: push it" + (" (memory)" if sel == 8 else " (%s)" % REG16[sel])
    mc((0xFF, 0x32, sel), text, ops + call_key(PUSH_KEY, FIN_KEY))

# Every documented opcode has a list; the undocumented ones don't
UNDOC = {0x0F, 0xC0, 0xC1, 0xC8, 0xC9, 0xD6, 0xF1} | set(range(0x60, 0x70))
for b in range(256):
    assert ((b,) in MICRO) == (b not in UNDOC), "%02X" % b

# --------------------------------------------------------------------------- assembler rules

ASM_CLASSES = []


def asm_class_names(name, mapping):
    ASM_CLASSES.append("    %s: {%s}" % (name, ", ".join("%s: %d" % kv for kv in mapping)))


asm_class_names("r8", [(n, i) for i, n in enumerate(REG8_NAME)])
asm_class_names("r16", [(n, i) for i, n in enumerate(REG16)])
asm_class_names("sreg", [(n, i) for i, n in enumerate(SREG)])
asm_class_names("sregw", [(n, i) for i, n in enumerate(SREG) if n != "CS"])
STROPS = [(STRINGS[k][0], k) for k in sorted(STRINGS)]
ASM_CLASSES.append("    strop: {%s}" % ", ".join("%s: 0x%02X" % kv for kv in STROPS))


def alt(match, fields=None, tail=None, prefix=None):
    parts = ['match: "%s"' % match]
    if fields:
        parts.append("fields: {%s}" % ", ".join("%s: %s" % kv for kv in fields.items()))
    if tail:
        parts.append('tail: "%s"' % tail)
    if prefix:
        parts.append('prefix: "%s"' % prefix)
    return "      - {" + ", ".join(parts) + "}"


def asm_alt_class(name, alts, comment):
    ASM_CLASSES.append("    %s:                          # %s" % (name, comment))
    ASM_CLASSES.extend(alts)


ea = []
for rm in range(8):
    t = EA_TEXT[rm]
    if rm == 6:
        ea.append(alt("[BP]", {"mod": 1, "rm": 6}, "0x00"))
    else:
        ea.append(alt("[%s]" % t, {"mod": 0, "rm": rm}))
    ea.append(alt("[%s{d}]" % t, {"mod": 1, "rm": rm}, "d`8s"))
    ea.append(alt("[%s{d}]" % t, {"mod": 2, "rm": rm}, "le(d`16)"))
ea.append(alt("[{d}]", {"mod": 0, "rm": 6}, "le(d`16)"))
asm_alt_class("ea", ea, "a memory operand: mod and r/m fields, displacement as the tail ([BP] is BP+0)")
asm_alt_class("mem", [alt("{s:sreg}:{m:ea}", {"mod": "m.mod", "rm": "m.rm"}, "m.tail", "0b001 s`2 0b110"),
                      alt("{m:ea}", {"mod": "m.mod", "rm": "m.rm"}, "m.tail")],
              "optionally with a segment override prefix (ES:[BX])")
SIZED = {"rm8": ("r8", "BYTE PTR", True), "rm16": ("r16", "WORD PTR", True),
         "erm8": ("r8", "BYTE PTR", False), "erm16": ("r16", "WORD PTR", False)}
for cls, (rcls, ptr, plain) in SIZED.items():
    alts = [alt("{r:%s}" % rcls, {"mod": 3, "rm": "r"}),
            alt("%s {m:mem}" % ptr, {"mod": "m.mod", "rm": "m.rm"}, "m.tail")]
    if plain:
        alts.append(alt("{m:mem}", {"mod": "m.mod", "rm": "m.rm"}, "m.tail"))
    asm_alt_class(cls, alts, ("register or memory" if plain else "register or " + ptr + " memory (size not given by a register)"))
asm_alt_class("wmem", [alt("WORD PTR {m:mem}", {"mod": "m.mod", "rm": "m.rm"}, "m.tail"),
                       alt("{m:mem}", {"mod": "m.mod", "rm": "m.rm"}, "m.tail")], "word memory")
asm_alt_class("dmem", [alt("DWORD PTR {m:mem}", {"mod": "m.mod", "rm": "m.rm"}, "m.tail"),
                       alt("{m:mem}", {"mod": "m.mod", "rm": "m.rm"}, "m.tail")], "doubleword memory (LDS, LES)")


def modrm_enc(opc, rm_name, reg):
    """Opcode byte, ModRM (reg = a constant 0..7 or a field name), then the displacement."""
    regbits = "0b" + format(reg, "03b") if isinstance(reg, int) else reg + "`3"
    return "0x%02X %s.mod`2 %s %s.rm`3 %s.tail" % (opc, rm_name, regbits, rm_name, rm_name)


REL8 = "(((a-$next+0x8000)&0xFFFF)-0x8000)`8s"
REL16 = "le(((a-$next)&0xFFFF)`16)"

ASM_RULES = []
R = ASM_RULES.append
for n in range(8):
    M, b = ALU[n], n << 3
    R("%s AL,{n} => 0x%02X n`8" % (M, b | 4))
    R("%s AX,{n} => 0x%02X le(n`16)" % (M, b | 5))
    R("%s {d:rm8},{s:r8} => %s" % (M, modrm_enc(b, "d", "s")))
    R("%s {d:rm16},{s:r16} => %s" % (M, modrm_enc(b | 1, "d", "s")))
    R("%s {d:r8},{s:rm8} => %s" % (M, modrm_enc(b | 2, "s", "d")))
    R("%s {d:r16},{s:rm16} => %s" % (M, modrm_enc(b | 3, "s", "d")))
    R("%s {d:erm8},{n} => %s n`8" % (M, modrm_enc(0x80, "d", n)))
    R("%s {d:erm16},{n} => %s n`8s" % (M, modrm_enc(0x83, "d", n)))
    R("%s {d:erm16},{n} => %s le(n`16)" % (M, modrm_enc(0x81, "d", n)))
R("MOV AL,[{a}] => 0xA0 le(a`16)")
R("MOV AX,[{a}] => 0xA1 le(a`16)")
R("MOV [{a}],AL => 0xA2 le(a`16)")
R("MOV [{a}],AX => 0xA3 le(a`16)")
R("MOV {d:rm8},{s:r8} => " + modrm_enc(0x88, "d", "s"))
R("MOV {d:rm16},{s:r16} => " + modrm_enc(0x89, "d", "s"))
R("MOV {d:r8},{s:rm8} => " + modrm_enc(0x8A, "s", "d"))
R("MOV {d:r16},{s:rm16} => " + modrm_enc(0x8B, "s", "d"))
R("MOV {d:rm16},{s:sreg} => " + modrm_enc(0x8C, "d", "s"))
R("MOV {s:sregw},{d:rm16} => " + modrm_enc(0x8E, "d", "s"))
R("MOV {d:r8},{n} => 0b10110 d`3 n`8")
R("MOV {d:r16},{n} => 0b10111 d`3 le(n`16)")
R("MOV {d:erm8},{n} => %s n`8" % modrm_enc(0xC6, "d", 0))
R("MOV {d:erm16},{n} => %s le(n`16)" % modrm_enc(0xC7, "d", 0))
R("TEST AL,{n} => 0xA8 n`8")
R("TEST AX,{n} => 0xA9 le(n`16)")
R("TEST {d:rm8},{s:r8} => " + modrm_enc(0x84, "d", "s"))
R("TEST {s:r8},{d:rm8} => " + modrm_enc(0x84, "d", "s"))
R("TEST {d:rm16},{s:r16} => " + modrm_enc(0x85, "d", "s"))
R("TEST {s:r16},{d:rm16} => " + modrm_enc(0x85, "d", "s"))
R("TEST {d:erm8},{n} => %s n`8" % modrm_enc(0xF6, "d", 0))
R("TEST {d:erm16},{n} => %s le(n`16)" % modrm_enc(0xF7, "d", 0))
# XCHG with AX uses 87 too, so the operands keep the order they were written in (90+r disassembles as AX, r)
R("XCHG {d:rm8},{s:r8} => " + modrm_enc(0x86, "d", "s"))
R("XCHG {s:r8},{d:rm8} => " + modrm_enc(0x86, "d", "s"))
R("XCHG {d:rm16},{s:r16} => " + modrm_enc(0x87, "d", "s"))
R("XCHG {s:r16},{d:rm16} => " + modrm_enc(0x87, "d", "s"))
R("LEA {r:r16},{m:wmem} => " + modrm_enc(0x8D, "m", "r"))
R("LDS {r:r16},{m:dmem} => " + modrm_enc(0xC5, "m", "r"))
R("LES {r:r16},{m:dmem} => " + modrm_enc(0xC4, "m", "r"))
R("INC {r:r16} => 0b01000 r`3")
R("DEC {r:r16} => 0b01001 r`3")
R("INC {d:erm8} => " + modrm_enc(0xFE, "d", 0))
R("DEC {d:erm8} => " + modrm_enc(0xFE, "d", 1))
R("INC {d:erm16} => " + modrm_enc(0xFF, "d", 0))
R("DEC {d:erm16} => " + modrm_enc(0xFF, "d", 1))
for n, M in ((2, "NOT"), (3, "NEG"), (4, "MUL"), (5, "IMUL"), (6, "DIV"), (7, "IDIV")):
    R("%s {d:erm8} => %s" % (M, modrm_enc(0xF6, "d", n)))
    R("%s {d:erm16} => %s" % (M, modrm_enc(0xF7, "d", n)))
for n, M in ((0, "ROL"), (1, "ROR"), (2, "RCL"), (3, "RCR"), (4, "SHL"), (4, "SAL"), (5, "SHR"), (7, "SAR")):
    R("%s {d:erm8},1 => %s" % (M, modrm_enc(0xD0, "d", n)))
    R("%s {d:erm16},1 => %s" % (M, modrm_enc(0xD1, "d", n)))
    R("%s {d:erm8},CL => %s" % (M, modrm_enc(0xD2, "d", n)))
    R("%s {d:erm16},CL => %s" % (M, modrm_enc(0xD3, "d", n)))
R("PUSH {r:r16} => 0b01010 r`3")
R("PUSH {s:sreg} => 0b000 s`2 0b110")
R("PUSH {m:wmem} => " + modrm_enc(0xFF, "m", 6))
R("POP {r:r16} => 0b01011 r`3")
R("POP {s:sregw} => 0b000 s`2 0b111")
R("POP {m:wmem} => " + modrm_enc(0x8F, "m", 0))
R("PUSHF => 0x9C")
R("POPF => 0x9D")
for M, opc in (("JO", 0x70), ("JNO", 0x71), ("JB", 0x72), ("JC", 0x72), ("JNAE", 0x72), ("JNB", 0x73), ("JAE", 0x73),
               ("JNC", 0x73), ("JZ", 0x74), ("JE", 0x74), ("JNZ", 0x75), ("JNE", 0x75), ("JBE", 0x76), ("JNA", 0x76),
               ("JA", 0x77), ("JNBE", 0x77), ("JS", 0x78), ("JNS", 0x79), ("JP", 0x7A), ("JPE", 0x7A), ("JNP", 0x7B),
               ("JPO", 0x7B), ("JL", 0x7C), ("JNGE", 0x7C), ("JGE", 0x7D), ("JNL", 0x7D), ("JLE", 0x7E), ("JNG", 0x7E),
               ("JG", 0x7F), ("JNLE", 0x7F), ("LOOPNZ", 0xE0), ("LOOPNE", 0xE0), ("LOOPZ", 0xE1), ("LOOPE", 0xE1),
               ("LOOP", 0xE2), ("JCXZ", 0xE3)):
    R("%s {a} => 0x%02X %s" % (M, opc, REL8))
R("JMP SHORT {a} => 0xEB " + REL8)
R("JMP NEAR {a} => 0xE9 " + REL16)
R("JMP {s}:{o} => 0xEA le(o`16) le(s`16)")
R("JMP {r:r16} => 0xFF 0b11100 r`3")
R("JMP WORD PTR {m:mem} => " + modrm_enc(0xFF, "m", 4))
R("JMP DWORD PTR {m:mem} => " + modrm_enc(0xFF, "m", 5))
R("JMP {m:mem} => " + modrm_enc(0xFF, "m", 4))
R("JMP {a} => 0xEB " + REL8)
R("JMP {a} => 0xE9 " + REL16)
R("CALL {s}:{o} => 0x9A le(o`16) le(s`16)")
R("CALL {r:r16} => 0xFF 0b11010 r`3")
R("CALL WORD PTR {m:mem} => " + modrm_enc(0xFF, "m", 2))
R("CALL DWORD PTR {m:mem} => " + modrm_enc(0xFF, "m", 3))
R("CALL {m:mem} => " + modrm_enc(0xFF, "m", 2))
R("CALL NEAR {a} => 0xE8 " + REL16)
R("CALL {a} => 0xE8 " + REL16)
R("RET => 0xC3")
R("RET {n} => 0xC2 le(n`16)")
R("RETF => 0xCB")
R("RETF {n} => 0xCA le(n`16)")
R("INT 3 => 0xCC")
R("INT {n} => 0xCD n`8u")
R("INTO => 0xCE")
R("IRET => 0xCF")
for name, opc in STROPS:
    R("%s => 0x%02X" % (name, opc))
for M, opc in (("REP", 0xF3), ("REPE", 0xF3), ("REPZ", 0xF3), ("REPNE", 0xF2), ("REPNZ", 0xF2)):
    R("%s {x:strop} => 0x%02X x`8" % (M, opc))
for s in range(4):
    R("%s: {x:strop} => 0x%02X x`8" % (SREG[s], 0x26 | (s << 3)))
    R("%s: XLAT => 0x%02X 0xD7" % (SREG[s], 0x26 | (s << 3)))
R("IN AL,DX => 0xEC")
R("IN AX,DX => 0xED")
R("IN AL,{p} => 0xE4 p`8u")
R("IN AX,{p} => 0xE5 p`8u")
R("OUT DX,AL => 0xEE")
R("OUT DX,AX => 0xEF")
R("OUT {p},AL => 0xE6 p`8u")
R("OUT {p},AX => 0xE7 p`8u")
for M, opc in (("NOP", 0x90), ("XLAT", 0xD7), ("XLATB", 0xD7), ("LAHF", 0x9F), ("SAHF", 0x9E), ("CBW", 0x98),
               ("CWD", 0x99), ("CLC", 0xF8), ("STC", 0xF9), ("CMC", 0xF5), ("CLI", 0xFA), ("STI", 0xFB), ("CLD", 0xFC),
               ("STD", 0xFD), ("AAA", 0x37), ("AAS", 0x3F), ("DAA", 0x27), ("DAS", 0x2F), ("WAIT", 0x9B),
               ("HLT", 0xF4)):
    R("%s => 0x%02X" % (M, opc))
R("AAM => 0xD4 0x0A")
R("AAM {n} => 0xD4 n`8u")
R("AAD => 0xD5 0x0A")
R("AAD {n} => 0xD5 n`8u")
R("ESC {n},{m:rm16} => 0b11011 (n>>3)`3u m.mod`2 (n&7)`3u m.rm`3 m.tail")
# LOCK before any instruction, then prefixes on their own line
for rule in list(ASM_RULES):
    R("LOCK " + rule.replace(" => ", " => 0xF0 ", 1))
R("LOCK => 0xF0")
for M, opc in (("REP", 0xF3), ("REPE", 0xF3), ("REPZ", 0xF3), ("REPNE", 0xF2), ("REPNZ", 0xF2)):
    R("%s => 0x%02X" % (M, opc))
for s in range(4):
    R("%s: => 0x%02X" % (SREG[s], 0x26 | (s << 3)))

# --------------------------------------------------------------------------- registers

REGISTERS = [
    ("AX", 2, False, None, None, "accumulator; AL = byte 1, AH = byte 0"),
    ("BX", 2, False, None, None, "base; BL / BH"),
    ("CX", 2, False, None, None, "count; CL / CH"),
    ("DX", 2, False, None, None, "data; DL / DH"),
    ("SP", 2, False, None, None, "stack pointer (in SS)"),
    ("BP", 2, False, None, None, "base pointer (addresses SS by default)"),
    ("SI", 2, False, None, None, "source index"),
    ("DI", 2, False, None, None, "destination index (strings: in ES)"),
    ("CS", 2, False, None, None, "code segment"),
    ("DS", 2, False, None, None, "data segment"),
    ("SS", 2, False, None, None, "stack segment"),
    ("ES", 2, False, None, None, "extra segment"),
    ("IP", 2, False, None, [0x01, 0x00], "instruction pointer (in CS)"),
    ("FLAGS", 2, False, "{11: OF, 10: DF, 9: IF, 8: TF, 7: SF, 6: ZF, 4: AF, 2: PF, 0: CF}", [0xF0, 0x02],
     "bits 15..12 and 1 are always 1, 5 and 3 always 0"),
    ("IR", 0, True, None, None, "instruction register: the opcode, or a routine / stage key"),
    ("PC", 3, True, None, [0x00, 0x01, 0x00], "CS*16 + IP at each instruction boundary (the listing's address)"),
    ("CSB", 3, True, None, None, "CS * 16, for instruction fetch"),
    ("FA", 3, True, None, None, "fetch address CSB + IP"),
    ("O3", 3, True, None, None, "an offset as a 3-byte number (byte 0 is never written: always 0)"),
    ("PA", 3, True, None, None, "physical address of a memory access"),
    ("REPM", 1, True, None, None, "REP prefix: 0 none, 1 REP/REPE, 2 REPNE"),
    ("OVR", 2, True, None, None, "segment override: its value, or 0"),
    ("NOVR", 2, True, None, [0xFF, 0xFF], "FFFF without a segment override, 0 with one (SEG = default & NOVR | OVR)"),
    ("MODRM", 1, True, None, None, "the ModRM byte"),
    ("MRM", 1, True, None, None, "ModRM & C7: mod and r/m (selects the EA routine)"),
    ("RGF", 1, True, None, None, "ModRM & 38: the reg field * 8"),
    ("SEL", 1, True, None, None, "r/m operand: register 0..7, or 8 = memory at SB:EA"),
    ("EA", 2, True, None, None, "effective address (offset) of the memory operand"),
    ("DISP", 2, True, None, None, "displacement, sign-extended; jump displacement"),
    ("SEG", 2, True, None, None, "segment of the memory operand"),
    ("SB", 3, True, None, None, "SEG * 16"),
    ("OFS", 2, True, None, None, "offset of the second byte of a word (16-bit wrap)"),
    ("T8", 1, True, None, None, "byte to or from memory"),
    ("RMB", 1, True, None, None, "r/m operand, byte"),
    ("RMW", 2, True, None, None, "r/m operand, word"),
    ("RB", 1, True, None, None, "reg-field operand, byte"),
    ("RW", 2, True, None, None, "reg-field operand, word"),
    ("X8", 1, True, None, None, "ALU destination, byte"),
    ("Y8", 1, True, None, None, "ALU source, byte"),
    ("X16", 2, True, None, None, "ALU destination, word"),
    ("Y16", 2, True, None, None, "ALU source, word"),
    ("K8", 1, True, None, None, "constant or mask, byte"),
    ("K16", 2, True, None, None, "constant or mask, word"),
    ("K32", 4, True, None, None, "mask, doubleword"),
    ("W1", 2, True, None, None, "word temporary (far pointer offset, swap, ...)"),
    ("W2", 2, True, None, None, "word temporary (far pointer segment, ...)"),
    ("PV", 2, True, None, None, "value pushed or popped"),
    ("SSB", 3, True, None, None, "SS * 16"),
    ("ESB", 3, True, None, None, "ES * 16 (string destination)"),
    ("DLT", 2, True, None, None, "string step: +-1 or +-2 by DF"),
    ("RETK", 2, True, None, None, "return key: the list a routine continues at"),
    ("COND", 1, True, None, None, "condition bit to branch on (bit 0)"),
    ("LCOND", 1, True, None, None, "loop condition bits (multiply/divide)"),
    ("CNT", 1, True, None, None, "loop count"),
    ("PORT", 2, True, None, None, "I/O port address"),
    ("VEC", 1, True, None, None, "interrupt type"),
    ("VA", 3, True, None, None, "address in the interrupt vector table"),
    ("TC", 1, True, None, None, "decimal adjust correction (06, 60, 66)"),
    ("MA", 4, True, None, None, "multiplicand (doubles each step); |dividend| for IDIV"),
    ("MQ", 2, True, None, None, "multiplier (halves each step)"),
    ("MP", 4, True, None, None, "product"),
    ("DN", 5, True, None, None, "division: remainder (bytes 0..2) and dividend / quotient bits (bytes 3..4)"),
    ("DD", 3, True, None, None, "divisor"),
    ("DT", 3, True, None, None, "trial remainder"),
    ("SGN", 1, True, None, None, "IDIV signs: bit 0 dividend, 1 divisor, 2 quotient"),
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
    w("# GENERATED by tools/gen/gen8086.py -- edit the generator, then run `make gen`.")
    w("# The Intel 8086 as a SimpleCPUsim machine: every documented instruction, run as micro-ops.")
    w("# Notes and project rules: docs/cpu/8086.md (and docs/cpu/8086-contract.md)")
    w("name: Intel 8086")
    w("description: >-")
    w("  The Intel 8086 (1978): every documented instruction, segments, string instructions with REP,")
    w("  MUL/DIV as shift loops, interrupts through the vector table at 00000H. Memory has 20-bit (3-byte)")
    w("  addresses, I/O ports 2-byte addresses. Hidden registers are what the microcode works with;")
    w("  opcode lists call shared routines (ModRM decoding, operand read/write, push/pop) through IR.")
    w("")
    w("cpu:")
    w("  endianness: BIG          # registers hold the high byte first; memory order is up to the microcode")
    w("  ir: IR")
    w("  pc: PC")
    w("  spaces: {3: Memory, 2: I/O ports}")
    w("")
    w("registers:")
    for name, size, hidden, bits, init, comment in REGISTERS:
        parts = ["name: " + name, "size: %d" % size]
        if hidden:
            parts.append("hidden: true")
        if init:
            parts.append("init: [" + ", ".join("0x%02X" % x for x in init) + "]")
        if bits:
            parts.append("bits: " + bits)
        line = "  - {" + ", ".join(parts) + "}"
        if comment:
            line = line.ljust(50) + " # " + comment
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
        w("  " + (hexkey(key) + ":").ljust(20) + "# " + comment)
        for o_ in ops:
            w("    - " + o_)
    w("")
    w("assembler:")
    w("  space: 3")
    w("  classes:")
    o.extend(ASM_CLASSES)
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
    print("wrote %s: %d microcode lists, %d flags, %d assembler rules"
          % (os.path.relpath(OUT), len(MICRO), len(FLAGS), len(ASM_RULES)))


if __name__ == "__main__":
    main()
