package sim;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Random;
import java.util.function.BinaryOperator;

import static sim.Check.*;

public class MicroOpTest {

    private static final Endianness LE = Endianness.LITTLE, BE = Endianness.BIG;

    private static CPU cpuWith(Endianness e, Buffer a, Buffer b) {
        Registers regs = new Registers();
        regs.addReg("A", a.getSize());
        regs.addReg("B", b.getSize());
        regs.write("A", a);
        regs.write("B", b);
        return new CPU(new Memory(), regs, new ControlUnit(), e);
    }

    private static Buffer afterOp(MicroOp op, Endianness e, Buffer a, Buffer b) {
        CPU cpu = cpuWith(e, a, b);
        op.execute(cpu);
        return cpu.reg.read("A");
    }

    public static void main(String[] args) {
        System.out.println("=== MicroOpTest ===");

        Buffer zero2 = buf(0, 0);

        // --- IncReg / DecReg follow endianness ---
        check("LE INC 00FF -> 0100 (carry into 2nd byte)",
                afterOp(new IncReg("A"), LE, buf(0xFF, 0x00), zero2).equals(buf(0x00, 0x01)));
        check("BE INC 00FF -> 0100 (carry into 1st byte)",
                afterOp(new IncReg("A"), BE, buf(0x00, 0xFF), zero2).equals(buf(0x01, 0x00)));
        check("LE INC 0001 -> 0002 (no carry)",
                afterOp(new IncReg("A"), LE, buf(0x01, 0x00), zero2).equals(buf(0x02, 0x00)));
        check("LE INC FFFF wraps -> 0000",
                afterOp(new IncReg("A"), LE, buf(0xFF, 0xFF), zero2).equals(buf(0x00, 0x00)));
        check("LE DEC 0100 -> 00FF (borrow from 2nd byte)",
                afterOp(new DecReg("A"), LE, buf(0x00, 0x01), zero2).equals(buf(0xFF, 0x00)));
        check("BE DEC 0100 -> 00FF (borrow from 1st byte)",
                afterOp(new DecReg("A"), BE, buf(0x01, 0x00), zero2).equals(buf(0x00, 0xFF)));
        check("BE DEC 0000 wraps -> FFFF",
                afterOp(new DecReg("A"), BE, buf(0x00, 0x00), zero2).equals(buf(0xFF, 0xFF)));

        // --- FetchNext increments a multi-byte PC per endianness ---
        Registers regs = new Registers();
        regs.addReg("PC", 2);
        regs.addReg("IR", 0);
        regs.write("PC", buf(0xFF, 0x00));               // LE address 0x00FF
        Memory mem = new Memory();
        mem.write(buf(0xFF, 0x00), buf(0x42));
        CPU cpu = new CPU(mem, regs, new ControlUnit(), LE);
        new FetchNext("PC", "IR").execute(cpu);
        check("LE FetchNext reads memory at PC", cpu.reg.read("IR").equals(buf(0x42)));
        check("LE FetchNext PC 00FF -> 0100", cpu.reg.read("PC").equals(buf(0x00, 0x01)));

        // Multi-byte memory cell: whole cell is appended to IR, PC advances by one address
        Registers wr = new Registers();
        wr.addReg("PC", 1);
        wr.addReg("IR", 0);
        Memory wmem = new Memory();
        wmem.write(buf(0x00), buf(0x80, 0x50));
        CPU wcpu = new CPU(wmem, wr, new ControlUnit(), LE);
        new FetchNext("PC", "IR").execute(wcpu);
        check("FetchNext appends whole 2-byte cell", wcpu.reg.read("IR").equals(buf(0x80, 0x50)));
        check("FetchNext advances PC by one address", wcpu.reg.read("PC").equals(buf(0x01)));

        // --- Bitwise ops (byte-wise, endianness-independent) ---
        Buffer a = buf(0x0F, 0xF0), b = buf(0x3C, 0x3C);
        check("AndReg", afterOp(new AndReg("A", "B"), LE, a, b).equals(buf(0x0C, 0x30)));
        check("OrReg", afterOp(new OrReg("A", "B"), LE, a, b).equals(buf(0x3F, 0xFC)));
        check("XorReg", afterOp(new XorReg("A", "B"), LE, a, b).equals(buf(0x33, 0xCC)));
        check("AndReg leaves B unchanged", cpuAfterAnd(a, b).reg.read("B").equals(b));

        boolean threw = false;
        try {
            afterOp(new AndReg("A", "B"), LE, buf(0x01), buf(0x01, 0x02));
        } catch (RuntimeException e) {
            threw = true;
        }
        check("AndReg size mismatch throws", threw);

        // --- Bitwise ops loaded from microcode YAML ---
        ControlUnit cu = new ControlUnit();
        MicroCodeLoader.load("src/test/resources/MicroOpTest/microcode.yaml", cu);
        Registers r = new Registers();
        r.addReg("IR", 1);
        r.addReg("A", 1);
        r.addReg("B", 1);
        CPU yamlCpu = new CPU(new Memory(), r, cu, LE);
        yamlCpu.start();

        int[][] cases = {
                {0x01, 0x0F & 0x3C},   // AndReg
                {0x02, 0x0F | 0x3C},   // OrReg
                {0x03, 0x0F ^ 0x3C},   // XorReg
        };
        String[] names = {"AndReg", "OrReg", "XorReg"};
        for (int i = 0; i < cases.length; i++) {
            r.write("IR", buf(cases[i][0]));
            r.write("A", buf(0x0F));
            r.write("B", buf(0x3C));
            cu.step(yamlCpu, "IR");
            check("YAML " + names[i], r.read("A").equals(buf(cases[i][1])));
        }

        moreTests();

        finish("MICROOP");
    }

