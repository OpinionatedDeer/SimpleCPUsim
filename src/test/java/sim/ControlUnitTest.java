package sim;

import java.nio.file.*;
import java.util.*;
import java.util.function.*;

import static sim.Check.*;

public class ControlUnitTest {

    private static final Endianness LE = Endianness.LITTLE, BE = Endianness.BIG;
    private static final List<MicroOp> FETCH = List.of(new FetchNext("PC", "IR"));

    /** PC=0, IR empty; [] -> FetchNext, given opcode -> given ops. */
    private static CPU build(Memory mem, int opcode, List<MicroOp> ops) {
        Registers regs = new Registers();
        regs.addReg("PC", 1);
        regs.addReg("IR", 0);
        regs.addReg("A", 1);

        ControlUnit cu = new ControlUnit();
        cu.register(new Buffer(0), List.of(new FetchNext("PC", "IR")));
        cu.register(buf(opcode), ops);

        return new CPU(mem, regs, cu, Endianness.LITTLE);
    }

    /** PC(1) IR(0) A(1) W(2) F(1); mem[i] = program[i]; [] -> FetchNext. Register opcodes on c.cu. */
    private static CPU machine(Endianness e, Flags flags, int... program) {
        Registers r = new Registers();
        r.addReg("PC", 1);
        r.addReg("IR", 0);
        r.addReg("A", 1);
        r.addReg("W", 2);
        r.addReg("F", 1);
        Memory m = new Memory();
        for (int i = 0; i < program.length; i++) m.write(buf(i), buf(program[i]));
        ControlUnit cu = new ControlUnit();
        cu.register(new Buffer(0), FETCH);
        return new CPU(m, r, cu, flags, e);
    }

    /** 16-bit value v in register storage order (BIG: last byte LSB, LITTLE: first byte LSB). */
    private static Buffer addr2(int v, Endianness e) {
        return e == BE ? buf(v >> 8 & 0xFF, v & 0xFF) : buf(v & 0xFF, v >> 8 & 0xFF);
    }

    /** All registers as "NAME=hex" in name order. */
    private static String regs(Registers r) {
        StringBuilder sb = new StringBuilder();
        for (String n : new TreeSet<>(r.getRegisterNames())) sb.append(n).append('=').append(r.read(n).toHexString()).append(' ');
        return sb.toString();
    }

    private static String regs(CPU c) {
        return regs(c.reg);
    }

    /** Run r, ignoring a RuntimeException, so a regression shows up as FAIL instead of aborting the suite. */
    private static void quietly(Runnable r) {
        try {
            r.run();
        } catch (RuntimeException ignored) {
        }
    }

    /** Step until no longer running (at most maxSteps); returns the fault message or null. */
    private static String runBounded(CPU c, int maxSteps) {
        c.start();
        try {
            for (int i = 0; i < maxSteps && c.isRunning(); i++) c.step();
        } catch (RuntimeException ex) {
            return ex.getMessage();
        }
        return null;
    }

