package sim.ref;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntUnaryOperator;

/**
 * An independent Intel 8086 reference emulator (test tree only), written from Intel's
 * <i>8086 Family User's Manual</i> (9800722-03, October 1979) and the project contract
 * (docs/cpu/8086-contract.md), without looking at the YAML microcode. One {@link #step()} runs one whole
 * instruction: its prefixes and, for a REP string instruction, every repetition.
 *
 * Sources and the places where the contract or a project choice decides are listed in
 * docs/cpu/8086-reference.md. In short:
 * - FLAGS bits 15..12 and 1 always read 1, bits 5 and 3 always 0 (reset value F002H).
 * - Undocumented forms (contract section 3) throw {@link BadOpcode} before changing any state.
 * - HLT halts for good; IP then points after the HLT. WAIT, LOCK and ESC do nothing; TF has no effect.
 * - INT n / INT 3 / INTO / divide error push FLAGS, CS, IP, clear IF and TF, then load IP and CS from n*4.
 * - Divide error (DIV/IDIV overflow or by 0, AAM 0) is INT 0 with the IP after the instruction; IDIV quotients
 *   are limited to -127..127 / -32767..32767; the destination registers keep their values.
 * - PUSH SP pushes the decremented SP; POP SP loads the popped word.
 * - Shifts and rotates use the whole CL; a count of 0 changes nothing.
 * - {@link #undefined} is the set of flags the manual leaves undefined after the last instruction.
 *
 * Memory is 1 MiB of bytes (physical address = segment * 16 + offset, 20 bits); I/O has 65536 byte ports.
 * A cell that was never written reads through {@link #memBackground} / {@link #portBackground}, or throws
 * {@link UnsetRead} when that is null.
 */
public final class I8086 {

    public static final int CF = 0x001, PF = 0x004, AF = 0x010, ZF = 0x040, SF = 0x080,
            TF = 0x100, IF = 0x200, DF = 0x400, OF = 0x800;
    /** The six arithmetic flags. */
    public static final int ARITH = OF | SF | ZF | AF | PF | CF;
    /** FLAGS bits that can change, and the value of the fixed ones. */
    public static final int WRITABLE = 0x0FD5, FIXED = 0xF002;

    /** Reading memory or a port that was never written, with no background function. */
    public static final class UnsetRead extends RuntimeException {
        public UnsetRead(String m) { super(m); }
    }

    /** An undocumented opcode or ModR/M form (contract section 3). */
    public static final class BadOpcode extends RuntimeException {
        public BadOpcode(String m) { super(m); }
    }

    public int ax, bx, cx, dx, sp, bp, si, di;
    public int cs, ds, ss, es, ip;
    public int flags = FIXED;
    public boolean halted;

    /** Flags whose value the manual leaves undefined after the last step (compare with ~undefined). */
    public int undefined;
    /** The last step had a REP prefix before a non-string instruction (not specified by the contract). */
    public boolean unspecified;

    /** Physical memory, -1 = never written. */
    public final int[] mem = new int[1 << 20];
    /** I/O ports, -1 = never written. */
    public final int[] port = new int[1 << 16];
    public IntUnaryOperator memBackground, portBackground;

    /** Physical addresses and ports written by the last step. */
    public final List<Integer> writes = new ArrayList<>();
    public final List<Integer> portWrites = new ArrayList<>();
    /** Bits of a byte written by the last step that hold undefined flags (the FLAGS pushed by a divide error). */
    public final Map<Integer, Integer> undefinedBits = new LinkedHashMap<>();

    public I8086() {
        Arrays.fill(mem, -1);
        Arrays.fill(port, -1);
    }

    // ------------------------------------------------------------------ memory and ports

    public static int phys(int seg, int off) {
        return (((seg & 0xFFFF) << 4) + (off & 0xFFFF)) & 0xFFFFF;
    }

    /** The byte at a physical address (background if never written). */
    public int peek(int addr) {
        addr &= 0xFFFFF;
        int v = mem[addr];
        if (v >= 0) return v;
        if (memBackground != null) return memBackground.applyAsInt(addr) & 0xFF;
        throw new UnsetRead(String.format("memory %05XH", addr));
    }

    public int peekPort(int p) {
        p &= 0xFFFF;
        int v = port[p];
        if (v >= 0) return v;
        if (portBackground != null) return portBackground.applyAsInt(p) & 0xFF;
        throw new UnsetRead(String.format("port %04XH", p));
    }

    /** Put bytes at a physical address without logging (test setup). */
    public void poke(int addr, int... bytes) {
        for (int i = 0; i < bytes.length; i++) mem[(addr + i) & 0xFFFFF] = bytes[i] & 0xFF;
    }

    /** Put bytes at seg:off (offset wrapping in the segment) without logging. */
    public void pokeAt(int seg, int off, int... bytes) {
        for (int i = 0; i < bytes.length; i++) mem[phys(seg, off + i)] = bytes[i] & 0xFF;
    }

    /** The word at seg:off, high byte from off+1 in the same segment. */
    public int peekWord(int seg, int off) {
        return peek(phys(seg, off)) | (peek(phys(seg, off + 1)) << 8);
    }

    private int rd8(int seg, int off) {
        return peek(phys(seg, off));
    }

    private int rd16(int seg, int off) {
        return rd8(seg, off) | (rd8(seg, off + 1) << 8);
    }

    private void wr8(int seg, int off, int v) {
        int a = phys(seg, off);
        mem[a] = v & 0xFF;
        writes.add(a);
    }

    private void wr16(int seg, int off, int v) {
        wr8(seg, off, v);
        wr8(seg, off + 1, v >> 8);
    }

    private int in8(int p) {
        return peekPort(p);
    }

    private void out8(int p, int v) {
        p &= 0xFFFF;
        port[p] = v & 0xFF;
        portWrites.add(p);
    }

    private int fetch8() {
        int v = rd8(cs, ip);
        ip = (ip + 1) & 0xFFFF;
        return v;
    }

    private int fetch16() {
        int lo = fetch8();
        return lo | (fetch8() << 8);
    }

    private void push(int v) {
        sp = (sp - 2) & 0xFFFF;
        wr16(ss, sp, v);
    }

    private int pop() {
        int v = rd16(ss, sp);
        sp = (sp + 2) & 0xFFFF;
        return v;
    }

    // ------------------------------------------------------------------ registers

    /** 16-bit register by its 3-bit code: AX CX DX BX SP BP SI DI. */
    public int reg16(int r) {
        return switch (r & 7) {
            case 0 -> ax; case 1 -> cx; case 2 -> dx; case 3 -> bx;
            case 4 -> sp; case 5 -> bp; case 6 -> si; default -> di;
        };
    }

