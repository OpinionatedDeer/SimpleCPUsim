package sim;

import java.util.*;
import java.util.function.Supplier;

import static sim.Check.*;

public class CPUTest {

    static final Endianness LE = Endianness.LITTLE, BE = Endianness.BIG;
    static final List<MicroOp> FETCH = List.of(new FetchNext("PC", "IR"));

    // 00: 80 50 INC A | 02: 80 50 INC A | 04: 80 51 DEC A | 06: 80 50 INC A | 08: FF HALT
    static final int[] PROGRAM = {0x80, 0x50, 0x80, 0x50, 0x80, 0x51, 0x80, 0x50, 0xFF};
    // FlagTest fixtures (A starts FF): INC (-> 00, Z C), DEC (-> FF, C), INC (-> 00, Z C), HALT
    static final int[] FLAG_PROGRAM = {0x80, 0x50, 0x80, 0x51, 0x80, 0x50, 0xFF};

    // Fixtures are loaded once; each CPU gets copies of the loaded registers and microcode
    static final Registers yamlRegs = new Registers(), flagRegs = new Registers();
    static final ControlUnit yamlCu = new ControlUnit(), flagCu = new ControlUnit();
    static final Flags flags = new Flags();

    public static void main(String[] args) {
        RegisterLoader.loadRegistersFromYaml("src/test/resources/CPUTest/registers.yaml", yamlRegs);
        MicroCodeLoader.load("src/test/resources/CPUTest/microcode.yaml", yamlCu);
        RegisterLoader.loadRegistersFromYaml("src/test/resources/FlagTest/registers.yaml", flagRegs);
        FlagLoader.load("src/test/resources/FlagTest/flags.yaml", flags, flagRegs);
        MicroCodeLoader.load("src/test/resources/FlagTest/microcode.yaml", flagCu, flags);

        // --- construction ---
        check("CPU rejects null components",
                throwsOn(() -> new CPU(null, new Registers(), new ControlUnit(), LE))
                && throwsOn(() -> new CPU(new Memory(), null, new ControlUnit(), LE))
                && throwsOn(() -> new CPU(new Memory(), new Registers(), null, LE))
                && throwsOn(() -> new CPU(new Memory(), new Registers(), new ControlUnit(), null, LE))
                && throwsOn(() -> new CPU(new Memory(), new Registers(), new ControlUnit(), null)));
        CPU fresh = yamlCpu(LE, PROGRAM);
        check("setEndianness(null) is rejected", throwsOn(() -> fresh.setEndianness(null)));
        check("new CPU is idle: not running, not halted, iteration 0",
                !fresh.isRunning() && !fresh.isHalted() && it(fresh) == 0);

        // --- YAML program: INC A, INC A, DEC A, INC A, HALT ---
        Registers regs = new Registers();
        RegisterLoader.loadRegistersFromYaml("src/test/resources/CPUTest/registers.yaml", regs);
        ControlUnit cu = new ControlUnit();
        MicroCodeLoader.load("src/test/resources/CPUTest/microcode.yaml", cu);
        CPU cpu = new CPU(mem(PROGRAM), regs, cu, LE);
        List<String> seen = new ArrayList<>();
        cpu.setOnStepComplete(() -> seen.add(cpu.cu.getState() + "/" + cpu.isHalted()));
        cpu.start();
        for (int i = 0; i < 100 && cpu.isRunning(); i++) cpu.step();
        check("final A == 3 (LITTLE: 03 00)", cpu.reg.read("A").equals(buf(0x03, 0x00)));
        check("B untouched", cpu.reg.read("B").equals(buf(0x03, 0x00)));
        check("final PC == 09 (one past HALT)", cpu.reg.read("PC").equals(buf(0x09)));
        check("final IR is empty", cpu.reg.read("IR").getSize() == 0);
        check("halted, not running, CU state HALT",
                cpu.isHalted() && !cpu.isRunning() && cpu.cu.getState() == CUState.HALT);
        check("19 steps: 4 per INC/DEC, 3 for HALT", it(cpu) == 19);
        List<String> expected = new ArrayList<>();
        for (int i = 0; i < 4; i++) expected.addAll(List.of("FETCH/false", "FETCH/false", "EXECUTE/false", "EXECUTE/false"));
        expected.addAll(List.of("FETCH/false", "EXECUTE/false", "HALT/true"));
        check("onStepComplete sees FETCH/EXECUTE per op, then HALT and isHalted on the End step", seen.equals(expected));

        CPU big = yamlCpu(BE, PROGRAM);
        big.run();
        check("BIG: init [01 00] is 256, final A == 258 (01 02), same PC and step count",
                big.reg.read("A").equals(buf(0x01, 0x02)) && big.reg.read("PC").equals(buf(0x09))
                && it(big) == 19 && big.isHalted());

        // --- step() before start() ---
        CPU idle = yamlCpu(LE, PROGRAM);
        int[] calls = {0};
        idle.setOnStepComplete(() -> calls[0]++);
        String idleBefore = dump(idle);
        idle.step();
        idle.step();
        check("step() before start() is a no-op (no state change, no callback)",
                dump(idle).equals(idleBefore) && calls[0] == 0 && !idle.isRunning() && !idle.isHalted());
        idle.start();
        idle.step();
        check("after start(), step() runs exactly one micro-op",
                it(idle) == 1 && calls[0] == 1 && idle.reg.read("IR").equals(buf(0x80))
                && idle.reg.read("PC").equals(buf(0x01)));

        // --- run() on a faulting program ---
        ControlUnit fcu = new ControlUnit();
        fcu.register(buf(), FETCH);
        fcu.register(buf(0x30), List.of(new IncReg("A"), new IncReg("NOPE"), new ClearIR("IR")));
        CPU f = new CPU(mem(0x30), regs("PC:1 IR:0 A:1"), fcu, LE);
        int[] fcalls = {0};
        f.setOnStepComplete(() -> fcalls[0]++);
        String msg = errorOf(f::run);
        check("run() rethrows a micro-op fault as 'CPU Hardware Fault ...' naming the register",
                msg != null && msg.startsWith("CPU Hardware Fault") && msg.contains("NOPE"));
        check("fault halts: halted, not running, CU state HALT",
                f.isHalted() && !f.isRunning() && f.cu.getState() == CUState.HALT);
        check("registers as of the fault: first IncReg done, ClearIR not run",
                f.reg.read("A").equals(buf(0x01)) && f.reg.read("IR").equals(buf(0x30))
                && f.reg.read("PC").equals(buf(0x01)));
        String faulted = dump(f);
        int faultedCalls = fcalls[0];
        check("run() again on the faulted CPU returns silently and changes nothing",
                errorOf(f::run) == null && dump(f).equals(faulted) && fcalls[0] == faultedCalls);
        f.start();
        check("start() does not resume a faulted CPU", !f.isRunning());

        CPU off = yamlCpu(LE, 0x80, 0x50);   // INC A with no HALT: runs off the end of memory
        String offMsg = errorOf(off::run);
        check("running off the end of memory faults naming the address",
                offMsg != null && offMsg.startsWith("CPU Hardware Fault") && offMsg.contains("02H"));
        check("... halted with A incremented, PC at the missing address, IR empty",
                off.isHalted() && off.cu.getState() == CUState.HALT && off.reg.read("A").equals(buf(0x02, 0x00))
                && off.reg.read("PC").equals(buf(0x02)) && off.reg.read("IR").getSize() == 0);

        CPU noCode = yamlCpu(LE, 0x77);
        String noCodeMsg = errorOf(noCode::run);
        check("run() on an opcode with no microcode throws naming it and halts",
                noCodeMsg != null && noCodeMsg.contains("77") && noCode.isHalted()
                && noCode.cu.getState() == CUState.HALT);

        // --- run() / start() / step() on a halted CPU ---
        ControlUnit hcu = new ControlUnit();
        hcu.register(buf(), FETCH);
        hcu.register(buf(0xFF), List.of(new End()));
        CPU h = new CPU(mem(0xFF), regs("PC:1 IR:0"), hcu, LE);
        List<String> hseen = new ArrayList<>();
        h.setOnStepComplete(() -> hseen.add(h.cu.getState() + "/" + h.isHalted()));
        h.run();
        check("End-only program: callbacks see FETCH/false then HALT/true",
                hseen.equals(List.of("FETCH/false", "HALT/true")) && it(h) == 2);
        String halted = dump(h);
        h.run();
        h.start();
        h.step();
        check("run(), start() and step() on a halted CPU are no-ops",
                dump(h).equals(halted) && hseen.size() == 2 && !h.isRunning() && h.isHalted()
                && h.reg.read("PC").equals(buf(0x01)));

        // --- stop() / start(): pause and resume ---
        CPU ref = yamlCpu(LE, PROGRAM);
        ref.run();
        CPU p = yamlCpu(LE, PROGRAM);
        p.setOnStepComplete(() -> { if (it(p) == 6) p.stop(); });
        p.run();
        check("stop() from onStepComplete makes run() return without halting",
                it(p) == 6 && !p.isRunning() && !p.isHalted() && p.cu.getState() == CUState.FETCH);
        String paused = dump(p);
        p.step();
        p.step();
        check("step() while paused is a no-op", dump(p).equals(paused));
        p.start();
        p.step();
        check("start() resumes at the next micro-op (second INC's IncReg)",
                p.isRunning() && it(p) == 7 && p.reg.read("A").equals(buf(0x03, 0x00)));
        p.run();
        check("resumed run() ends in the same state as an uninterrupted run()", dump(p).equals(dump(ref)));

        // --- copy() mid-instruction ---
        ControlUnit mcu = new ControlUnit();
        mcu.register(buf(), FETCH);
        mcu.register(buf(0xAA), List.of(new IncReg("A"), new IncReg("A"), new ClearIR("IR")));
        mcu.register(buf(0xFF), List.of(new ClearIR("IR"), new End()));
        CPU orig = new CPU(mem(0xAA, 0xFF), regs("PC:1 IR:0 A:1"), mcu, LE);
        orig.start();
        orig.step();   // fetch AA
        orig.step();   // first IncReg
        CPU clone = orig.copy();
        String atCopy = dump(orig);
        check("copy() equals the original at copy time, iteration included",
                dump(clone).equals(atCopy) && it(clone) == 2);
        clone.start();
        clone.step();
        clone.step();
        check("copy continues mid-instruction: second IncReg, then ClearIR",
                clone.reg.read("A").equals(buf(0x02)) && clone.reg.read("IR").getSize() == 0
                && clone.cu.isInstructionDone() && it(clone) == 4);
        check("stepping the copy leaves the original untouched", dump(orig).equals(atCopy));
        orig.step();
        check("original resumes at its own position (second IncReg)",
                orig.reg.read("A").equals(buf(0x02)) && !orig.cu.isInstructionDone());
        orig.run();
        clone.run();
        check("original and copy reach the same final state",
                orig.isHalted() && orig.reg.read("PC").equals(buf(0x02)) && dump(orig).equals(dump(clone)));

        // --- copy() at every step of a flag program (FlagTest fixtures) ---
        CPU whole = flagCpu();
        whole.run();
        check("flag program: A == 00, F == 41 (Z and C), PC == 07, 21 steps",
                whole.reg.read("A").equals(buf(0x00)) && whole.reg.read("F").equals(buf(0x41))
                && whole.reg.read("PC").equals(buf(0x07)) && it(whole) == 21 && whole.isHalted());
        int copyMismatches = 0;
        for (int k = 0; k <= it(whole); k++) {
            CPU a = flagCpu();
            a.start();
            for (int i = 0; i < k; i++) a.step();
            CPU b = a.copy();
            String snap = dump(a);
            boolean ok = dump(b).equals(snap);
            b.run();
            ok &= dump(a).equals(snap);
            a.run();
            ok &= dump(a).equals(dump(b)) && dump(b).equals(dump(whole));
            if (!ok) {
                copyMismatches++;
                System.out.println("     (mismatch for copy after " + k + " steps)");
            }
        }
        check("copy() after each step (0..21) replays to the identical final state (regs, prev, halted, CU state)",
                copyMismatches == 0);

        // --- copy() is independent of later in-place mutation ---
        Registers mr = regs("PC:1 IR:0 A:2 B:2");
        mr.write("A", buf(0x12, 0x34));
        Memory mm = new Memory();
        mm.write(buf(0x00), buf(0xAA));
        ControlUnit icu = new ControlUnit();
        icu.register(buf(), List.of(new IncReg("A")));   // IR stays empty: IncReg A forever
        CPU o = new CPU(mm, mr, icu, LE);
        CPU s = o.copy();
        o.reg.transfer("A", "B", 0, 0, 2);
        o.reg.appendToReg("IR", (byte) 0x80);
        o.memory.write(buf(0x00), buf(0x55));
        o.memory.write(buf(0x01), buf(0x66));
        check("original was mutated (transfer, append, memory writes)",
                o.reg.read("B").equals(buf(0x12, 0x34)) && o.reg.read("IR").equals(buf(0x80))
                && o.memory.read(buf(0x00)).equals(buf(0x55)) && o.memory.contains(buf(0x01)));
        check("copy keeps its registers and memory",
                s.reg.read("B").equals(buf(0x00, 0x00)) && s.reg.read("IR").getSize() == 0
                && s.memory.read(buf(0x00)).equals(buf(0xAA)) && !s.memory.contains(buf(0x01)));
        s.reg.write("A", buf(0x01, 0x01));
        s.reg.clearReg("B");
        s.memory.clear();
        check("mutating the copy leaves the original alone",
                o.reg.read("A").equals(buf(0x12, 0x34)) && o.reg.read("B").equals(buf(0x12, 0x34))
                && o.memory.contains(buf(0x00)) && o.memory.read(buf(0x00)).equals(buf(0x55)));
        o.reg.clearReg("IR");
        o.start();
        o.step();   // prev = A 12 34, A = 13 34
        CPU s2 = o.copy();
        o.getPrevRegisters().write("A", buf(0x00, 0x00));
        o.step();
        check("copy's prev snapshot is its own",
                s2.getPrevRegisters().read("A").equals(buf(0x12, 0x34)) && s2.reg.read("A").equals(buf(0x13, 0x34)));

        // --- run() and repeated step() reach identical state ---
        List<Supplier<CPU>> programs = List.of(
                () -> yamlCpu(LE, PROGRAM), () -> yamlCpu(BE, PROGRAM), CPUTest::flagCpu);
        boolean same = true, samePaused = true;
        for (var make : programs) {
            CPU c1 = make.get(), c2 = make.get(), c3 = make.get();
            c1.run();
            c2.start();
            for (int i = 0; i < 1000 && c2.isRunning(); i++) c2.step();
            drive(c3, 3);
            same &= dump(c1).equals(dump(c2)) && c1.isHalted();
            samePaused &= dump(c1).equals(dump(c3));
        }
        check("run() and repeated step() reach identical state (LE, BE, flag program)", same);
        check("pausing (stop, no-op step, start) every 3 steps doesn't change the result", samePaused);

        // --- 2-byte PC carries from 00FF to 0100 (both endiannesses) ---
        for (Endianness e : List.of(LE, BE)) {
            Registers r = regs("PC:2 IR:0 A:1 F:1");
            r.write("PC", addr(0xFE, e));
            r.write("A", buf(0xFE));
            Memory m = new Memory();
            m.write(addr(0xFE, e), buf(0x01));
            m.write(addr(0xFF, e), buf(0x01));
            m.write(addr(0x100, e), buf(0xFF));
            CPU c = new CPU(m, r, RAND_CU.copy(), RAND_FLAGS, e);
            String out = drive(c, Integer.MAX_VALUE);
            check(e + ": INC at 00FE and 00FF, HALT at 0100: PC == 0101, A == 00, F == 41 (Z and C), 13 steps",
                    out.equals("halted") && c.isHalted() && c.reg.read("PC").equals(addr(0x101, e))
                    && c.reg.read("A").equals(buf(0x00)) && c.reg.read("F").equals(buf(0x41)) && it(c) == 13);
        }

        // --- undo replay: a copy() taken before each step reproduces the run, faults included ---
        Random rnd = new Random(31337);
        int replays = 0, drifted = 0, diverged = 0;
        Set<String> outcomes = new TreeSet<>();
        for (int t = 0; t < 300; t++) {
            CPU c = randomProgram(rnd);
            List<CPU> snaps = new ArrayList<>();
            List<String> snapDumps = new ArrayList<>();
            String outcome = "halted";
            c.start();
            for (int i = 0; i < 1000 && c.isRunning(); i++) {
                CPU snap = c.copy();
                snaps.add(snap);
                snapDumps.add(dump(snap));
                try {
                    c.step();
                } catch (RuntimeException e) {
                    outcome = e.getMessage();
                    break;
                }
            }
            outcomes.add(outcome.contains("No microcode") ? "no-microcode"
                    : outcome.contains("Memory read error") ? "memory" : outcome);
            String fin = dump(c);
            for (int i = 0; i < snaps.size(); i++) {
                CPU snap = snaps.get(i);
                if (!dump(snap).equals(snapDumps.get(i))) drifted++;
                if (!drive(snap, 7).equals(outcome) || !dump(snap).equals(fin)) diverged++;
                replays++;
            }
        }
        System.out.println("     (" + replays + " replays, outcomes " + outcomes + ")");
        check("random programs cover normal halt, no-microcode and memory faults",
                outcomes.equals(new TreeSet<>(List.of("halted", "no-microcode", "memory"))));
        check("undo snapshots don't drift while the original keeps running", drifted == 0);
        check("each replayed snapshot (paused every 7 steps) ends with the same outcome and state", diverged == 0);

        // --- missing instruction register: a fault that halts before any micro-op ---
        ControlUnit nirCu = new ControlUnit();
        nirCu.register(buf(), List.of(new IncReg("A")));
        CPU nir = new CPU(new Memory(), regs("PC:1 A:1"), nirCu, LE);
        int[] nirCalls = {0};
        nir.setOnStepComplete(() -> nirCalls[0]++);
        nir.start();
        Throwable nirErr = thrown(nir::step);
        String nirMsg = nirErr instanceof RuntimeException ? String.valueOf(nirErr.getMessage()) : "";
        check("step() without an IR register throws a fault: instruction register IR not found",
                nirMsg.contains("instruction register IR") && nirMsg.contains("not found"));
        check("... and halts: not running, CU state HALT, no micro-op run, step not counted, no callback",
                nir.isHalted() && !nir.isRunning() && nir.cu.getState() == CUState.HALT
                && nir.reg.read("A").equals(buf(0x00)) && it(nir) == 0 && nirCalls[0] == 0);
        String nirHalted = dump(nir);
        check("... later run() and step() return silently and change nothing",
                thrown(nir::run) == null && thrown(nir::step) == null && dump(nir).equals(nirHalted));

        // --- an Error inside a micro-op halts like a fault and is rethrown as is ---
        ControlUnit ecu = new ControlUnit();
        StackOverflowError[] raised = {null};
        MicroOp boom = new MicroOp() {
            public void execute(CPU c) { throw raised[0] = new StackOverflowError("synthetic"); }
        };
        ecu.register(buf(), FETCH);
        ecu.register(buf(0x01), List.of(new IncReg("A"), boom, new IncReg("A"), new ClearIR("IR")));
        CPU err = new CPU(mem(0x01), regs("PC:1 IR:0 A:1"), ecu, LE);
        Throwable errThrown = thrown(err::run);
        check("run(): an Error from a micro-op is rethrown as the same instance, not wrapped",
                errThrown != null && errThrown == raised[0]);
        check("... and halts: not running, CU state HALT, no current micro-op, A incremented once, IR kept",
                err.isHalted() && !err.isRunning() && err.cu.getState() == CUState.HALT && err.cu.getCurrentOp() == null
                && err.reg.read("A").equals(buf(0x01)) && err.reg.read("IR").equals(buf(0x01)));
        String errHalted = dump(err);
        check("... the next step() and run() don't skip past the failed micro-op: no throw, no change",
                thrown(err::step) == null && thrown(err::run) == null && dump(err).equals(errHalted));

        // --- external halt() shows HALT at once ---
        CPU ext = yamlCpu(LE, PROGRAM);
        ext.start();
        ext.step();
        ext.step();   // [80 50] fetched, its IncReg not yet run
        ext.halt();
        check("external halt() mid-instruction sets CU state HALT immediately, without another step",
                ext.cu.getState() == CUState.HALT && ext.isHalted() && !ext.isRunning());
        ext.step();
        ext.run();
        ext.start();
        check("external halt(): step(), run() and start() don't resume or change anything; CU stays HALT",
                ext.isHalted() && !ext.isRunning() && it(ext) == 2 && ext.reg.read("IR").equals(buf(0x80, 0x50))
                && ext.reg.read("A").equals(buf(0x01, 0x00)) && ext.cu.getState() == CUState.HALT);
        CPU idleHalt = yamlCpu(LE, PROGRAM), pausedHalt = yamlCpu(LE, PROGRAM);
        idleHalt.halt();
        pausedHalt.start();
        pausedHalt.step();
        pausedHalt.stop();
        pausedHalt.halt();
        CPU haltCopy = pausedHalt.copy();
        check("halt() on a never-started or a paused CPU also shows HALT at once, and copy() keeps it",
                idleHalt.cu.getState() == CUState.HALT && pausedHalt.cu.getState() == CUState.HALT
                && haltCopy.cu.getState() == CUState.HALT && haltCopy.isHalted());

        // --- configurable instruction register ---
        CPU named = yamlCpu(LE, PROGRAM);
        check("instruction register defaults to IR", named.getInstructionRegister().equals("IR"));
        check("setInstructionRegister(null) and (\"\") are rejected and leave IR",
                throwsOn(() -> named.setInstructionRegister(null)) && throwsOn(() -> named.setInstructionRegister(""))
                && named.getInstructionRegister().equals("IR"));
        named.setInstructionRegister("INS");
        check("... and leave a non-default name (INS) unchanged",
                named.getInstructionRegister().equals("INS")
                && throwsOn(() -> named.setInstructionRegister(null)) && throwsOn(() -> named.setInstructionRegister(""))
                && named.getInstructionRegister().equals("INS"));
        for (Endianness e : List.of(LE, BE)) {
            CPU irRun = yamlCpu(e, PROGRAM);
            irRun.run();
            CPU ins = insCpu(e);
            ins.setInstructionRegister("INS");
            String out = drive(ins, Integer.MAX_VALUE);
            check(e + ": a machine fetching into INS runs to End after setInstructionRegister(\"INS\"), same final state as with IR",
                    out.equals("halted") && ins.isHalted() && asIR(ins).equals(dump(irRun)));
        }
        CPU insWhole = insCpu(LE);
        insWhole.setInstructionRegister("INS");
        String insEnd = drive(insWhole, Integer.MAX_VALUE);
        int insMismatches = 0;
        for (int k = 0; k <= it(insWhole); k++) {
            CPU a = insCpu(LE);
            a.setInstructionRegister("INS");
            a.start();
            for (int i = 0; i < k; i++) thrown(a::step);
            CPU b = a.copy();
            boolean ok = b.getInstructionRegister().equals("INS") && dump(b).equals(dump(a));
            ok &= drive(b, Integer.MAX_VALUE).equals("halted") && dump(b).equals(dump(insWhole));
            if (!ok) {
                insMismatches++;
                System.out.println("     (INS mismatch for copy after " + k + " steps)");
            }
        }
        check("INS machine: copy() after each step (0.." + it(insWhole) + ") keeps INS and replays to the same final state",
                insEnd.equals("halted") && insMismatches == 0 && it(insWhole) == 19);
        CPU unset = insCpu(LE);
        String unsetMsg = errorOf(unset::run);
        check("INS machine without setInstructionRegister halts on its first step with a fault naming IR",
                unsetMsg != null && unsetMsg.contains("instruction register IR") && unset.isHalted()
                && unset.cu.getState() == CUState.HALT && it(unset) == 0 && unset.reg.read("PC").equals(buf(0x00)));

        finish("CPU");
    }

