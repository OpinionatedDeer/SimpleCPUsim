package sim;

public class FlagTest {

    private static int failures = 0;

    private static void check(String name, boolean cond) {
        System.out.println((cond ? "PASS " : "FAIL ") + name);
        if (!cond) failures++;
    }

    private static boolean eval(String expr, Registers cur, Registers prev) {
        return FlagExprParser.parse(expr).eval(cur, prev, Endianness.LITTLE);
    }

    private static boolean throwsOn(Runnable r) {
        try {
            r.run();
            return false;
        } catch (RuntimeException e) {
            System.out.println("     (expected error: " + e.getMessage() + ")");
            return true;
        }
    }

    private static Registers regs(int a, int b) {
        Registers r = new Registers();
        r.addReg("A", 1);
        r.addReg("B", 1);
        r.write("A", new Buffer(new byte[]{(byte) a}));
        r.write("B", new Buffer(new byte[]{(byte) b}));
        return r;
    }

    /** Step until an instruction finishes with PC at the given address. */
    private static void runTo(CPU cpu, int pc) {
        for (int i = 0; i < 100 && cpu.isRunning(); i++) {
            cpu.cu.step(cpu, "IR");
            if (cpu.cu.isInstructionDone()
                    && cpu.reg.read("IR").getSize() == 0
                    && (cpu.reg.read("PC").getByte(0) & 0xFF) == pc) {
                return;
            }
        }
        throw new RuntimeException("Did not reach PC=" + pc);
    }

    private static int f(CPU cpu) {
        return cpu.reg.read("F").getByte(0) & 0xFF;
    }

