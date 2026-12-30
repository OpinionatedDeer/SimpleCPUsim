package sim;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;

import sim.ref.I8085;

import static sim.Check.*;

/**
 * config/8085/machine.yaml against the independent reference (sim.ref.I8085), instruction by instruction:
 * every documented opcode from many random states, then long random instruction streams. Registers, flags,
 * the hidden interrupt-control registers, and every memory cell or port either side wrote are compared.
 * Also: the machine's assembler encodes every opcode as the reference's disassembly says.
 *
 * Args: [vectors per opcode] [stream length] [seed].
 */
public class Diff8085Test {

    static final String MACHINE = "config/8085/machine.yaml";
    static final String[] REGS = {"A", "F", "B", "C", "D", "E", "H", "L"};

    /** Memory that remembers which addresses were written since the last clear. */
    static final class LoggedMemory extends Memory {
        final Set<Buffer> written = new LinkedHashSet<>();

        @Override
        public void write(Buffer address, Buffer data) {
            written.add(new Buffer(address));
            super.write(address, data);
        }
    }

    final CPU template;
    final LoggedMemory mem = new LoggedMemory();
    final I8085 ref = new I8085();
    final Random rnd;
    CPU cpu;
    int failures, instructions, microSteps;

    Diff8085Test(long seed) {
        template = MachineLoader.load(MACHINE);
        rnd = new Random(seed);
        for (int a = 0; a < 0x10000; a++) poke(a, rnd.nextInt(256));
        for (int p = 0; p < 0x100; p++) {
            int v = rnd.nextInt(256);
            ref.port[p] = v;
            mem.write(buf(p), buf(v));
        }
    }

    void poke(int addr, int v) {
        ref.mem[addr] = v;
        mem.write(buf(addr >> 8, addr & 0xFF), buf(v));
    }

    static int u8(Buffer b) { return b.getByte(0) & 0xFF; }

    static int u16(Buffer b) { return ((b.getByte(0) & 0xFF) << 8) | (b.getByte(1) & 0xFF); }

    /** A fresh simulator CPU sharing the memory, with the reference's registers. */
    void syncToSim() {
        cpu = new CPU(mem, template.reg.copy(), template.cu.copy(), template.flags, Endianness.BIG);
        cpu.setInstructionRegister("IR");
        int[] v = {ref.a, ref.f, ref.b, ref.c, ref.d, ref.e, ref.h, ref.l};
        for (int i = 0; i < REGS.length; i++) cpu.reg.write(REGS[i], buf(v[i]));
        cpu.reg.write("SP", buf(ref.sp >> 8, ref.sp & 0xFF));
        cpu.reg.write("PC", buf(ref.pc >> 8, ref.pc & 0xFF));
        cpu.reg.write("IE", buf(ref.ie ? 1 : 0));
        cpu.reg.write("MASK", buf(ref.mask));
        cpu.reg.write("SOD", buf(ref.sod));
    }

    void randomState() {
        ref.a = rnd.nextInt(256);
        ref.f = rnd.nextInt(256);
        ref.b = rnd.nextInt(256);
        ref.c = rnd.nextInt(256);
        ref.d = rnd.nextInt(256);
        ref.e = rnd.nextInt(256);
        ref.h = rnd.nextInt(256);
        ref.l = rnd.nextInt(256);
        ref.sp = rnd.nextInt(0x10000);
        ref.pc = rnd.nextInt(0x10000);
        ref.ie = rnd.nextBoolean();
        ref.mask = rnd.nextInt(8);
        ref.sod = rnd.nextInt(2);
        ref.halted = false;
    }

    /** Outcome of one instruction on one side. */
    record Outcome(String kind, String detail) {}