    static long it(CPU c) {
        return c.getIteration().longValueExact();
    }

    /** Registers from a spec like "PC:1 IR:0 A:2". */
    static Registers regs(String spec) {
        Registers r = new Registers();
        for (String s : spec.split(" ")) {
            String[] p = s.split(":");
            r.addReg(p[0], Integer.parseInt(p[1]));
        }
        return r;
    }

    /** Memory with program[i] at the 1-byte address i. */
    static Memory mem(int... program) {
        Memory m = new Memory();
        for (int i = 0; i < program.length; i++) m.write(buf(i), buf(program[i]));
        return m;
    }

    static CPU yamlCpu(Endianness e, int... program) {
        return new CPU(mem(program), yamlRegs.copy(), yamlCu.copy(), e);
    }

    static CPU flagCpu() {
        return new CPU(mem(FLAG_PROGRAM), flagRegs.copy(), flagCu.copy(), flags, LE);
    }

    /** CPUTest/microcode.yaml and registers.yaml with the instruction register named INS; PROGRAM in memory. */
    static CPU insCpu(Endianness e) {
        List<MicroOp> fetch = List.of(new FetchNext("PC", "INS"));
        ControlUnit c = new ControlUnit();
        c.register(buf(), fetch);
        c.register(buf(0x80), fetch);
        c.register(buf(0x80, 0x50), List.of(new IncReg("A"), new ClearIR("INS")));
        c.register(buf(0x80, 0x51), List.of(new DecReg("A"), new ClearIR("INS")));
        c.register(buf(0xFF), List.of(new ClearIR("INS"), new End()));
        Registers r = regs("PC:1 INS:0 A:2 B:2");
        r.write("A", buf(0x01, 0x00));
        r.write("B", buf(0x03, 0x00));
        return new CPU(mem(PROGRAM), r, c, e);
    }