    private static CPU cpuAfterAnd(Buffer a, Buffer b) {
        CPU cpu = cpuWith(Endianness.LITTLE, a, b);
        new AndReg("A", "B").execute(cpu);
        return cpu;
    }

    private static String tag(Endianness e) { return e == BE ? "BE" : "LE"; }

    /** msg names register reg with its size n next to it, e.g. "ACC (1 bytes)". */
    private static boolean namesSize(String msg, String reg, int n) {
        return msg != null && msg.matches("(?s).*\\b" + reg + "\\W+" + n + "\\b.*");
    }

    private static String name(MicroOp op) { return op.getClass().getSimpleName(); }

    /** check() that also prints how many cases failed. */
    private static void noneBad(String name, int bad) {
        if (bad != 0) System.out.println("     (" + bad + " mismatches)");
        check(name, bad == 0);
    }

    /** 16-bit v as 2 bytes in storage order. */
    private static Buffer enc16(int v, Endianness e) {
        return e == BE ? buf(v >> 8, v & 0xFF) : buf(v & 0xFF, v >> 8);
    }

    /** v mod 2^(8n) as n bytes in storage order (BIG: last byte is LSB, LITTLE: first). */
    private static Buffer enc(BigInteger v, int n, Endianness e) {
        byte[] d = new byte[n];
        for (int i = 0; i < n; i++) d[e == BE ? n - 1 - i : i] = v.shiftRight(8 * i).byteValue();
        return new Buffer(d);
    }

    /** Unsigned value of b (BIG: last byte is LSB, LITTLE: first). */
    private static BigInteger dec(Buffer b, Endianness e) {
        byte[] d = b.getData();
        if (e == LE) {
            for (int i = 0, j = d.length - 1; i < j; i++, j--) { byte t = d[i]; d[i] = d[j]; d[j] = t; }
        }
        return new BigInteger(1, d);
    }

    /** n random bytes, two thirds of them 00 or FF so carries and masks hit the edges. */
    private static Buffer randBuf(Random rnd, int n) {
        int[] d = new int[n];
        for (int i = 0; i < n; i++) {
            int k = rnd.nextInt(3);
            d[i] = k == 0 ? 0x00 : k == 1 ? 0xFF : rnd.nextInt(256);
        }
        return buf(d);
    }

    /** PC = pc, IR = ir bytes, memory[pc] = cell; runs one FetchNext(PC, IR) directly. */
    private static CPU fetched(Endianness e, Buffer pc, Buffer cell, int... ir) {
        Registers r = new Registers();
        r.addReg("PC", pc.getSize());
        r.addReg("IR", 0);
        r.write("PC", pc);
        for (int b : ir) r.appendToReg("IR", (byte) b);
        Memory m = new Memory();
        m.write(pc, cell);
        CPU c = new CPU(m, r, new ControlUnit(), e);
        new FetchNext("PC", "IR").execute(c);
        return c;
    }