    public void setReg16(int r, int v) {
        v &= 0xFFFF;
        switch (r & 7) {
            case 0 -> ax = v; case 1 -> cx = v; case 2 -> dx = v; case 3 -> bx = v;
            case 4 -> sp = v; case 5 -> bp = v; case 6 -> si = v; default -> di = v;
        }
    }

    /** 8-bit register by its 3-bit code: AL CL DL BL AH CH DH BH. */
    public int reg8(int r) {
        r &= 7;
        return r < 4 ? reg16(r) & 0xFF : reg16(r - 4) >> 8;
    }

    public void setReg8(int r, int v) {
        r &= 7;
        v &= 0xFF;
        if (r < 4) setReg16(r, (reg16(r) & 0xFF00) | v);
        else setReg16(r - 4, (reg16(r - 4) & 0x00FF) | (v << 8));
    }

    /** Segment register by its 2-bit code: ES CS SS DS. */
    public int sreg(int s) {
        return switch (s & 3) { case 0 -> es; case 1 -> cs; case 2 -> ss; default -> ds; };
    }

    public void setSreg(int s, int v) {
        v &= 0xFFFF;
        switch (s & 3) { case 0 -> es = v; case 1 -> cs = v; case 2 -> ss = v; default -> ds = v; }
    }

    public int al() { return ax & 0xFF; }

    public int ah() { return ax >> 8; }

    private void setAl(int v) { ax = (ax & 0xFF00) | (v & 0xFF); }

    private void setAh(int v) { ax = (ax & 0x00FF) | ((v & 0xFF) << 8); }

    // ------------------------------------------------------------------ flags

    private boolean f(int m) {
        return (flags & m) != 0;
    }

    private void setF(int m, boolean on) {
        flags = on ? flags | m : flags & ~m;
    }

    /** Write all of FLAGS (POPF, IRET): the fixed bits stay fixed. */
    private void loadFlags(int v) {
        flags = (v & WRITABLE) | FIXED;
    }

    private static boolean evenParity(int v) {
        return Integer.bitCount(v & 0xFF) % 2 == 0;
    }

    private void szp(int r, boolean w) {
        r &= w ? 0xFFFF : 0xFF;
        setF(SF, (r & (w ? 0x8000 : 0x80)) != 0);
        setF(ZF, r == 0);
        setF(PF, evenParity(r));
    }

    private int add(int a, int b, int c, boolean w) {
        int mask = w ? 0xFFFF : 0xFF, sign = w ? 0x8000 : 0x80;
        int r = a + b + c;
        setF(CF, r > mask);
        setF(AF, ((a ^ b ^ r) & 0x10) != 0);
        setF(OF, ((a ^ r) & (b ^ r) & sign) != 0);
        r &= mask;
        szp(r, w);
        return r;
    }

    private int sub(int a, int b, int c, boolean w) {
        int mask = w ? 0xFFFF : 0xFF, sign = w ? 0x8000 : 0x80;
        int r = a - b - c;
        setF(CF, r < 0);
        setF(AF, ((a ^ b ^ r) & 0x10) != 0);
        setF(OF, ((a ^ b) & (a ^ r) & sign) != 0);
        r &= mask;
        szp(r, w);
        return r;
    }

    /** AND, OR, XOR, TEST: CF = OF = 0, SF ZF PF from the result, AF undefined. */
    private int logic(int r, boolean w) {
        r &= w ? 0xFFFF : 0xFF;
        setF(CF, false);
        setF(OF, false);
        setF(AF, false);
        undefined |= AF;
        szp(r, w);
        return r;
    }

    /** ALU operation by its 3-bit code: ADD OR ADC SBB AND SUB XOR CMP. */
    private int alu(int op, int a, int b, boolean w) {
        int c = f(CF) ? 1 : 0;
        return switch (op & 7) {
            case 0 -> add(a, b, 0, w);
            case 1 -> logic(a | b, w);
            case 2 -> add(a, b, c, w);
            case 3 -> sub(a, b, c, w);
            case 4 -> logic(a & b, w);
            case 5, 7 -> sub(a, b, 0, w);
            default -> logic(a ^ b, w);
        };
    }

    /** Condition of Jcc by the low 4 bits of its opcode. */
    private boolean cond(int cc) {
        boolean c = switch ((cc >> 1) & 7) {
            case 0 -> f(OF);
            case 1 -> f(CF);
            case 2 -> f(ZF);
            case 3 -> f(CF) || f(ZF);
            case 4 -> f(SF);
            case 5 -> f(PF);
            case 6 -> f(SF) != f(OF);
            default -> f(ZF) || (f(SF) != f(OF));
        };
        return (cc & 1) == 0 ? c : !c;
    }

    // ------------------------------------------------------------------ decoding state of one instruction

    private int segOverride;        // -1 or a segment register code
    private int mod, regf, rm;
    private boolean memOp;
    private int eaOff, eaSeg;

    private int dataSeg() {
        return segOverride >= 0 ? sreg(segOverride) : ds;
    }

    private void modrm() {
        int b = fetch8();
        mod = b >> 6;
        regf = (b >> 3) & 7;
        rm = b & 7;
        memOp = mod != 3;
        if (!memOp) return;
        int base;
        boolean ssBased = false;
        if (mod == 0 && rm == 6) {
            base = fetch16();
        } else {
            base = switch (rm) {
                case 0 -> bx + si;
                case 1 -> bx + di;
                case 2 -> bp + si;
                case 3 -> bp + di;
                case 4 -> si;
                case 5 -> di;
                case 6 -> bp;
                default -> bx;
            };
            ssBased = rm == 2 || rm == 3 || rm == 6;
            if (mod == 1) base += (byte) fetch8();
            else if (mod == 2) base += fetch16();
        }
        eaOff = base & 0xFFFF;
        eaSeg = segOverride >= 0 ? sreg(segOverride) : ssBased ? ss : ds;
    }

    private int getE(boolean w) {
        if (!memOp) return w ? reg16(rm) : reg8(rm);
        return w ? rd16(eaSeg, eaOff) : rd8(eaSeg, eaOff);
    }

    private void setE(boolean w, int v) {
        if (!memOp) {
            if (w) setReg16(rm, v); else setReg8(rm, v);
        } else if (w) {
            wr16(eaSeg, eaOff, v);
        } else {
            wr8(eaSeg, eaOff, v);
        }
    }

    private int getG(boolean w) {
        return w ? reg16(regf) : reg8(regf);
    }

