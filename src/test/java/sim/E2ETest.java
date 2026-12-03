package sim;

import java.math.BigInteger;
import java.util.*;

import static sim.Check.*;

/**
 * End-to-end runs of a small 16-bit ISA loaded from YAML in src/test/resources/E2ETest/
 * (registers, then flags, then microcode). Opcodes (see microcode_cell1.yaml):
 *   01 INC A  02 DEC A  03 XOR A,B  04 AND A,B  05 OR A,B  06 INC B  FF HALT
 *   ED 10 01  B -= 2    ED 10 02  B ^= A
 * F bits: 7 S = A.15, 6 Z = (A == 0), 2 P = even parity of A's low byte, 0 C = INC/DEC A carry/borrow.
 * The same program runs BIG and LITTLE endian, with 1- and 2-byte memory cells.
 */
public class E2ETest {

    private static final String DIR = "src/test/resources/E2ETest/";
    private static final Endianness BIG = Endianness.BIG, LITTLE = Endianness.LITTLE;

    private static final int[] INC_A = {0x01}, DEC_A = {0x02}, XOR = {0x03}, AND = {0x04}, OR = {0x05},
            INC_B = {0x06}, SUB2_B = {0xED, 0x10, 0x01}, XOR_BA = {0xED, 0x10, 0x02}, HALT = {0xFF};
    private static final int[][] OPS = {INC_A, DEC_A, XOR, AND, OR, INC_B, SUB2_B, XOR_BA};

    /** Starts from the fixture registers: PC = 00FA, A = FFFE, B = 0103, F = 00. */
    private static final List<int[]> PROGRAM =
            List.of(INC_A, INC_A, DEC_A, SUB2_B, XOR, XOR_BA, AND, INC_B, OR, INC_A, HALT);

    /** A, B, F after each PROGRAM instruction (hand-computed; same for every endianness and cell width). */
    private static final String[] ABF = {
        "A=FFFF B=0103 F=84",   // INC A    S; P (FF has 8 bits set)
        "A=0000 B=0103 F=45",   // INC A    Z; C (FFFF -> 0000); P
        "A=FFFF B=0103 F=85",   // DEC A    S; C (borrow); P
        "A=FFFF B=0101 F=85",   // B -= 2   F untouched
        "A=FEFE B=0101 F=81",   // XOR      S; P=0 (FE has 7 bits set); C kept
        "A=FEFE B=FFFF F=81",   // B ^= A
        "A=FEFE B=FFFF F=81",   // AND
        "A=FEFE B=0000 F=81",   // INC B
        "A=FEFE B=0000 F=81",   // OR
        "A=FEFF B=0000 F=84",   // INC A    S; P; no carry
        "A=FEFF B=0000 F=84",   // HALT
    };
    /** PC after each instruction; ED 10 01 (3 cells, or 2 with 2-byte cells) ends at 00FF, so PC carries into 0100. */
    private static final int[] PC_CELL1 = {0x00FB, 0x00FC, 0x00FD, 0x0100, 0x0101, 0x0104, 0x0105, 0x0106, 0x0107, 0x0108, 0x0109};
    private static final int[] PC_CELL2 = {0x00FC, 0x00FD, 0x00FE, 0x0100, 0x0101, 0x0103, 0x0104, 0x0105, 0x0106, 0x0107, 0x0108};

    private static final Map<String, CPU> TEMPLATES = new HashMap<>();

    /** Load the fixtures (registers, flags, microcode, in that order) into a CPU with empty memory. */
    private static CPU load(Endianness e, int cellWidth) {
        Registers regs = new Registers();
        RegisterLoader.loadRegistersFromYaml(DIR + (e == BIG ? "registers_big.yaml" : "registers_little.yaml"), regs);
        Flags flags = new Flags();
        FlagLoader.load(DIR + "flags.yaml", flags, regs);
        ControlUnit cu = new ControlUnit();
        MicroCodeLoader.load(DIR + "microcode_cell" + cellWidth + ".yaml", cu, flags, regs);
        return new CPU(new Memory(), regs, cu, flags, e);
    }

    /** Fixture CPU with PROGRAM in memory. With 2-byte cells PC starts at 00FB, so ED 10 01 still ends at 00FF. */
    private static CPU handCpu(Endianness e, int cellWidth) {
        CPU cpu = load(e, cellWidth);
        if (cellWidth == 2) cpu.reg.write("PC", word(0x00FB, e));
        writeProgram(cpu, cellWidth, PROGRAM);
        return cpu;
    }

