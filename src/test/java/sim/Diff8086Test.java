package sim;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.IntPredicate;

import sim.ref.I8086;

import static sim.Check.*;
import static sim.ref.I8086.*;

/**
 * config/8086/machine.yaml against the independent reference (sim.ref.I8086), per docs/cpu/8086-contract.md
 * section 6: every opcode (all 256 ModR/M bytes of each ModR/M opcode, so every group form) and every prefix from
 * random states, then long random instruction streams. Compared after each instruction: the programmer registers
 * (FLAGS without the flags the reference calls undefined), halting, faulting at undocumented forms, every memory
 * cell and port either side wrote, and the cpu.pc register (= CS * 16 + IP at a boundary). Also the assembler round
 * trip of section 5: disassemble -> assemble with the machine's assembler -> disassemble gives the same text.
 *
 * Before that, the harness checks itself on a small fixture machine (src/test/resources/Diff8086Test/mini.yaml)
 * and on broken copies of it, which must be caught. Without config/8086/machine.yaml the comparison is SKIPPED.
 *
 * Args: [vectors per opcode] [stream length] [seed]; ModR/M opcodes get at least 256 vectors.
 * Gradle: ./gradlew runDiff8086Test -PdiffArgs="64 20000 8086"
 */
public class Diff8086Test {

    /** The machine under test; -Ddiff8086.machine=path checks another file (e.g. a candidate). */
    static final String MACHINE = System.getProperty("diff8086.machine", "config/8086/machine.yaml");
    static final String FIXTURE = "src/test/resources/Diff8086Test/mini.yaml";
    static final String[] REGS = {"AX", "BX", "CX", "DX", "SP", "BP", "SI", "DI", "CS", "DS", "SS", "ES", "IP", "FLAGS"};
    /** Micro-ops allowed for one instruction (REP gets CX below 16; shifts by CL up to 255). */
    static final int MICRO_CAP = 2_000_000;

    // ------------------------------------------------------------------ background memory (both sides)

    static int mix(int x) {
        x *= 0x9E3779B1;
        x ^= x >>> 15;
        x *= 0x85EBCA77;
        x ^= x >>> 13;
        return x;
    }

    /** The value of a memory byte nobody wrote: a fixed function of the physical address. */
    static int memBackground(int addr) {
        return mix(addr ^ 0x5A5A5) & 0xFF;
    }

    static int portBackground(int p) {
        return mix(p ^ 0x7E000000) >>> 24;
    }

    static Buffer addr3(int a) {
        return buf((a >> 16) & 0x0F, (a >> 8) & 0xFF, a & 0xFF);
    }

    static Buffer addr2(int p) {
        return buf((p >> 8) & 0xFF, p & 0xFF);
    }

    static int u16(Buffer b) {
        return ((b.getByte(0) & 0xFF) << 8) | (b.getByte(1) & 0xFF);
    }

    static int unsigned(Buffer b) {
        int v = 0;
        for (int i = 0; i < b.getSize(); i++) v = (v << 8) | (b.getByte(i) & 0xFF);
        return v;
    }

    /** Memory that logs writes and reads unwritten cells as the background (3-byte memory, 2-byte ports). */
    static final class LoggedMemory extends Memory {
        final Set<Buffer> written = new LinkedHashSet<>();

        @Override
        public void write(Buffer address, Buffer data) {
            written.add(new Buffer(address));
            super.write(address, data);
        }

        @Override
        public Buffer read(Buffer address) {
            if (address != null && !contains(address)) {
                if (address.getSize() == 3) return buf(memBackground(unsigned(address)));
                if (address.getSize() == 2) return buf(portBackground(unsigned(address)));
            }
            return super.read(address);
        }
    }

    // ------------------------------------------------------------------ state

    final CPU template;
    final String irName;
    final String pcName;            // cpu.pc, or null
    final IntPredicate allowed;     // opcodes (first byte after prefixes) the random instructions may use
    final LoggedMemory mem = new LoggedMemory();
    final I8086 ref = new I8086();
    final Random rnd;
    final boolean quiet;
    CPU cpu;
    int failures, printed, instructions, microSteps, maxMicro, skipped, pcMismatches;
    String firstMismatch;
    final Map<String, Integer> failing = new TreeMap<>();