    private void setG(boolean w, int v) {
        if (w) setReg16(regf, v); else setReg8(regf, v);
    }

    private BadOpcode bad(int op) {
        return new BadOpcode(String.format("%02XH /%d (mod %d)", op, regf, mod));
    }

    // ------------------------------------------------------------------ execution

    /** Opcodes with no documented instruction at all (contract section 3). */
    public static boolean documentedOpcode(int op) {
        op &= 0xFF;
        return !(op == 0x0F || (op >= 0x60 && op <= 0x6F) || op == 0xC0 || op == 0xC1 || op == 0xC8
                || op == 0xC9 || op == 0xD6 || op == 0xF1);
    }

    public static boolean isPrefix(int op) {
        return op == 0x26 || op == 0x2E || op == 0x36 || op == 0x3E || op == 0xF0 || op == 0xF2 || op == 0xF3;
    }

    /** MOVS CMPS STOS LODS SCAS (byte or word). */
    public static boolean isString(int op) {
        return (op >= 0xA4 && op <= 0xA7) || (op >= 0xAA && op <= 0xAF);
    }

    /** Opcodes followed by a ModR/M byte. */
    public static boolean hasModrm(int op) {
        op &= 0xFF;
        if (op < 0x40) return (op & 7) < 4 && !isPrefix(op);
        return (op >= 0x80 && op <= 0x8F) || op == 0xC4 || op == 0xC5 || op == 0xC6 || op == 0xC7
                || (op >= 0xD0 && op <= 0xD3) || (op >= 0xD8 && op <= 0xDF) || op == 0xF6 || op == 0xF7
                || op == 0xFE || op == 0xFF;
    }

    /** Group opcodes: the reg field of the ModR/M byte selects the operation. */
    public static boolean isGroup(int op) {
        return (op >= 0x80 && op <= 0x83) || op == 0x8F || op == 0xC6 || op == 0xC7 || (op >= 0xD0 && op <= 0xD3)
                || op == 0xF6 || op == 0xF7 || op == 0xFE || op == 0xFF;
    }

    /** Run one instruction (with its prefixes and all REP repetitions). */
    public void step() {
        if (halted) return;
        writes.clear();
        portWrites.clear();
        undefinedBits.clear();
        undefined = 0;
        unspecified = false;
        int startIp = ip;
        segOverride = -1;
        int rep = 0;
        int op;
        for (int n = 0; ; n++) {
            if (n > 0x10000) throw new BadOpcode("a segment full of prefixes");
            op = fetch8();
            if (op == 0x26 || op == 0x2E || op == 0x36 || op == 0x3E) segOverride = (op >> 3) & 3;
            else if (op == 0xF2 || op == 0xF3) rep = op;
            else if (op != 0xF0) break;
        }
        if (!documentedOpcode(op)) {
            ip = startIp;
            throw new BadOpcode(String.format("%02XH", op));
        }
        if (rep != 0 && !isString(op)) unspecified = true;
        try {
            execute(op, rep);
        } catch (BadOpcode e) {
            ip = startIp;      // only fetches happened before an undocumented form is detected
            throw e;
        }
    }