    Outcome runSim() {
        mem.written.clear();
        try {
            int n = 0;
            do {
                cpu.step();
                n++;
                if (n > 100_000) return new Outcome("RUNAWAY", "no boundary after 100000 micro-ops");
            } while (!cpu.isHalted() && !(cpu.cu.getCurrentOps() == null && cpu.reg.read("IR").getSize() == 0));
            microSteps += n;
            return new Outcome(cpu.isHalted() ? "HALT" : "OK", null);
        } catch (CpuFault f) {
            return new Outcome(f.getKind() == CpuFault.Kind.DECODE ? "BADOP" : "UNSET", f.getMessage());
        }
    }

    Outcome runRef() {
        try {
            ref.step();
            return new Outcome(ref.halted ? "HALT" : "OK", null);
        } catch (I8085.BadOpcode e) {
            return new Outcome("BADOP", e.getMessage());
        } catch (I8085.UnsetRead e) {
            return new Outcome("UNSET", e.getMessage());
        }
    }

    /** Compare after one instruction; returns a description of the differences, or null. */
    String compare(Outcome s, Outcome r) {
        List<String> diffs = new ArrayList<>();
        if (!s.kind().equals(r.kind())) {
            diffs.add("outcome sim " + s.kind() + " (" + s.detail() + ") vs ref " + r.kind() + " (" + r.detail() + ")");
            return String.join("; ", diffs);
        }
        if (!s.kind().equals("OK") && !s.kind().equals("HALT")) return null;   // both faulted the same way
        int[] v = {ref.a, ref.f, ref.b, ref.c, ref.d, ref.e, ref.h, ref.l};
        for (int i = 0; i < REGS.length; i++) {
            int x = u8(cpu.reg.read(REGS[i]));
            if (x != v[i]) diffs.add(String.format("%s sim %02X ref %02X", REGS[i], x, v[i]));
        }
        int sp = u16(cpu.reg.read("SP")), pc = u16(cpu.reg.read("PC"));
        if (sp != ref.sp) diffs.add(String.format("SP sim %04X ref %04X", sp, ref.sp));
        if (pc != ref.pc) diffs.add(String.format("PC sim %04X ref %04X", pc, ref.pc));
        if (u8(cpu.reg.read("IE")) != (ref.ie ? 1 : 0)) diffs.add("IE differs");
        if (u8(cpu.reg.read("MASK")) != ref.mask) diffs.add("MASK sim " + u8(cpu.reg.read("MASK")) + " ref " + ref.mask);
        if (u8(cpu.reg.read("SOD")) != ref.sod) diffs.add("SOD differs");
        Set<Integer> addrs = new LinkedHashSet<>(ref.writes);
        Set<Integer> ports = new LinkedHashSet<>(ref.portWrites);
        for (Buffer a : mem.written) {
            if (a.getSize() == 2) addrs.add(u16(a)); else ports.add(u8(a));
        }
        for (int a : addrs) {
            int x = u8(mem.read(buf(a >> 8, a & 0xFF)));
            if (x != ref.mem[a]) diffs.add(String.format("[%04X] sim %02X ref %02X", a, x, ref.mem[a]));
        }
        for (int p : ports) {
            int x = u8(mem.read(buf(p)));
            if (x != ref.port[p]) diffs.add(String.format("port %02X sim %02X ref %02X", p, x, ref.port[p]));
        }
        return diffs.isEmpty() ? null : String.join("; ", diffs);
    }

    /** Make the simulator's memory equal the reference's for cells either side wrote (after a mismatch). */
    void resyncMemory() {
        for (Buffer a : new ArrayList<>(mem.written)) {
            if (a.getSize() == 2) {
                int x = u16(a);
                mem.write(a, buf(ref.mem[x]));
            } else {
                mem.write(a, buf(ref.port[u8(a)]));
            }
        }
        for (int a : ref.writes) mem.write(buf(a >> 8, a & 0xFF), buf(ref.mem[a]));
        for (int p : ref.portWrites) mem.write(buf(p), buf(ref.port[p]));
    }

    String state() {
        return String.format("A=%02X F=%02X B=%02X C=%02X D=%02X E=%02X H=%02X L=%02X SP=%04X PC=%04X",
                ref.a, ref.f, ref.b, ref.c, ref.d, ref.e, ref.h, ref.l, ref.sp, ref.pc);
    }

