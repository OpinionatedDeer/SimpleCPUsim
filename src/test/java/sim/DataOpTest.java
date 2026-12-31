package sim;

import java.util.Map;

import static sim.Check.*;

/**
 * The data micro-ops (Store, Load, Copy, Set, Append, Add, Sub, Shl, Shr), hidden registers and bit names,
 * cpu.spaces / cpu.pc, and WebSession.stepInstruction.
 */
public class DataOpTest {

    private static final Endianness LE = Endianness.LITTLE, BE = Endianness.BIG;

    /** Registers A, B (n bytes each), C (1 byte), IR (size 0), ADDR (2 bytes). */
    private static CPU cpu(Endianness e, int n) {
        Registers r = new Registers();
        r.addReg("A", n);
        r.addReg("B", n);
        r.addReg("C", 1);
        r.addReg("IR", 0);
        r.addReg("ADDR", 2);
        return new CPU(new Memory(), r, new ControlUnit(), e);
    }

    private static Buffer run(CPU c, MicroOp op, String reg) {
        op.execute(c);
        return c.reg.read(reg);
    }

    private static Buffer arith(MicroOp op, Endianness e, Buffer a, Buffer b, int carry) {
        CPU c = cpu(e, a.getSize());
        c.reg.write("A", a);
        c.reg.write("B", b);
        c.reg.write("C", buf(carry));
        return run(c, op, "A");
    }

    private static Buffer shift(MicroOp op, Endianness e, Buffer a) {
        CPU c = cpu(e, a.getSize());
        c.reg.write("A", a);
        return run(c, op, "A");
    }

    private static final String BASE = """
            registers:
              - {name: PC, size: 2}
              - {name: IR, size: 0}
              - {name: A, size: 1}
              - {name: T, size: 2, hidden: true}
              - {name: F, size: 1, bits: {0: CY, 6: Z}}
            """;

    private static String machineError(String yaml) {
        return errorOf(() -> MachineLoader.loadText(yaml));
    }