    private void execute(int op, int rep) {
        boolean w = (op & 1) != 0;

        // ADD OR ADC SBB AND SUB XOR CMP: 00-05, 08-0D, ..., 38-3D
        if (op < 0x40 && (op & 7) < 6) {
            int a = op >> 3;
            switch (op & 7) {
                case 0, 1 -> {
                    modrm();
                    int r = alu(a, getE(w), getG(w), w);
                    if (a != 7) setE(w, r);
                }
                case 2, 3 -> {
                    modrm();
                    int r = alu(a, getG(w), getE(w), w);
                    if (a != 7) setG(w, r);
                }
                case 4 -> {
                    int r = alu(a, al(), fetch8(), false);
                    if (a != 7) setAl(r);
                }
                default -> {
                    int r = alu(a, ax, fetch16(), true);
                    if (a != 7) ax = r;
                }
            }
            return;
        }
        if (op >= 0x40 && op <= 0x4F) {                                     // INC / DEC r16
            boolean c = f(CF);
            int r = op & 7;
            setReg16(r, op < 0x48 ? add(reg16(r), 1, 0, true) : sub(reg16(r), 1, 0, true));
            setF(CF, c);
            return;
        }
        if (op >= 0x50 && op <= 0x57) {                                     // PUSH r16
            pushReg(op & 7);
            return;
        }
        if (op >= 0x58 && op <= 0x5F) {                                     // POP r16
            int v = pop();
            setReg16(op & 7, v);
            return;
        }
        if (op >= 0x70 && op <= 0x7F) {                                     // Jcc short
            int rel = (byte) fetch8();
            if (cond(op & 15)) ip = (ip + rel) & 0xFFFF;
            return;
        }
        if (op >= 0x91 && op <= 0x97) {                                     // XCHG AX, r16
            int t = ax;
            ax = reg16(op & 7);
            setReg16(op & 7, t);
            return;
        }
        if (op >= 0xB0 && op <= 0xB7) { setReg8(op & 7, fetch8()); return; }    // MOV r8, imm8
        if (op >= 0xB8 && op <= 0xBF) { setReg16(op & 7, fetch16()); return; } // MOV r16, imm16
        if (isString(op)) { string(op, rep); return; }
        if (op >= 0xD8 && op <= 0xDF) { modrm(); return; }                 // ESC: decode, nothing else

        switch (op) {
            case 0x06, 0x0E, 0x16, 0x1E -> push(sreg(op >> 3));            // PUSH ES/CS/SS/DS
            case 0x07, 0x17, 0x1F -> setSreg(op >> 3, pop());              // POP ES/SS/DS
            case 0x27 -> daa();
            case 0x2F -> das();
            case 0x37 -> aaa();
            case 0x3F -> aas();
            case 0x80, 0x81, 0x82, 0x83 -> {                               // ALU r/m, imm
                modrm();
                int imm = op == 0x81 ? fetch16() : op == 0x83 ? ((byte) fetch8()) & 0xFFFF : fetch8();
                int r = alu(regf, getE(w), imm, w);
                if (regf != 7) setE(w, r);
            }
            case 0x84, 0x85 -> {                                            // TEST r/m, reg
                modrm();
                logic(getE(w) & getG(w), w);
            }
            case 0x86, 0x87 -> {                                            // XCHG r/m, reg
                modrm();
                int a = getE(w), b = getG(w);
                setE(w, b);
                setG(w, a);
            }
            case 0x88, 0x89 -> { modrm(); setE(w, getG(w)); }              // MOV r/m, reg
            case 0x8A, 0x8B -> { modrm(); setG(w, getE(w)); }              // MOV reg, r/m
            case 0x8C -> {                                                  // MOV r/m16, sreg
                modrm();
                if (regf >= 4) throw bad(op);
                setE(true, sreg(regf));
            }
            case 0x8D -> {                                                  // LEA
                modrm();
                if (!memOp) throw bad(op);
                setReg16(regf, eaOff);
            }
            case 0x8E -> {                                                  // MOV sreg, r/m16
                modrm();
                if (regf == 1 || regf >= 4) throw bad(op);
                setSreg(regf, getE(true));
            }
            case 0x8F -> {                                                  // POP r/m16
                modrm();
                if (regf != 0) throw bad(op);
                int v = pop();
                setE(true, v);
            }
            case 0x90 -> { }                                                // NOP
            case 0x98 -> ax = (byte) al() & 0xFFFF;                         // CBW
            case 0x99 -> dx = (ax & 0x8000) != 0 ? 0xFFFF : 0;              // CWD
            case 0x9A -> {                                                  // CALL far direct
                int off = fetch16(), seg = fetch16();
                push(cs);
                push(ip);
                cs = seg;
                ip = off;
            }
            case 0x9B -> { }                                                // WAIT
            case 0x9C -> push(flags);                                       // PUSHF
            case 0x9D -> loadFlags(pop());                                  // POPF
            case 0x9E -> flags = (flags & ~(SF | ZF | AF | PF | CF)) | (ah() & (SF | ZF | AF | PF | CF));   // SAHF
            case 0x9F -> setAh(flags & 0xFF);                               // LAHF
            case 0xA0 -> setAl(rd8(dataSeg(), fetch16()));                  // MOV AL, [moffs]
            case 0xA1 -> ax = rd16(dataSeg(), fetch16());                   // MOV AX, [moffs]
            case 0xA2 -> wr8(dataSeg(), fetch16(), al());                   // MOV [moffs], AL
            case 0xA3 -> wr16(dataSeg(), fetch16(), ax);                    // MOV [moffs], AX
            case 0xA8 -> logic(al() & fetch8(), false);                     // TEST AL, imm8
            case 0xA9 -> logic(ax & fetch16(), true);                       // TEST AX, imm16
            case 0xC2 -> { int n = fetch16(); ip = pop(); sp = (sp + n) & 0xFFFF; }      // RET n
            case 0xC3 -> ip = pop();                                        // RET
            case 0xC4, 0xC5 -> {                                            // LES / LDS
                modrm();
                if (!memOp) throw bad(op);
                int off = rd16(eaSeg, eaOff), seg = rd16(eaSeg, eaOff + 2);
                setReg16(regf, off);
                if (op == 0xC4) es = seg; else ds = seg;
            }
            case 0xC6, 0xC7 -> {                                            // MOV r/m, imm
                modrm();
                if (regf != 0) throw bad(op);
                setE(w, w ? fetch16() : fetch8());
            }
            case 0xCA -> { int n = fetch16(); ip = pop(); cs = pop(); sp = (sp + n) & 0xFFFF; }   // RETF n
            case 0xCB -> { ip = pop(); cs = pop(); }                       // RETF
            case 0xCC -> interrupt(3, 0);                                   // INT 3
            case 0xCD -> interrupt(fetch8(), 0);                            // INT n
            case 0xCE -> { if (f(OF)) interrupt(4, 0); }                    // INTO
            case 0xCF -> { ip = pop(); cs = pop(); loadFlags(pop()); }      // IRET
            case 0xD0, 0xD1, 0xD2, 0xD3 -> {                                // shifts and rotates
                modrm();
                if (regf == 6) throw bad(op);
                shift(regf, w, (op & 2) != 0 ? cx & 0xFF : 1);
            }
            case 0xD4 -> {                                                  // AAM
                int base = fetch8();
                if (base == 0) { divideError(); return; }
                int a = al();
                setAh(a / base);
                setAl(a % base);
                szp(al(), false);
                undefined |= AF | CF | OF;
            }
            case 0xD5 -> {                                                  // AAD
                int base = fetch8();
                setAl(ah() * base + al());
                setAh(0);
                szp(al(), false);
                undefined |= AF | CF | OF;
            }
            case 0xD7 -> setAl(rd8(dataSeg(), bx + al()));                  // XLAT
            case 0xE0, 0xE1, 0xE2 -> {                                      // LOOPNZ / LOOPZ / LOOP
                int rel = (byte) fetch8();
                cx = (cx - 1) & 0xFFFF;
                boolean go = cx != 0 && (op == 0xE2 || (op == 0xE1) == f(ZF));
                if (go) ip = (ip + rel) & 0xFFFF;
            }
            case 0xE3 -> {                                                  // JCXZ
                int rel = (byte) fetch8();
                if (cx == 0) ip = (ip + rel) & 0xFFFF;
            }
            case 0xE4 -> setAl(in8(fetch8()));                              // IN AL, imm8
            case 0xE5 -> { int p = fetch8(); ax = in8(p) | (in8(p + 1) << 8); }          // IN AX, imm8
            case 0xE6 -> out8(fetch8(), al());                              // OUT imm8, AL
            case 0xE7 -> { int p = fetch8(); out8(p, ax); out8(p + 1, ax >> 8); }       // OUT imm8, AX
            case 0xE8 -> { int rel = fetch16(); push(ip); ip = (ip + rel) & 0xFFFF; }   // CALL near
            case 0xE9 -> { int rel = fetch16(); ip = (ip + rel) & 0xFFFF; }            // JMP near
            case 0xEA -> { int off = fetch16(), seg = fetch16(); ip = off; cs = seg; }   // JMP far
            case 0xEB -> { int rel = (byte) fetch8(); ip = (ip + rel) & 0xFFFF; }       // JMP short
            case 0xEC -> setAl(in8(dx));                                    // IN AL, DX
            case 0xED -> ax = in8(dx) | (in8(dx + 1) << 8);                 // IN AX, DX
            case 0xEE -> out8(dx, al());                                    // OUT DX, AL
            case 0xEF -> { out8(dx, ax); out8(dx + 1, ax >> 8); }           // OUT DX, AX
            case 0xF4 -> halted = true;                                     // HLT
            case 0xF5 -> setF(CF, !f(CF));                                  // CMC
            case 0xF6, 0xF7 -> group3(op, w);
            case 0xF8 -> setF(CF, false);
            case 0xF9 -> setF(CF, true);
            case 0xFA -> setF(IF, false);
            case 0xFB -> setF(IF, true);
            case 0xFC -> setF(DF, false);
            case 0xFD -> setF(DF, true);
            case 0xFE -> {                                                  // INC / DEC r/m8
                modrm();
                if (regf >= 2) throw bad(op);
                boolean c = f(CF);
                int v = getE(false);
                setE(false, regf == 0 ? add(v, 1, 0, false) : sub(v, 1, 0, false));
                setF(CF, c);
            }
            case 0xFF -> group5(op);
            default -> throw new BadOpcode(String.format("%02XH (unhandled)", op));
        }
    }