    /** One instruction on both sides from the reference's current state; false on a mismatch. */
    boolean one(String label) {
        String before = state();
        int pc = ref.pc;
        String text;
        try {
            text = I8085.disasm(ref.mem[pc], ref.mem[(pc + 1) & 0xFFFF], ref.mem[(pc + 2) & 0xFFFF]);
        } catch (I8085.BadOpcode e) {
            text = String.format("undocumented %02XH", ref.mem[pc]);
        }
        syncToSim();
        Outcome s = runSim();
        Outcome r = runRef();
        instructions++;
        String d = compare(s, r);
        if (d != null) {
            failures++;
            if (failures <= 25) System.out.println("MISMATCH " + label + " " + text + " from " + before + ": " + d);
            resyncMemory();
            return false;
        }
        return true;
    }

    public static void main(String[] args) {
        System.out.println("=== Diff8085Test ===");
        int perOpcode = args.length > 0 ? Integer.parseInt(args[0]) : 200;
        int stream = args.length > 1 ? Integer.parseInt(args[1]) : 30_000;
        long seed = args.length > 2 ? Long.parseLong(args[2]) : 8085;
        Diff8085Test t = new Diff8085Test(seed);

        // The machine's assembler encodes each documented opcode as the reference disassembles it
        Assembler asm = AssemblerLoader.load(MACHINE);
        int asmBad = 0, documented = 0;
        for (int op = 0; op < 256; op++) {
            if (!I8085.documented(op)) continue;
            documented++;
            String text = I8085.disasm(op, 0x12, 0x34);
            byte[] got = asm.assemble(text).listing().get(0).bytes();
            int len = I8085.length(op);
            boolean ok = got.length == len && (got[0] & 0xFF) == op
                    && (len < 2 || (got[1] & 0xFF) == 0x12) && (len < 3 || (got[2] & 0xFF) == 0x34);
            if (!ok) {
                asmBad++;
                if (asmBad < 10) System.out.println("ASM " + text + " -> " + Arrays.toString(got));
            }
        }
        check("assembler encodes all " + documented + " documented opcodes", asmBad == 0 && documented == 246);

        // Every opcode (documented or not) from random states
        int[] perOpFailures = new int[256];
        for (int op = 0; op < 256; op++) {
            for (int i = 0; i < perOpcode; i++) {
                t.randomState();
                t.poke(t.ref.pc, op);
                if (!t.one("opcode " + String.format("%02X", op) + " #" + i)) perOpFailures[op]++;
            }
        }
        List<String> bad = new ArrayList<>();
        for (int op = 0; op < 256; op++) if (perOpFailures[op] > 0) bad.add(String.format("%02X", op));
        check("every opcode matches the reference from " + perOpcode + " random states" + (bad.isEmpty() ? "" : ": " + bad),
                bad.isEmpty());

        // Long random instruction streams over random memory
        int before = t.failures;
        t.randomState();
        for (int i = 0; i < stream; i++) {
            if (t.ref.halted || !I8085.documented(t.ref.mem[t.ref.pc])) t.randomState();
            t.one("stream #" + i);
        }
        check(stream + " instructions of random streams match", t.failures == before);

        // An unset address faults on both sides
        Diff8085Test u = new Diff8085Test(1);
        u.ref.mem[0x4000] = -1;
        u.mem.written.clear();
        CPU probe = MachineLoader.load(MACHINE);
        probe.memory.write(buf(0, 0), buf(0x3A));
        probe.memory.write(buf(0, 1), buf(0x00));
        probe.memory.write(buf(0, 2), buf(0x40));
        check("LDA from an unwritten address is an execution fault", errorOf(() -> {
            for (int i = 0; i < 100; i++) probe.step();
        }).contains("no data at address 4000H"));

        System.out.printf("%d instructions, %d micro-ops (%.1f per instruction)%n",
                t.instructions, t.microSteps, t.microSteps / (double) Math.max(1, t.instructions));
        finish("DIFF8085");
    }
}