    /** A copy of a loaded, never-run fixture CPU with PC, A, B, F set and prog written from PC. */
    private static CPU randomCpu(Endianness e, int cellWidth, List<int[]> prog, int pc, int a, int b, int f) {
        CPU cpu = TEMPLATES.computeIfAbsent(e + "/" + cellWidth, k -> load(e, cellWidth)).copy();
        cpu.reg.write("PC", word(pc, e));
        cpu.reg.write("A", word(a, e));
        cpu.reg.write("B", word(b, e));
        cpu.reg.write("F", buf(f));
        writeProgram(cpu, cellWidth, prog);
        return cpu;
    }

    /** Write prog to memory from the current PC; addresses are stored in the CPU's byte order. */
    private static void writeProgram(CPU cpu, int cellWidth, List<int[]> prog) {
        Endianness e = cpu.getEndianness();
        int addr = value(cpu.reg.read("PC"), e);
        for (int[] ins : prog) {
            for (int[] cell : cells(ins, cellWidth)) {
                cpu.memory.write(word(addr, e), buf(cell));
                addr = (addr + 1) & 0xFFFF;
            }
        }
    }

    /** Memory cells of one instruction: a byte each, or [X 00] / [ED 10] [xx 00] with 2-byte cells. */
    private static int[][] cells(int[] ins, int cellWidth) {
        if (cellWidth == 2) return ins.length == 1 ? new int[][]{{ins[0], 0}} : new int[][]{{ins[0], ins[1]}, {ins[2], 0}};
        int[][] out = new int[ins.length][];
        for (int i = 0; i < ins.length; i++) out[i] = new int[]{ins[i]};
        return out;
    }

    /** 16-bit value in storage order (BIG: first byte most significant, LITTLE: first byte least). */
    private static Buffer word(int v, Endianness e) {
        return e == BIG ? buf(v >> 8 & 0xFF, v & 0xFF) : buf(v & 0xFF, v >> 8 & 0xFF);
    }

    private static int value(Buffer b, Endianness e) {
        int first = b.getByte(0) & 0xFF, second = b.getByte(1) & 0xFF;
        return e == BIG ? first << 8 | second : second << 8 | first;
    }

    /** Decoded registers, e.g. "PC=0109 A=FEFF B=0000 F=84". */
    private static String regs(CPU c) {
        Endianness e = c.getEndianness();
        return String.format("PC=%04X A=%04X B=%04X F=%02X", value(c.reg.read("PC"), e),
                value(c.reg.read("A"), e), value(c.reg.read("B"), e), c.reg.read("F").getByte(0) & 0xFF);
    }

    /** Every register as "NAME=hex" in name order. */
    private static String dump(Registers r) {
        StringBuilder sb = new StringBuilder();
        for (String n : new TreeSet<>(r.getRegisterNames())) sb.append(n).append('=').append(r.read(n).toHexString()).append(' ');
        return sb.toString();
    }

    /** Everything a step can change (this ISA never writes memory). */
    private static String state(CPU c) {
        return dump(c.reg) + "| prev " + dump(c.getPrevRegisters()) + "| steps=" + c.getIteration()
                + " halted=" + c.isHalted() + " cu=" + c.cu.getState() + " done=" + c.cu.isInstructionDone();
    }

    /** "halted", or "fault: <message>" if r throws. */
    private static String outcome(Runnable r) {
        try {
            r.run();
            return "halted";
        } catch (RuntimeException ex) {
            return "fault: " + ex.getMessage();
        }
    }

    /** start(), then step() while running (bounded). */
    private static void stepToEnd(CPU c) {
        c.start();
        for (int i = 0; c.isRunning() && i < 10_000; i++) c.step();
    }

    /** Run one section; an unexpected throwable fails it instead of aborting the suite. */
    private static void section(String name, Runnable body) {
        System.out.println("--- " + name + " ---");
        Throwable t = thrown(body);
        if (t != null) {
            t.printStackTrace(System.out);
            check(name + ": section ended by " + t, false);
        }
    }