    /** PUSH r16; PUSH SP pushes the value after the decrement. */
    private void pushReg(int r) {
        if (r == 4) {
            sp = (sp - 2) & 0xFFFF;
            wr16(ss, sp, sp);
        } else {
            push(reg16(r));
        }
    }

    private void group3(int op, boolean w) {
        modrm();
        if (regf == 1) throw bad(op);
        switch (regf) {
            case 0 -> logic(getE(w) & (w ? fetch16() : fetch8()), w);       // TEST r/m, imm
            case 2 -> setE(w, ~getE(w));                                    // NOT
            case 3 -> setE(w, sub(0, getE(w), 0, w));                       // NEG
            case 4 -> {                                                     // MUL
                int s = getE(w);
                if (w) {
                    long r = (long) ax * s;
                    ax = (int) (r & 0xFFFF);
                    dx = (int) (r >>> 16) & 0xFFFF;
                    setF(CF, dx != 0);
                    setF(OF, dx != 0);
                } else {
                    ax = al() * s;
                    setF(CF, ah() != 0);
                    setF(OF, ah() != 0);
                }
                undefined |= SF | ZF | AF | PF;
            }
            case 5 -> {                                                     // IMUL
                int s = getE(w);
                if (w) {
                    int r = (short) ax * (short) s;
                    ax = r & 0xFFFF;
                    dx = (r >>> 16) & 0xFFFF;
                    setF(CF, r != (short) r);
                    setF(OF, r != (short) r);
                } else {
                    int r = (byte) al() * (byte) s;
                    ax = r & 0xFFFF;
                    setF(CF, r != (byte) r);
                    setF(OF, r != (byte) r);
                }
                undefined |= SF | ZF | AF | PF;
            }
            case 6 -> {                                                     // DIV
                int s = getE(w);
                undefined |= ARITH;
                if (w) {
                    long num = ((long) dx << 16) | ax;
                    if (s == 0 || num / s > 0xFFFF) { divideError(); return; }
                    ax = (int) (num / s);
                    dx = (int) (num % s);
                } else {
                    if (s == 0 || ax / s > 0xFF) { divideError(); return; }
                    int q = ax / s, r = ax % s;
                    setAl(q);
                    setAh(r);
                }
            }
            default -> {                                                    // IDIV
                int s = getE(w);
                undefined |= ARITH;
                if (w) {
                    long num = (int) ((dx << 16) | ax);
                    long d = (short) s;
                    if (d == 0) { divideError(); return; }
                    long q = num / d, r = num % d;
                    if (q > 32767 || q < -32767) { divideError(); return; }
                    ax = (int) q & 0xFFFF;
                    dx = (int) r & 0xFFFF;
                } else {
                    int num = (short) ax, d = (byte) s;
                    if (d == 0) { divideError(); return; }
                    int q = num / d, r = num % d;
                    if (q > 127 || q < -127) { divideError(); return; }
                    setAl(q);
                    setAh(r);
                }
            }
        }
    }

    private void group5(int op) {
        modrm();
        if (regf == 7 || ((regf == 3 || regf == 5) && !memOp)) throw bad(op);
        switch (regf) {
            case 0, 1 -> {                                                  // INC / DEC r/m16
                boolean c = f(CF);
                int v = getE(true);
                setE(true, regf == 0 ? add(v, 1, 0, true) : sub(v, 1, 0, true));
                setF(CF, c);
            }
            case 2 -> { int t = getE(true); push(ip); ip = t; }             // CALL r/m16
            case 3 -> {                                                     // CALL far [mem]
                int off = rd16(eaSeg, eaOff), seg = rd16(eaSeg, eaOff + 2);
                push(cs);
                push(ip);
                cs = seg;
                ip = off;
            }
            case 4 -> ip = getE(true);                                      // JMP r/m16
            case 5 -> {                                                     // JMP far [mem]
                int off = rd16(eaSeg, eaOff), seg = rd16(eaSeg, eaOff + 2);
                ip = off;
                cs = seg;
            }
            default -> {                                                    // PUSH r/m16
                if (!memOp) pushReg(rm);
                else push(getE(true));
            }
        }
    }

    /** INT n: push FLAGS, CS, IP; clear IF and TF; IP and CS from the vector at n * 4 (contract order). */
    private void interrupt(int n, int undefinedInPushedFlags) {
        sp = (sp - 2) & 0xFFFF;
        wr16(ss, sp, flags);
        if (undefinedInPushedFlags != 0) {
            undefinedBits.merge(phys(ss, sp), undefinedInPushedFlags & 0xFF, (a, b) -> a | b);
            undefinedBits.merge(phys(ss, sp + 1), undefinedInPushedFlags >> 8, (a, b) -> a | b);
        }
        push(cs);
        push(ip);
        flags &= ~(IF | TF);
        ip = rd16(0, n * 4);
        cs = rd16(0, n * 4 + 2);
    }

    /**
     * Divide error: INT 0 with the IP of the next instruction; the arithmetic flags are undefined, in FLAGS and in
     * the pushed copy (the manual leaves them undefined after DIV/IDIV; the machine may have changed them midway).
     */
    private void divideError() {
        undefined |= ARITH;
        interrupt(0, ARITH);
    }