    public static void main(String[] args) {
        System.out.println("=== DataOpTest ===");
        RegBit cin = new RegBit("C", 0);

        // --- Add / Sub: endian-aware, wrap, carry/borrow in ---
        check("BE Add 00FF + 0001 = 0100", arith(new Add("A", "B", null), BE, buf(0x00, 0xFF), buf(0x00, 0x01), 0)
                .equals(buf(0x01, 0x00)));
        check("LE Add 00FF + 0001 = 0100", arith(new Add("A", "B", null), LE, buf(0xFF, 0x00), buf(0x01, 0x00), 0)
                .equals(buf(0x00, 0x01)));
        check("Add wraps FFFF + 0001 = 0000", arith(new Add("A", "B", null), BE, buf(0xFF, 0xFF), buf(0x00, 0x01), 0)
                .equals(buf(0x00, 0x00)));
        check("Add with cin set adds one more", arith(new Add("A", "B", cin), BE, buf(0x10), buf(0x20), 1).equals(buf(0x31)));
        check("Add with cin clear", arith(new Add("A", "B", cin), BE, buf(0x10), buf(0x20), 0).equals(buf(0x30)));
        check("Add cin carries through all bytes", arith(new Add("A", "B", cin), BE, buf(0xFF, 0xFF), buf(0, 0), 1)
                .equals(buf(0, 0)));
        check("BE Sub 0100 - 0001 = 00FF", arith(new Sub("A", "B", null), BE, buf(0x01, 0x00), buf(0x00, 0x01), 0)
                .equals(buf(0x00, 0xFF)));
        check("Sub wraps 00 - 01 = FF", arith(new Sub("A", "B", null), BE, buf(0x00), buf(0x01), 0).equals(buf(0xFF)));
        check("Sub with borrow in", arith(new Sub("A", "B", cin), BE, buf(0x30), buf(0x10), 1).equals(buf(0x1F)));
        check("Add size mismatch names both registers", errorOf(() -> {
            CPU c = cpu(BE, 1);
            new Add("A", "ADDR", null).execute(c);
        }).contains("ADDR"));

        // --- Shl / Shr ---
        check("BE Shl 4080 -> 8100", shift(new Shl("A"), BE, buf(0x40, 0x80)).equals(buf(0x81, 0x00)));
        check("LE Shl 8040 (=0x4080) -> 0081", shift(new Shl("A"), LE, buf(0x80, 0x40)).equals(buf(0x00, 0x81)));
        check("BE Shr 0181 -> 00C0", shift(new Shr("A"), BE, buf(0x01, 0x81)).equals(buf(0x00, 0xC0)));
        check("LE Shr 8101 (=0x0181) -> C000", shift(new Shr("A"), LE, buf(0x81, 0x01)).equals(buf(0xC0, 0x00)));
        check("Shl drops the top bit", shift(new Shl("A"), BE, buf(0x80)).equals(buf(0x00)));

        // --- Copy ---
        CPU c = cpu(BE, 2);
        c.reg.write("B", buf(0x12, 0x34));
        check("Copy whole", run(c, new Copy("A", "B", null, null, null), "A").equals(buf(0x12, 0x34)));
        c.reg.write("C", buf(0xAB));
        check("Copy C into ADDR[0]", run(c, new Copy("ADDR", "C", 0, null, null), "ADDR").equals(buf(0xAB, 0x00)));
        check("Copy B[1] into C", run(c, new Copy("C", "B", null, 1, null), "C").equals(buf(0x34)));
        check("Copy B[0..1] into ADDR[1], 1 byte", run(c, new Copy("ADDR", "B", 1, 0, 1), "ADDR").equals(buf(0xAB, 0x12)));
        check("Copy whole with different sizes is an error",
                errorOf(() -> new Copy("A", "C", null, null, null).execute(cpu(BE, 2))).contains("size mismatch"));
        check("Copy out of range is an error",
                errorOf(() -> new Copy("C", "B", null, 1, 2).execute(cpu(BE, 2))).contains("out of range"));
        check("Copy rejects negative offsets", throwsOn(() -> new Copy("A", "B", -1, null, null)));

        // --- Set / Append ---
        c = cpu(BE, 2);
        check("Set a 2-byte register", run(c, new SetReg("A", buf(0xBE, 0xEF)), "A").equals(buf(0xBE, 0xEF)));
        check("Set IR (size 0) to any length", run(c, new SetReg("IR", buf(1, 2, 3)), "IR").equals(buf(1, 2, 3)));
        check("Set IR to empty", run(c, new SetReg("IR", buf()), "IR").equals(buf()));
        check("Set with the wrong length is an error", throwsOn(() -> new SetReg("A", buf(1)).execute(cpu(BE, 2))));
        c.reg.write("C", buf(0x07));
        new SetReg("IR", buf(0xF0)).execute(c);
        check("Append C to IR", run(c, new Append("IR", "C"), "IR").equals(buf(0xF0, 0x07)));

        // --- Load / Store ---
        c = cpu(BE, 1);
        c.reg.write("ADDR", buf(0x20, 0x00));
        c.reg.write("A", buf(0x5A));
        new Store("ADDR", "A").execute(c);
        check("Store writes memory[ADDR]", c.memory.read(buf(0x20, 0x00)).equals(buf(0x5A)));
        check("Load reads memory[ADDR]", run(c, new Load("ADDR", "B"), "B").equals(buf(0x5A)));
        check("Load of an unwritten address is an error", throwsOn(() -> {
            CPU d = cpu(BE, 1);
            new Load("ADDR", "B").execute(d);
        }));
        check("Load into a register of another width is an error", errorOf(() -> {
            CPU d = cpu(BE, 1);
            d.memory.write(buf(0, 0), buf(1, 2));
            new Load("ADDR", "A").execute(d);
        }).contains("2 byte(s)"));

        // --- Loader: fields, optional fields and checks ---
        String mc = BASE + """
                microcode:
                  []: [{type: FetchNext, pc: PC, ir: IR}]
                  0x01:
                    - {type: Set, reg: T, value: [0x12, 0x34]}
                    - {type: Copy, dst: A, src: T, srcAt: 1}
                    - {type: Add, r1: A, r2: A, cin: F.0}
                    - {type: Shl, reg: A}
                    - {type: Shr, reg: A}
                    - {type: Sub, r1: A, r2: A}
                    - {type: Store, addr: T, src: A}
                    - {type: Load, addr: T, dst: A}
                    - {type: Set, reg: IR, value: []}
                    - {type: Append, reg: IR, src: A}
                  0x00: [{type: Set, reg: IR, value: []}, {type: End}]
                memory:
                  - {at: [0x00, 0x00], cells: [0x01]}
                """;
        CPU m = MachineLoader.loadText(mc);
        for (int i = 0; i < 11; i++) m.step();
        check("loaded data ops run: 0x34+0x34+0 = 0x68, <<1 >>1, - itself = 0, stored and loaded",
                m.reg.read("A").equals(buf(0x00)) && m.memory.read(buf(0x12, 0x34)).equals(buf(0x00)));
        check("Append then lookup dispatches on the appended byte", m.reg.read("IR").equals(buf(0x00)));
        m.step();
        m.step();
        check("dispatched list ran to End", m.isHalted());

        String wrongSet = BASE + "microcode:\n  []: [{type: Set, reg: T, value: [1]}]\n";
        check("Set length is checked against the declared size", has(machineError(wrongSet), "value has 1 byte(s)", "T is 2"));
        String badCin = BASE + "microcode:\n  []: [{type: Add, r1: A, r2: A, cin: F.8}]\n";
        check("cin bit is checked", has(machineError(badCin), "cin bit 8 out of range"));
        String badCinForm = BASE + "microcode:\n  []: [{type: Add, r1: A, r2: A, cin: F}]\n";
        check("cin must be REG.BIT", has(machineError(badCinForm), "expected REG.BIT"));
        String noReg = BASE + "microcode:\n  []: [{type: Copy, dst: A, src: Q}]\n";
        check("Copy register names are checked", has(machineError(noReg), "register not found: Q"));
        String typo = BASE + "microcode:\n  []: [{type: Copy, dst: A, src: T, srcat: 1}]\n";
        check("Copy rejects a misspelt key", has(machineError(typo), "srcat", "srcAt"));
        String noValue = BASE + "microcode:\n  []: [{type: Set, reg: A}]\n";
        check("Set needs a value", has(machineError(noValue), "missing 'value'"));

        // --- Hidden registers and bit names ---
        Registers regs = RegisterLoader.loadText(BASE);
        check("hidden: true marks the register", regs.isHidden("T") && !regs.isHidden("A"));
        check("bits names flag bits", regs.getBitNames("F").equals(Map.of(0, "CY", 6, "Z")));
        check("copy keeps hidden and bits", regs.copy().isHidden("T") && regs.copy().getBitNames("F").size() == 2);
        check("hidden must be a boolean", has(errorOf(() -> RegisterLoader.loadText(
                "registers:\n  - {name: A, size: 1, hidden: yes please}\n")), "hidden must be true or false"));
        check("bits out of range", has(errorOf(() -> RegisterLoader.loadText(
                "registers:\n  - {name: A, size: 1, bits: {8: X}}\n")), "bit 8 out of range"));

        // --- cpu.spaces and cpu.pc ---
        String io = BASE.replace("registers:", "cpu: {pc: PC, spaces: {2: Memory, 1: I/O ports}}\nregisters:\n  - {name: P, size: 1}")
                + """
                microcode:
                  []: [{type: FetchNext, pc: PC, ir: IR}]
                  0x01: [{type: Load, addr: P, dst: A}, {type: Set, reg: IR, value: []}]
                memory:
                  - {at: [0x00, 0x00], cells: [0x01]}
                  - {at: 0x05, cells: [0x77]}
                """;
        CPU iocpu = MachineLoader.loadText(io.replace("{name: P, size: 1}", "{name: P, size: 1, init: [5]}"));
        iocpu.step();
        iocpu.step();
        check("spaces: a 1-byte port next to 2-byte memory", iocpu.reg.read("A").equals(buf(0x77)));
        check("without spaces, mixed widths are rejected",
                has(machineError(io.replace("cpu: {pc: PC, spaces: {2: Memory, 1: I/O ports}}\n", "")), "address register"));
        check("an address width outside spaces is rejected",
                has(machineError(io.replace("{at: 0x05, cells: [0x77]}", "{at: [1, 2, 3], cells: [0x77]}")),
                        "010203H", "declares widths [1, 2]"));
        check("an address register outside spaces is rejected",
                has(machineError(io.replace("{name: P, size: 1}", "{name: P, size: 3}")), "address register P is 3"));
        check("cpu.pc must be a register", has(machineError(io.replace("cpu: {pc: PC", "cpu: {pc: Q")), "pc register 'Q'"));
        check("spaces must map widths to names", has(machineError(io.replace("{2: Memory, 1: I/O ports}", "{0: x}")),
                "not an address width"));

        // --- WebSession: stepInstruction, hidden, bits, spaces ---
        WebSession s = new WebSession();
        String prog = BASE.replace("registers:", "cpu: {pc: PC}\nregisters:") + """
                microcode:
                  []: [{type: FetchNext, pc: PC, ir: IR}]
                  0x01: [{type: IncReg, reg: A}, {type: Set, reg: IR, value: [0xF0]}]
                  0xF0: [{type: IncReg, reg: A}, {type: ClearIR, ir: IR}]
                  0xFF: [{type: End}]
                memory:
                  - {at: [0x00, 0x00], cells: [0x01, 0x01, 0xFF]}
                """;
        check("session loads", s.load(prog).contains("\"ok\":true"));
        check("stepInstruction runs fetch + both lists of the instruction", s.stepInstruction() == 5);
        String st = s.state();
        check("state: at a boundary after stepInstruction", st.contains("\"atBoundary\":true"));
        check("state: A = 2", st.contains("\"name\":\"A\",\"declared\":1,\"bytes\":[2]"));
        check("state: pc and hidden", st.contains("\"pc\":\"PC\"") && st.contains("\"name\":\"T\",\"declared\":2,\"bytes\":[0,0],\"prev\":[0,0],\"hidden\":true"));
        check("state: bit names", st.contains("\"bits\":[{\"bit\":0,\"name\":\"CY\"},{\"bit\":6,\"name\":\"Z\"}]"));
        check("instrAt: PC where the instruction started", st.contains("\"instrAt\":[0,0]"));
        check("stepInstruction again", s.stepInstruction() == 5);
        check("instrAt follows", s.state().contains("\"instrAt\":[0,1]"));
        check("stepInstruction stops at the halt", s.stepInstruction() == 2 && s.state().contains("\"halted\":true"));
        check("undo steps back one micro-op", s.undo() && s.state().contains("\"halted\":false"));

        finish("DATAOP");
    }

    private static boolean has(String m, String... parts) {
        if (m == null) return false;
        for (String p : parts) if (!m.contains(p)) return false;
        return true;
    }
}
