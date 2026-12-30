package sim;

import java.util.List;

public abstract class MicroOp {
    public abstract void execute(CPU cpu);

    /** Registers this op names directly, so loaders can check they exist. */
    List<String> registers() { return List.of(); }

    /**
     * Add +1 or -1 to buf as an unsigned integer, propagating carry/borrow
     * from the least significant byte (last byte for BIG, first for LITTLE).
     * Wraps around on overflow/underflow.
     */
    static void addOne(Buffer buf, int delta, Endianness e) {
        if (delta != 1 && delta != -1) {
            throw new IllegalArgumentException("delta must be +1 or -1");
        }
        int size = buf.getSize();
        for (int k = 0; k < size; k++) {
            int i = e == Endianness.BIG ? size - 1 - k : k;
            int val = (buf.getByte(i) & 0xFF) + delta;
            buf.setByte((byte) val, i);
            if (val >= 0 && val <= 0xFF) break;
        }
    }
}

class FetchNext extends MicroOp {
    private String pcReg;
    private String irReg;

    public FetchNext(String pc, String ir) {
        if (pc == null || ir == null) {
            throw new IllegalArgumentException("PC/IR cannot be null");
        }
        // The IR grows on fetch, so a shared register could never be written back as PC
        if (pc.equals(ir)) {
            throw new IllegalArgumentException("FetchNext: pc and ir must be different registers (both " + pc + ")");
        }
        this.pcReg = pc;
        this.irReg = ir;
    }

    List<String> registers() { return List.of(pcReg, irReg); }

    String pcRegister() { return pcReg; }

    @Override
    public String toString() { return "FetchNext pc=" + pcReg + " ir=" + irReg; }

    public void execute(CPU cpu) {
        if (cpu == null) throw new IllegalArgumentException("CPU null");

        Buffer pc = cpu.reg.read(pcReg);
        Buffer data = cpu.memory.read(pc);

        // A memory cell may be wider than one byte (CPU-defined); fetch all of it
        for (int i = 0; i < data.getSize(); i++) {
            cpu.reg.appendToReg(irReg, data.getByte(i));
        }

        addOne(pc, 1, cpu.getEndianness());
        cpu.reg.write(pcReg, pc);
    }
}

class ClearIR extends MicroOp {
    private String ir;

    public ClearIR(String ir) {
        if (ir == null) throw new IllegalArgumentException("IR null");
        this.ir = ir;
    }

    List<String> registers() { return List.of(ir); }

    @Override
    public String toString() { return "ClearIR ir=" + ir; }

    public void execute(CPU cpu) {
        cpu.reg.clearReg(ir);
    }
}

class End extends MicroOp {
    @Override
    public String toString() { return "End"; }

    public void execute(CPU cpu) {
        cpu.halt();
    }
}

class FlagOp extends MicroOp {
    private String name;

    public FlagOp(String name) {
        if (name == null) throw new IllegalArgumentException("Flag name null");
        this.name = name;
    }

    public String getName() { return name; }

    @Override
    public String toString() { return "Flag name=" + name; }

    public void execute(CPU cpu) {
        cpu.flags.evaluate(name, cpu);
    }
}

class IncReg extends MicroOp {
    private String reg;

    @Override
    public String toString() { return "IncReg reg=" + reg; }

    public IncReg(String reg) {
        if (reg == null) throw new IllegalArgumentException("Reg null");
        this.reg = reg;
    }

    List<String> registers() { return List.of(reg); }

    public void execute(CPU cpu) {
        Buffer b = cpu.reg.read(reg);
        addOne(b, 1, cpu.getEndianness());
        cpu.reg.write(reg, b);
    }
}

class DecReg extends MicroOp {
    private String reg;

    @Override
    public String toString() { return "DecReg reg=" + reg; }

    public DecReg(String reg) {
        if (reg == null) throw new IllegalArgumentException("Reg null");
        this.reg = reg;
    }

    List<String> registers() { return List.of(reg); }

    public void execute(CPU cpu) {
        Buffer b = cpu.reg.read(reg);
        addOne(b, -1, cpu.getEndianness());
        cpu.reg.write(reg, b);
    }
}