    private void shift(int kind, boolean w, int count) {
        if (count == 0) return;                     // contract: a count of 0 changes nothing, flags included
        int mask = w ? 0xFFFF : 0xFF, msb = w ? 0x8000 : 0x80;
        int v = getE(w), orig = v;
        boolean cf = f(CF);
        for (int i = 0; i < count; i++) {
            boolean out;
            switch (kind) {
                case 0 -> { cf = (v & msb) != 0; v = ((v << 1) | (cf ? 1 : 0)) & mask; }      // ROL
                case 1 -> { cf = (v & 1) != 0; v = (v >> 1) | (cf ? msb : 0); }               // ROR
                case 2 -> { out = (v & msb) != 0; v = ((v << 1) | (cf ? 1 : 0)) & mask; cf = out; }   // RCL
                case 3 -> { out = (v & 1) != 0; v = (v >> 1) | (cf ? msb : 0); cf = out; }    // RCR
                case 4 -> { cf = (v & msb) != 0; v = (v << 1) & mask; }                        // SHL
                case 5 -> { cf = (v & 1) != 0; v >>= 1; }                                      // SHR
                default -> { cf = (v & 1) != 0; v = (v >> 1) | (v & msb); }                    // SAR
            }
        }
        setE(w, v);
        setF(CF, cf);
        boolean top = (v & msb) != 0, next = (v & (msb >> 1)) != 0;
        // Single-bit: OF = the sign bit changed. Multi-bit: OF undefined (the value set here is not compared).
        boolean of = switch (kind) {
            case 0, 2, 4 -> top != cf;
            case 1, 3 -> top != next;
            case 5 -> (orig & msb) != 0;
            default -> false;
        };
        setF(OF, of);
        if (count != 1) undefined |= OF;
        if (kind >= 4) {
            szp(v, w);
            undefined |= AF;
        }
    }

    private void string(int op, int rep) {
        boolean w = (op & 1) != 0;
        int d = f(DF) ? (w ? -2 : -1) : (w ? 2 : 1);
        int src = dataSeg();
        boolean compares = op == 0xA6 || op == 0xA7 || op == 0xAE || op == 0xAF;
        if (rep == 0) {
            stringOnce(op, w, d, src);
            return;
        }
        while (cx != 0) {
            stringOnce(op, w, d, src);
            cx = (cx - 1) & 0xFFFF;
            if (compares && (rep == 0xF3) != f(ZF)) break;     // REPE stops on ZF = 0, REPNE on ZF = 1
        }
    }

    private void stringOnce(int op, boolean w, int d, int src) {
        switch (op) {
            case 0xA4, 0xA5 -> {                                            // MOVS
                if (w) wr16(es, di, rd16(src, si)); else wr8(es, di, rd8(src, si));
                si = (si + d) & 0xFFFF;
                di = (di + d) & 0xFFFF;
            }
            case 0xA6, 0xA7 -> {                                            // CMPS: [SI] - [DI]
                int a = w ? rd16(src, si) : rd8(src, si);
                int b = w ? rd16(es, di) : rd8(es, di);
                sub(a, b, 0, w);
                si = (si + d) & 0xFFFF;
                di = (di + d) & 0xFFFF;
            }
            case 0xAA, 0xAB -> {                                            // STOS
                if (w) wr16(es, di, ax); else wr8(es, di, al());
                di = (di + d) & 0xFFFF;
            }
            case 0xAC, 0xAD -> {                                            // LODS
                if (w) ax = rd16(src, si); else setAl(rd8(src, si));
                si = (si + d) & 0xFFFF;
            }
            default -> {                                                    // SCAS: AL/AX - [DI]
                sub(w ? ax : al(), w ? rd16(es, di) : rd8(es, di), 0, w);
                di = (di + d) & 0xFFFF;
            }
        }
    }

    /** DAA as Intel's later manuals give it; the 1979 manual describes it only in words (see the notes). */
    private void daa() {
        int a = al(), old = a;
        boolean oldCf = f(CF);
        if ((a & 0x0F) > 9 || f(AF)) {
            a += 6;
            setF(AF, true);
        } else {
            setF(AF, false);
        }
        if (old > 0x99 || oldCf) {
            a += 0x60;
            setF(CF, true);
        } else {
            setF(CF, false);
        }
        setAl(a);
        szp(a, false);
        undefined |= OF;
    }

    private void das() {
        int a = al(), old = a;
        boolean oldCf = f(CF), cf = false;
        if ((a & 0x0F) > 9 || f(AF)) {
            cf = oldCf || a < 6;
            a -= 6;
            setF(AF, true);
        } else {
            setF(AF, false);
        }
        if (old > 0x99 || oldCf) {
            a -= 0x60;
            cf = true;
        }
        setF(CF, cf);
        setAl(a);
        szp(a, false);
        undefined |= OF;
    }

    /** AAA, 8086 form: AL + 6 and AH + 1 separately (no carry from AL into AH). */
    private void aaa() {
        if ((al() & 0x0F) > 9 || f(AF)) {
            setAl(al() + 6);
            setAh(ah() + 1);
            setF(AF, true);
            setF(CF, true);
        } else {
            setF(AF, false);
            setF(CF, false);
        }
        setAl(al() & 0x0F);
        undefined |= OF | SF | ZF | PF;
    }

    private void aas() {
        if ((al() & 0x0F) > 9 || f(AF)) {
            setAl(al() - 6);
            setAh(ah() - 1);
            setF(AF, true);
            setF(CF, true);
        } else {
            setF(AF, false);
            setF(CF, false);
        }
        setAl(al() & 0x0F);
        undefined |= OF | SF | ZF | PF;
    }

    // ------------------------------------------------------------------ disassembly (contract section 4 syntax)

    /** Text of one instruction and its length in bytes. */
    public record Decoded(String text, int length) {}

    private static final String[] R8 = {"AL", "CL", "DL", "BL", "AH", "CH", "DH", "BH"};
    private static final String[] R16 = {"AX", "CX", "DX", "BX", "SP", "BP", "SI", "DI"};
    private static final String[] SR = {"ES", "CS", "SS", "DS"};
    private static final String[] ALU = {"ADD", "OR", "ADC", "SBB", "AND", "SUB", "XOR", "CMP"};
    private static final String[] SHIFTS = {"ROL", "ROR", "RCL", "RCR", "SHL", "SHR", null, "SAR"};
    private static final String[] GRP3 = {"TEST", null, "NOT", "NEG", "MUL", "IMUL", "DIV", "IDIV"};
    private static final String[] JCC = {"JO", "JNO", "JB", "JNB", "JZ", "JNZ", "JBE", "JA",
            "JS", "JNS", "JP", "JNP", "JL", "JGE", "JLE", "JG"};
    private static final String[] BASE = {"BX+SI", "BX+DI", "BP+SI", "BP+DI", "SI", "DI", "BP", "BX"};

    /** Hex with an H suffix and a leading digit: 2 digits. */
    public static String h8(int v) {
        String s = String.format("%02XH", v & 0xFF);
        return Character.isDigit(s.charAt(0)) ? s : "0" + s;
    }

    /** Hex with an H suffix and a leading digit: 4 digits. */
    public static String h16(int v) {
        String s = String.format("%04XH", v & 0xFFFF);
        return Character.isDigit(s.charAt(0)) ? s : "0" + s;
    }