    /** dump() with INS reported as IR (both sort between B and PC), to compare with the IR machine. */
    static String asIR(CPU c) {
        return dump(c).replace("INS=", "IR=");
    }

    /** Everything observable except isRunning, in a stable order (register/memory maps are unordered). */
    static String dump(CPU c) {
        StringBuilder sb = new StringBuilder();
        appendRegs(sb, c.reg);
        sb.append("| prev ");
        appendRegs(sb, c.getPrevRegisters());
        Map<String, String> m = new TreeMap<>();
        c.memory.getMemoryMap().forEach((a, d) -> m.put(a.toHexString(), d.toHexString()));
        return sb.append("| mem ").append(m).append(" | it=").append(c.getIteration())
                .append(" halted=").append(c.isHalted()).append(' ').append(c.cu.getState())
                .append(" done=").append(c.cu.isInstructionDone()).toString();
    }

    static void appendRegs(StringBuilder sb, Registers r) {
        for (String n : new TreeSet<>(r.getRegisterNames())) sb.append(n).append('=').append(r.read(n).toHexString()).append(' ');
    }

    /** Run to the end, pausing (stop, a no-op step, start) every pauseEvery steps; returns "halted" or the fault message. */
    static String drive(CPU c, int pauseEvery) {
        String outcome = "halted";
        c.start();
        for (int k = 1; k <= 10000 && c.isRunning(); k++) {
            try {
                c.step();
            } catch (RuntimeException e) {
                outcome = e.getMessage();
                break;
            }
            if (k % pauseEvery == 0 && c.isRunning()) {
                c.stop();
                c.step();
                c.start();
            }
        }
        return outcome;
    }

