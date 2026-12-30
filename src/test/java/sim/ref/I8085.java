package sim.ref;

/**
 * An independent Intel 8085 reference emulator (test tree only), written from Intel's instruction-set
 * descriptions without looking at the YAML microcode. One call to {@link #step()} runs one instruction.
 * The documented instructions only; the ten undocumented opcodes throw.
 *
 * Project rules where the documents leave a choice (docs/cpu/8085.md lists them):
 * - Memory and I/O ports that were never written can't be read (UnsetRead), as in the simulator.
 * - Flag bits 5, 3 and 1 are not computed: instructions that set flags leave them alone; POP PSW loads them.
 * - AC after a subtraction (SUB, SBB, SUI, SBI, CMP, CPI, DCR) is the carry out of bit 3 of
 *   A + ~operand + (1 - borrow), i.e. set when there is no borrow out of bit 3.
 * - ANA/ANI set AC (8085); ORA/XRA clear it.
 * - DAA: add 06H if the low nibble is > 9 or AC; add 60H if A > 99H or CY (then CY = 1); AC is the carry
 *   out of bit 3 of that addition.
 * - No interrupt source exists: HLT halts for good; RIM reads SID = 0 and no pending interrupts.
 */
public final class I8085 {

    public static final int S = 0x80, Z = 0x40, AC = 0x10, P = 0x04, CY = 0x01;

    /** Reading memory or a port that was never written. */
    public static final class UnsetRead extends RuntimeException {
        public UnsetRead(String m) { super(m); }
    }

    /** An opcode with no documented instruction. */
    public static final class BadOpcode extends RuntimeException {
        public BadOpcode(String m) { super(m); }
    }

    public int a, f, b, c, d, e, h, l, sp, pc;
    public boolean ie;
    public int mask;      // RST 7.5 / 6.5 / 5.5 masks, bits 2..0
    public int sod;       // serial output latch
    public boolean halted;

    /** -1 = never written. */
    public final int[] mem = new int[0x10000];
    public final int[] port = new int[0x100];

    /** Addresses written by the last step (memory), for comparing. */
    public final java.util.List<Integer> writes = new java.util.ArrayList<>();
    public final java.util.List<Integer> portWrites = new java.util.ArrayList<>();

    public I8085() {
        java.util.Arrays.fill(mem, -1);
        java.util.Arrays.fill(port, -1);
    }

    // ------------------------------------------------------------------ memory

    public int read(int addr) {
        int v = mem[addr & 0xFFFF];
        if (v < 0) throw new UnsetRead(String.format("memory %04XH", addr & 0xFFFF));
        return v;
    }

    public void write(int addr, int v) {
        mem[addr & 0xFFFF] = v & 0xFF;
        writes.add(addr & 0xFFFF);
    }

    private int imm8() {
        int v = read(pc);
        pc = (pc + 1) & 0xFFFF;
        return v;
    }

    private int imm16() {
        int lo = imm8();
        return lo | (imm8() << 8);
    }

    private void push(int v) {
        sp = (sp - 1) & 0xFFFF;
        write(sp, v >> 8);
        sp = (sp - 1) & 0xFFFF;
        write(sp, v);
    }

    private int pop() {
        int lo = read(sp);
        sp = (sp + 1) & 0xFFFF;
        int hi = read(sp);
        sp = (sp + 1) & 0xFFFF;
        return lo | (hi << 8);
    }

    // ------------------------------------------------------------------ registers

    public int bc() { return (b << 8) | c; }

    public int de() { return (d << 8) | e; }

    public int hl() { return (h << 8) | l; }

    /** Register by its 3-bit code: B C D E H L M A. */
    private int reg(int code) {
        return switch (code) {
            case 0 -> b; case 1 -> c; case 2 -> d; case 3 -> e;
            case 4 -> h; case 5 -> l; case 6 -> read(hl()); default -> a;
        };
    }

    private void setReg(int code, int v) {
        v &= 0xFF;
        switch (code) {
            case 0 -> b = v; case 1 -> c = v; case 2 -> d = v; case 3 -> e = v;
            case 4 -> h = v; case 5 -> l = v; case 6 -> write(hl(), v); default -> a = v;
        }
    }

    /** Pair by its 2-bit code: BC DE HL SP. */
    private int pair(int code) {
        return switch (code) { case 0 -> bc(); case 1 -> de(); case 2 -> hl(); default -> sp; };
    }

    private void setPair(int code, int v) {
        v &= 0xFFFF;
        switch (code) {
            case 0 -> { b = v >> 8; c = v & 0xFF; }
            case 1 -> { d = v >> 8; e = v & 0xFF; }
            case 2 -> { h = v >> 8; l = v & 0xFF; }
            default -> sp = v;
        }
    }