    /** Independent model of the ISA (int arithmetic mod 2^16): expected registers and step count. */
    private static String reference(List<int[]> prog, int cellWidth, int pc, int a, int b, int f) {
        long steps = 0;
        for (int[] ins : prog) {
            int cells = cells(ins, cellWidth).length;
            pc = (pc + cells) & 0xFFFF;
            steps += cells;                                        // one FetchNext step per cell
            int op = ins.length == 3 ? 0xED00 | ins[2] : ins[0], oldA = a;
            switch (op) {
                case 0x01 -> a = (a + 1) & 0xFFFF;
                case 0x02 -> a = (a - 1) & 0xFFFF;
                case 0x03 -> a ^= b;
                case 0x04 -> a &= b;
                case 0x05 -> a |= b;
                case 0x06 -> b = (b + 1) & 0xFFFF;
                case 0xED01 -> b = (b - 2) & 0xFFFF;
                case 0xED02 -> b ^= a;
                default -> { }                                     // FF: HALT
            }
            if (op <= 0x05) {                                      // ops on A set S, Z, P
                f = withBit(f, 7, a >= 0x8000);
                f = withBit(f, 6, a == 0);
                f = withBit(f, 2, Integer.bitCount(a & 0xFF) % 2 == 0);
            }
            if (op == 0x01) f = withBit(f, 0, oldA == 0xFFFF);    // carry out
            if (op == 0x02) f = withBit(f, 0, oldA == 0x0000);    // borrow
            steps += switch (op) {                                 // micro-ops after the fetches
                case 0x01, 0x02 -> 6;
                case 0x03, 0x04, 0x05 -> 5;
                case 0xED01 -> 3;
                default -> 2;
            };
        }
        return String.format("PC=%04X A=%04X B=%04X F=%02X steps=%d", pc, a, b, f, steps);
    }

    private static int withBit(int f, int bit, boolean on) {
        return on ? f | 1 << bit : f & ~(1 << bit);
    }

    /** 1..maxLen random instructions, without an ending. */
    private static List<int[]> randomProgram(Random rnd, int maxLen) {
        List<int[]> prog = new ArrayList<>();
        for (int n = 1 + rnd.nextInt(maxLen); n > 0; n--) prog.add(OPS[rnd.nextInt(OPS.length)]);
        return prog;
    }

    /** An edge value half the time, otherwise uniform. */
    private static int randomWord(Random rnd) {
        int[] edges = {0x0000, 0xFFFF, 0x00FF, 0xFF00, 0x7FFF, 0x8000, 0x0100, 0xFFFE, 0x0001};
        return rnd.nextBoolean() ? edges[rnd.nextInt(edges.length)] : rnd.nextInt(0x10000);
    }

    /** Just below a boundary: 00D9..0100, or FFD9..0000 so PC wraps. */
    private static int randomStart(Random rnd) {
        return ((rnd.nextBoolean() ? 0x0100 : 0x10000) - rnd.nextInt(40)) & 0xFFFF;
    }

    public static void main(String[] args) {
        System.out.println("=== E2ETest ===");
        section("fixtures", E2ETest::fixtures);
        section("hand-computed program: run()", E2ETest::handRun);
        section("hand-computed program: step() trace", E2ETest::handTrace);
        section("PC wraps FFFF -> 0000", E2ETest::pcWrap);
        section("pause and halt", E2ETest::pauseAndHalt);
        section("faults", E2ETest::faults);
        section("copy between IncReg and its flags", E2ETest::copyMidInstruction);
        section("random programs vs reference", E2ETest::randomPrograms);
        section("undo history replay", E2ETest::undoReplay);
        section("instruction register INSTR (HALT only)", E2ETest::noIrRegister);
        section("instruction register INS (full ISA)", E2ETest::insRegister);
        finish("E2E");
    }

    // --- Fixtures ---
    private static void fixtures() {
        for (Endianness e : Endianness.values()) {
            check(e + ": fixture init (storage order) decodes to PC=00FA A=FFFE B=0103 F=00",
                    regs(load(e, 1)).equals("PC=00FA A=FFFE B=0103 F=00"));
        }
    }