/** r1 = r1 OP r2, byte by byte; both registers must have the same size. */
abstract class BitwiseRegOp extends MicroOp {
    private String r1, r2;

    BitwiseRegOp(String r1, String r2) {
        if (r1 == null || r2 == null) {
            throw new IllegalArgumentException("Registers cannot be null");
        }
        this.r1 = r1;
        this.r2 = r2;
    }

    List<String> registers() { return List.of(r1, r2); }

    abstract int apply(int a, int b);

    /** The YAML type name, e.g. "AndReg" (not getClass().getSimpleName(): TeaVM may rename classes). */
    abstract String typeName();

    @Override
    public String toString() { return typeName() + " r1=" + r1 + " r2=" + r2; }

    public void execute(CPU cpu) {
        Buffer a = cpu.reg.read(r1);
        Buffer b = cpu.reg.read(r2);

        if (a.getSize() != b.getSize()) {
            throw new RuntimeException("Register size mismatch: " + r1 + " (" + a.getSize() + " bytes) vs "
                    + r2 + " (" + b.getSize() + " bytes)");
        }

        for (int i = 0; i < a.getSize(); i++) {
            a.setByte((byte) apply(a.getByte(i), b.getByte(i)), i);
        }

        cpu.reg.write(r1, a);
    }
}

class AndReg extends BitwiseRegOp {
    public AndReg(String r1, String r2) {
        super(r1, r2);
    }

    int apply(int a, int b) { return a & b; }

    String typeName() { return "AndReg"; }
}

class OrReg extends BitwiseRegOp {
    public OrReg(String r1, String r2) {
        super(r1, r2);
    }

    int apply(int a, int b) { return a | b; }

    String typeName() { return "OrReg"; }
}

class XorReg extends BitwiseRegOp {
    public XorReg(String r1, String r2) {
        super(r1, r2);
    }

    int apply(int a, int b) { return a ^ b; }

    String typeName() { return "XorReg"; }
}

/** A bit of a register, written REG.BIT in YAML (e.g. the carry-in of Add/Sub). */
record RegBit(String reg, int bit) {

    static RegBit parse(String text, String ctx) {
        int dot = text.lastIndexOf('.');
        if (dot <= 0 || dot == text.length() - 1) {
            throw new RuntimeException(ctx + ": expected REG.BIT, got '" + text + "'");
        }
        String digits = text.substring(dot + 1);
        for (int i = 0; i < digits.length(); i++) {
            char c = digits.charAt(i);
            if (c < '0' || c > '9') throw new RuntimeException(ctx + ": expected REG.BIT, got '" + text + "'");
        }
        if (digits.length() > 9) throw new RuntimeException(ctx + ": bit index too large in '" + text + "'");
        return new RegBit(text.substring(0, dot), Integer.parseInt(digits));
    }

    boolean read(CPU cpu) {
        return cpu.reg.read(reg).getBit(bit, cpu.getEndianness());
    }

    @Override
    public String toString() { return reg + "." + bit; }
}

/** memory[addr] = src: the cell becomes src's bytes. */
class Store extends MicroOp {
    private final String addr, src;

    Store(String addr, String src) {
        if (addr == null || src == null) throw new IllegalArgumentException("Registers cannot be null");
        this.addr = addr;
        this.src = src;
    }

    List<String> registers() { return List.of(addr, src); }

    String addrRegister() { return addr; }

    @Override
    public String toString() { return "Store addr=" + addr + " src=" + src; }

    public void execute(CPU cpu) {
        cpu.memory.write(cpu.reg.read(addr), cpu.reg.read(src));
    }
}

/** dst = memory[addr]; the cell must be as wide as dst. */
class Load extends MicroOp {
    private final String addr, dst;

    Load(String addr, String dst) {
        if (addr == null || dst == null) throw new IllegalArgumentException("Registers cannot be null");
        this.addr = addr;
        this.dst = dst;
    }

    List<String> registers() { return List.of(addr, dst); }

    String addrRegister() { return addr; }

    @Override
    public String toString() { return "Load addr=" + addr + " dst=" + dst; }