    /** PC(1)=00, IR(0), ACC(1), WIDE(2); memory[i] = program[i]; [] -> FetchNext(PC, IR). */
    private static CPU machine(Endianness e, int... program) {
        Registers r = new Registers();
        r.addReg("PC", 1);
        r.addReg("IR", 0);
        r.addReg("ACC", 1);
        r.addReg("WIDE", 2);
        Memory m = new Memory();
        for (int i = 0; i < program.length; i++) m.write(buf(i), buf(program[i]));
        ControlUnit cu = new ControlUnit();
        cu.register(buf(), List.of(new FetchNext("PC", "IR")));
        return new CPU(m, r, cu, e);
    }

    private static String tempYaml(String content) {
        try {
            Path p = Files.createTempFile("microop", ".yaml");
            p.toFile().deleteOnExit();
            Files.writeString(p, content);
            return p.toString();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void moreTests() {
        // --- IncReg / DecReg: exhaustive 16-bit, both endiannesses ---
        for (Endianness e : Endianness.values()) {
            CPU c = cpuWith(e, buf(0, 0), buf());
            for (int delta : new int[] {1, -1}) {
                MicroOp op = delta == 1 ? new IncReg("A") : new DecReg("A");
                int bad = 0;
                for (int v = 0; v <= 0xFFFF; v++) {
                    c.reg.write("A", enc16(v, e));
                    op.execute(c);
                    if (!c.reg.read("A").equals(enc16((v + delta) & 0xFFFF, e))) bad++;
                }
                noneBad(tag(e) + " " + name(op) + " on all 65536 16-bit values == (v"
                        + (delta == 1 ? "+" : "-") + "1) & 0xFFFF", bad);
            }
        }

        // --- IncReg / DecReg: carry and borrow chains on 3- and 4-byte registers ---
        IncReg inc = new IncReg("A");
        DecReg decr = new DecReg("A");
        check("BE INC 00FFFFFF -> 01000000 (carry through 3 bytes)",
                afterOp(inc, BE, buf(0x00, 0xFF, 0xFF, 0xFF), buf()).equals(buf(0x01, 0x00, 0x00, 0x00)));
        check("LE INC 00FFFFFF -> 01000000 (carry through 3 bytes)",
                afterOp(inc, LE, buf(0xFF, 0xFF, 0xFF, 0x00), buf()).equals(buf(0x00, 0x00, 0x00, 0x01)));
        check("BE DEC 01000000 -> 00FFFFFF (borrow through 3 bytes)",
                afterOp(decr, BE, buf(0x01, 0x00, 0x00, 0x00), buf()).equals(buf(0x00, 0xFF, 0xFF, 0xFF)));
        check("LE DEC 01000000 -> 00FFFFFF (borrow through 3 bytes)",
                afterOp(decr, LE, buf(0x00, 0x00, 0x00, 0x01), buf()).equals(buf(0xFF, 0xFF, 0xFF, 0x00)));
        check("LE INC 007FFF -> 008000 (carry stops at the middle byte)",
                afterOp(inc, LE, buf(0xFF, 0x7F, 0x00), buf()).equals(buf(0x00, 0x80, 0x00)));
        check("BE INC 127FFF -> 128000 (carry stops at the middle byte)",
                afterOp(inc, BE, buf(0x12, 0x7F, 0xFF), buf()).equals(buf(0x12, 0x80, 0x00)));
        check("LE DEC 058000 -> 057FFF (borrow stops at the middle byte)",
                afterOp(decr, LE, buf(0x00, 0x80, 0x05), buf()).equals(buf(0xFF, 0x7F, 0x05)));
        check("BE DEC 058000 -> 057FFF (borrow stops at the middle byte)",
                afterOp(decr, BE, buf(0x05, 0x80, 0x00), buf()).equals(buf(0x05, 0x7F, 0xFF)));
        check("LE INC 12FFFF -> 130000 (carry into the top byte)",
                afterOp(inc, LE, buf(0xFF, 0xFF, 0x12), buf()).equals(buf(0x00, 0x00, 0x13)));
        check("BE DEC 120000 -> 11FFFF (borrow from the top byte)",
                afterOp(decr, BE, buf(0x12, 0x00, 0x00), buf()).equals(buf(0x11, 0xFF, 0xFF)));

        // --- IncReg / DecReg: wrap-around both ways, 1- and 4-byte, both endiannesses ---
        for (Endianness e : Endianness.values()) {
            check(tag(e) + " INC 1-byte FF -> 00", afterOp(inc, e, buf(0xFF), buf()).equals(buf(0x00)));
            check(tag(e) + " DEC 1-byte 00 -> FF", afterOp(decr, e, buf(0x00), buf()).equals(buf(0xFF)));
            check(tag(e) + " INC 4-byte FFFFFFFF -> 00000000",
                    afterOp(inc, e, buf(0xFF, 0xFF, 0xFF, 0xFF), buf()).equals(buf(0, 0, 0, 0)));
            check(tag(e) + " DEC 4-byte 00000000 -> FFFFFFFF",
                    afterOp(decr, e, buf(0, 0, 0, 0), buf()).equals(buf(0xFF, 0xFF, 0xFF, 0xFF)));
        }

        // --- IncReg / DecReg vs BigInteger on random 1..16-byte registers ---
        Random rnd = new Random(54321);
        for (Endianness e : Endianness.values()) {
            int bad = 0;
            for (int t = 0; t < 2000; t++) {
                int n = 1 + rnd.nextInt(16);
                Buffer a = randBuf(rnd, n);
                BigInteger v = dec(a, e);
                if (!afterOp(inc, e, a, buf()).equals(enc(v.add(BigInteger.ONE), n, e))) bad++;
                if (!afterOp(decr, e, a, buf()).equals(enc(v.subtract(BigInteger.ONE), n, e))) bad++;
            }
            noneBad(tag(e) + " IncReg/DecReg == v+-1 mod 2^(8n) on 2000 random 1..16-byte values", bad);
        }

        // Endianness is read when the op runs, not when the CPU is built
        CPU sw = cpuWith(LE, buf(0x00, 0xFF), buf());
        inc.execute(sw);                          // LE: first byte is LSB -> [01 FF]
        sw.setEndianness(BE);
        inc.execute(sw);                          // BE: last byte is LSB -> [02 00]
        check("IncReg follows setEndianness between ops", sw.reg.read("A").equals(buf(0x02, 0x00)));

        // Ops change a copy and write it back: a buffer read before the op keeps its value
        CPU rc = cpuWith(LE, buf(0xFF, 0x00), buf());
        Buffer before = rc.reg.read("A");
        inc.execute(rc);
        check("IncReg leaves a buffer read before the op unchanged",
                before.equals(buf(0xFF, 0x00)) && rc.reg.read("A").equals(buf(0x00, 0x01)));

        // --- IncReg on a grown IR follows endianness and redirects dispatch ---
        for (Endianness e : Endianness.values()) {
            Buffer next = e == LE ? buf(0x11, 0x20) : buf(0x10, 0x21);
            CPU c = machine(e, 0x10, 0x20);
            c.cu.register(buf(0x10), List.of(new FetchNext("PC", "IR"), new IncReg("ACC")));
            c.cu.register(buf(0x10, 0x20), List.of(new IncReg("IR")));
            c.cu.register(next, List.of(new End()));
            String err = errorOf(c::run);
            check(tag(e) + " IncReg IR [10 20] -> " + next.toHexString() + ", then dispatches on it",
                    err == null && c.isHalted() && c.reg.read("IR").equals(next)
                            && c.reg.read("ACC").equals(buf(0x01)) && c.getIteration().intValue() == 5);
        }

        // --- FetchNext: PC wrap-around and multi-byte PC per endianness ---
        for (Endianness e : Endianness.values()) {
            CPU c1 = fetched(e, buf(0xFF), buf(0x42));
            check(tag(e) + " FetchNext 1-byte PC FF -> 00",
                    c1.reg.read("PC").equals(buf(0x00)) && c1.reg.read("IR").equals(buf(0x42)));
            CPU c2 = fetched(e, buf(0xFF, 0xFF), buf(0x42));
            check(tag(e) + " FetchNext 2-byte PC FFFF -> 0000",
                    c2.reg.read("PC").equals(buf(0x00, 0x00)) && c2.reg.read("IR").equals(buf(0x42)));
        }
        CPU be = fetched(BE, buf(0x00, 0xFF), buf(0xAA, 0xBB, 0xCC));
        check("BE FetchNext PC 00FF -> 0100", be.reg.read("PC").equals(buf(0x01, 0x00)));
        check("BE FetchNext appends a whole 3-byte cell", be.reg.read("IR").equals(buf(0xAA, 0xBB, 0xCC)));
        check("LE FetchNext PC FF00 -> FF01 (first byte is LSB)",
                fetched(LE, buf(0x00, 0xFF), buf(0x42)).reg.read("PC").equals(buf(0x01, 0xFF)));
        check("FetchNext appends after the bytes already in IR",
                fetched(LE, buf(0x00), buf(0x50), 0x80).reg.read("IR").equals(buf(0x80, 0x50)));

        // --- FetchNext at an unwritten address ---
        Registers mr = new Registers();
        mr.addReg("PC", 2);
        mr.addReg("IR", 0);
        mr.write("PC", buf(0x00, 0x05));
        mr.appendToReg("IR", (byte) 0xAA);
        Memory mm = new Memory();
        mm.write(buf(0x00, 0x00), buf(0x01));
        CPU mc = new CPU(mm, mr, new ControlUnit(), BE);
        String mmsg = errorOf(() -> new FetchNext("PC", "IR").execute(mc));
        check("FetchNext at an unwritten address throws, naming the address",
                mmsg != null && mmsg.contains("0005H"));
        check("FetchNext at an unwritten address leaves PC and IR untouched",
                mc.reg.read("PC").equals(buf(0x00, 0x05)) && mc.reg.read("IR").equals(buf(0xAA)));

        CPU fc = machine(LE, 0x10);              // second fetch runs past the program
        fc.cu.register(buf(0x10), List.of(new FetchNext("PC", "IR")));
        fc.start();
        fc.step();
        String fmsg = errorOf(fc::step);
        check("FetchNext past the program faults and halts",
                fmsg != null && fmsg.contains("01H") && fc.isHalted() && fc.cu.getState() == CUState.HALT);
        check("FetchNext fault keeps PC = 01 and IR = [10]",
                fc.reg.read("PC").equals(buf(0x01)) && fc.reg.read("IR").equals(buf(0x10)));

        // --- FetchNext with pc == ir is rejected when the op is built ---
        Throwable pcIr = thrown(() -> new FetchNext("PC", "PC"));
        check("FetchNext(PC, PC) rejected by the constructor, naming the register",
                pcIr instanceof IllegalArgumentException && pcIr.getMessage() != null && pcIr.getMessage().contains("PC"));
        String emptyKey = tempYaml("microcode:\n  []:\n    - {type: FetchNext, pc: PC, ir: PC}\n");
        String loadMsg = errorOf(() -> MicroCodeLoader.load(emptyKey, new ControlUnit()));
        check("FetchNext pc == ir rejected at load, with instruction [] and micro-op #1 context",
                loadMsg != null && loadMsg.contains("[]") && loadMsg.contains("#1")
                        && loadMsg.contains("FetchNext") && loadMsg.contains("PC"));
        String hexKey = tempYaml("microcode:\n  [0x80, 0x50]:\n    - {type: End}\n"
                + "    - {type: FetchNext, pc: IR, ir: IR}\n");
        String hexMsg = errorOf(() -> MicroCodeLoader.load(hexKey, new ControlUnit()));
        check("FetchNext pc == ir load error names instruction 8050H, micro-op #2 and the register",
                hexMsg != null && hexMsg.contains("8050H") && hexMsg.contains("#2") && hexMsg.contains("IR"));

        // --- And / Or / Xor vs BigInteger on random 1..4-byte values ---
        MicroOp[] bitOps = {new AndReg("A", "B"), new OrReg("A", "B"), new XorReg("A", "B")};
        List<BinaryOperator<BigInteger>> ref = List.of(BigInteger::and, BigInteger::or, BigInteger::xor);
        MicroOp[] selfOps = {new AndReg("A", "A"), new OrReg("A", "A"), new XorReg("A", "A")};
        int[] bad = new int[3];
        int selfBad = 0;
        rnd = new Random(12345);
        for (Endianness e : Endianness.values()) {
            for (int n = 1; n <= 4; n++) {
                for (int t = 0; t < 500; t++) {
                    Buffer a = randBuf(rnd, n), b = randBuf(rnd, n);
                    for (int k = 0; k < 3; k++) {
                        CPU c = cpuWith(e, a, b);
                        bitOps[k].execute(c);
                        Buffer want = enc(ref.get(k).apply(dec(a, e), dec(b, e)), n, e);
                        if (!c.reg.read("A").equals(want) || !c.reg.read("B").equals(b)) bad[k]++;
                    }
                    for (int k = 0; k < 3; k++) {
                        CPU c = cpuWith(e, a, b);
                        selfOps[k].execute(c);
                        if (!c.reg.read("A").equals(k == 2 ? new Buffer(n) : a)) selfBad++;
                    }
                }
            }
        }
        for (int k = 0; k < 3; k++) {
            noneBad(name(bitOps[k]) + " == BigInteger reference on 4000 random 1..4-byte pairs (LE+BE), B unchanged",
                    bad[k]);
        }
        noneBad("r1 == r2 on 4000 random values: And/Or keep A, Xor zeroes it", selfBad);

        // r1 == r2 self-aliasing, fixed value
        CPU al = cpuWith(LE, buf(0x5A, 0xC3), buf());
        new AndReg("A", "A").execute(al);
        boolean andKeeps = al.reg.read("A").equals(buf(0x5A, 0xC3));
        new OrReg("A", "A").execute(al);
        boolean orKeeps = al.reg.read("A").equals(buf(0x5A, 0xC3));
        new XorReg("A", "A").execute(al);
        check("AndReg A,A and OrReg A,A keep 5AC3", andKeeps && orKeeps);
        check("XorReg A,A zeroes A", al.reg.read("A").equals(buf(0x00, 0x00)));

        // --- Bitwise size mismatch ---
        for (MicroOp op : bitOps) {
            CPU c = cpuWith(LE, buf(0x12, 0x34), buf(0xFF));
            String msg = errorOf(() -> op.execute(c));
            check(name(op) + " rejects r1 wider than r2, naming A (2 bytes) and B (1 byte), r1 unchanged",
                    namesSize(msg, "A", 2) && namesSize(msg, "B", 1) && c.reg.read("A").equals(buf(0x12, 0x34)));
        }
        for (MicroOp op : new MicroOp[] {new AndReg("ACC", "WIDE"), new OrReg("ACC", "WIDE"), new XorReg("ACC", "WIDE")}) {
            CPU c = machine(LE, 0x10);
            c.cu.register(buf(0x10), List.of(op));
            c.reg.write("ACC", buf(0x5A));
            c.start();
            c.step();
            String msg = errorOf(c::step);
            check(name(op) + " ACC(1), WIDE(2) faults and halts, ACC unchanged",
                    msg != null && c.isHalted() && c.cu.getState() == CUState.HALT
                            && c.reg.read("ACC").equals(buf(0x5A)));
            check(name(op) + " size-mismatch fault names ACC (1 byte) and WIDE (2 bytes)",
                    namesSize(msg, "ACC", 1) && namesSize(msg, "WIDE", 2));
        }

        // --- Missing registers: the error names the register ---
        String[] labels = {"FetchNext pc", "FetchNext ir", "ClearIR", "IncReg", "DecReg",
                "AndReg r1", "OrReg r2", "XorReg r1"};
        MicroOp[] missing = {new FetchNext("NOPE", "IR"), new FetchNext("PC", "NOPE"), new ClearIR("NOPE"),
                new IncReg("NOPE"), new DecReg("NOPE"), new AndReg("NOPE", "ACC"), new OrReg("ACC", "NOPE"),
                new XorReg("NOPE", "ACC")};
        for (int i = 0; i < missing.length; i++) {
            MicroOp op = missing[i];
            CPU c = machine(LE, 0x10);
            String msg = errorOf(() -> op.execute(c));
            check(labels[i] + " on a missing register names it", msg != null && msg.contains("NOPE"));
        }

        // --- ClearIR ---
        Registers cr = new Registers();
        cr.addReg("A", 3);
        cr.addReg("IR", 0);
        cr.write("A", buf(0x12, 0x34, 0x56));
        cr.appendToReg("IR", (byte) 0x80);
        cr.appendToReg("IR", (byte) 0x50);
        CPU cc = new CPU(new Memory(), cr, new ControlUnit(), LE);
        new ClearIR("A").execute(cc);
        check("ClearIR on a fixed 3-byte register zeroes it, size kept", cc.reg.read("A").equals(buf(0, 0, 0)));
        new ClearIR("IR").execute(cc);
        check("ClearIR on a grown IR declared size 0 empties it", cc.reg.read("IR").getSize() == 0);
    }
}