    // --- Hand-computed program: run() ---
    private static void handRun() {
        for (Endianness e : Endianness.values()) {
            for (int cell = 1; cell <= 2; cell++) {
                String tag = e + " cell=" + cell + ": ";
                String end = String.format("PC=%04X ", cell == 1 ? 0x0109 : 0x0108) + ABF[10];
                int steps = cell == 1 ? 63 : 61;
                CPU cpu = handCpu(e, cell);
                int[] callbacks = {0};
                cpu.setOnStepComplete(() -> callbacks[0]++);
                String result = outcome(cpu::run);
                check(tag + "run() ends with " + end + " (" + result + ")", result.equals("halted") && regs(cpu).equals(end));
                check(tag + "final A is FEFF in storage order",
                        cpu.reg.read("A").equals(e == BIG ? buf(0xFE, 0xFF) : buf(0xFF, 0xFE)));
                check(tag + "IR is empty", cpu.reg.read("IR").getSize() == 0);
                check(tag + "halted, not running, control unit HALT",
                        cpu.isHalted() && !cpu.isRunning() && cpu.cu.getState() == CUState.HALT);
                check(tag + "exactly " + steps + " steps (iteration count and onStepComplete calls)",
                        cpu.getIteration().equals(BigInteger.valueOf(steps)) && callbacks[0] == steps);

                String done = state(cpu);
                Buffer firstAddr = word(cell == 1 ? 0x00FA : 0x00FB, e);
                cpu.reg.read("A").setZero();
                cpu.getPrevRegisters().read("A").setZero();
                cpu.memory.read(firstAddr).setZero();
                check(tag + "registers, prev and memory read for display are copies: scribbling on them changes nothing",
                        state(cpu).equals(done) && cpu.memory.read(firstAddr).equals(buf(cells(INC_A, cell)[0])));
            }
        }
    }

    // --- Hand-computed program: step() trace, same end as run() ---
    private static void handTrace() {
        for (Endianness e : Endianness.values()) {
            for (int cell = 1; cell <= 2; cell++) {
                String tag = e + " cell=" + cell + ": ";
                CPU ran = handCpu(e, cell);
                outcome(ran::run);

                CPU cpu = handCpu(e, cell);
                List<String> trace = new ArrayList<>();
                List<CUState> states = new ArrayList<>();
                String result = outcome(() -> {
                    cpu.start();
                    for (int i = 0; cpu.isRunning() && i < 1000; i++) {
                        cpu.step();
                        states.add(cpu.cu.getState());
                        if (cpu.cu.isInstructionDone() && cpu.reg.read("IR").getSize() == 0) trace.add(regs(cpu));
                    }
                });
                List<String> want = new ArrayList<>();
                for (int i = 0; i < ABF.length; i++) {
                    want.add(String.format("PC=%04X ", (cell == 1 ? PC_CELL1 : PC_CELL2)[i]) + ABF[i]);
                }
                check(tag + "PC, A, B, F after each instruction match the hand trace (" + result + ")", trace.equals(want));
                if (!trace.equals(want)) System.out.println("     got  " + trace + "\n     want " + want);

                int fetches = cell == 1 ? 15 : 13;
                check(tag + "control unit: FETCH once per memory cell (" + fetches + "), EXECUTE otherwise, HALT after End",
                        Collections.frequency(states, CUState.FETCH) == fetches && !states.isEmpty()
                                && Collections.frequency(states, CUState.EXECUTE) == states.size() - fetches - 1
                                && states.get(states.size() - 1) == CUState.HALT);
                check(tag + "repeated step() ends in the same state as run()", state(cpu).equals(state(ran)));
            }
        }
    }

    // --- PC wraps FFFF -> 0000 inside ED 10 01 ---
    private static void pcWrap() {
        for (Endianness e : Endianness.values()) {
            CPU cpu = load(e, 1);
            cpu.reg.write("PC", word(0xFFFA, e));
            writeProgram(cpu, 1, PROGRAM);
            String result = outcome(cpu::run);
            check(e + ": program at FFFA wraps PC to 0009 with the same result in 63 steps (" + result + ")",
                    regs(cpu).equals("PC=0009 " + ABF[10]) && cpu.getIteration().intValue() == 63 && cpu.isHalted());
        }
    }

