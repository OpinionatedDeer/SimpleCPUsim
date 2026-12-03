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
        CUState beforeStop = cpu.cu.getState();
        cpu.stop();
        check("stop() keeps the control unit state (not HALT) and does not halt",
                cpu.cu.getState() == beforeStop && beforeStop != CUState.HALT && !cpu.isHalted());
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
            faults.add(new Fault(n + " size mismatch (A=1, W=2 bytes)", p, List.of(mk.apply("A", "W")), null,
                    "A (1 bytes) vs W (2 bytes)"));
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
                    && c.cu.getCurrentOp() == null && regs(c).equals(before);
            c.start();
            ok &= !c.isRunning();
            quietly(c::step);
            quietly(() -> c.cu.step(c, "IR"));
            ok &= regs(c).equals(before) && c.cu.getState() == CUState.HALT;
            check("fault halts, clears the current op, changes nothing, start() refused: " + row.name(), ok);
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

        // --- Pause mid-instruction: stepping continues at the next op ---
        CPU pause = machine(LE, new Flags(), 0x10);
        pause.cu.register(buf(0x10), List.of(new IncReg("A"), new IncReg("A"), new ClearIR("IR")));
        pause.start();
        pause.step();                    // fetch
        pause.step();                    // IncReg A -> 01
        pause.stop();
        Buffer aPaused = pause.reg.read("A");
        pause.step();                    // IncReg A -> 02
        pause.cu.step(pause, "IR");      // ClearIR, straight on the control unit: not counted
        check("paused mid-instruction: step() and cu.step() run the next ops (A=02, IR empty, done, 3 counted steps)",
                pause.reg.read("A").equals(buf(0x02)) && pause.reg.read("IR").getSize() == 0
                        && pause.cu.isInstructionDone() && pause.getIteration().intValue() == 3
                        && !pause.isHalted() && !pause.isRunning());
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

        // --- The first micro-op ever snapshots prev, even a Flag op ---
        Flags ff = new Flags();
        ff.define(new FlagDefinition("S", "1", "F", 1));
        ff.define(new FlagDefinition("Q", "prev.F.1", "F", 0));
        CPU first = machine(LE, ff);
        first.reg.appendToReg("IR", (byte) 0x10);            // dispatch straight to 0x10, no fetch
        first.cu.register(buf(0x10), List.of(new FlagOp("S"), new FlagOp("Q"), new End()));
        first.start();
        first.step();                                       // S: first op ever, snapshots F=00, sets F.1
        boolean ownPrev = first.getPrevRegisters() != first.reg && first.getPrevRegisters().read("F").equals(buf(0x00));
        first.step();                                       // Q: no snapshot, prev.F.1 is still 0
        check("first op ever is a Flag op: prev is its own snapshot (F=00), not the live registers", ownPrev);
        check("the next Flag op does not snapshot: Q reads prev.F.1 = 0, prev F still 00 (F=02)",
                first.reg.read("F").equals(buf(0x02)) && first.getPrevRegisters().read("F").equals(buf(0x00)));

        // --- Undefined flag loaded without Flags faults and halts at runtime ---
        Path mcFile = Files.createTempFile("cu-undefined-flag", ".yaml");
        mcFile.toFile().deleteOnExit();
        Files.writeString(mcFile, "microcode:\n  0x01:\n    - type: Flag\n      name: NOPE\n    - type: End\n");
        ControlUnit loaded = MicroCodeLoader.load(mcFile.toString());   // no Flags: names not checked at load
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
        check("no microcode for an empty IR: message shows [] and says empty, CPU halts",
                emptyMsg != null && emptyMsg.contains("[]") && emptyMsg.contains("empty") && noEmpty.isHalted());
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

        // --- Missing instruction register: fault names it, CPU halts ---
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
            String tm = t == null ? "" : String.valueOf(t.getMessage());
            check(entryNames.get(i) + " without an IR register faults: instruction register IR not found",
                    t instanceof RuntimeException && tm.contains("instruction register IR") && tm.contains("not found"));
            check(entryNames.get(i) + " without an IR register halts the CPU (HALT, no current op)",
                    c.isHalted() && !c.isRunning() && cu.getState() == CUState.HALT && cu.getCurrentOp() == null);
            c.start();
            Throwable again = thrown(() -> entry.accept(c));
            check(entryNames.get(i) + " after the IR fault: start() refused, next step does nothing (PC=00, 0 steps)",
                    again == null && !c.isRunning() && c.reg.read("PC").equals(buf(0x00)) && c.getIteration().signum() == 0);
        }

        // --- Instruction register name is configurable ---
        CPU dflt = machine(LE, new Flags());
        check("instruction register defaults to IR", dflt.getInstructionRegister().equals("IR"));
        check("setInstructionRegister rejects null and empty names, keeping IR",
                throwsOn(() -> dflt.setInstructionRegister(null)) && throwsOn(() -> dflt.setInstructionRegister(""))
                        && dflt.getInstructionRegister().equals("IR"));
        Registers insRegs = new Registers();
        insRegs.addReg("PC", 1);
        insRegs.addReg("INS", 0);
        insRegs.addReg("A", 1);
        Memory insMem = new Memory();
        insMem.write(buf(0x00), buf(0x01));
        insMem.write(buf(0x01), buf(0xFF));
        ControlUnit insCu = new ControlUnit();
        insCu.register(new Buffer(0), List.of(new FetchNext("PC", "INS")));
        insCu.register(buf(0x01), List.of(new IncReg("A"), new ClearIR("INS")));
        insCu.register(buf(0xFF), List.of(new ClearIR("INS"), new End()));
        CPU ins = new CPU(insMem, insRegs, insCu, LE);
        ins.setInstructionRegister("INS");
        CPU insCopy = ins.copy();
        String insErr = runBounded(ins, 100);
        check("cpu.step() dispatches on the configured register INS (A=01, PC=02, 6 steps)",
                insErr == null && ins.isHalted() && ins.reg.read("A").equals(buf(0x01))
                        && ins.reg.read("PC").equals(buf(0x02)) && ins.getIteration().intValue() == 6);
        check("copy() keeps the instruction register name and runs the same",
                insCopy.getInstructionRegister().equals("INS") && runBounded(insCopy, 100) == null
                        && regs(insCopy).equals(regs(ins)) && insCopy.isHalted());
        CPU misnamed = machine(LE, new Flags(), 0x10);          // has IR, but INS is configured
        misnamed.setInstructionRegister("INS");
        misnamed.start();
        String insMsg = errorOf(misnamed::step);
        check("IR-read fault names the configured register INS (not found); CPU halts, PC unchanged",
                insMsg != null && insMsg.contains("instruction register INS") && insMsg.contains("not found")
                        && misnamed.isHalted() && misnamed.cu.getState() == CUState.HALT
                        && misnamed.reg.read("PC").equals(buf(0x00)));

        // --- Error from a micro-op: rethrown as the same instance, CPU halts ---
        CPU errCpu = machine(LE, new Flags(), 0x10);
        StackOverflowError soe = new StackOverflowError("synthetic");
        MicroOp boom = new MicroOp() {
            public void execute(CPU c) { throw soe; }
        };
        errCpu.cu.register(buf(0x10), List.of(boom, new IncReg("A"), new End()));
        errCpu.start();
        errCpu.step();
        String beforeErr = regs(errCpu);
        Throwable errThrown = thrown(errCpu::step);
        check("a java.lang.Error from a micro-op is rethrown as the same instance (not wrapped)", errThrown == soe);
        check("an Error halts the CPU: HALT, not running, no current op, registers unchanged",
                errCpu.isHalted() && !errCpu.isRunning() && errCpu.cu.getState() == CUState.HALT
                        && errCpu.cu.getCurrentOp() == null && regs(errCpu).equals(beforeErr));
        errCpu.start();
        Throwable errAgain = thrown(errCpu::step);
        quietly(() -> errCpu.cu.step(errCpu, "IR"));
        check("after an Error: start() refused, the next op never runs (A stays 00, 1 step)",
                errAgain == null && !errCpu.isRunning() && errCpu.reg.read("A").equals(buf(0x00))
                        && errCpu.getIteration().intValue() == 1);

        CPU rtCpu = machine(LE, new Flags(), 0x10);
        IllegalStateException ise = new IllegalStateException("synthetic state");
        rtCpu.cu.register(buf(0x10), List.of(new MicroOp() {
            public void execute(CPU c) { throw ise; }
        }));
        rtCpu.start();
        rtCpu.step();
        Throwable rt = thrown(rtCpu::step);
        check("a RuntimeException from a micro-op is wrapped as an EXECUTE CpuFault keeping its message and cause",
                rt instanceof CpuFault cfExec && rt != ise && rt.getCause() == ise
                        && cfExec.getKind() == CpuFault.Kind.EXECUTE && cfExec.getDetail().equals("synthetic state")
                        && rt.getMessage().equals("CPU execution fault: synthetic state")
                        && rtCpu.isHalted() && rtCpu.cu.getState() == CUState.HALT);

        // --- Fault kinds: DECODE (IR unreadable or no microcode for it), EXECUTE (a micro-op failed) ---
        CPU noMc = machine(LE, new Flags(), 0x42);
        noMc.step();                      // fetch: IR = [42], which has no microcode
        Throwable nm = thrown(noMc::step);
        check("no microcode for the IR is a DECODE CpuFault: 'CPU decode fault: No microcode for IR 42H'",
                nm instanceof CpuFault cfNoMc && cfNoMc.getKind() == CpuFault.Kind.DECODE
                        && cfNoMc.getDetail().equals("No microcode for IR 42H")
                        && nm.getMessage().equals("CPU decode fault: No microcode for IR 42H") && noMc.isHalted());
        CPU noIr = machine(LE, new Flags(), 0x10);
        noIr.setInstructionRegister("GONE");
        Throwable ni = thrown(noIr::step);
        check("an unreadable instruction register is a DECODE CpuFault naming it, with the cause",
                ni instanceof CpuFault cfNoIr && cfNoIr.getKind() == CpuFault.Kind.DECODE
                        && cfNoIr.getDetail().startsWith("Cannot read instruction register GONE")
                        && ni.getCause() != null && noIr.isHalted());
        CPU bare = machine(LE, new Flags(), 0x10);
        bare.cu.register(buf(0x10), List.of(new MicroOp() {
            public void execute(CPU c) { throw new IllegalStateException(); }
        }));
        bare.step();                      // fetch
        Throwable nb = thrown(bare::step);
        check("a micro-op exception with no message still gives a detail (its class name)",
                nb instanceof CpuFault cfBare && cfBare.getKind() == CpuFault.Kind.EXECUTE
                        && cfBare.getDetail().contains("IllegalStateException") && !nb.getMessage().contains("null"));

        // --- External halt() shows HALT at once; a pause (stop) never does ---
        CPU fresh = machine(LE, new Flags());
        CUState initial = fresh.cu.getState();
        fresh.halt();
        check("halt() before any step: control unit goes from FETCH to HALT at once",
                initial == CUState.FETCH && fresh.cu.getState() == CUState.HALT && fresh.isHalted());

        CPU ext = machine(LE, new Flags(), 0x10);
        ext.cu.register(buf(0x10), List.of(new ClearIR("IR")));
        ext.start();
        ext.step();                       // fetch: IR = [10]
        ext.halt();
        check("external halt(): control unit reports HALT immediately, without a step",
                ext.cu.getState() == CUState.HALT);
        ext.start();
        check("external halt(): not running, start() refused", ext.isHalted() && !ext.isRunning());
        ext.step();
        check("external halt(): step() runs nothing (IR still [10], 1 step) and the control unit stays HALT",
                ext.reg.read("IR").equals(buf(0x10)) && ext.getIteration().intValue() == 1
                        && ext.cu.getState() == CUState.HALT);
        quietly(() -> ext.cu.step(ext, "IR"));
        check("external halt(): cu.step() reports HALT and runs nothing",
                ext.cu.getState() == CUState.HALT && ext.reg.read("IR").equals(buf(0x10)));
        CPU extCopy = ext.copy();
        check("copy() of an externally halted CPU is halted with a HALT control unit",
                extCopy.isHalted() && extCopy.cu.getState() == CUState.HALT);

        CPU pz = machine(LE, new Flags(), 0x10);
        pz.cu.register(buf(0x10), List.of(new IncReg("A"), new ClearIR("IR")));
        pz.start();
        pz.step();                        // fetch
        pz.stop();
        boolean fetchKept = pz.cu.getState() == CUState.FETCH;
        pz.start();
        pz.step();                        // IncReg A
        pz.stop();
        check("stop() right after a step keeps FETCH / EXECUTE, never HALT, and does not halt",
                fetchKept && pz.cu.getState() == CUState.EXECUTE && !pz.isHalted());
        pz.start();
        pz.step();                        // ClearIR
        check("after stop(), start() resumes and finishes the instruction (A=01, IR empty, done)",
                pz.isRunning() && pz.reg.read("A").equals(buf(0x01)) && pz.reg.read("IR").getSize() == 0
                        && pz.cu.isInstructionDone());

        // --- Introspection for the UI ---
        {
            Memory im = new Memory();
            im.write(buf(0x00), buf(0x01));
            CPU ic = build(im, 0x01, List.of(new IncReg("A"), new DecReg("A"), new ClearIR("IR")));
            ControlUnit cu = ic.cu;
            check("between lists: no current instruction, no ops, next index 0",
                    cu.getCurrentInstruction() == null && cu.getCurrentOps() == null && cu.getNextOpIndex() == 0);
            check("no last op before the first step", cu.getLastOp() == null);
            ic.step();   // [] -> FetchNext, list done
            check("after a one-op list completes: back between lists, last op still FetchNext",
                    cu.getCurrentInstruction() == null && cu.getCurrentOps() == null && cu.getCurrentOp() == null
                            && cu.getLastOp() instanceof FetchNext);
            ic.step();   // 01 -> IncReg
            check("mid-list: current instruction 01, 3 ops, next index 1, current op IncReg",
                    buf(0x01).equals(cu.getCurrentInstruction()) && cu.getCurrentOps().size() == 3
                            && cu.getNextOpIndex() == 1 && cu.getCurrentOp() instanceof IncReg);
            Buffer ci = cu.getCurrentInstruction();
            ci.setByte((byte) 0x55, 0);
            check("getCurrentInstruction returns a copy", buf(0x01).equals(cu.getCurrentInstruction()));
            check("getCurrentOps is read-only", throwsOn(() -> cu.getCurrentOps().clear()));
            ControlUnit cc = cu.copy();
            check("copy keeps the current instruction, next index and last op",
                    buf(0x01).equals(cc.getCurrentInstruction()) && cc.getNextOpIndex() == 1
                            && cc.getLastOp() instanceof IncReg);

            Map<Buffer, List<MicroOp>> mc = cu.getMicrocode();
            check("getMicrocode lists instructions in registration order",
                    new ArrayList<>(mc.keySet()).equals(List.of(new Buffer(0), buf(0x01))));
            Buffer k = new ArrayList<>(mc.keySet()).get(1);
            k.setByte((byte) 0x77, 0);
            check("getMicrocode keys are copies and the map is read-only",
                    cu.getMicrocode().containsKey(buf(0x01)) && throwsOn(() -> mc.clear()));

            List<MicroOp> ops = new ArrayList<>(List.of(new End()));
            ControlUnit reg = new ControlUnit();
            reg.register(buf(0x02), ops);
            ops.add(new IncReg("A"));
            check("register copies the op list (later changes to the caller's list don't leak in)",
                    reg.getMicrocode().get(buf(0x02)).size() == 1);

            check("micro-ops describe themselves as in YAML",
                    new FetchNext("PC", "IR").toString().equals("FetchNext pc=PC ir=IR")
                            && new IncReg("A").toString().equals("IncReg reg=A")
                            && new DecReg("A").toString().equals("DecReg reg=A")
                            && new AndReg("A", "B").toString().equals("AndReg r1=A r2=B")
                            && new OrReg("A", "B").toString().equals("OrReg r1=A r2=B")
                            && new XorReg("A", "B").toString().equals("XorReg r1=A r2=B")
                            && new ClearIR("IR").toString().equals("ClearIR ir=IR")
                            && new FlagOp("Z").toString().equals("Flag name=Z")
                            && new End().toString().equals("End"));
        }

        finish("CONTROLUNIT");
    }
}