    public void execute(CPU cpu) {
        Buffer address = cpu.reg.read(addr);
        Buffer cell = cpu.memory.read(address);
        Buffer target = cpu.reg.read(dst);
        if (cell.getSize() != target.getSize()) {
            throw new RuntimeException("Load: cell at " + address.toHexString() + " is " + cell.getSize()
                    + " byte(s), register " + dst + " is " + target.getSize());
        }
        cpu.reg.write(dst, cell);
    }
}

/**
 * Copy bytes in storage order. Without offsets both registers must be the same size and all of
 * src is copied; with dstAt/srcAt/bytes, 'bytes' (default: the rest of src) bytes from src[srcAt]
 * go to dst[dstAt], and dst keeps its size.
 */
class Copy extends MicroOp {
    private final String dst, src;
    private final Integer dstAt, srcAt, bytes;   // null = not given

    Copy(String dst, String src, Integer dstAt, Integer srcAt, Integer bytes) {
        if (dst == null || src == null) throw new IllegalArgumentException("Registers cannot be null");
        if ((dstAt != null && dstAt < 0) || (srcAt != null && srcAt < 0) || (bytes != null && bytes < 0)) {
            throw new IllegalArgumentException("dstAt, srcAt and bytes cannot be negative");
        }
        this.dst = dst;
        this.src = src;
        this.dstAt = dstAt;
        this.srcAt = srcAt;
        this.bytes = bytes;
    }

    List<String> registers() { return List.of(dst, src); }

    private boolean whole() { return dstAt == null && srcAt == null && bytes == null; }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder("Copy dst=" + dst + " src=" + src);
        if (dstAt != null) sb.append(" dstAt=").append(dstAt);
        if (srcAt != null) sb.append(" srcAt=").append(srcAt);
        if (bytes != null) sb.append(" bytes=").append(bytes);
        return sb.toString();
    }

    public void execute(CPU cpu) {
        Buffer s = cpu.reg.read(src);
        Buffer d = cpu.reg.read(dst);
        if (whole()) {
            if (s.getSize() != d.getSize()) {
                throw new RuntimeException("Register size mismatch: " + dst + " (" + d.getSize() + " bytes) vs "
                        + src + " (" + s.getSize() + " bytes); give dstAt/srcAt/bytes to copy part of one");
            }
            cpu.reg.write(dst, s);
            return;
        }
        int from = srcAt != null ? srcAt : 0, to = dstAt != null ? dstAt : 0;
        int n = bytes != null ? bytes : s.getSize() - from;
        if (n < 0 || from > s.getSize() - n || to > d.getSize() - n) {
            throw new RuntimeException("Copy out of range: " + n + " byte(s) from " + src + "[" + from + "] ("
                    + s.getSize() + " bytes) to " + dst + "[" + to + "] (" + d.getSize() + " bytes)");
        }
        for (int i = 0; i < n; i++) d.setByte(s.getByte(from + i), to + i);
        cpu.reg.write(dst, d);
    }
}

/** reg = a constant. A register declared with size 0 (like IR) takes any length. */
class SetReg extends MicroOp {
    private final String reg;
    private final Buffer value;

    SetReg(String reg, Buffer value) {
        if (reg == null || value == null) throw new IllegalArgumentException("Register and value cannot be null");
        this.reg = reg;
        this.value = new Buffer(value);
    }

    List<String> registers() { return List.of(reg); }

    int length() { return value.getSize(); }

    @Override
    public String toString() {
        return "Set reg=" + reg + " value=" + (value.getSize() == 0 ? "[]" : value.toHexString());
    }

    public void execute(CPU cpu) {
        if (cpu.reg.getDeclaredSize(reg) == 0) {
            cpu.reg.replace(reg, value);
        } else {
            cpu.reg.write(reg, value);
        }
    }
}

/** Append src's bytes to reg (as FetchNext appends a memory cell), e.g. to dispatch on a value. */
class Append extends MicroOp {
    private final String reg, src;

    Append(String reg, String src) {
        if (reg == null || src == null) throw new IllegalArgumentException("Registers cannot be null");
        this.reg = reg;
        this.src = src;
    }

    List<String> registers() { return List.of(reg, src); }

