package sim;

import java.io.IOException;
import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import static sim.Check.*;

public class FlagTest {

    private static final Endianness BIG = Endianness.BIG, LITTLE = Endianness.LITTLE;

    private static boolean eval(String expr, Registers cur, Registers prev) {
        return FlagExprParser.parse(expr).eval(cur, prev, Endianness.LITTLE);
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

    private static Path dir;
    private static int fileNo = 0;

    private static String yaml(String content) {
        try {
            Path p = dir.resolve("flags" + fileNo++ + ".yaml");
            Files.writeString(p, content);
            return p.toString();
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    /** One flags.yaml list entry targeting F. */
    private static String entry(String name, String expr, String bit) {
        return "  - name: " + name + "\n    expr: \"" + expr + "\"\n    target: { reg: F, bit: " + bit + " }\n";
    }

    /** m contains every part. */
    private static boolean has(String m, String... parts) {
        if (m == null) return false;
        for (String p : parts) if (!m.contains(p)) return false;
        return true;
    }

    /** A(1), F(2), IR(0): what the validation and loader cases run against. */
    private static Registers vregs() {
        Registers r = new Registers();
        r.addReg("A", 1);
        r.addReg("F", 2);
        r.addReg("IR", 0);
        return r;
    }

    private static String loadError(String content) {
        String path = yaml(content);
        return errorOf(() -> FlagLoader.load(path, new Flags(), vregs()));
    }

    /** Flags targeting F, from (name, expr, bit) triples. */
    private static Flags flags(Object... t) {
        Flags fl = new Flags();
        for (int i = 0; i < t.length; i += 3) {
            fl.define(new FlagDefinition((String) t[i], (String) t[i + 1], "F", (Integer) t[i + 2]));
        }
        return fl;
    }

    /** Started CPU: PC(1), IR(0), A(1)=a, F(fSize); ops (if any) run for the empty IR. */
    private static CPU newCpu(int a, int fSize, Flags fl, Endianness e, MicroOp... ops) {
        Registers r = new Registers();
        r.addReg("PC", 1);
        r.addReg("IR", 0);
        r.addReg("A", 1);
        r.addReg("F", fSize);
        r.write("A", buf(a));
        ControlUnit cu = new ControlUnit();
        if (ops.length > 0) cu.register(buf(), List.of(ops));
        CPU c = new CPU(new Memory(), r, cu, fl, e);
        c.start();
        return c;
    }

    private static void steps(CPU c, int n) {
        for (int i = 0; i < n; i++) c.step();
    }

    /** Run r on a thread with a fixed 1 MiB stack, so stack-depth cases don't depend on -Xss; returns what it throws. */
    private static Throwable onFixedStack(Runnable r) {
        Throwable[] out = new Throwable[1];
        Thread t = new Thread(null, () -> {
            try {
                r.run();
            } catch (Throwable x) {
                out[0] = x;
            }
        }, "fixed-stack", 1 << 20);
        t.start();
        try {
            t.join();
        } catch (InterruptedException e) {
            throw new RuntimeException(e);
        }
        if (out[0] != null) {   // the message may quote a 100000-character expression
            String s = out[0].toString();
            System.out.println("     (thrown: " + (s.length() > 200 ? s.substring(0, 200) + "..." : s) + ")");
        }
        return out[0];
    }

    /** eval on a fixed 1 MiB stack, or null if it throws anything (Errors included). */
    private static Boolean evalOnFixedStack(String expr, Registers cur, Registers prev) {
        Boolean[] out = new Boolean[1];
        onFixedStack(() -> out[0] = eval(expr, cur, prev));
        return out[0];
    }

    /** Unsigned value of raw register bytes (independent of Buffer.getBit). */
    private static BigInteger value(byte[] raw, Endianness e) {
        byte[] msbFirst = new byte[raw.length];
        for (int i = 0; i < raw.length; i++) msbFirst[i] = raw[e == BIG ? i : raw.length - 1 - i];
        return new BigInteger(1, msbFirst);
    }

    // Expression AST for the differential test; Seq is a flat chain applied strictly left to right.
    private sealed interface Ast permits Lit, Ref, Not, Seq {}
    private record Lit(boolean v) implements Ast {}
    private record Ref(String reg, int bit, boolean prev) implements Ast {}
    private record Not(Ast inner) implements Ast {}
    private record Seq(List<Ast> terms, String ops) implements Ast {}

    private static final String[] NAMES = {"A", "R2", "prev"};

    private static Ast genSeq(Random r, int depth, Map<String, byte[]> regs) {
        List<Ast> terms = new ArrayList<>();
        StringBuilder ops = new StringBuilder();
        for (int i = 0, n = 1 + r.nextInt(4); i < n; i++) {
            if (i > 0) ops.append(r.nextBoolean() ? '&' : '|');
            terms.add(genUnary(r, depth, regs));
        }
        return new Seq(terms, ops.toString());
    }

    private static Ast genUnary(Random r, int depth, Map<String, byte[]> regs) {
        int c = r.nextInt(20);
        if (c < 2) return new Lit(r.nextBoolean());
        if (c < 5 && depth > 0) return new Not(genUnary(r, depth - 1, regs));
        if (c < 9 && depth > 0) return genSeq(r, depth - 1, regs);
        String reg = NAMES[r.nextInt(NAMES.length)];
        return new Ref(reg, r.nextInt(regs.get(reg).length * 8), r.nextBoolean());
    }

    /** Reference value: strictly left to right, or (prec) with '&' binding tighter than '|'. */
    private static boolean ref(Ast a, Map<String, byte[]> cur, Map<String, byte[]> prev, Endianness e, boolean prec) {
        return switch (a) {
            case Lit l -> l.v();
            case Ref x -> value((x.prev() ? prev : cur).get(x.reg()), e).testBit(x.bit());
            case Not n -> !ref(n.inner(), cur, prev, e, prec);
            case Seq s -> {
                boolean acc = ref(s.terms().get(0), cur, prev, e, prec), orDone = false;
                for (int i = 1; i < s.terms().size(); i++) {
                    boolean v = ref(s.terms().get(i), cur, prev, e, prec);
                    char op = s.ops().charAt(i - 1);
                    if (op == '&') acc = acc && v;
                    else if (!prec) acc = acc || v;
                    else { orDone |= acc; acc = v; }
                }
                yield orDone || acc;
            }
        };
    }

    private static String ws(Random r) {
        return switch (r.nextInt(8)) {
            case 0 -> " ";
            case 1 -> "  ";
            case 2 -> "\t";
            case 3 -> "\n";
            default -> "";
        };
    }

    /** Print in operand position: a multi-term Seq needs parens; sometimes add redundant ones. */
    private static String unary(Ast a, Random r) {
        String s = print(a, r);
        if (a instanceof Seq q && q.terms().size() > 1) s = "(" + ws(r) + s + ws(r) + ")";
        return r.nextInt(8) == 0 ? "(" + ws(r) + s + ws(r) + ")" : s;
    }

    private static String print(Ast a, Random r) {
        return switch (a) {
            case Lit l -> l.v() ? "1" : "0";
            case Ref x -> (x.prev() ? "prev" + ws(r) + "." + ws(r) : "") + x.reg() + ws(r) + "." + ws(r) + x.bit();
            case Not n -> "!" + ws(r) + unary(n.inner(), r);
            case Seq s -> {
                StringBuilder sb = new StringBuilder(unary(s.terms().get(0), r));
                for (int i = 1; i < s.terms().size(); i++) {
                    sb.append(ws(r)).append(s.ops().charAt(i - 1)).append(ws(r)).append(unary(s.terms().get(i), r));
                }
                yield sb.toString();
            }
        };
    }

    private static String visible(String s) {
        return s.replace("\n", "\\n").replace("\t", "\\t");
    }

    /** eval, or null if it throws (so one bad case doesn't abort the suite). */
    private static Boolean tryEval(String expr, Registers cur, Registers prev) {
        try {
            return eval(expr, cur, prev);
        } catch (RuntimeException e) {
            return null;
        }
    }

    public static void main(String[] args) throws IOException {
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

        dir = Files.createTempDirectory("simflag");
        differential();
        prevRegisterName();
        parseErrors();
        prevSemantics();
        targetBits();
        validation();
        deepExpressions();

        finish("FLAG");
    }

    private static void differential() {
        // --- Differential: random expressions vs a strict left-to-right reference ---
        Random r = new Random(20261009L);
        int cases = 4000, mismatches = 0, precDiffers = 0;
        String firstBad = null;
        for (int it = 0; it < cases; it++) {
            Endianness e = r.nextBoolean() ? BIG : LITTLE;
            Map<String, byte[]> cur = new HashMap<>(), prev = new HashMap<>();
            Registers rc = new Registers(), rp = new Registers();
            for (String n : NAMES) {
                int size = 1 + r.nextInt(3);
                byte[] c = new byte[size], p = new byte[size];
                r.nextBytes(c);
                r.nextBytes(p);
                cur.put(n, c);
                prev.put(n, p);
                rc.addReg(n, size);
                rc.write(n, new Buffer(c));
                rp.addReg(n, size);
                rp.write(n, new Buffer(p));
            }
            Ast a = genSeq(r, 4, cur);
            String s = ws(r) + unary(a, r) + ws(r);
            boolean want = ref(a, cur, prev, e, false), got;
            try {
                got = FlagExprParser.parse(s).eval(rc, rp, e);
            } catch (RuntimeException ex) {
                got = !want;
            }
            if (got != want && mismatches++ == 0) firstBad = visible(s);
            if (ref(a, cur, prev, e, true) != want) precDiffers++;
        }
        if (firstBad != null) System.out.println("     (first mismatch: " + firstBad + ")");
        // precDiffers guards the generator: it must keep producing cases where precedence matters
        check(cases + " random expressions (whitespace, extra parens, register 'prev', 1..3 bytes, both endiannesses)"
                + " match the left-to-right reference (" + precDiffers + " differ if '&' bound tighter)",
                mismatches == 0 && precDiffers > cases / 100);
    }

    private static void prevRegisterName() {
        // --- A register named prev, in every position ---
        Registers cur = new Registers(), snap = new Registers();
        cur.addReg("prev", 1);
        cur.addReg("A", 1);
        cur.write("prev", buf(0x01));
        cur.write("A", buf(0x08));
        snap.addReg("prev", 1);
        snap.addReg("A", 1);
        snap.write("prev", buf(0x80));
        String[][] cases = {
                {"prev.0", "1"}, {"prev.7", "0"}, {"prev.prev.7", "1"}, {"prev.prev.0", "0"},
                {"prev . prev . 7", "1"}, {"prev\n.\tprev\n.7", "1"}, {"prev . 0", "1"},
                {"prev.A.3", "0"}, {"A.3", "1"}, {"!prev.prev.7 | prev.0 & prev.prev.0", "0"},
        };
        for (String[] c : cases) {
            check("register 'prev' (now 01, snapshot 80): " + visible(c[0]) + " == " + c[1],
                    Boolean.valueOf(c[1].equals("1")).equals(tryEval(c[0], cur, snap)));
        }
    }

    private static void parseErrors() {
        // --- Parse error columns ---
        String[][] cases = {
                {"()", "2"}, {"!!", "3"}, {"A.3 A.7", "5"}, {"A..3", "3"}, {"A.3 && A.7", "6"}, {"  (A.1", "7"},
                {"A.-1", "3"}, {"prev.A", "7"}, {"A.1 ^ B.0", "5"}, {"A.1 &", "6"}, {"1 2", "3"}, {"A.2 | (B.1 & )", "14"},
                {"prev & A.0", "6"}, {"prev A.0", "6"},
        };
        for (String[] c : cases) {
            String m = errorOf(() -> FlagExprParser.parse(c[0]));
            check("parse error in '" + c[0] + "' reported at column " + c[1] + " with the expression",
                    m != null && m.matches("(?s).*column " + c[1] + "\\b.*") && m.contains(c[0]));
        }
        check("empty, blank and null expressions rejected", throwsOn(() -> FlagExprParser.parse(""))
                && throwsOn(() -> FlagExprParser.parse(" \t")) && throwsOn(() -> FlagExprParser.parse(null)));

        // --- Bit index beyond int: "Bit index too large" at the index's column ---
        String[][] big = {{"A.99999999999", "3"}, {"prev.A.2147483648", "8"}, {"A.0 | prev.A.99999999999", "14"}};
        for (String[] c : big) {
            String m = errorOf(() -> FlagExprParser.parse(c[0]));
            check("bit index beyond int in '" + c[0] + "': 'Bit index too large' at column " + c[1] + " with the expression",
                    m != null && m.contains("Bit index too large") && m.matches("(?s).*column " + c[1] + "\\b.*")
                            && m.contains(c[0]));
        }
        check("bit index 2147483647 (Integer.MAX_VALUE) still parses", !throwsOn(() -> FlagExprParser.parse("A.2147483647")));

        // --- Digits are ASCII only (Arabic-Indic 3, fullwidth 3), like YAML byte values ---
        String[][] nonAscii = {{"A.٣", "3"}, {"prev.A.３", "8"}, {"A.3٣", "4"}};
        boolean rejected = true;
        for (String[] c : nonAscii) {
            String m = errorOf(() -> FlagExprParser.parse(c[0]));
            rejected &= m != null && m.contains("Invalid character") && m.matches("(?s).*column " + c[1] + "\\b.*");
        }
        check("non-ASCII digits in a bit index are an invalid character at their column", rejected);
        check("a non-ASCII digit inside a register name is part of the name",
                !throwsOn(() -> FlagExprParser.parse("A٣.0")));
    }

    private static void prevSemantics() {
        // --- prev before the first step and right after a fetch ---
        Registers fr = new Registers();
        fr.addReg("PC", 1);
        fr.addReg("IR", 0);
        ControlUnit fcu = new ControlUnit();
        fcu.register(buf(), List.of(new FetchNext("PC", "IR")));
        fcu.register(buf(0x10), List.of(new ClearIR("IR")));
        Memory mem = new Memory();
        mem.write(buf(0x00), buf(0x10));
        CPU fc = new CPU(mem, fr, fcu, LITTLE);
        check("before the first step prev reads the current PC=00", fc.getPrevRegisters().read("PC").equals(buf(0x00)));
        fc.start();
        fc.step();
        Registers p = fc.getPrevRegisters();
        check("after FetchNext prev has PC=00 and an empty IR (now PC=01, IR=10)",
                p.read("PC").equals(buf(0x00)) && p.read("IR").getSize() == 0
                        && fr.read("PC").equals(buf(0x01)) && fr.read("IR").equals(buf(0x10)));
        fc.step();
        p = fc.getPrevRegisters();
        check("after ClearIR prev has the fetched IR=10 and PC=01",
                p.read("IR").equals(buf(0x10)) && p.read("PC").equals(buf(0x01)));

        // --- prev equals current before the first step, on the CPU and on a copy ---
        CPU orig = newCpu(0x01, 1, flags("P", "prev.A.0 & A.0", 3), BIG, new FlagOp("P"), new End());
        CPU early = orig.copy();
        early.start();
        orig.step();
        early.step();
        check("first op is a Flag: prev.A.0 == A.0 == 1 on the CPU and on a copy taken before any step (F=08)",
                f(orig) == 0x08 && f(early) == 0x08);

        // --- The first micro-op ever snapshots prev, even a Flag; Flag ops never advance it ---
        Flags sc = flags("SET", "1", 1, "COPYPREV", "prev.F.1", 2);
        CPU first = newCpu(0, 1, sc, LITTLE, new FlagOp("SET"), new FlagOp("COPYPREV"), new End());
        steps(first, 2);
        check("Flag ops before any non-Flag op: the first snapshots prev, so SET's write is not visible through prev (F=02)",
                f(first) == 0x02);

        // Five leading Flag ops on F=01: all of them read prev F=01, taken before the first
        Flags lead = flags("CLR0", "0", 0, "SET1", "1", 1, "CP0", "prev.F.0", 4, "CP1", "prev.F.1", 5,
                "EDGE", "F.1 & !prev.F.1", 6);
        CPU lc = newCpu(0, 1, lead, BIG, new FlagOp("CLR0"), new FlagOp("SET1"), new FlagOp("CP0"),
                new FlagOp("CP1"), new FlagOp("EDGE"), new End());
        lc.reg.write("F", buf(0x01));
        CPU lcCopy = lc.copy();   // taken before any step: no snapshot yet
        lcCopy.start();
        boolean consistent = true;
        for (int want : new int[]{0x00, 0x02, 0x12, 0x12, 0x52}) {
            lc.step();
            lcCopy.step();
            consistent &= f(lc) == want && f(lcCopy) == want;
        }
        check("five leading Flag ops all see prev F=01 (F: 00 02 12 12 52) on the CPU and on a copy taken before any step",
                consistent && lc.getPrevRegisters().read("F").equals(buf(0x01))
                        && lcCopy.getPrevRegisters().read("F").equals(buf(0x01)));
        check("after the first op prev is a snapshot, not the live registers", lc.getPrevRegisters() != lc.reg);

        CPU later = newCpu(0, 1, sc, LITTLE, new IncReg("A"), new FlagOp("SET"), new FlagOp("COPYPREV"), new End());
        steps(later, 3);
        check("after IncReg: SET's write is not visible through prev (F=02)", f(later) == 0x02);

        Flags cf = flags("C_inc", "prev.A.7 & !A.7", 0, "COPY", "prev.F.0", 1);
        CPU frozen = newCpu(0xFF, 1, cf, LITTLE,
                new IncReg("A"), new FlagOp("C_inc"), new FlagOp("C_inc"), new FlagOp("COPY"), new End());
        steps(frozen, 4);
        check("prev frozen across Flag ops: C_inc twice stays 1, prev.F.0 is the pre-IncReg 0 (F=01)", f(frozen) == 0x01);

        // --- A Flag after ClearIR compares against the state before ClearIR (documented rule) ---
        CPU right = newCpu(0xFF, 1, cf, LITTLE, new IncReg("A"), new FlagOp("C_inc"), new ClearIR("IR"), new End());
        CPU late = newCpu(0xFF, 1, cf, LITTLE, new IncReg("A"), new ClearIR("IR"), new FlagOp("C_inc"), new End());
        steps(right, 2);
        steps(late, 3);
        check("IncReg A; Flag C_inc: carry seen (F=01)", f(right) == 0x01);
        check("IncReg A; ClearIR; Flag C_inc: prev is post-IncReg, no carry (F=00, A=00)",
                f(late) == 0x00 && late.reg.read("A").equals(buf(0x00)));

        // --- copy() between IncReg and its Flag keeps prev ---
        CPU src = newCpu(0xFF, 1, cf, LITTLE,
                new IncReg("A"), new FlagOp("C_inc"), new IncReg("PC"), new IncReg("A"), new End());
        src.step();
        CPU copy = src.copy();
        steps(src, 3);
        copy.start();
        copy.step();
        check("copy taken after IncReg: the copy's Flag still sees the carry (F=01)", f(copy) == 0x01);
        check("copy keeps prev.A=FF while the original's prev moves on to 00",
                copy.getPrevRegisters().read("A").equals(buf(0xFF)) && src.getPrevRegisters().read("A").equals(buf(0x00)));
        check("original finishes with F=01, A=01", f(src) == 0x01 && src.reg.read("A").equals(buf(0x01)));
    }

    private static void targetBits() {
        // --- Multi-byte target bits per endianness ---
        Object[][] cases = {   // endianness, F size, bit, F afterwards (storage order)
                {BIG, 2, 0, buf(0x00, 0x01)}, {BIG, 2, 8, buf(0x01, 0x00)}, {BIG, 2, 15, buf(0x80, 0x00)},
                {LITTLE, 2, 0, buf(0x01, 0x00)}, {LITTLE, 2, 8, buf(0x00, 0x01)}, {LITTLE, 2, 15, buf(0x00, 0x80)},
                {BIG, 3, 12, buf(0x00, 0x10, 0x00)}, {BIG, 3, 16, buf(0x01, 0x00, 0x00)},
                {LITTLE, 3, 12, buf(0x00, 0x10, 0x00)}, {LITTLE, 3, 23, buf(0x00, 0x00, 0x80)},
        };
        for (Object[] c : cases) {
            int bit = (Integer) c[2];
            CPU cp = newCpu(0, (Integer) c[1], flags("S", "1", bit), (Endianness) c[0]);
            cp.flags.evaluate("S", cp);
            check(c[0] + " " + c[1] + "-byte F, set bit " + bit + " -> " + ((Buffer) c[3]).toHexString(),
                    cp.reg.read("F").equals(c[3]));
        }

        // --- Flags.evaluate changes only the target bit ---
        Random r = new Random(11);
        int bad = 0, n = 0;
        for (Endianness e : Endianness.values()) {
            for (int size = 1; size <= 3; size++) {
                for (int bit = 0; bit < size * 8; bit++) {
                    for (String ex : new String[]{"0", "1", "A.5", "!A.5"}) {
                        byte[] raw = new byte[size];
                        r.nextBytes(raw);
                        int a = r.nextInt(256);
                        CPU cp = newCpu(a, size, flags("X", ex, bit), e);
                        cp.reg.write("F", new Buffer(raw));
                        cp.flags.evaluate("X", cp);
                        boolean a5 = (a & 0x20) != 0;
                        boolean v = switch (ex) {
                            case "0" -> false;
                            case "1" -> true;
                            case "A.5" -> a5;
                            default -> !a5;
                        };
                        BigInteger want = v ? value(raw, e).setBit(bit) : value(raw, e).clearBit(bit);
                        n++;
                        if (!value(cp.reg.read("F").getData(), e).equals(want) || !cp.reg.read("A").equals(buf(a))) bad++;
                    }
                }
            }
        }
        check("Flags.evaluate writes only the target bit, operands untouched (" + n + " cases)", bad == 0);

        // --- Flag bit numbering agrees with IncReg/DecReg on random multi-byte values ---
        Random r2 = new Random(7);
        int wrong = 0;
        for (int it = 0; it < 2000; it++) {
            Endianness e = r2.nextBoolean() ? BIG : LITTLE;
            int size = 1 + r2.nextInt(4), d = r2.nextBoolean() ? 1 : -1, mode = r2.nextInt(4);
            byte[] raw = new byte[size];
            r2.nextBytes(raw);
            if (mode == 0) Arrays.fill(raw, (byte) (d == 1 ? 0xFF : 0x00));   // carry/borrow through every byte
            if (mode == 1) raw[e == BIG ? size - 1 : 0] = (byte) (d == 1 ? 0xFE : 0x01);   // low byte stops at FF/00
            BigInteger want = value(raw, e).add(BigInteger.valueOf(d)).mod(BigInteger.ONE.shiftLeft(8 * size));
            Buffer b = new Buffer(raw);
            MicroOp.addOne(b, d, e);
            for (int k = 0; k < 8 * size; k++) {
                if (b.getBit(k, e) != want.testBit(k)) {
                    wrong++;
                    break;
                }
            }
        }
        check("getBit(k) after +1/-1 is bit k of (v+-1) mod 2^(8n): 2000 random 1..4-byte values", wrong == 0);

        // --- Self-toggling flag; two flags on one bit (last writer wins) ---
        CPU tc = newCpu(0, 1, flags("TOG", "!F.0", 0, "ONE", "1", 3, "ZERO", "0", 3), LITTLE);
        tc.flags.evaluate("TOG", tc);
        int t1 = f(tc);
        tc.flags.evaluate("TOG", tc);
        check("!F.0 -> F.0 toggles: 01 then 00", t1 == 0x01 && f(tc) == 0x00);
        tc.flags.evaluate("ONE", tc);
        int one = f(tc);
        tc.flags.evaluate("ZERO", tc);
        int zero = f(tc);
        tc.flags.evaluate("ONE", tc);
        check("ONE / ZERO / ONE on F.3: last writer wins (08, 00, 08)", one == 0x08 && zero == 0x00 && f(tc) == 0x08);
        String m = errorOf(() -> tc.flags.evaluate("NOPEQ", tc));
        check("evaluating an undefined flag names it", m != null && m.contains("NOPEQ"));
        m = errorOf(() -> tc.flags.define(new FlagDefinition("TOG", "1", "F", 1)));
        check("define rejects a duplicate name", m != null && m.contains("TOG"));
    }

    private static void validation() {
        // --- Validation messages ---
        Registers vr = vregs();
        String m = errorOf(() -> new FlagDefinition("TBQ", "1", "F", 16).validate(vr));
        check("target bit 16 on 2-byte F: names flag, bit, register and bit count",
                m != null && m.contains("TBQ") && m.contains("bit 16") && m.contains("register F") && m.contains("16 bits"));
        m = errorOf(() -> new FlagDefinition("OBQ", "A.1 | prev.A.8", "F", 0).validate(vr));
        check("operand prev.A.8 on 1-byte A: names flag, bit, register and bit count",
                m != null && m.contains("OBQ") && m.contains("bit 8") && m.contains("register A") && m.contains("8 bits"));
        m = errorOf(() -> new FlagDefinition("URQ", "A.0 & Nope.0", "F", 0).validate(vr));
        check("unknown operand register: names flag and register", m != null && m.contains("URQ") && m.contains("Nope"));
        m = errorOf(() -> new FlagDefinition("UTQ", "1", "Nope", 0).validate(vr));
        check("unknown target register: names flag and register", m != null && m.contains("UTQ") && m.contains("Nope"));
        // Whether IR bits should be referenceable is an open design question; only the message is checked
        m = errorOf(() -> new FlagDefinition("IRQ", "IR.0", "F", 0).validate(vr));
        check("IR.0 with IR declared size 0: if rejected, says register IR has 0 bits",
                m == null || (m.contains("IR") && m.contains("0 bits")));
        // Validation uses the declared size: ClearIR shrinks a grown register back to it
        Registers grown = vregs();
        grown.appendToReg("IR", (byte) 0x01);
        grown.appendToReg("A", (byte) 0x02);
        String mIr = errorOf(() -> new FlagDefinition("GIR", "IR.0", "F", 0).validate(grown));
        String mA = errorOf(() -> new FlagDefinition("GA", "A.8", "F", 0).validate(grown));
        String mT = errorOf(() -> new FlagDefinition("GT", "1", "A", 8).validate(grown));
        check("bits past the declared size of a grown register rejected (operand and target)",
                has(mIr, "GIR", "IR", "0 bits") && has(mA, "GA", "bit 8", "register A", "8 bits")
                        && has(mT, "GT", "bit 8", "register A", "8 bits"));
        check("bits within the declared size of a grown register still accepted",
                errorOf(() -> new FlagDefinition("GOK", "A.7", "A", 0).validate(grown)) == null);
        m = errorOf(() -> new FlagDefinition("MXQ", "A.2147483647", "F", 0).validate(vr));
        check("operand bit Integer.MAX_VALUE is a range error", m != null && m.contains("2147483647") && m.contains("8 bits"));
        m = errorOf(() -> new FlagDefinition("MXQ", "1", "F", Integer.MAX_VALUE).validate(vr));
        check("target bit Integer.MAX_VALUE is a range error", m != null && m.contains("2147483647") && m.contains("16 bits"));
        check("negative target bit, empty name, empty target register rejected",
                throwsOn(() -> new FlagDefinition("X", "1", "F", -1)) && throwsOn(() -> new FlagDefinition("", "1", "F", 0))
                        && throwsOn(() -> new FlagDefinition("X", "1", "", 0)));

        // --- Validation reaches every operand position ---
        String[] badRefs = {"Nope.0", "prev.Nope.0", "A.8", "prev.A.8"};
        String[] spots = {"X", "!X", "(X)", "X & A.0", "A.0 | X", "!(0 | !(X & 1))", "(X | A.1) & 1", "!!(A.0 & 1 | X)"};
        int missed = 0;
        for (String bad : badRefs) {
            for (String spot : spots) {
                String ex = spot.replace("X", bad);
                try {
                    new FlagDefinition("PQ", ex, "F", 0).validate(vr);
                    System.out.println("     (accepted: " + ex + ")");
                    missed++;
                } catch (RuntimeException e) {
                    if (!String.valueOf(e.getMessage()).contains(bad.contains("Nope") ? "Nope" : "bit 8")) missed++;
                }
            }
        }
        check("unknown register / out-of-range bit rejected in every operand position ("
                + badRefs.length * spots.length + " cases)", missed == 0);

        // --- FlagLoader errors name the flag ---
        m = loadError("flags:\n" + entry("Z", "A.0", "0") + entry("CQ", "A.0 | Nope.0", "1"));
        check("second flag with unknown register: names flag CQ and register Nope",
                m != null && m.contains("CQ") && m.contains("Nope"));
        m = loadError("flags:\n" + entry("DUPQ", "A.0", "0") + entry("DUPQ", "A.1", "1"));
        check("duplicate flag name in a file rejected",
                m != null && m.contains("DUPQ") && m.toLowerCase().matches("(?s).*(already|duplicate).*"));
        m = loadError("flags:\n" + entry("NEGQ", "A.0", "-1"));
        check("target bit -1 rejected with flag name",
                m != null && m.contains("NEGQ") && (m.contains("negative") || m.contains("-1")));
        m = loadError("flags:\n" + entry("STRQ", "A.0", "x"));
        check("non-numeric target bit rejected with flag name", m != null && m.contains("STRQ") && m.contains("bit"));
        m = loadError("flags:\n" + entry("COLQ", "A.1 &", "0"));
        check("expression error through the loader: flag name and column", m != null && m.contains("COLQ") && m.contains("column 6"));
        m = loadError("flags:\n" + entry("BIGQ", "1", "16"));
        check("target bit 16 on 2-byte F rejected at load", m != null && m.contains("BIGQ") && m.contains("16 bits"));

        // --- Target bit integers: decimal (leading zeros allowed) or 0x hex only ---
        Flags oct = new Flags();
        String octPath = yaml("flags:\n" + entry("OCT", "A.0", "010") + entry("HEX", "A.0", "0x0B"));
        Throwable t = thrown(() -> FlagLoader.load(octPath, oct, vregs()));
        check("target bit 010 loads as decimal bit 10 (not octal 8), 0x0B as bit 11",
                t == null && oct.get("OCT").getTargetBit() == 10 && oct.get("HEX").getTargetBit() == 11);
        for (String bit : new String[]{"0b1", "1_0", "1:30", "0x1_0", "\"10\""}) {
            m = loadError("flags:\n" + entry("NIQ", "A.0", bit));
            check("target bit " + bit + " is not an integer: rejected naming the flag and 'bit'",
                    m != null && m.contains("NIQ") && m.contains("'bit'") && m.contains("integer"));
        }
    }

    private static void deepExpressions() {
        // --- Long and deeply nested expressions ---
        Registers none = new Registers();
        check("50 nested parens around 51 '!' parse and evaluate (!0 -> 1)",
                eval("(".repeat(50) + "!".repeat(51) + "0" + ")".repeat(50), none, none));

        Registers cur = regs(0x01, 0x00), prev = regs(0x00, 0x00);   // A.0 = 1, prev.A.0 = 0
        String chain = "0" + "|0".repeat(99_998) + "|A.0";   // 100000 terms
        check("100000-term '|' chain parses and evaluates on a 1 MiB stack (-> A.0 = 1)",
                Boolean.TRUE.equals(evalOnFixedStack(chain, cur, prev)));
        String chainPath = yaml("flags:\n" + entry("CHAIN", chain, "0"));
        Flags chainFlags = new Flags();
        Throwable t = onFixedStack(() -> FlagLoader.load(chainPath, chainFlags, vregs()));
        check("FlagLoader loads and validates a 100000-term chain on a 1 MiB stack", t == null && chainFlags.has("CHAIN"));
        String badChain = "0" + "|0".repeat(99_998) + "|Nope.0";
        t = onFixedStack(() -> new FlagDefinition("BADCH", badChain, "F", 0).validate(vregs()));
        check("validate reaches the last of 100000 terms: unknown register Nope",
                t instanceof RuntimeException && t.getMessage().contains("BADCH") && t.getMessage().contains("Nope"));

        // --- Parenthesis nesting: 256 levels parse, the 257th '(' is rejected at its column ---
        String parens = "(".repeat(50_000) + "A.0" + ")".repeat(50_000);
        t = onFixedStack(() -> FlagExprParser.parse(parens));
        check("50000 nested parens: a RuntimeException (not StackOverflowError) at the 257th '(', column 257",
                t instanceof RuntimeException && tooDeep(t.getMessage(), 257));
        String deepPath = yaml("flags:\n" + entry("DEEP", parens, "0"));
        t = onFixedStack(() -> FlagLoader.load(deepPath, new Flags(), vregs()));
        check("FlagLoader, 50000 nested parens: 'Flag load failed', flag DEEP, nesting error at column 257",
                t instanceof RuntimeException && t.getMessage().startsWith("Flag load failed")
                        && t.getMessage().contains("DEEP") && tooDeep(t.getMessage(), 257));

        String p256 = "(".repeat(256) + "!A.0" + ")".repeat(256), q256 = "(".repeat(256) + "prev.A.0 | A.0" + ")".repeat(256);
        check("256 nested parens parse and evaluate on a 1 MiB stack (!A.0 -> 0)",
                Boolean.FALSE.equals(evalOnFixedStack(p256, cur, prev)));
        check("two sibling 256-deep groups: nesting depth is per group (0 | 1 -> 1)",
                Boolean.TRUE.equals(evalOnFixedStack(p256 + " | " + q256, cur, prev)));
        String p257 = "(" + q256 + ")";
        check("257 nested parens rejected at column 257", tooDeep(errorOf(() -> FlagExprParser.parse(p257)), 257));
        check("'1 & ' + 257 nested parens rejected at column 261", tooDeep(errorOf(() -> FlagExprParser.parse("1 & " + p257)), 261));
        int sibCol = p256.length() + 3 + 257;
        check("256-deep group | 257-deep group: rejected in the second group (column " + sibCol + ")",
                tooDeep(errorOf(() -> FlagExprParser.parse(p256 + " | " + p257)), sibCol));

        // 256 levels, each a chain with '!' runs and prev, against a running reference value
        Random nr = new Random(256);
        String mixed = "A.0";
        boolean mv = true;
        for (int i = 0; i < 256; i++) {
            switch (nr.nextInt(4)) {
                case 0 -> mixed = "(1 & " + mixed + ")";
                case 1 -> mixed = "(" + mixed + " | prev.A.0)";
                case 2 -> { mixed = "(!" + mixed + " & 1)"; mv = !mv; }
                default -> { mixed = "(0 | !!!" + mixed + ")"; mv = !mv; }
            }
        }
        check("256 levels of chains, '!' runs and prev evaluate like the reference (" + (mv ? 1 : 0) + ")",
                Boolean.valueOf(mv).equals(evalOnFixedStack(mixed, cur, prev)));
        String mixedOver = "(" + mixed + ")";
        int mixedCol = 0;
        for (int i = 0, open = 0; mixedCol == 0 && i < mixedOver.length(); i++) {
            if (mixedOver.charAt(i) == '(' && ++open == 257) mixedCol = i + 1;
        }
        int col = mixedCol;
        check("the same wrapped once more is rejected at its 257th '(' (column " + col + ")",
                tooDeep(errorOf(() -> FlagExprParser.parse(mixedOver)), col));

        // --- Runs of '!' collapse: an even count cancels, an odd count negates ---
        String n100k = "!".repeat(100_000), n100k1 = n100k + "!";
        Object[][] nots = {   // name, expression, value with A.0 = 1 and prev.A.0 = 0
                {"100000 '!' A.0", n100k + "A.0", true},
                {"100001 '!' A.0", n100k1 + "A.0", false},
                {"100000 '!' (0 | A.0)", n100k + "(0 | A.0)", true},
                {"100001 '!' (0 | A.0)", n100k1 + "(0 | A.0)", false},
                {"1 & <100001 '!'> prev.A.0 & A.0", "1 & " + n100k1 + "prev.A.0 & A.0", true},
                {"1 & <100000 '!'> prev.A.0 | 0", "1 & " + n100k + "prev.A.0 | 0", false},
                {"A.0 & <100000 '!'> (prev.A.0 | 1) & <99999 '!'> prev.A.0",
                        "A.0 & " + n100k + "(prev.A.0 | 1) & " + "!".repeat(99_999) + "prev.A.0", true},
                {"! ! !\\t!\\n!A.0 (whitespace inside the run)", "! ! !\t!\n!A.0", false},
                {"!!!(!!(A.0 & !!!0))", "!!!(!!(A.0 & !!!0))", false},
                {"0 | !!(!!!!prev.A.0 | !!!!!!0) | !!!!A.0", "0 | !!(!!!!prev.A.0 | !!!!!!0) | !!!!A.0", true},
        };
        for (Object[] c : nots) {
            check("'!' run: " + c[0] + " == " + ((Boolean) c[2] ? 1 : 0) + " (1 MiB stack)",
                    c[2].equals(evalOnFixedStack((String) c[1], cur, prev)));
        }

        // --- 100000-term chains with prev operands vs the left-to-right reference ---
        Random r = new Random(100_000L);
        int trials = 24, wrong = 0, precDiffers = 0, prevMatters = 0, ones = 0;
        for (int it = 0; it < trials; it++) {
            int a = r.nextInt(256), pa = r.nextInt(256);
            Map<String, byte[]> cm = Map.of("A", new byte[]{(byte) a}), pm = Map.of("A", new byte[]{(byte) pa});
            // Odd trials: nearly every operator is the identity for its term, so terms far from the end decide
            boolean far = it % 2 == 1;
            List<Ast> terms = new ArrayList<>();
            StringBuilder ops = new StringBuilder();
            for (int i = 0; i < 100_000; i++) {
                Ast term = r.nextInt(5) == 0 ? new Lit(r.nextBoolean()) : new Ref("A", r.nextInt(8), r.nextBoolean());
                for (int k = r.nextInt(3); k > 0; k--) term = new Not(term);
                if (i > 0) {
                    boolean v = ref(term, cm, pm, LITTLE, false);
                    ops.append(far && r.nextInt(1000) != 0 ? (v ? '&' : '|') : (r.nextBoolean() ? '&' : '|'));
                }
                terms.add(term);
            }
            Seq seq = new Seq(terms, ops.toString());
            boolean want = ref(seq, cm, pm, LITTLE, false);
            if (!Boolean.valueOf(want).equals(evalOnFixedStack(print(seq, r), regs(a, 0), regs(pa, 0)))) wrong++;
            if (ref(seq, cm, pm, LITTLE, true) != want) precDiffers++;
            if (ref(seq, cm, cm, LITTLE, false) != want) prevMatters++;
            if (want) ones++;
        }
        // The counts guard the generator: precedence and prev must matter in some trials, both results occur
        check(trials + " random 100000-term chains (prev operands, '!' runs, extra parens) match the left-to-right reference ("
                        + precDiffers + " differ if '&' bound tighter, " + prevMatters + " if prev read the current registers, "
                        + ones + " are 1)",
                wrong == 0 && precDiffers > 0 && prevMatters > 0 && ones > 0 && ones < trials);

        // --- A left-deep BinaryExpr tree in a CPU step ---
        // The parser now builds one flat chain; this builds the same 100000-term chain pair by pair
        // as a left-deep BinaryExpr tree, attached directly (validate() never sees it). Evaluating it
        // must not recurse once per level either.
        FlagExpr head = new ConstExpr(false);
        for (int i = 2; i < 100_000; i++) head = new BinaryExpr('|', head, new ConstExpr(false));
        FlagExpr tree = new BinaryExpr('|', head, new BitRef("A", 0, false));
        Flags lf = new Flags();
        lf.define(new FlagDefinition("LONG", "A.0", "F", 0) {
            @Override
            public FlagExpr getExpr() { return tree; }
        });
        CPU lc = newCpu(0x01, 1, lf, LITTLE, new FlagOp("LONG"), new IncReg("PC"), new End());
        Throwable err = onFixedStack(lc::step);
        check("left-deep 100000-term BinaryExpr flag in a CPU step on a 1 MiB stack: F=01, CPU not halted",
                err == null && f(lc) == 0x01 && !lc.isHalted() && lc.cu.getState() != CUState.HALT);
        onFixedStack(lc::step);
        check("left-deep BinaryExpr flag: the next step runs IncReg PC (PC=01)", lc.reg.read("PC").equals(buf(0x01)));

        // --- An Error inside a flag expression halts the CPU like a fault ---
        StackOverflowError boom = new StackOverflowError("synthetic flag overflow");
        Flags ef = new Flags();
        ef.define(new FlagDefinition("BOOM", "A.0", "F", 0) {
            @Override
            public FlagExpr getExpr() {
                return new FlagExpr() {
                    boolean eval(Registers c, Registers p, Endianness e) { throw boom; }
                };
            }
        });
        CPU ec = newCpu(0x01, 1, ef, LITTLE, new FlagOp("BOOM"), new IncReg("PC"), new End());
        Throwable got = thrown(ec::step);
        ec.step();
        check("Error in a flag expression: rethrown as the same instance, CPU and CU halted, next step doesn't skip ahead (PC=00)",
                got == boom && ec.isHalted() && ec.cu.getState() == CUState.HALT && ec.reg.read("PC").equals(buf(0x00)));
    }

    private static boolean tooDeep(String m, int column) {
        return m != null && m.contains("nested too deeply") && m.contains("max 256")
                && m.matches("(?s).*column " + column + "\\b.*");
    }
}
