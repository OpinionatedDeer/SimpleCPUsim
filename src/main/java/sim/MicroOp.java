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