    /**
     * A displacement as text: nothing for 0, a signed 2-digit value when it fits a signed byte (whether it was
     * encoded as disp8 or disp16), else "+" and the unsigned 4-digit value. So equal addresses give equal text
     * whichever displacement size encodes them.
     */
    static String dispText(int disp) {
        int s = (short) disp;
        if (s == 0) return "";
        if (s >= -128 && s <= 127) return s < 0 ? "-" + h8(-s) : "+" + h8(s);
        return "+" + h16(disp);
    }

    private static final class Dis {
        final int[] c;
        int p, seg = -1, mod, reg, rm;
        String mem;
        boolean segUsed;

        Dis(int[] c) { this.c = c; }

        int b() {
            if (p >= c.length) throw new BadOpcode("instruction runs past the bytes given");
            return c[p++] & 0xFF;
        }

        int w() {
            int lo = b();
            return lo | (b() << 8);
        }

        String segPrefix() {
            if (seg < 0) return "";
            segUsed = true;
            return SR[seg] + ":";
        }

        void modrm() {
            int m = b();
            mod = m >> 6;
            reg = (m >> 3) & 7;
            rm = m & 7;
            if (mod == 3) return;
            if (mod == 0 && rm == 6) {
                mem = segPrefix() + "[" + h16(w()) + "]";
            } else {
                int disp = mod == 1 ? (byte) b() : mod == 2 ? w() : 0;
                mem = segPrefix() + "[" + BASE[rm] + dispText(disp) + "]";
            }
        }

        String e(boolean w) { return mod == 3 ? (w ? R16[rm] : R8[rm]) : mem; }

        String g(boolean w) { return w ? R16[reg] : R8[reg]; }

        /** r/m with BYTE PTR / WORD PTR when it is memory. */
        String ptr(boolean w) { return mod == 3 ? e(w) : (w ? "WORD PTR " : "BYTE PTR ") + mem; }

        /** Two registers of a symmetric instruction (XCHG, TEST) in a fixed order: lower code first. */
        String pair(boolean w) {
            int a = Math.min(reg, rm), b2 = Math.max(reg, rm);
            return w ? R16[a] + ", " + R16[b2] : R8[a] + ", " + R8[b2];
        }

        BadOpcode bad(int op) { return new BadOpcode(String.format("%02XH /%d (mod %d)", op, reg, mod)); }
    }

    /** Disassemble the instruction at code[0..]; ip is its offset (for jump targets). */
    public static Decoded decode(int[] code, int ip) {
        Dis d = new Dis(code);
        int rep = 0;
        boolean lock = false;
        int op;
        for (;;) {
            op = d.b();
            if (op == 0x26 || op == 0x2E || op == 0x36 || op == 0x3E) d.seg = (op >> 3) & 3;
            else if (op == 0xF2 || op == 0xF3) rep = op;
            else if (op == 0xF0) lock = true;
            else break;
        }
        if (!documentedOpcode(op)) throw new BadOpcode(String.format("%02XH", op));
        String t = body(d, op, ip);
        if (isString(op)) {
            boolean cmp = op == 0xA6 || op == 0xA7 || op == 0xAE || op == 0xAF;
            if (d.seg >= 0) t = SR[d.seg] + ": " + t;      // display only (no syntax in the contract)
            if (rep != 0) t = (rep == 0xF3 ? (cmp ? "REPE " : "REP ") : "REPNE ") + t;
        } else {
            if (d.seg >= 0 && !d.segUsed) t = SR[d.seg] + ": " + t;      // override with no memory operand
            if (rep != 0) t = (rep == 0xF3 ? "REP " : "REPNE ") + t;    // not specified (see unspecified)
        }
        if (lock) t = "LOCK " + t;
        return new Decoded(t, d.p);
    }

    public static String disasm(int[] code, int ip) {
        return decode(code, ip).text();
    }

    public static int length(int[] code) {
        return decode(code, 0).length();
    }

    private static String rel8(Dis d, int ip) {
        int rel = (byte) d.b();
        return h16(ip + d.p + rel);
    }

    private static String rel16(Dis d, int ip) {
        int rel = d.w();
        return h16(ip + d.p + rel);
    }