    @Override
    public String toString() { return "Append reg=" + reg + " src=" + src; }

    public void execute(CPU cpu) {
        Buffer s = cpu.reg.read(src);
        for (int i = 0; i < s.getSize(); i++) cpu.reg.appendToReg(reg, s.getByte(i));
    }
}

/** r1 = r1 + r2 (+ cin) or r1 - r2 (- cin), unsigned with wrap-around, endian-aware; same sizes. */
abstract class ArithRegOp extends MicroOp {
    private final String r1, r2;
    private final RegBit cin;   // carry (Add) or borrow (Sub) in; null = none

    ArithRegOp(String r1, String r2, RegBit cin) {
        if (r1 == null || r2 == null) throw new IllegalArgumentException("Registers cannot be null");
        this.r1 = r1;
        this.r2 = r2;
        this.cin = cin;
    }

    List<String> registers() {
        return cin == null ? List.of(r1, r2) : List.of(r1, r2, cin.reg());
    }

    RegBit carryIn() { return cin; }

    abstract String typeName();

    abstract boolean subtract();

    @Override
    public String toString() {
        return typeName() + " r1=" + r1 + " r2=" + r2 + (cin != null ? " cin=" + cin : "");
    }

    public void execute(CPU cpu) {
        Buffer a = cpu.reg.read(r1);
        Buffer b = cpu.reg.read(r2);
        if (a.getSize() != b.getSize()) {
            throw new RuntimeException("Register size mismatch: " + r1 + " (" + a.getSize() + " bytes) vs "
                    + r2 + " (" + b.getSize() + " bytes)");
        }
        int carry = cin != null && cin.read(cpu) ? 1 : 0;
        int size = a.getSize();
        boolean big = cpu.getEndianness() == Endianness.BIG;
        for (int k = 0; k < size; k++) {
            int i = big ? size - 1 - k : k;
            int x = a.getByte(i) & 0xFF, y = b.getByte(i) & 0xFF;
            int v;
            if (subtract()) {
                v = x - y - carry;
                carry = v < 0 ? 1 : 0;
            } else {
                v = x + y + carry;
                carry = v > 0xFF ? 1 : 0;
            }
            a.setByte((byte) v, i);
        }
        cpu.reg.write(r1, a);
    }
}

class Add extends ArithRegOp {
    Add(String r1, String r2, RegBit cin) { super(r1, r2, cin); }

    String typeName() { return "Add"; }

    boolean subtract() { return false; }
}

class Sub extends ArithRegOp {
    Sub(String r1, String r2, RegBit cin) { super(r1, r2, cin); }

    String typeName() { return "Sub"; }

    boolean subtract() { return true; }
}

/** Shift reg by one bit (endian-aware), shifting in 0; the bit shifted out is in prev. */
abstract class ShiftOp extends MicroOp {
    private final String reg;

    ShiftOp(String reg) {
        if (reg == null) throw new IllegalArgumentException("Reg null");
        this.reg = reg;
    }

    List<String> registers() { return List.of(reg); }

    abstract boolean left();

    @Override
    public String toString() { return (left() ? "Shl" : "Shr") + " reg=" + reg; }

    public void execute(CPU cpu) {
        Buffer b = cpu.reg.read(reg);
        int size = b.getSize();
        boolean big = cpu.getEndianness() == Endianness.BIG;
        int carry = 0;
        for (int k = 0; k < size; k++) {
            // Shl walks from the least significant byte up, Shr from the most significant down
            int lsbFirst = big ? size - 1 - k : k;
            int i = left() ? lsbFirst : (big ? k : size - 1 - k);
            int v = b.getByte(i) & 0xFF;
            if (left()) {
                b.setByte((byte) ((v << 1) | carry), i);
                carry = v >>> 7;
            } else {
                b.setByte((byte) ((v >>> 1) | (carry << 7)), i);
                carry = v & 1;
            }
        }
        cpu.reg.write(reg, b);
    }
}

class Shl extends ShiftOp {
    Shl(String reg) { super(reg); }

    boolean left() { return true; }
}

class Shr extends ShiftOp {
    Shr(String reg) { super(reg); }

    boolean left() { return false; }
}