    public static void main(String[] args) {
        System.out.println("=== FlagTest ===");

        // --- Expression semantics ---
        Registers none = new Registers();
        check("left-to-right: 1 | 0 & 0 == 0", !eval("1 | 0 & 0", none, none));
        check("!0 & 1 == 1", eval("!0 & 1", none, none));
        check("!(1|0) == 0", !eval("!(1|0)", none, none));
        check("nested !(!1|(0&1)) == 1", eval("!(!1|(0&1))", none, none));
        check("double negation !!1 == 1", eval("!!1", none, none));

        Registers cur = regs(0x02, 0x04);   // A.1 = 1, B.2 = 1
        Registers prevSet = regs(0x00, 0x04); // prev.B.2 = 1
        Registers prevClr = regs(0x00, 0x00); // prev.B.2 = 0
        check("!(A.1&prev.B.2) with prev.B.2=1 -> 0", !eval("!(A.1&prev.B.2)", cur, prevSet));
        check("!(A.1&prev.B.2) with prev.B.2=0 -> 1", eval("!(A.1&prev.B.2)", cur, prevClr));
        check("spaces optional", eval(" ! ( A.1 & prev.B.2 ) ", cur, prevClr));
        check("B.2 reads current", eval("B.2", cur, prevClr));
        check("prev.B.2 reads previous", !eval("prev.B.2", cur, prevClr));

        Registers withPrevReg = new Registers();
        withPrevReg.addReg("prev", 1);
        withPrevReg.write("prev", new Buffer(new byte[]{0x01}));
        check("register named 'prev' still usable", eval("prev.0", withPrevReg, withPrevReg));

        // --- Parse errors ---
        check("error: 'A.'", throwsOn(() -> FlagExprParser.parse("A.")));
        check("error: '& 1'", throwsOn(() -> FlagExprParser.parse("& 1")));
        check("error: 'A.1 &'", throwsOn(() -> FlagExprParser.parse("A.1 &")));
        check("error: '(A.1'", throwsOn(() -> FlagExprParser.parse("(A.1")));
        check("error: 'A.1)'", throwsOn(() -> FlagExprParser.parse("A.1)")));
        check("error: constant 2", throwsOn(() -> FlagExprParser.parse("2")));
        check("error: unknown op ^", throwsOn(() -> FlagExprParser.parse("A.1 ^ B.0")));

        // --- Load-time validation ---
        check("error: unknown register",
                throwsOn(() -> new FlagDefinition("X", "Q.0", "A", 0).validate(cur)));
        check("error: operand bit out of range",
                throwsOn(() -> new FlagDefinition("X", "A.8", "A", 0).validate(cur)));
        check("error: target bit out of range",
                throwsOn(() -> new FlagDefinition("X", "A.0", "B", 8).validate(cur)));

        // --- Bit indexing per endianness ---
        Buffer buf = new Buffer(new byte[]{(byte) 0x80, 0x01});
        check("BIG bit 0 = last byte LSB", buf.getBit(0, Endianness.BIG));
        check("BIG bit 15 = first byte MSB", buf.getBit(15, Endianness.BIG));
        check("LITTLE bit 0 = first byte LSB (clear)", !buf.getBit(0, Endianness.LITTLE));
        check("LITTLE bit 7 = first byte MSB", buf.getBit(7, Endianness.LITTLE));
        check("LITTLE bit 8 = second byte LSB", buf.getBit(8, Endianness.LITTLE));
        buf.setBit(1, true, Endianness.BIG);
        check("BIG setBit 1 -> last byte 0x03", buf.getByte(1) == 0x03);
        buf.setBit(15, false, Endianness.LITTLE);
        check("LITTLE clearBit 15 -> last byte 0x03 (bit 7 already clear)", buf.getByte(1) == 0x03);
        buf.setBit(7, false, Endianness.LITTLE);
        check("LITTLE clearBit 7 -> first byte 0x00", buf.getByte(0) == 0x00);

        // --- Flag bits agree with IncReg arithmetic on multi-byte registers ---
        for (Endianness e : Endianness.values()) {
            Registers mr = new Registers();
            mr.addReg("A", 2);
            mr.addReg("F", 1);
            // value 0x00FF in storage order for this endianness
            mr.write("A", e == Endianness.BIG ? new Buffer(new byte[]{0x00, (byte) 0xFF})
                                              : new Buffer(new byte[]{(byte) 0xFF, 0x00}));
            Flags mf = new Flags();
            mf.define(new FlagDefinition("HC", "prev.A.7 & !A.7 & A.8", "F", 4)); // carry out of low byte
            CPU mcpu = new CPU(new Memory(), mr, new ControlUnit(), mf, e);
            mcpu.snapshotPrev();
            new IncReg("A").execute(mcpu);           // 0x00FF -> 0x0100
            mf.evaluate("HC", mcpu);
            check(e + ": INC 00FF -> 0100 sets low-byte carry flag (bit 8)", (f(mcpu) & 0x10) != 0);
        }

        // --- Microcode validation ---
        Flags empty = new Flags();
        check("error: microcode references undefined flag",
                throwsOn(() -> MicroCodeLoader.load("src/test/resources/FlagTest/bad_microcode.yaml",
                        new ControlUnit(), empty)));

        // --- Full CPU run ---
        Registers r = new Registers();
        RegisterLoader.loadRegistersFromYaml("src/test/resources/FlagTest/registers.yaml", r);
        Flags flags = new Flags();
        FlagLoader.load("src/test/resources/FlagTest/flags.yaml", flags, r);
        ControlUnit cu = new ControlUnit();
        MicroCodeLoader.load("src/test/resources/FlagTest/microcode.yaml", cu, flags);

        /*
           00: 80 50  INC A   FF -> 00   Z=1 C=1
           02: 80 50  INC A   00 -> 01   Z=0 C=0
           04: 80 51  DEC A   01 -> 00   Z=1 C=0
           06: 80 51  DEC A   00 -> FF   Z=0 C=1
           08: FF     HALT
        */
        Memory mem = new Memory();
        int[] prog = {0x80, 0x50, 0x80, 0x50, 0x80, 0x51, 0x80, 0x51, 0xFF};
        for (int i = 0; i < prog.length; i++) {
            mem.write(new Buffer(new byte[]{(byte) i}), new Buffer(new byte[]{(byte) prog[i]}));
        }

        CPU cpu = new CPU(mem, r, cu, flags, Endianness.LITTLE);
        cpu.start();

        runTo(cpu, 2);
        check("INC FF->00: A=00", (r.read("A").getByte(0) & 0xFF) == 0x00);
        check("INC FF->00: F=0x41 (Z,C set)", f(cpu) == 0x41);

        runTo(cpu, 4);
        check("INC 00->01: F=0x00", f(cpu) == 0x00);

        runTo(cpu, 6);
        check("DEC 01->00: F=0x40 (Z via Z_dec on same bit)", f(cpu) == 0x40);

        runTo(cpu, 8);
        check("DEC 00->FF: A=FF", (r.read("A").getByte(0) & 0xFF) == 0xFF);
        check("DEC 00->FF: F=0x01 (borrow via C_dec on same bit)", f(cpu) == 0x01);

        CPU clone = cpu.copy();
        check("copy() keeps flag definitions", clone.flags.has("Z_inc"));
        // last non-flag op was ClearIR (after DecReg), so prev.A is already FF
        check("copy() keeps prev state", (clone.getPrevRegisters().read("A").getByte(0) & 0xFF) == 0xFF);
        check("copy() prev is independent", clone.getPrevRegisters() != cpu.getPrevRegisters());

        System.out.println("==================");
        System.out.println(failures == 0 ? "ALL FLAG TESTS PASSED" : failures + " FLAG TEST(S) FAILED");
        if (failures != 0) System.exit(1);
    }
}