    private static String body(Dis d, int op, int ip) {
        boolean w = (op & 1) != 0;
        if (op < 0x40 && (op & 7) < 6) {
            String m = ALU[op >> 3];
            switch (op & 7) {
                case 0, 1: d.modrm(); return m + " " + d.e(w) + ", " + d.g(w);
                case 2, 3: d.modrm(); return m + " " + d.g(w) + ", " + d.e(w);
                case 4: return m + " AL, " + h8(d.b());
                default: return m + " AX, " + h16(d.w());
            }
        }
        if (op >= 0x40 && op <= 0x47) return "INC " + R16[op & 7];
        if (op >= 0x48 && op <= 0x4F) return "DEC " + R16[op & 7];
        if (op >= 0x50 && op <= 0x57) return "PUSH " + R16[op & 7];
        if (op >= 0x58 && op <= 0x5F) return "POP " + R16[op & 7];
        if (op >= 0x70 && op <= 0x7F) return JCC[op & 15] + " " + rel8(d, ip);
        if (op >= 0x91 && op <= 0x97) return "XCHG AX, " + R16[op & 7];
        if (op >= 0xB0 && op <= 0xB7) return "MOV " + R8[op & 7] + ", " + h8(d.b());
        if (op >= 0xB8 && op <= 0xBF) return "MOV " + R16[op & 7] + ", " + h16(d.w());
        if (op >= 0xD8 && op <= 0xDF) {
            d.modrm();
            return "ESC " + h8(((op & 7) << 3) | d.reg) + ", " + d.e(true);
        }
        switch (op) {
            case 0x06: return "PUSH ES";
            case 0x07: return "POP ES";
            case 0x0E: return "PUSH CS";
            case 0x16: return "PUSH SS";
            case 0x17: return "POP SS";
            case 0x1E: return "PUSH DS";
            case 0x1F: return "POP DS";
            case 0x27: return "DAA";
            case 0x2F: return "DAS";
            case 0x37: return "AAA";
            case 0x3F: return "AAS";
            case 0x80: case 0x81: case 0x82: case 0x83: {
                d.modrm();
                String imm = op == 0x81 ? h16(d.w()) : op == 0x83 ? h16((byte) d.b()) : h8(d.b());
                return ALU[d.reg] + " " + d.ptr(w) + ", " + imm;
            }
            case 0x84: case 0x85:
                d.modrm();
                return "TEST " + (d.mod == 3 ? d.pair(w) : d.mem + ", " + d.g(w));
            case 0x86: case 0x87:
                d.modrm();
                return "XCHG " + (d.mod == 3 ? d.pair(w) : d.mem + ", " + d.g(w));
            case 0x88: case 0x89: d.modrm(); return "MOV " + d.e(w) + ", " + d.g(w);
            case 0x8A: case 0x8B: d.modrm(); return "MOV " + d.g(w) + ", " + d.e(w);
            case 0x8C:
                d.modrm();
                if (d.reg >= 4) throw d.bad(op);
                return "MOV " + d.e(true) + ", " + SR[d.reg];
            case 0x8D:
                d.modrm();
                if (d.mod == 3) throw d.bad(op);
                return "LEA " + R16[d.reg] + ", " + d.mem;
            case 0x8E:
                d.modrm();
                if (d.reg == 1 || d.reg >= 4) throw d.bad(op);
                return "MOV " + SR[d.reg] + ", " + d.e(true);
            case 0x8F:
                d.modrm();
                if (d.reg != 0) throw d.bad(op);
                return "POP " + d.ptr(true);
            case 0x90: return "NOP";
            case 0x98: return "CBW";
            case 0x99: return "CWD";
            case 0x9A: { int off = d.w(), seg = d.w(); return "CALL " + h16(seg) + ":" + h16(off); }
            case 0x9B: return "WAIT";
            case 0x9C: return "PUSHF";
            case 0x9D: return "POPF";
            case 0x9E: return "SAHF";
            case 0x9F: return "LAHF";
            case 0xA0: return "MOV AL, " + d.segPrefix() + "[" + h16(d.w()) + "]";
            case 0xA1: return "MOV AX, " + d.segPrefix() + "[" + h16(d.w()) + "]";
            case 0xA2: return "MOV " + d.segPrefix() + "[" + h16(d.w()) + "], AL";
            case 0xA3: return "MOV " + d.segPrefix() + "[" + h16(d.w()) + "], AX";
            case 0xA4: return "MOVSB";
            case 0xA5: return "MOVSW";
            case 0xA6: return "CMPSB";
            case 0xA7: return "CMPSW";
            case 0xA8: return "TEST AL, " + h8(d.b());
            case 0xA9: return "TEST AX, " + h16(d.w());
            case 0xAA: return "STOSB";
            case 0xAB: return "STOSW";
            case 0xAC: return "LODSB";
            case 0xAD: return "LODSW";
            case 0xAE: return "SCASB";
            case 0xAF: return "SCASW";
            case 0xC2: return "RET " + h16(d.w());
            case 0xC3: return "RET";
            case 0xC4: case 0xC5:
                d.modrm();
                if (d.mod == 3) throw d.bad(op);
                return (op == 0xC4 ? "LES " : "LDS ") + R16[d.reg] + ", " + d.mem;
            case 0xC6: case 0xC7:
                d.modrm();
                if (d.reg != 0) throw d.bad(op);
                return "MOV " + d.ptr(w) + ", " + (w ? h16(d.w()) : h8(d.b()));
            case 0xCA: return "RETF " + h16(d.w());
            case 0xCB: return "RETF";
            case 0xCC: return "INT 3";
            case 0xCD: return "INT " + h8(d.b());
            case 0xCE: return "INTO";
            case 0xCF: return "IRET";
            case 0xD0: case 0xD1: case 0xD2: case 0xD3:
                d.modrm();
                if (d.reg == 6) throw d.bad(op);
                return SHIFTS[d.reg] + " " + d.ptr(w) + ", " + ((op & 2) != 0 ? "CL" : "1");
            case 0xD4: { int b = d.b(); return b == 10 ? "AAM" : "AAM " + h8(b); }
            case 0xD5: { int b = d.b(); return b == 10 ? "AAD" : "AAD " + h8(b); }
            case 0xD7: d.segPrefix(); d.segUsed = false; return "XLAT";   // an override shows as a prefix
            case 0xE0: return "LOOPNZ " + rel8(d, ip);
            case 0xE1: return "LOOPZ " + rel8(d, ip);
            case 0xE2: return "LOOP " + rel8(d, ip);
            case 0xE3: return "JCXZ " + rel8(d, ip);
            case 0xE4: return "IN AL, " + h8(d.b());
            case 0xE5: return "IN AX, " + h8(d.b());
            case 0xE6: return "OUT " + h8(d.b()) + ", AL";
            case 0xE7: return "OUT " + h8(d.b()) + ", AX";
            case 0xE8: return "CALL " + rel16(d, ip);
            case 0xE9: return "JMP NEAR " + rel16(d, ip);
            case 0xEA: { int off = d.w(), seg = d.w(); return "JMP " + h16(seg) + ":" + h16(off); }
            case 0xEB: return "JMP SHORT " + rel8(d, ip);
            case 0xEC: return "IN AL, DX";
            case 0xED: return "IN AX, DX";
            case 0xEE: return "OUT DX, AL";
            case 0xEF: return "OUT DX, AX";
            case 0xF4: return "HLT";
            case 0xF5: return "CMC";
            case 0xF6: case 0xF7: {
                d.modrm();
                if (d.reg == 1) throw d.bad(op);
                if (d.reg == 0) return "TEST " + d.ptr(w) + ", " + (w ? h16(d.w()) : h8(d.b()));
                return GRP3[d.reg] + " " + d.ptr(w);
            }
            case 0xF8: return "CLC";
            case 0xF9: return "STC";
            case 0xFA: return "CLI";
            case 0xFB: return "STI";
            case 0xFC: return "CLD";
            case 0xFD: return "STD";
            case 0xFE:
                d.modrm();
                if (d.reg >= 2) throw d.bad(op);
                return (d.reg == 0 ? "INC " : "DEC ") + d.ptr(false);
            case 0xFF:
                d.modrm();
                if (d.reg == 7 || ((d.reg == 3 || d.reg == 5) && d.mod == 3)) throw d.bad(op);
                return switch (d.reg) {
                    case 0 -> "INC " + d.ptr(true);
                    case 1 -> "DEC " + d.ptr(true);
                    case 2 -> "CALL " + d.ptr(true);
                    case 3 -> "CALL DWORD PTR " + d.mem;
                    case 4 -> "JMP " + d.ptr(true);
                    case 5 -> "JMP DWORD PTR " + d.mem;
                    default -> "PUSH " + d.ptr(true);
                };
            default:
                throw new BadOpcode(String.format("%02XH (no text)", op));
        }
    }
}