    // --- Pausing is transparent; halting is sticky ---
    private static void pauseAndHalt() {
        for (Endianness e : Endianness.values()) {
            CPU ran = handCpu(e, 1);
            outcome(ran::run);
            CPU cpu = handCpu(e, 1);
            boolean pausedStepSame = true;
            cpu.start();
            for (int n = 1; cpu.isRunning() && n < 1000; n++) {
                cpu.step();
                if (n % 7 == 0 && cpu.isRunning()) {
                    cpu.stop();
                    CPU twin = cpu.copy();
                    twin.start();
                    twin.step();
                    cpu.step();
                    pausedStepSame &= state(cpu).equals(state(twin)) && !cpu.isRunning();
                    cpu.start();
                }
            }
            check(e + ": step() while paused runs the same micro-op as a running step", pausedStepSame);
            check(e + ": pausing every 7 steps ends in the same state as run()", state(cpu).equals(state(ran)));

            String done = state(ran);
            String again = outcome(() -> { ran.start(); ran.step(); ran.run(); });
            check(e + ": after End, start()/step()/run() change nothing (" + again + ")",
                    again.equals("halted") && state(ran).equals(done) && !ran.isRunning());
            CPU copy = ran.copy();
            String copyRun = outcome(copy::run);
            check(e + ": a copy of the finished CPU is halted too; run() changes nothing (" + copyRun + ")",
                    copyRun.equals("halted") && copy.isHalted() && !copy.isRunning() && state(copy).equals(done));
        }

        CPU cpu = handCpu(LITTLE, 1);
        cpu.start();
        for (int i = 0; i < 10; i++) cpu.step();               // inside the second INC A
        cpu.halt();
        check("external halt() mid-instruction sets the control unit to HALT at once, without another step",
                cpu.cu.getState() == CUState.HALT && cpu.isHalted() && !cpu.isRunning());
        String atHalt = state(cpu);
        String resumed = outcome(() -> { cpu.start(); cpu.step(); cpu.run(); });
        check("external halt() is sticky: start()/step()/run() change nothing, control unit stays HALT (" + resumed + ")",
                resumed.equals("halted") && state(cpu).equals(atHalt) && cpu.isHalted() && !cpu.isRunning());
    }

    // --- Faults halt the program for good ---
    private static void faults() {
        for (Endianness e : Endianness.values()) {
            CPU cpu = load(e, 1);
            writeProgram(cpu, 1, List.of(INC_A, new int[]{0x77}, INC_A, HALT));
            String msg = errorOf(cpu::run);
            check(e + ": undefined opcode 77 faults with a message naming it", msg != null && msg.contains("77"));
            check(e + ": ... after INC A and the fetch of 77: PC=00FC A=FFFF F=84, halted, control unit HALT",
                    regs(cpu).equals("PC=00FC A=FFFF B=0103 F=84") && cpu.isHalted() && cpu.cu.getState() == CUState.HALT);
            String atFault = state(cpu);
            CPU copy = cpu.copy();
            String rerun = outcome(cpu::run) + ", " + outcome(copy::run);
            check(e + ": ... and run() resumes neither it nor a copy of it (" + rerun + ")", rerun.equals("halted, halted")
                    && state(cpu).equals(atFault) && state(copy).equals(atFault) && !cpu.isRunning() && !copy.isRunning());

            CPU off = load(e, 1);
            writeProgram(off, 1, List.of(INC_A, INC_A));      // no HALT
            String offMsg = errorOf(off::run);
            check(e + ": running off the end of memory faults, naming the address",
                    offMsg != null && (offMsg.contains("00FC") || offMsg.contains("FC00")));
            check(e + ": ... with PC=00FC, IR empty, A=0000 F=45, halted, control unit HALT",
                    regs(off).equals("PC=00FC A=0000 B=0103 F=45") && off.reg.read("IR").getSize() == 0
                            && off.isHalted() && off.cu.getState() == CUState.HALT);
        }
    }

    // --- A copy taken between IncReg and its Flag ops keeps prev, so C is still right ---
    private static void copyMidInstruction() {
        for (Endianness e : Endianness.values()) {
            CPU cpu = handCpu(e, 1);
            cpu.start();
            while (cpu.isRunning() && !cpu.reg.read("A").isZero()) cpu.step();   // second INC A: FFFF -> 0000
            CPU snap = cpu.copy();
            cpu.run();                                                            // the original moves on
            snap.start();
            for (int i = 0; i < 4; i++) snap.step();                              // Flag Z, C_inc, S, P
            check(e + ": copy taken right after IncReg computes C from its own prev (F=45)",
                    snap.reg.read("F").equals(buf(0x45)));
            snap.run();
            check(e + ": ... and then finishes in the original's final state", state(snap).equals(state(cpu)));
        }
    }