    Diff8086Test(String yamlText, IntPredicate allowed, long seed, boolean quiet) {
        template = MachineLoader.loadText(yamlText);
        irName = template.getInstructionRegister();
        pcName = pcRegisterOf(yamlText);
        this.allowed = allowed;
        this.quiet = quiet;
        rnd = new Random(seed);
        ref.memBackground = Diff8086Test::memBackground;
        ref.portBackground = Diff8086Test::portBackground;
    }

    static String pcRegisterOf(String yamlText) {
        if (YamlUtil.parseText(yamlText) instanceof Map<?, ?> top && top.get("cpu") instanceof Map<?, ?> c
                && c.get("pc") instanceof String s) {
            return s;
        }
        return null;
    }

    /** Write a byte at a physical address on both sides. */
    void poke(int addr, int v) {
        addr &= 0xFFFFF;
        ref.mem[addr] = v & 0xFF;
        mem.write(addr3(addr), buf(v & 0xFF));
    }

    /** Put instruction bytes at CS:IP (wrapping in the segment). */
    void place(int[] bytes) {
        for (int i = 0; i < bytes.length; i++) poke(phys(ref.cs, ref.ip + i), bytes[i]);
    }

    /** The next n bytes at CS:IP as the reference sees them. */
    int[] code(int n) {
        int[] b = new int[n];
        for (int i = 0; i < n; i++) b[i] = ref.peek(phys(ref.cs, ref.ip + i));
        return b;
    }

    int[] refRegs() {
        I8086 r = ref;
        return new int[]{r.ax, r.bx, r.cx, r.dx, r.sp, r.bp, r.si, r.di, r.cs, r.ds, r.ss, r.es, r.ip, r.flags};
    }

    void randomState() {
        ref.ax = rnd.nextInt(0x10000);
        ref.bx = rnd.nextInt(0x10000);
        ref.cx = rnd.nextInt(0x10000);
        ref.dx = rnd.nextInt(0x10000);
        ref.sp = rnd.nextInt(0x10000);
        ref.bp = rnd.nextInt(0x10000);
        ref.si = rnd.nextInt(0x10000);
        ref.di = rnd.nextInt(0x10000);
        ref.cs = rnd.nextInt(0x10000);
        ref.ds = rnd.nextInt(0x10000);
        ref.ss = rnd.nextInt(0x10000);
        ref.es = rnd.nextInt(0x10000);
        ref.ip = rnd.nextInt(0x10000);
        ref.flags = (rnd.nextInt(0x10000) & WRITABLE) | FIXED;
        ref.halted = false;
    }

    /** A REP string instruction gets a small CX, so a vector stays short. */
    void shortenRep() {
        int[] b = code(8);
        boolean rep = false;
        int k = 0;
        while (k < b.length - 1 && isPrefix(b[k])) {
            if (b[k] == 0xF2 || b[k] == 0xF3) rep = true;
            k++;
        }
        if (rep && isString(b[k])) ref.cx = rnd.nextInt(16);
    }

    /** A fresh simulator CPU over the shared memory, with the reference's programmer registers. */
    void syncToSim() {
        cpu = new CPU(mem, template.reg.copy(), template.cu.copy(), template.flags, Endianness.BIG);
        cpu.setInstructionRegister(irName);
        int[] v = refRegs();
        for (int i = 0; i < REGS.length; i++) cpu.reg.write(REGS[i], buf(v[i] >> 8, v[i] & 0xFF));
    }

    /** Outcome of one instruction on one side. */
    record Outcome(String kind, String detail) {}