    // ------------------------------------------------------------------ flags

    static boolean evenParity(int v) {
        return Integer.bitCount(v & 0xFF) % 2 == 0;
    }

    /** Set S, Z and P from a result; keep the other bits. */
    private void szp(int r) {
        r &= 0xFF;
        f &= ~(S | Z | P);
        if ((r & 0x80) != 0) f |= S;
        if (r == 0) f |= Z;
        if (evenParity(r)) f |= P;
    }

    private void set(int flag, boolean on) {
        if (on) f |= flag; else f &= ~flag;
    }

    private boolean cy() { return (f & CY) != 0; }

    // ------------------------------------------------------------------ ALU

    private void add(int v, int carry) {
        int r = a + v + carry;
        set(AC, ((a & 0x0F) + (v & 0x0F) + carry) > 0x0F);
        set(CY, r > 0xFF);
        a = r & 0xFF;
        szp(a);
    }

    /** a - v - borrow, flags as described; returns the result without storing it. */
    private int sub(int v, int borrow) {
        int r = a - v - borrow;
        set(AC, ((a & 0x0F) + ((~v) & 0x0F) + (1 - borrow)) > 0x0F);
        set(CY, r < 0);
        szp(r);
        return r & 0xFF;
    }

    private void alu(int op, int v) {
        switch (op) {
            case 0 -> add(v, 0);                                // ADD
            case 1 -> add(v, cy() ? 1 : 0);                     // ADC
            case 2 -> a = sub(v, 0);                            // SUB
            case 3 -> a = sub(v, cy() ? 1 : 0);                 // SBB
            case 4 -> { a &= v; szp(a); set(CY, false); set(AC, true); }    // ANA
            case 5 -> { a ^= v; szp(a); set(CY, false); set(AC, false); }   // XRA
            case 6 -> { a |= v; szp(a); set(CY, false); set(AC, false); }   // ORA
            default -> sub(v, 0);                               // CMP
        }
    }

    private boolean cond(int cc) {
        return switch (cc) {
            case 0 -> (f & Z) == 0;  case 1 -> (f & Z) != 0;
            case 2 -> (f & CY) == 0; case 3 -> (f & CY) != 0;
            case 4 -> (f & P) == 0;  case 5 -> (f & P) != 0;
            case 6 -> (f & S) == 0;  default -> (f & S) != 0;
        };
    }

    // ------------------------------------------------------------------ execution

    public static boolean documented(int op) {
        return switch (op) {
            case 0x08, 0x10, 0x18, 0x28, 0x38, 0xCB, 0xD9, 0xDD, 0xED, 0xFD -> false;
            default -> true;
        };
    }