    static final ControlUnit RAND_CU = new ControlUnit();
    static final Flags RAND_FLAGS = new Flags();
    static {
        RAND_FLAGS.define(new FlagDefinition("C_inc", "prev.A.7 & !A.7", "F", 0));
        RAND_FLAGS.define(new FlagDefinition("C_dec", "!prev.A.7 & A.7", "F", 0));
        RAND_FLAGS.define(new FlagDefinition("Z", "!(A.0|A.1|A.2|A.3|A.4|A.5|A.6|A.7)", "F", 6));
        RAND_CU.register(buf(), FETCH);
        RAND_CU.register(buf(0x01), List.of(new IncReg("A"), new FlagOp("C_inc"), new FlagOp("Z"), new ClearIR("IR")));
        RAND_CU.register(buf(0x02), List.of(new DecReg("A"), new FlagOp("C_dec"), new FlagOp("Z"), new ClearIR("IR")));
        RAND_CU.register(buf(0x03), List.of(new IncReg("PC"), new ClearIR("IR")));   // skip a byte
        RAND_CU.register(buf(0xFF), List.of(new ClearIR("IR"), new End()));
    }

    /** 2-byte PC just below 0x0100 (carry into the high byte); 0x77 and 0x55 have no microcode; half have no HALT. */
    static CPU randomProgram(Random rnd) {
        Endianness e = rnd.nextBoolean() ? BE : LE;
        Registers r = regs("PC:2 IR:0 A:1 F:1");
        int pc = 0xF8 + rnd.nextInt(8);
        r.write("PC", addr(pc, e));
        r.write("A", buf(rnd.nextInt(256)));
        Memory m = new Memory();
        int[] choices = {0x01, 0x01, 0x02, 0x02, 0x03, 0x77, 0x55};
        int n = 1 + rnd.nextInt(25);
        for (int i = 0; i < n; i++) {
            int op = choices[rnd.nextInt(choices.length)];
            if (op == 0x77 && rnd.nextInt(4) != 0) op = 0x01;
            m.write(addr(pc + i, e), buf(op));
        }
        if (rnd.nextBoolean()) m.write(addr(pc + n, e), buf(0xFF));
        return new CPU(m, r, RAND_CU.copy(), RAND_FLAGS, e);
    }

    static Buffer addr(int a, Endianness e) {
        return e == BE ? buf(a >> 8, a & 0xFF) : buf(a & 0xFF, a >> 8);
    }
}