    Outcome runSim() {
        mem.written.clear();
        int n = 0;
        try {
            do {
                cpu.step();
                n++;
                if (n > MICRO_CAP) return new Outcome("RUNAWAY", "no boundary after " + MICRO_CAP + " micro-ops");
            } while (!cpu.isHalted() && !(cpu.cu.getCurrentOps() == null && cpu.reg.read(irName).getSize() == 0));
            return new Outcome(cpu.isHalted() ? "HALT" : "OK", null);
        } catch (CpuFault f) {
            return new Outcome(f.getKind() == CpuFault.Kind.DECODE ? "BADOP" : "FAULT", f.getMessage());
        } finally {
            microSteps += n;
            maxMicro = Math.max(maxMicro, n);
        }
    }

    Outcome runRef() {
        try {
            ref.step();
            return new Outcome(ref.halted ? "HALT" : "OK", null);
        } catch (I8086.BadOpcode e) {
            return new Outcome("BADOP", e.getMessage());
        }
    }

    /** Differences after one instruction, or null. */
    String compare(Outcome s, Outcome r) {
        if (!s.kind().equals(r.kind())) {
            return "outcome sim " + s.kind() + (s.detail() == null ? "" : " (" + s.detail() + ")")
                    + " vs ref " + r.kind() + (r.detail() == null ? "" : " (" + r.detail() + ")");
        }
        if (s.kind().equals("BADOP")) return null;          // both fault at an undocumented form
        List<String> diffs = new ArrayList<>();
        int[] v = refRegs();
        for (int i = 0; i < REGS.length; i++) {
            int x = u16(cpu.reg.read(REGS[i]));
            int mask = REGS[i].equals("FLAGS") ? ~ref.undefined & 0xFFFF : 0xFFFF;
            if ((x & mask) != (v[i] & mask)) {
                diffs.add(String.format("%s sim %04X ref %04X", REGS[i], x, v[i])
                        + (mask != 0xFFFF ? String.format(" (undefined %04X)", ref.undefined) : ""));
            }
        }
        Set<Integer> addrs = new LinkedHashSet<>(ref.writes);
        Set<Integer> ports = new LinkedHashSet<>(ref.portWrites);
        for (Buffer a : mem.written) {
            if (a.getSize() == 3) addrs.add(unsigned(a));
            else if (a.getSize() == 2) ports.add(unsigned(a));
            else diffs.add("write to a " + a.getSize() + "-byte address " + a.toHexString());
        }
        for (int a : addrs) {
            int x = mem.read(addr3(a)).getByte(0) & 0xFF, y = ref.peek(a);
            int mask = ~ref.undefinedBits.getOrDefault(a, 0) & 0xFF;
            if ((x & mask) != (y & mask)) diffs.add(String.format("[%05X] sim %02X ref %02X", a, x, y));
        }
        for (int p : ports) {
            int x = mem.read(addr2(p)).getByte(0) & 0xFF, y = ref.peekPort(p);
            if (x != y) diffs.add(String.format("port %04X sim %02X ref %02X", p, x, y));
        }
        return diffs.isEmpty() ? null : String.join("; ", diffs);
    }

    /** After every instruction: memory either side wrote takes the reference's value. */
    void resyncMemory() {
        Set<Buffer> touched = new LinkedHashSet<>(mem.written);
        for (int a : ref.writes) touched.add(addr3(a));
        for (int p : ref.portWrites) touched.add(addr2(p));
        for (Buffer a : touched) {
            int x = unsigned(a);
            mem.write(a, buf(a.getSize() == 3 ? ref.peek(x) : ref.peekPort(x)));
        }
        mem.written.clear();
    }

    String state() {
        return String.format("AX=%04X BX=%04X CX=%04X DX=%04X SP=%04X BP=%04X SI=%04X DI=%04X "
                        + "CS=%04X DS=%04X SS=%04X ES=%04X IP=%04X FLAGS=%04X",
                ref.ax, ref.bx, ref.cx, ref.dx, ref.sp, ref.bp, ref.si, ref.di,
                ref.cs, ref.ds, ref.ss, ref.es, ref.ip, ref.flags);
    }