    public static void main(String[] args) throws Exception {
        System.out.println("=== ControlUnitTest ===");

        // --- FETCH vs EXECUTE state ---
        Memory mem = new Memory();
        mem.write(buf(0x00), buf(0xAA));
        CPU cpu = build(mem, 0xAA, List.of(new IncReg("A"), new ClearIR("IR")));
        cpu.start();

        cpu.cu.step(cpu, "IR");
        check("FetchNext step reports FETCH", cpu.cu.getState() == CUState.FETCH);
        cpu.cu.step(cpu, "IR");
        check("IncReg step reports EXECUTE", cpu.cu.getState() == CUState.EXECUTE);
        cpu.cu.step(cpu, "IR");
        check("ClearIR step reports EXECUTE", cpu.cu.getState() == CUState.EXECUTE);
        check("instruction done after last op", cpu.cu.isInstructionDone());

        // --- Pause is not halt ---
        cpu.stop();
        cpu.cu.step(cpu, "IR");
        check("paused CPU keeps state (not HALT)", cpu.cu.getState() != CUState.HALT);
        cpu.start();
        check("paused CPU can resume", cpu.isRunning());

        // --- End halts permanently ---
        Memory mem2 = new Memory();
        mem2.write(buf(0x00), buf(0xFF));
        mem2.write(buf(0x01), buf(0xAA));
        CPU h = build(mem2, 0xFF, List.of(new ClearIR("IR"), new End()));
        h.start();
        for (int i = 0; i < 3; i++) h.cu.step(h, "IR");
        check("End halts", h.isHalted() && !h.isRunning());
        check("End sets HALT state", h.cu.getState() == CUState.HALT);
        h.start();
        check("start() does not resume a halted CPU", !h.isRunning());
        Buffer pcAfterHalt = h.reg.read("PC");
        h.cu.step(h, "IR");
        check("stepping a halted CPU does nothing", h.reg.read("PC").equals(pcAfterHalt));
        check("copy() keeps halted", h.copy().isHalted());

        // --- Fault halts and does not re-run a half-done instruction ---
        Memory mem3 = new Memory();
        mem3.write(buf(0x00), buf(0xAB));
        CPU f = build(mem3, 0xAB, List.of(new IncReg("A"), new IncReg("NOPE"), new ClearIR("IR")));
        f.start();
        f.cu.step(f, "IR");              // fetch
        f.cu.step(f, "IR");              // IncReg A -> 1
        boolean faulted = throwsOn(() -> f.cu.step(f, "IR"));  // IncReg NOPE
        check("bad register faults", faulted);
        check("fault halts CPU", f.isHalted() && f.cu.getState() == CUState.HALT);
        f.start();
        f.cu.step(f, "IR");
        check("after fault, A incremented exactly once",
                f.reg.read("A").equals(buf(0x01)));

        // --- Missing microcode: message shows IR bytes ---
        Memory mem4 = new Memory();
        mem4.write(buf(0x00), buf(0x42));
        CPU m = build(mem4, 0xAA, List.of(new ClearIR("IR")));
        m.start();
        m.cu.step(m, "IR");              // fetch 0x42
        String msg = errorOf(() -> m.cu.step(m, "IR"));
        check("no-microcode fault names IR value", msg != null && msg.contains("42H"));
        check("no-microcode fault halts", m.isHalted());

        // --- Every micro-op fault halts permanently (table) ---
        // Each row: fetch opcode 0x10, then the faulting op (or no microcode for 0x77).
        // "changes nothing" also covers no partial fetch (e.g. FetchNext into a missing IR keeps PC).
        record Fault(String name, int[] program, List<MicroOp> ops, Flags flags, String inMsg) {}
        int[] p = {0x10, 0x00};
        Flags badBit = new Flags();
        badBit.define(new FlagDefinition("BT", "1", "F", 8));         // never validated: F has bits 0..7
        Flags badOperand = new Flags();
        badOperand.define(new FlagDefinition("BO", "NOPE.0", "F", 0)); // never validated: no register NOPE
        List<Fault> faults = new ArrayList<>(List.of(
                new Fault("FetchNext missing address", new int[] {0x10}, FETCH, null, "01H"),
                new Fault("FetchNext bad PC", p, List.of(new FetchNext("NOPE", "IR")), null, "NOPE"),
                new Fault("FetchNext bad IR", p, List.of(new FetchNext("PC", "NOPE")), null, "NOPE"),
                new Fault("ClearIR bad reg", p, List.of(new ClearIR("NOPE")), null, "NOPE"),
                new Fault("IncReg bad reg", p, List.of(new IncReg("NOPE")), null, "NOPE"),
                new Fault("DecReg bad reg", p, List.of(new DecReg("NOPE")), null, "NOPE"),
                new Fault("Flag undefined at runtime", p, List.of(new FlagOp("UNDEF")), null, "UNDEF"),
                new Fault("Flag target bit out of range", p, List.of(new FlagOp("BT")), badBit, null),
                new Fault("Flag operand register missing", p, List.of(new FlagOp("BO")), badOperand, "NOPE"),
                new Fault("no microcode for IR", new int[] {0x77}, null, null, "77H")));
        Map<String, BiFunction<String, String, MicroOp>> bitwise = new LinkedHashMap<>();
        bitwise.put("AndReg", AndReg::new);
        bitwise.put("OrReg", OrReg::new);
        bitwise.put("XorReg", XorReg::new);
        bitwise.forEach((n, mk) -> {
            faults.add(new Fault(n + " bad r1", p, List.of(mk.apply("NOPE", "A")), null, "NOPE"));
            faults.add(new Fault(n + " bad r2", p, List.of(mk.apply("A", "NOPE")), null, "NOPE"));
            faults.add(new Fault(n + " size mismatch (A=1, W=2 bytes)", p, List.of(mk.apply("A", "W")), null, null));
        });
        for (Fault row : faults) {
            CPU c = machine(LE, row.flags() == null ? new Flags() : row.flags(), row.program());
            if (row.ops() != null) c.cu.register(buf(0x10), row.ops());
            c.start();
            c.step();                                  // fetch the opcode
            String before = regs(c);
            String err = errorOf(c::step);
            boolean ok = err != null && (row.inMsg() == null || err.contains(row.inMsg()))
                    && c.isHalted() && !c.isRunning() && c.cu.getState() == CUState.HALT
                    && regs(c).equals(before);
            c.start();
            ok &= !c.isRunning();
            quietly(c::step);
            quietly(() -> c.cu.step(c, "IR"));
            ok &= regs(c).equals(before) && c.cu.getState() == CUState.HALT;
            check("fault halts, changes nothing, start() refused: " + row.name(), ok);
        }

        // --- FetchNext fault leaves no partial fetch ---
        for (Endianness e : Endianness.values()) {
            // 2-byte PC 00FF -> fetch -> 0100 (carry into the high byte), then memory[0100] is missing
            Registers r = new Registers();
            r.addReg("PC", 2);
            r.addReg("IR", 0);
            r.write("PC", addr2(0x00FF, e));
            Memory mm = new Memory();
            mm.write(addr2(0x00FF, e), buf(0x10));
            ControlUnit cu = new ControlUnit();
            cu.register(new Buffer(0), FETCH);
            cu.register(buf(0x10), FETCH);
            CPU c = new CPU(mm, r, cu, e);
            c.start();
            c.step();
            String err = errorOf(c::step);
            Buffer next = addr2(0x0100, e);
            check("FetchNext missing address (" + e + ", 2-byte PC): PC and IR unchanged, message names "
                            + next.toHexString() + " and width",
                    c.reg.read("PC").equals(next) && c.reg.read("IR").equals(buf(0x10)) && err != null
                            && err.contains(next.toHexString()) && err.contains("2-byte") && c.isHalted());
        }

        // --- End in the middle of a list stops the remaining ops ---
        CPU mid = machine(LE, new Flags(), 0x20);
        mid.cu.register(buf(0x20), List.of(new IncReg("A"), new End(), new IncReg("A"), new ClearIR("IR")));
        int[] callbacks = {0};
        mid.setOnStepComplete(() -> callbacks[0]++);
        runBounded(mid, 100);
        check("End mid-list: later IncReg/ClearIR never run (A=01, IR=20)",
                mid.reg.read("A").equals(buf(0x01)) && mid.reg.read("IR").equals(buf(0x20)));
        check("End mid-list: HALT after 3 steps and 3 callbacks",
                mid.cu.getState() == CUState.HALT && mid.isHalted()
                        && mid.getIteration().intValue() == 3 && callbacks[0] == 3);

        // --- Microcode lookup happens only at list start ---
        CPU look = machine(LE, new Flags(), 0x10, 0xFF);
        look.cu.register(buf(0x10), List.of(new ClearIR("IR"), new IncReg("A"), new IncReg("A")));
        look.cu.register(buf(0xFF), List.of(new End()));
        runBounded(look, 100);
        check("ClearIR first in a list: the rest of the list still runs (A=02, 6 steps)",
                look.reg.read("A").equals(buf(0x02)) && look.getIteration().intValue() == 6 && look.isHalted());

        // --- 3-byte opcode prefix chain, with FETCH/EXECUTE/HALT per step ---
        CPU chain = machine(LE, new Flags(), 0x01, 0x02, 0x03, 0x01, 0x02, 0x04, 0xFF);
        chain.cu.register(buf(0x01), FETCH);
        chain.cu.register(buf(0x01, 0x02), FETCH);
        chain.cu.register(buf(0x01, 0x02, 0x03), List.of(new IncReg("A"), new ClearIR("IR")));
        chain.cu.register(buf(0x01, 0x02, 0x04), List.of(new DecReg("A"), new DecReg("A"), new ClearIR("IR")));
        chain.cu.register(buf(0xFF), List.of(new ClearIR("IR"), new End()));
        StringBuilder states = new StringBuilder();
        chain.setOnStepComplete(() -> states.append(chain.cu.getState().name().charAt(0)));
        runBounded(chain, 100);
        check("3-byte opcodes 010203 (INC) then 010204 (DEC x2): A=FF, PC=07, 14 steps",
                chain.reg.read("A").equals(buf(0xFF)) && chain.reg.read("PC").equals(buf(0x07))
                        && chain.getIteration().intValue() == 14);
        check("state per step is FETCH for every FetchNext, EXECUTE otherwise, HALT on End",
                states.toString().equals("FFFEEFFFEEEFEH"));

        // --- IncReg on IR redirects the next dispatch, following endianness ---
        for (Endianness e : Endianness.values()) {
            Buffer next = e == LE ? buf(0x11, 0x20) : buf(0x10, 0x21);
            CPU c = machine(e, new Flags(), 0x10, 0x20);
            c.cu.register(buf(0x10), List.of(new FetchNext("PC", "IR"), new IncReg("A")));
            c.cu.register(buf(0x10, 0x20), List.of(new IncReg("IR")));
            c.cu.register(next, List.of(new End()));
            runBounded(c, 100);
            check(e + ": IncReg IR [10 20] -> " + next.toHexString() + ", then dispatches to it",
                    c.isHalted() && c.reg.read("IR").equals(next) && c.reg.read("A").equals(buf(0x01))
                            && c.getIteration().intValue() == 5);
        }

        // --- Pause mid-instruction, then resume at the next op ---
        CPU pause = machine(LE, new Flags(), 0x10);
        pause.cu.register(buf(0x10), List.of(new IncReg("A"), new IncReg("A"), new ClearIR("IR")));
        pause.start();
        pause.step();                    // fetch
        pause.step();                    // IncReg A -> 01
        pause.stop();
        pause.step();
        pause.cu.step(pause, "IR");
        check("paused mid-instruction: steps ignored (A=01, EXECUTE, not done, 2 steps)",
                pause.reg.read("A").equals(buf(0x01)) && pause.cu.getState() == CUState.EXECUTE
                        && !pause.cu.isInstructionDone() && pause.getIteration().intValue() == 2 && !pause.isHalted());
        Buffer aPaused = pause.reg.read("A");
        pause.start();
        pause.step();                    // IncReg A -> 02
        pause.step();                    // ClearIR
        check("resume continues at the next op and finishes the list (A=02, IR empty, done)",
                pause.reg.read("A").equals(buf(0x02)) && pause.reg.read("IR").getSize() == 0
                        && pause.cu.isInstructionDone() && pause.getIteration().intValue() == 4);
        check("A read while paused is a copy: the later IncReg does not change it (still 01)", aPaused.equals(buf(0x01)));

        // --- prev is snapshotted before every non-Flag op, never by a Flag op ---
        Flags pf = new Flags();
        pf.define(new FlagDefinition("C", "prev.A.7 & !A.7", "F", 0));
        pf.define(new FlagDefinition("P", "prev.F.0", "F", 1));
        CPU pv = machine(LE, pf, 0x10, 0xFF);
        pv.reg.write("A", buf(0xFF));
        pv.cu.register(buf(0x10), List.of(new IncReg("A"), new FlagOp("C"), new FlagOp("P"), new ClearIR("IR")));
        pv.cu.register(buf(0xFF), List.of(new ClearIR("IR"), new End()));
        String kinds = "NNFFNNNN";       // per step: F = Flag op, N = FetchNext/IncReg/ClearIR/End
        boolean prevOk = true;
        StringBuilder pvStates = new StringBuilder();
        CPU pvCopy = null;
        pv.start();
        for (int i = 0; i < kinds.length(); i++) {
            String now = regs(pv), prev = regs(pv.getPrevRegisters());
            if (i == 2) pvCopy = pv.copy();
            quietly(pv::step);
            prevOk &= regs(pv.getPrevRegisters()).equals(kinds.charAt(i) == 'F' ? prev : now);
            pvStates.append(pv.cu.getState().name().charAt(0));
        }
        check("after every step prev = registers before the latest non-Flag op", prevOk && pv.isHalted());
        check("Flag ops report EXECUTE (states FEEEEFEH)", pvStates.toString().equals("FEEEEFEH"));
        check("IncReg A FF->00, Flag C (carry) = 1, Flag P sees the pre-IncReg F.0 = 0 (F=01)",
                pv.reg.read("F").equals(buf(0x01)));
        pv.memory.write(buf(0x01), buf(0x77));       // edit the original after the copy was taken
        runBounded(pvCopy, 10);
        check("copy() taken between IncReg and its Flag ops ends like the original (own prev and memory)",
                regs(pvCopy).equals(regs(pv)) && pvCopy.isHalted());

        // --- Undefined flag loaded without Flags faults and halts at runtime ---
        Path mcFile = Files.createTempFile("cu-undefined-flag", ".yaml");
        mcFile.toFile().deleteOnExit();
        Files.writeString(mcFile, "microcode:\n  0x01:\n    - type: Flag\n      name: NOPE\n    - type: End\n");
        ControlUnit loaded = new ControlUnit();
        MicroCodeLoader.load(mcFile.toString(), loaded);   // no Flags: names not checked at load
        Registers lr = new Registers();
        lr.addReg("PC", 1);
        lr.addReg("IR", 0);
        lr.addReg("A", 1);
        lr.appendToReg("IR", (byte) 0x01);
        CPU lc = new CPU(new Memory(), lr, loaded, BE);
        lc.start();
        String flagMsg = errorOf(() -> loaded.step(lc, "IR"));
        check("undefined flag from unvalidated microcode faults at runtime naming it, and halts",
                flagMsg != null && flagMsg.contains("NOPE") && lc.isHalted() && loaded.getState() == CUState.HALT);

        // --- No-microcode messages ---
        CPU noEmpty = machine(LE, new Flags());
        noEmpty.cu = new ControlUnit();
        noEmpty.cu.register(buf(0x01), List.of(new End()));
        noEmpty.start();
        String emptyMsg = errorOf(noEmpty::step);
        check("no microcode for an empty IR: message says so, CPU halts",
                emptyMsg != null && (emptyMsg.contains("[]") || emptyMsg.contains("empty")) && noEmpty.isHalted());
        CPU noLong = machine(LE, new Flags(), 0x80, 0x51);
        noLong.cu.register(buf(0x80), FETCH);
        String longMsg = runBounded(noLong, 10);
        check("no microcode for a 2-byte IR: message shows both bytes (8051H)",
                longMsg != null && longMsg.contains("8051H") && noLong.isHalted());

        // --- register() ---
        ControlUnit keyCu = new ControlUnit();
        Buffer key = buf(0x40);
        keyCu.register(key, List.of(new End()));
        key.setByte((byte) 0x41, 0);                       // caller mutates its key afterwards
        Registers kr = new Registers();
        kr.addReg("IR", 1);
        kr.write("IR", buf(0x40));
        CPU kc = new CPU(new Memory(), kr, keyCu, LE);
        kc.start();
        check("register() copies the opcode key", !throwsOn(() -> keyCu.step(kc, "IR")) && kc.isHalted());
        check("register() rejects null key, null list, empty list",
                throwsOn(() -> new ControlUnit().register(null, List.of(new End())))
                        && throwsOn(() -> new ControlUnit().register(buf(0x01), null))
                        && throwsOn(() -> new ControlUnit().register(buf(0x01), List.of())));
        check("step(null CPU) is rejected", throwsOn(() -> new ControlUnit().step(null, "IR")));

        // --- Random programs vs a reference model (2-byte PC crossing 00FF, both endiannesses) ---
        // 01: A+1   02: A-1   80 01: A+2   03 xx: skip xx (IncReg PC)   FF: end   77: no microcode
        Random rnd = new Random(20261009);
        int modelBad = 0, copyBad = 0, faultsSeen = 0;
        for (int t = 0; t < 300; t++) {
            Endianness e = t % 2 == 0 ? LE : BE;
            List<Integer> prog = new ArrayList<>();
            for (int n = rnd.nextInt(12); n > 0; n--) {
                switch (rnd.nextInt(4)) {
                    case 0 -> prog.add(0x01);
                    case 1 -> prog.add(0x02);
                    case 2 -> { prog.add(0x80); prog.add(0x01); }
                    default -> { prog.add(0x03); prog.add(rnd.nextInt(256)); }
                }
            }
            boolean faulty = rnd.nextInt(4) == 0;
            prog.add(faulty ? 0x77 : 0xFF);
            int start = 0xF0 + rnd.nextInt(16), a0 = rnd.nextInt(256);

            int pc = 0, a = a0, steps = 0;           // model: pc is an index into prog
            for (boolean done = false; !done; ) {
                switch (prog.get(pc)) {
                    case 0x01 -> { a++; pc += 1; steps += 3; }
                    case 0x02 -> { a--; pc += 1; steps += 3; }
                    case 0x80 -> { a += 2; pc += 2; steps += 5; }
                    case 0x03 -> { pc += 2; steps += 3; }
                    default -> { steps += faulty ? 1 : 3; pc += 1; done = true; }
                }
            }

            Registers r = new Registers();
            r.addReg("PC", 2);
            r.addReg("IR", 0);
            r.addReg("A", 1);
            r.write("PC", addr2(start, e));
            r.write("A", buf(a0));
            Memory mm = new Memory();
            for (int i = 0; i < prog.size(); i++) mm.write(addr2(start + i, e), buf(prog.get(i)));
            ControlUnit cu = new ControlUnit();
            cu.register(new Buffer(0), FETCH);
            cu.register(buf(0x01), List.of(new IncReg("A"), new ClearIR("IR")));
            cu.register(buf(0x02), List.of(new DecReg("A"), new ClearIR("IR")));
            cu.register(buf(0x80), FETCH);
            cu.register(buf(0x80, 0x01), List.of(new IncReg("A"), new IncReg("A"), new ClearIR("IR")));
            cu.register(buf(0x03), List.of(new IncReg("PC"), new ClearIR("IR")));
            cu.register(buf(0xFF), List.of(new ClearIR("IR"), new End()));
            CPU c = new CPU(mm, r, cu, e);

            int copyAt = rnd.nextInt(steps);
            CPU snap = null;
            String err = null;
            c.start();
            try {
                for (int i = 0; i < 1000 && c.isRunning(); i++) {
                    if (i == copyAt) snap = c.copy();
                    c.step();
                }
            } catch (RuntimeException ex) {
                err = ex.getMessage();
            }
            if (err != null) faultsSeen++;
            boolean ok = c.isHalted() && c.cu.getState() == CUState.HALT
                    && c.reg.read("A").equals(buf(a & 0xFF)) && c.reg.read("PC").equals(addr2(start + pc, e))
                    && (faulty ? err != null && err.contains("77H")
                               : err == null && c.getIteration().intValue() == steps && c.reg.read("IR").getSize() == 0);
            if (!ok && modelBad++ == 0) System.out.println("     (first model mismatch: program " + t + " " + e + " " + regs(c) + err + ")");
            String err2 = snap == null ? "no snapshot" : runBounded(snap, 1000);
            boolean same = snap != null && Objects.equals(err, err2) && regs(snap).equals(regs(c))
                    && snap.isHalted() && snap.getIteration().equals(c.getIteration());
            if (!same && copyBad++ == 0) System.out.println("     (first copy mismatch: program " + t + " " + e + ")");
        }
        check("300 random programs match the model (A, PC, IR, step count, fault message)", modelBad == 0 && faultsSeen > 0);
        check("cpu.copy() taken at a random step finishes exactly like the original", copyBad == 0);

        // --- Known bugs ---
        List<Consumer<CPU>> entryPoints = List.of(CPU::step, c -> c.cu.step(c, "IR"));
        List<String> entryNames = List.of("cpu.step()", "cu.step()");
        for (int i = 0; i < entryPoints.size(); i++) {
            Registers r = new Registers();
            r.addReg("PC", 1);                                   // no IR register at all
            ControlUnit cu = new ControlUnit();
            cu.register(new Buffer(0), FETCH);
            CPU c = new CPU(new Memory(), r, cu, LE);
            c.start();
            Consumer<CPU> entry = entryPoints.get(i);
            Throwable t = thrown(() -> entry.accept(c));
            check(entryNames.get(i) + " without an IR register throws naming IR",
                    t != null && String.valueOf(t.getMessage()).contains("IR"));
            knownBug("[B1] " + entryNames.get(i) + " without an IR register halts the CPU (HALT)",
                    c.isHalted() && !c.isRunning() && cu.getState() == CUState.HALT);
        }

        CPU errCpu = machine(LE, new Flags(), 0x10);
        MicroOp boom = new MicroOp() {
            public void execute(CPU c) { throw new StackOverflowError("synthetic"); }
        };
        errCpu.cu.register(buf(0x10), List.of(boom, new IncReg("A"), new End()));
        errCpu.start();
        errCpu.step();
        check("a java.lang.Error from a micro-op is reported to the caller", thrown(errCpu::step) != null);
        boolean haltedAfterError = errCpu.isHalted() && !errCpu.isRunning() && errCpu.cu.getState() == CUState.HALT;
        thrown(errCpu::step);
        knownBug("[B2] an Error in a micro-op halts like a fault; the next op never runs (A stays 00)",
                haltedAfterError && errCpu.reg.read("A").equals(buf(0x00)));

        CPU ext = machine(LE, new Flags(), 0x10);
        ext.cu.register(buf(0x10), List.of(new ClearIR("IR")));
        ext.start();
        ext.step();                       // fetch: IR = [10]
        ext.halt();
        ext.start();
        check("external halt(): not running, start() refused", ext.isHalted() && !ext.isRunning());
        ext.step();
        check("external halt(): step() runs nothing (IR still [10])", ext.reg.read("IR").equals(buf(0x10)));
        knownBug("[B3] after external cpu.halt(), cpu.step() leaves the control unit in HALT",
                ext.cu.getState() == CUState.HALT);
        quietly(() -> ext.cu.step(ext, "IR"));
        check("external halt(): cu.step() reports HALT and runs nothing",
                ext.cu.getState() == CUState.HALT && ext.reg.read("IR").equals(buf(0x10)));

        finish("CONTROLUNIT");
    }
}