    // --- Random programs vs an independent reference interpreter ---
    private static void randomPrograms() {
        Random rnd = new Random(4242);
        for (Endianness e : Endianness.values()) {
            for (int cell = 1; cell <= 2; cell++) {
                int mismatches = 0;
                for (int t = 0; t < 50; t++) {
                    List<int[]> prog = randomProgram(rnd, 30);
                    prog.add(HALT);
                    int pc = randomStart(rnd), a = randomWord(rnd), b = randomWord(rnd), f = rnd.nextInt(256);
                    CPU cpu = randomCpu(e, cell, prog, pc, a, b, f);
                    String result = outcome(cpu::run);
                    String want = reference(prog, cell, pc, a, b, f);
                    String got = regs(cpu) + " steps=" + cpu.getIteration();
                    boolean ok = result.equals("halted") && got.equals(want) && cpu.isHalted()
                            && cpu.cu.getState() == CUState.HALT && cpu.reg.read("IR").getSize() == 0;
                    if (!ok && mismatches++ < 3) System.out.println("     want " + want + "\n     got  " + got + " (" + result + ")");
                }
                check(e + " cell=" + cell + ": 50 random programs match the reference interpreter", mismatches == 0);
            }
        }
    }

    // --- Undo history: every cpu.copy() snapshot replays to the original end ---
    private static void undoReplay() {
        Random rnd = new Random(777);
        int replays = 0, drifted = 0, diverged = 0, wrongEnding = 0;
        for (int t = 0; t < 60; t++) {
            Endianness e = rnd.nextBoolean() ? BIG : LITTLE;
            int cell = 1 + rnd.nextInt(2);
            List<int[]> prog = randomProgram(rnd, 12);
            int ending = t % 4;                                  // 0, 3: HALT; 1: undefined opcode; 2: off the end
            if (ending != 2) prog.add(ending == 1 ? new int[]{0x77} : HALT);
            CPU cpu = randomCpu(e, cell, prog, randomStart(rnd), randomWord(rnd), randomWord(rnd), rnd.nextInt(256));

            List<CPU> history = new ArrayList<>();
            List<String> before = new ArrayList<>();
            String result = outcome(() -> {
                cpu.start();
                while (cpu.isRunning() && history.size() < 10_000) {
                    history.add(cpu.copy());
                    before.add(state(cpu));
                    cpu.step();
                }
            });
            boolean asBuilt = switch (ending) {
                case 1 -> result.startsWith("fault") && result.contains("77");
                case 2 -> result.startsWith("fault");
                default -> result.equals("halted");
            };
            if (!asBuilt) wrongEnding++;
            String end = result + " | " + state(cpu);

            for (int k = history.size() - 1; k >= 0; k--) {     // newest first, like repeated undo
                CPU snap = history.get(k), again = snap.copy();
                if (!state(snap).equals(before.get(k))) drifted++;
                String viaRun = outcome(again::run) + " | " + state(again);
                String viaStep = outcome(() -> stepToEnd(snap)) + " | " + state(snap);
                if ((!viaRun.equals(end) || !viaStep.equals(end)) && diverged++ < 3) {
                    System.out.println("     end  " + end + "\n     run  " + viaRun + "\n     step " + viaStep);
                }
                replays++;
            }
        }
        check("undo history: 60 programs ended as built (HALT, undefined opcode, end of memory)", wrongEnding == 0);
        check("undo history: every snapshot still matches the state it was taken from", drifted == 0);
        check("undo history: all " + replays + " snapshots reach the original end (run() on a copy, and step())",
                diverged == 0 && replays > 0);
    }

    // --- A HALT-only machine whose instruction register is called INSTR ---
    private static CPU instrCpu() {
        Registers regs = new Registers();
        RegisterLoader.loadRegistersFromYaml(DIR + "registers_no_ir.yaml", regs);
        ControlUnit cu = new ControlUnit();
        MicroCodeLoader.load(DIR + "microcode_no_ir.yaml", cu);
        Memory mem = new Memory();
        mem.write(buf(0x00), buf(0xFF));
        return new CPU(mem, regs, cu, LITTLE);
    }