    /** Run one instruction. */
    public void step() {
        if (halted) return;
        writes.clear();
        portWrites.clear();
        int op = imm8();
        if (!documented(op)) throw new BadOpcode(String.format("%02XH", op));

        if (op == 0x76) { halted = true; return; }                       // HLT
        if ((op & 0xC0) == 0x40) { setReg((op >> 3) & 7, reg(op & 7)); return; }   // MOV
        if ((op & 0xC0) == 0x80) { alu((op >> 3) & 7, reg(op & 7)); return; }      // ALU r

        int r = (op >> 3) & 7, rp = (op >> 4) & 3;
        switch (op) {
            case 0x00 -> { }                                              // NOP
            case 0x01, 0x11, 0x21, 0x31 -> setPair(rp, imm16());           // LXI
            case 0x02 -> write(bc(), a);                                  // STAX B
            case 0x12 -> write(de(), a);                                  // STAX D
            case 0x0A -> a = read(bc());                                  // LDAX B
            case 0x1A -> a = read(de());                                  // LDAX D
            case 0x03, 0x13, 0x23, 0x33 -> setPair(rp, pair(rp) + 1);      // INX
            case 0x0B, 0x1B, 0x2B, 0x3B -> setPair(rp, pair(rp) - 1);      // DCX
            case 0x09, 0x19, 0x29, 0x39 -> {                              // DAD
                int s = hl() + pair(rp);
                set(CY, s > 0xFFFF);
                setPair(2, s);
            }
            case 0x04, 0x0C, 0x14, 0x1C, 0x24, 0x2C, 0x34, 0x3C -> {       // INR
                int v = (reg(r) + 1) & 0xFF;
                set(AC, (v & 0x0F) == 0);
                szp(v);
                setReg(r, v);
            }
            case 0x05, 0x0D, 0x15, 0x1D, 0x25, 0x2D, 0x35, 0x3D -> {       // DCR
                int v = (reg(r) - 1) & 0xFF;
                set(AC, (v & 0x0F) != 0x0F);
                szp(v);
                setReg(r, v);
            }
            case 0x06, 0x0E, 0x16, 0x1E, 0x26, 0x2E, 0x36, 0x3E -> setReg(r, imm8());   // MVI
            case 0x07 -> { set(CY, (a & 0x80) != 0); a = ((a << 1) | (a >> 7)) & 0xFF; }          // RLC
            case 0x0F -> { set(CY, (a & 1) != 0); a = ((a >> 1) | (a << 7)) & 0xFF; }             // RRC
            case 0x17 -> { int c0 = cy() ? 1 : 0; set(CY, (a & 0x80) != 0); a = ((a << 1) | c0) & 0xFF; }   // RAL
            case 0x1F -> { int c0 = cy() ? 0x80 : 0; set(CY, (a & 1) != 0); a = (a >> 1) | c0; }            // RAR
            case 0x20 -> a = (ie ? 0x08 : 0) | (mask & 7);                  // RIM: SID 0, nothing pending
            case 0x30 -> {                                                // SIM
                if ((a & 0x08) != 0) mask = a & 7;
                if ((a & 0x40) != 0) sod = (a >> 7) & 1;
            }
            case 0x22 -> { int ad = imm16(); write(ad, l); write(ad + 1, h); }        // SHLD
            case 0x2A -> { int ad = imm16(); l = read(ad); h = read((ad + 1) & 0xFFFF); }   // LHLD
            case 0x32 -> write(imm16(), a);                               // STA
            case 0x3A -> a = read(imm16());                               // LDA
            case 0x27 -> {                                                // DAA
                int corr = 0;
                boolean carry = cy();
                if ((a & 0x0F) > 9 || (f & AC) != 0) corr |= 0x06;
                if (a > 0x99 || carry) { corr |= 0x60; carry = true; }
                set(AC, ((a & 0x0F) + (corr & 0x0F)) > 0x0F);
                a = (a + corr) & 0xFF;
                set(CY, carry);
                szp(a);
            }
            case 0x2F -> a = (~a) & 0xFF;                                 // CMA
            case 0x37 -> set(CY, true);                                   // STC
            case 0x3F -> set(CY, !cy());                                  // CMC
            case 0xC6, 0xCE, 0xD6, 0xDE, 0xE6, 0xEE, 0xF6, 0xFE -> alu(r, imm8());   // ADI..CPI
            case 0xC3 -> pc = imm16();                                    // JMP
            case 0xC2, 0xCA, 0xD2, 0xDA, 0xE2, 0xEA, 0xF2, 0xFA -> {       // Jcc
                int ad = imm16();
                if (cond(r)) pc = ad;
            }
            case 0xCD -> { int ad = imm16(); push(pc); pc = ad; }         // CALL
            case 0xC4, 0xCC, 0xD4, 0xDC, 0xE4, 0xEC, 0xF4, 0xFC -> {       // Ccc
                int ad = imm16();
                if (cond(r)) { push(pc); pc = ad; }
            }
            case 0xC9 -> pc = pop();                                      // RET
            case 0xC0, 0xC8, 0xD0, 0xD8, 0xE0, 0xE8, 0xF0, 0xF8 -> {       // Rcc
                if (cond(r)) pc = pop();
            }
            case 0xC7, 0xCF, 0xD7, 0xDF, 0xE7, 0xEF, 0xF7, 0xFF -> { push(pc); pc = r * 8; }   // RST
            case 0xC5, 0xD5, 0xE5 -> push(pair(rp));                      // PUSH B/D/H
            case 0xF5 -> push((a << 8) | f);                              // PUSH PSW
            case 0xC1, 0xD1, 0xE1 -> setPair(rp, pop());                  // POP B/D/H
            case 0xF1 -> { int v = pop(); a = v >> 8; f = v & 0xFF; }     // POP PSW
            case 0xE3 -> {                                                // XTHL
                int lo = read(sp), hi = read((sp + 1) & 0xFFFF);
                write(sp, l);
                write(sp + 1, h);
                l = lo;
                h = hi;
            }
            case 0xE9 -> pc = hl();                                       // PCHL
            case 0xF9 -> sp = hl();                                       // SPHL
            case 0xEB -> { int t = d; d = h; h = t; t = e; e = l; l = t; }   // XCHG
            case 0xD3 -> { int p = imm8(); port[p] = a; portWrites.add(p); }  // OUT
            case 0xDB -> {                                                // IN
                int p = imm8();
                if (port[p] < 0) throw new UnsetRead(String.format("port %02XH", p));
                a = port[p];
            }
            case 0xF3 -> ie = false;                                      // DI
            case 0xFB -> ie = true;                                       // EI
            default -> throw new BadOpcode(String.format("%02XH (unhandled)", op));
        }
    }
}