    static String hex(int[] b, int n) {
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < Math.min(n, b.length); i++) s.append(i == 0 ? "" : " ").append(String.format("%02X", b[i]));
        return s.toString();
    }

    /** "8B", "F7/6", "F3 A4": the opcode (and group form) after the prefixes, for the summary. */
    static String key(int[] b) {
        StringBuilder s = new StringBuilder();
        int k = 0;
        while (k < b.length - 1 && isPrefix(b[k])) s.append(String.format("%02X ", b[k++]));
        s.append(String.format("%02X", b[k]));
        if (isGroup(b[k]) && k + 1 < b.length) s.append('/').append((b[k + 1] >> 3) & 7);
        return s.toString();
    }

    /** One instruction on both sides from the reference's current state; false on a mismatch. */
    boolean one(String label) {
        String before = state();
        int[] b = code(16);
        String text;
        int len;
        try {
            I8086.Decoded dd = I8086.decode(b, ref.ip);
            text = dd.text();
            len = dd.length();
        } catch (I8086.BadOpcode e) {
            text = "undocumented";
            len = 4;
        }
        String k = key(b);
        syncToSim();
        Outcome s = runSim();
        Outcome r = runRef();
        instructions++;
        if (ref.unspecified) {                     // REP before a non-string instruction: not in the contract
            skipped++;
            resyncMemory();
            return true;
        }
        String d = compare(s, r);
        if (d == null && pcName != null && (s.kind().equals("OK"))) {
            int pc = unsigned(cpu.reg.read(pcName)), want = phys(ref.cs, ref.ip);
            if (pc != want) {
                pcMismatches++;
                if (pcMismatches <= 5 && !quiet) {
                    System.out.printf("PC MISMATCH after %s: %s = %05X, CS*16+IP = %05X%n", text, pcName, pc, want);
                }
            }
        }
        resyncMemory();
        if (d == null) return true;
        failures++;
        boolean firstOfItsKind = !failing.containsKey(k);
        failing.merge(k, 1, Integer::sum);
        String line = "MISMATCH " + label + " " + text + " [" + hex(b, len) + "] from " + before + ": " + d;
        if (firstMismatch == null) firstMismatch = line;
        if (firstOfItsKind && printed < 25 && !quiet) {       // the first mismatch of each opcode / group form
            printed++;
            System.out.println(line);
        }
        return false;
    }

    // ------------------------------------------------------------------ instruction generators

    int[] randomBytes(int n) {
        int[] b = new int[n];
        for (int i = 0; i < n; i++) b[i] = rnd.nextInt(256);
        return b;
    }

    /** A random documented instruction (no prefix) whose opcode passes the filter. */
    int[] randomInstruction(IntPredicate opOk) {
        for (int tries = 0; ; tries++) {
            if (tries > 100_000) throw new IllegalStateException("no allowed instruction");
            int op = rnd.nextInt(256);
            if (!documentedOpcode(op) || isPrefix(op) || !allowed.test(op) || !opOk.test(op)) continue;
            int[] b = randomBytes(8);
            b[0] = op;
            if (op == 0xD4 || op == 0xD5) b[1] = rnd.nextInt(4) == 0 ? rnd.nextInt(256) : 0x0A;
            try {
                I8086.decode(b, 0);
                return b;
            } catch (I8086.BadOpcode e) {
                // undocumented ModR/M form: try again
            }
        }
    }

    static int[] concat(int[] a, int[] b) {
        int[] c = new int[a.length + b.length];
        System.arraycopy(a, 0, c, 0, a.length);
        System.arraycopy(b, 0, c, a.length, b.length);
        return c;
    }

    /** True if the instruction has a memory operand a segment override applies to. */
    static boolean usesDataSegment(int[] b) {
        int op = b[0];
        if (isString(op) || op == 0xD7 || (op >= 0xA0 && op <= 0xA3)) return true;
        return hasModrm(op) && (b[1] >> 6) != 3 && op != 0x8D && !(op >= 0xD8 && op <= 0xDF);
    }

    /** Bytes for vector i of opcode op. */
    int[] vector(int op, int i) {
        if (op == 0x26 || op == 0x2E || op == 0x36 || op == 0x3E) {
            int[] inner;
            do {
                inner = randomInstruction(x -> true);
            } while (!usesDataSegment(inner));
            return concat(new int[]{op}, inner);
        }
        if (op == 0xF2 || op == 0xF3) {
            int[] inner = randomInstruction(I8086::isString);
            if (rnd.nextInt(3) == 0) inner = concat(new int[]{0x26 + 8 * rnd.nextInt(4)}, inner);
            return concat(new int[]{op}, inner);
        }
        if (op == 0xF0) return concat(new int[]{op}, randomInstruction(x -> true));
        int[] b = randomBytes(8);
        b[0] = op;
        if (hasModrm(op)) b[1] = i & 0xFF;
        if (op == 0xD4 || op == 0xD5) b[1] = switch (i % 4) { case 0 -> 0x0A; case 1 -> 0; default -> rnd.nextInt(256); };
        return b;
    }

    void opcodeVectors(int op, int n) {
        for (int i = 0; i < n; i++) {
            randomState();
            place(vector(op, i));
            shortenRep();
            one(String.format("opcode %02X #%d", op, i));
        }
    }

    /** Can the stream run the instruction at CS:IP? */
    boolean runnable() {
        if (ref.halted) return false;
        int[] b = code(16);
        try {
            I8086.decode(b, ref.ip);
        } catch (I8086.BadOpcode e) {
            return false;
        }
        int k = 0, rep = 0;
        while (isPrefix(b[k])) {
            if (b[k] == 0xF2 || b[k] == 0xF3) rep = b[k];
            k++;
        }
        return allowed.test(b[k]) && (rep == 0 || isString(b[k]));
    }

    /** Random instruction streams: run on from each state until an instruction can't be run, then reseed. */
    void stream(int n) {
        randomState();
        for (int i = 0; i < n; i++) {
            if (!runnable()) {
                randomState();
                place(randomInstruction(x -> true));
            }
            shortenRep();
            one("stream #" + i);
        }
    }

    // ------------------------------------------------------------------ assembler round trip (contract section 5)

    static boolean relativeJump(int op) {
        return (op >= 0x70 && op <= 0x7F) || (op >= 0xE0 && op <= 0xE3) || op == 0xE8 || op == 0xE9 || op == 0xEB;
    }

    /** Every documented form, with random operand bytes; forms that have no unique text are left out. */
    List<int[]> roundTripForms() {
        List<int[]> out = new ArrayList<>();
        for (int op = 0; op < 256; op++) {
            if (!documentedOpcode(op) || isPrefix(op) || !allowed.test(op)) continue;
            if (op >= 0xD8 && op <= 0xDF) continue;          // ESC: no syntax required
            if (hasModrm(op)) {
                for (int m = 0; m < 256; m++) {
                    if (op == 0x87 && m == 0xC0) continue;   // XCHG AX, AX may assemble as NOP
                    int[] b = randomBytes(8);
                    b[0] = op;
                    b[1] = m;
                    if (decodes(b)) out.add(b);
                }
            } else {
                for (int k = 0; k < 4; k++) {
                    int[] b = randomBytes(8);
                    b[0] = op;
                    if (op == 0xD4 || op == 0xD5) b[1] = 0x0A;
                    out.add(b);
                }
            }
        }
        if (allowed.test(0x26)) {
            // Segment overrides on memory operands (not the redundant DS: / SS: ones)
            for (int k = 0; k < 600; k++) {
                int[] inner = randomInstruction(x -> !isString(x) && x != 0xD7 && !(x >= 0xD8 && x <= 0xDF));
                if (!usesDataSegment(inner) || (inner[0] == 0x87 && inner[1] == 0xC0)) continue;
                int seg = rnd.nextInt(4);
                boolean bpBased = inner[0] < 0xA0 || inner[0] > 0xA3 ? bpBased(inner[1]) : false;
                if ((seg == 3 && !bpBased) || (seg == 2 && bpBased)) continue;
                out.add(concat(new int[]{0x26 + 8 * seg}, inner));
            }
        }
        if (allowed.test(0xF3)) {
            for (int op : new int[]{0xA4, 0xA5, 0xAA, 0xAB, 0xAC, 0xAD, 0xA6, 0xA7, 0xAE, 0xAF}) {
                out.add(new int[]{0xF3, op});
                if (op == 0xA6 || op == 0xA7 || op == 0xAE || op == 0xAF) out.add(new int[]{0xF2, op});
            }
        }
        if (allowed.test(0xF0)) {
            for (int[] b : new int[][]{{0x86, 0x07}, {0x87, 0x4F, 0x02}, {0x01, 0x07}, {0xFF, 0x07}, {0xFE, 0x0F}}) {
                out.add(concat(new int[]{0xF0}, b));
            }
        }
        return out;
    }

    static boolean bpBased(int modrm) {
        int mod = modrm >> 6, rm = modrm & 7;
        return mod != 3 && (rm == 2 || rm == 3 || (rm == 6 && mod != 0));
    }

    static boolean decodes(int[] b) {
        try {
            I8086.decode(b, 0);
            return true;
        } catch (I8086.BadOpcode e) {
            return false;
        }
    }

    /** Round-trip every form; returns the number of failures (the first 25 printed). */
    int roundTrip(Assembler asm, List<int[]> forms) {
        int bad = 0, shown = 0;
        Map<String, Integer> byMnemonic = new TreeMap<>();
        for (int[] b : forms) {
            int ip = 0;
            String text = null;
            for (int tries = 0; tries < 1000; tries++) {
                ip = 0x0100 + rnd.nextInt(0xEE00);
                I8086.Decoded d = I8086.decode(b, ip);
                int k = 0;
                while (isPrefix(b[k])) k++;
                if (relativeJump(b[k])) {
                    int rel = d.length() - k == 2 ? (byte) b[k + 1] : (short) (b[k + 1] | (b[k + 2] << 8));
                    int target = ip + d.length() + rel;
                    if (target < 0 || target > 0xFFFF) continue;     // keep jumps from wrapping around 64K
                }
                text = d.text();
                break;
            }
            if (text == null) continue;
            String problem;
            String back = null;
            try {
                byte[] got = assembledBytes(asm, "ORG " + h16(ip) + "\n" + text + "\n");
                int[] g = new int[got.length + 8];
                for (int i = 0; i < got.length; i++) g[i] = got[i] & 0xFF;
                I8086.Decoded d2 = I8086.decode(g, ip);
                back = d2.text();
                if (d2.length() != got.length) {
                    problem = "assembled " + got.length + " bytes but they decode as " + d2.length() + " ("
                            + hex(g, got.length) + ")";
                } else if (!back.equals(text)) {
                    problem = "assembled " + hex(g, got.length) + " which reads back as '" + back + "'";
                } else {
                    problem = null;
                }
            } catch (RuntimeException e) {
                problem = "assembler: " + e.getMessage();
            }
            if (problem != null) {
                bad++;
                String m = text.split(" ")[0];
                if (m.equals("REP") || m.equals("REPE") || m.equals("REPNE") || m.equals("LOCK")) m = text.split(" ")[1] + " (" + m + ")";
                boolean firstOfItsKind = !byMnemonic.containsKey(m);
                byMnemonic.merge(m, 1, Integer::sum);
                if (firstOfItsKind && shown++ < 25 && !quiet) {
                    System.out.printf("ROUND TRIP at %s: '%s' [%s]: %s%n", h16(ip), text, hex(b, I8086.length(b)), problem);
                }
            }
        }
        if (bad > 0 && !quiet) System.out.println("round-trip failures by mnemonic: " + byMnemonic);
        return bad;
    }

    static byte[] assembledBytes(Assembler asm, String source) {
        Assembler.Program p = asm.assemble(source);
        List<Byte> out = new ArrayList<>();
        for (Assembler.Listing l : p.listing()) {
            if (l.line() == 2) for (byte x : l.bytes()) out.add(x);
        }
        byte[] b = new byte[out.size()];
        for (int i = 0; i < b.length; i++) b[i] = out.get(i);
        if (b.length == 0) throw new RuntimeException("no bytes for the instruction line");
        return b;
    }

    // ------------------------------------------------------------------ harness self-check on the fixture

    static final int[] FIXTURE_OPS = {0x90, 0xF4, 0xB0, 0xA0, 0xA2, 0xEC, 0xEE};

    static boolean fixtureOp(int op) {
        for (int x : FIXTURE_OPS) if (x == op) return true;
        return false;
    }

    static Diff8086Test fixtureRun(String text, boolean quiet) {
        Diff8086Test t = new Diff8086Test(text, Diff8086Test::fixtureOp, 1, quiet);
        for (int op : FIXTURE_OPS) t.opcodeVectors(op, 40);
        for (int op : new int[]{0x0F, 0x63, 0xC1, 0xF1}) t.opcodeVectors(op, 5);    // both sides fault
        t.stream(400);
        return t;
    }

    static void selfCheck() throws IOException {
        String text = Files.readString(Path.of(FIXTURE));
        Diff8086Test t = fixtureRun(text, false);
        t.checkStartState("harness (fixture): ");
        check("harness: the fixture machine matches the reference on its opcodes (" + t.instructions
                + " instructions, " + t.failures + " mismatches)", t.failures == 0 && t.instructions > 300);
        check("harness: the fixture's cpu.pc is CS*16+IP at every boundary", t.pcMismatches == 0 && t.pcName != null);
        Assembler asm = AssemblerLoader.loadText(text);
        List<int[]> forms = t.roundTripForms();
        check("harness: the fixture assembler round-trips its " + forms.size() + " forms",
                forms.size() > 20 && t.roundTrip(asm, forms) == 0);

        // Broken copies must be caught, each by the comparison it exercises
        String[][] broken = {
                {"MARK-B0", "dstAt: 1}   # MARK-B0", "dstAt: 0}   # MARK-B0", "AX sim"},
                {"MARK-A2", "srcAt: 1, bytes: 1}   # MARK-A2", "srcAt: 0, bytes: 1}   # MARK-A2", "] sim"},
                {"MARK-EE", "srcAt: 1, bytes: 1}   # MARK-EE", "srcAt: 0, bytes: 1}   # MARK-EE", "port "},
                {"missing B0", "  0xB0:", "  0xB1:", "outcome sim BADOP"},
                {"HLT that doesn't halt", "    - {type: End}", "    - {type: ClearIR, ir: IR}", "outcome sim OK"},
        };
        for (String[] c : broken) {
            if (!text.contains(c[1])) {
                check("harness: broken fixture " + c[0] + " can be made", false);
                continue;
            }
            Diff8086Test b = fixtureRun(text.replace(c[1], c[2]), true);
            boolean caught = b.failures > 0 && b.firstMismatch != null && b.firstMismatch.contains(c[3]);
            check("harness: catches a broken fixture (" + c[0] + "): " + b.failures + " mismatches", caught);
            if (b.firstMismatch != null) System.out.println("     e.g. " + b.firstMismatch);
        }
        // The pc check and the round trip catch their faults too
        String nop = "  0x90:      # NOP\n";
        String stalePc = text.replace(nop, nop + "    - {type: Set, reg: M20, value: [0, 0, 0]}\n");
        Diff8086Test p = fixtureRun(stalePc, true);
        check("harness: catches a wrong cpu.pc", !stalePc.equals(text) && p.pcMismatches > 0 && p.failures == 0);
        Assembler wrongAsm = AssemblerLoader.loadText(text.replace("\"IN AL, DX => 0xEC\"", "\"IN AL, DX => 0xEE\""));
        Diff8086Test q = new Diff8086Test(text, Diff8086Test::fixtureOp, 2, true);
        check("harness: catches a wrong assembler rule", q.roundTrip(wrongAsm, q.roundTripForms()) == 4);
    }

    // ------------------------------------------------------------------ the machine

    /** Contract section 1 (registers, sizes, start values, everything else hidden) and the cpu.pc register. */
    void checkStartState(String label) {
        CPU c = template;
        boolean ok = true;
        for (String r : REGS) {
            if (!c.reg.has(r) || c.reg.getDeclaredSize(r) != 2 || c.reg.isHidden(r)) {
                System.out.println("register " + r + ": missing, not 2 bytes or hidden");
                ok = false;
                continue;
            }
            int want = r.equals("IP") ? 0x0100 : r.equals("FLAGS") ? 0xF002 : 0;
            int got = u16(c.reg.read(r));
            if (got != want) {
                System.out.printf("register %s starts at %04X, contract says %04X%n", r, got, want);
                ok = false;
            }
        }
        check(label + "contract section 1: programmer registers, sizes and start values", ok);
        List<String> visible = new ArrayList<>();
        for (String r : c.reg.getRegisterNames()) {
            if (!c.reg.isHidden(r) && !List.of(REGS).contains(r)) visible.add(r);
        }
        check(label + "contract section 1: every other register is hidden" + (visible.isEmpty() ? "" : " " + visible),
                visible.isEmpty());
        check(label + "contract section 3: cpu.pc names a 3-byte register", pcName != null && c.reg.has(pcName)
                && c.reg.getDeclaredSize(pcName) == 3);
    }

    public static void main(String[] args) throws IOException {
        System.out.println("=== Diff8086Test ===");
        selfCheck();

        if (!Files.exists(Path.of(MACHINE))) {
            System.out.println("SKIPPED Diff8086Test: " + MACHINE + " not found (the 8086 machine isn't merged yet);"
                    + " only the harness self-check ran");
            finish("DIFF8086");
            return;
        }
        int perOpcode = args.length > 0 ? Integer.parseInt(args[0]) : 64;
        int streamLength = args.length > 1 ? Integer.parseInt(args[1]) : 20_000;
        long seed = args.length > 2 ? Long.parseLong(args[2]) : 8086;
        String text = Files.readString(Path.of(MACHINE));
        Diff8086Test t = new Diff8086Test(text, op -> true, seed, false);
        t.checkStartState("");

        // Assembler round trip (contract section 5)
        Assembler asm = AssemblerLoader.load(MACHINE);
        List<int[]> forms = t.roundTripForms();
        int rtBad = t.roundTrip(asm, forms);
        check("assembler round trip of " + forms.size() + " documented forms" + (rtBad == 0 ? "" : ": " + rtBad + " failed"),
                rtBad == 0);

        // Every opcode and prefix from random states; ModR/M opcodes see all 256 ModR/M bytes
        for (int op = 0; op < 256; op++) {
            t.opcodeVectors(op, hasModrm(op) ? Math.max(perOpcode, 256) : perOpcode);
        }
        int vectorFailures = t.failures;
        if (!t.failing.isEmpty()) System.out.println("failing vectors by opcode/form: " + t.failing);
        check("every opcode, group form and prefix matches the reference (" + t.instructions + " vectors, "
                + vectorFailures + " mismatches in " + t.failing.size() + " opcodes/forms)", vectorFailures == 0);

        // Long random instruction streams
        t.failing.clear();
        int before = t.failures, beforeN = t.instructions;
        t.stream(streamLength);
        if (!t.failing.isEmpty()) System.out.println("failing stream instructions by opcode/form: " + t.failing);
        check(streamLength + " instructions of random streams match (" + (t.failures - before) + " mismatches)",
                t.failures == before);
        check("cpu.pc equals CS*16+IP at every boundary (" + t.pcMismatches + " times not)", t.pcMismatches == 0);

        System.out.printf("%d instructions (%d in streams), %d skipped (REP before a non-string instruction), "
                        + "%d micro-ops (%.1f per instruction, at most %d)%n",
                t.instructions, t.instructions - beforeN, t.skipped, t.microSteps,
                t.microSteps / (double) Math.max(1, t.instructions), t.maxMicro);
        finish("DIFF8086");
    }
}