    private static void noIrRegister() {
        CPU cpu = instrCpu();
        cpu.start();
        Throwable first = thrown(cpu::step);
        String msg = first instanceof RuntimeException ? String.valueOf(first.getMessage()) : "";
        check("INSTR machine (no setter): the first step() faults, instruction register IR not found",
                msg.contains("instruction register IR") && msg.contains("not found"));
        check("... and halts: not running, control unit HALT, no step counted, PC and INSTR untouched",
                cpu.isHalted() && !cpu.isRunning() && cpu.cu.getState() == CUState.HALT && cpu.getIteration().signum() == 0
                        && cpu.reg.read("PC").equals(buf(0x00)) && cpu.reg.read("INSTR").getSize() == 0);
        String atFault = state(cpu);
        String again = outcome(() -> { cpu.step(); cpu.run(); });
        check("... later step()/run() don't fault again and change nothing (" + again + ")",
                again.equals("halted") && state(cpu).equals(atFault));

        CPU named = instrCpu();
        named.setInstructionRegister("INSTR");
        String result = outcome(named::run);
        check("INSTR machine with setInstructionRegister(\"INSTR\") runs HALT: PC=01, INSTR empty, 3 steps (" + result + ")",
                result.equals("halted") && named.isHalted() && named.cu.getState() == CUState.HALT
                        && named.reg.read("PC").equals(buf(0x01)) && named.reg.read("INSTR").getSize() == 0
                        && named.getIteration().intValue() == 3);
    }

    // --- The full ISA with its instruction register named INS (registers_ins.yaml, microcode_ins.yaml) ---
    /** INS machine with PC, A, B, F as in registers_<e>.yaml and PROGRAM in memory (1-byte cells). */
    private static CPU insCpu(Endianness e) {
        Registers regs = new Registers();
        RegisterLoader.loadRegistersFromYaml(DIR + "registers_ins.yaml", regs);
        Flags flags = new Flags();
        FlagLoader.load(DIR + "flags.yaml", flags, regs);
        ControlUnit cu = new ControlUnit();
        MicroCodeLoader.load(DIR + "microcode_ins.yaml", cu, flags, regs);
        CPU cpu = new CPU(new Memory(), regs, cu, flags, e);
        CPU fixture = load(e, 1);
        for (String r : List.of("PC", "A", "B", "F")) cpu.reg.write(r, fixture.reg.read(r));
        writeProgram(cpu, 1, PROGRAM);
        return cpu;
    }

    /** state() with INS reported as IR (both sort between F and PC), to compare with the IR machine. */
    private static String stateAsIR(CPU c) {
        return state(c).replace("INS=", "IR=");
    }

    private static void insRegister() {
        for (Endianness e : Endianness.values()) {
            CPU ran = handCpu(e, 1);
            outcome(ran::run);
            String want = state(ran);

            CPU unset = insCpu(e);
            check(e + ": INS machine: instruction register defaults to IR", unset.getInstructionRegister().equals("IR"));
            String msg = errorOf(unset::run);
            check(e + ": ... without the setter, run() halts on the first step with a fault naming IR",
                    msg != null && msg.contains("instruction register IR") && msg.contains("not found")
                            && unset.isHalted() && unset.cu.getState() == CUState.HALT && unset.getIteration().signum() == 0
                            && regs(unset).equals("PC=00FA A=FFFE B=0103 F=00"));

            CPU cpu = insCpu(e);
            cpu.setInstructionRegister("INS");
            CPU early = cpu.copy();
            String result = outcome(cpu::run);
            check(e + ": ... after setInstructionRegister(\"INS\"), run() ends in the IR machine's final state (" + result + ")",
                    result.equals("halted") && cpu.getInstructionRegister().equals("INS") && stateAsIR(cpu).equals(want));

            CPU mid = insCpu(e);
            mid.setInstructionRegister("INS");
            mid.start();
            for (int i = 0; i < 30; i++) mid.step();     // inside XOR, between its Flag ops
            CPU midCopy = mid.copy();
            boolean copied = early.getInstructionRegister().equals("INS") && midCopy.getInstructionRegister().equals("INS")
                    && state(midCopy).equals(state(mid)) && !midCopy.cu.isInstructionDone();
            String runs = outcome(early::run) + ", " + outcome(() -> stepToEnd(midCopy)) + ", " + outcome(mid::run);
            check(e + ": ... copy() before any step and after 30 steps keeps INS and reaches the same end (" + runs + ")",
                    copied && runs.equals("halted, halted, halted")
                            && stateAsIR(early).equals(want) && stateAsIR(midCopy).equals(want) && stateAsIR(mid).equals(want));
        }
    }
}
