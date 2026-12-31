package sim;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static sim.Check.*;

/**
 * Every program in config/index.json assembles with its machine, runs to a halt, and ends in the state its
 * ";!" lines expect. Expectations, separated by spaces: REG=value (the register as an unsigned number),
 * [addr]=value (a cell in the assembler's address space), [addr]@W=value (a cell in the W-byte space),
 * and "halted". Values use the assembler's number syntax (2AH, 0x2A, 42).
 */
public class ProgramTest {

    static final Path CONFIG = Path.of("config");
    static final int STEP_LIMIT = 2_000_000;
    private static final Pattern ENTRY = Pattern.compile("\"(machine|program)\"\\s*:\\s*\"([^\"]+)\"");
    private static final Pattern MEM = Pattern.compile("\\[([^\\]]+)\\](?:@(\\d+))?=(\\S+)");
    private static final Pattern REG = Pattern.compile("([A-Za-z_][A-Za-z0-9_]*)=(\\S+)");

    record Program(String machine, String file) {}

    static List<Program> programs() throws IOException {
        String index = Files.readString(CONFIG.resolve("index.json"));
        List<Program> out = new ArrayList<>();
        String machine = null;
        Matcher m = ENTRY.matcher(index);
        while (m.find()) {
            if (m.group(1).equals("machine")) machine = m.group(2);
            else out.add(new Program(machine, m.group(2)));
        }
        return out;
    }

    static long num(String text) {
        Long v = Assembler.parseNumber(text);
        if (v == null) throw new IllegalArgumentException("bad number in expectation: " + text);
        return v;
    }

    static long unsigned(Buffer b) {
        long v = 0;
        for (int i = 0; i < b.getSize(); i++) v = (v << 8) | (b.getByte(i) & 0xFF);   // BIG machines
        return v;
    }

    /** Check one program; returns problems, empty if all expectations hold. */
    static List<String> run(Program p) throws IOException {
        List<String> problems = new ArrayList<>();
        String machineText = Files.readString(CONFIG.resolve(p.machine()));
        String source = Files.readString(CONFIG.resolve(p.file()));
        WebSession s = new WebSession();
        String load = s.load(machineText);
        if (!load.contains("\"ok\":true")) return List.of("machine does not load: " + load);
        String asm = s.assemble(source);
        if (!asm.contains("\"ok\":true")) return List.of("does not assemble: " + asm);
        int ran = s.step(STEP_LIMIT);
        CPU cpu = s.cpu();
        if (s.state().contains("\"fault\":{")) {
            problems.add("faulted: " + s.state().replaceAll(".*\"fault\":(\\{[^}]*\\}).*", "$1"));
        }
        int space = AssemblerLoader.loadText(machineText).space;
        int lines = 0;
        for (String line : source.split("\n")) {
            if (!line.startsWith(";!")) continue;
            lines++;
            for (String item : line.substring(2).trim().split("\\s+")) {
                if (item.equals("halted")) {
                    if (!cpu.isHalted()) problems.add("not halted after " + ran + " micro-ops");
                    continue;
                }
                Matcher mm = MEM.matcher(item);
                Matcher rm = REG.matcher(item);
                if (mm.matches()) {
                    int width = mm.group(2) != null ? Integer.parseInt(mm.group(2)) : space;
                    Buffer addr = WebSession.address(width, num(mm.group(1)), cpu.getEndianness());
                    long want = num(mm.group(3));
                    if (!cpu.memory.contains(addr)) {
                        problems.add(item + ": nothing at that address");
                    } else if (unsigned(cpu.memory.read(addr)) != want) {
                        problems.add(item + ": got " + Long.toHexString(unsigned(cpu.memory.read(addr))).toUpperCase() + "H");
                    }
                } else if (rm.matches()) {
                    long got = unsigned(cpu.reg.read(rm.group(1)));
                    if (got != num(rm.group(2))) problems.add(item + ": got " + Long.toHexString(got).toUpperCase() + "H");
                } else {
                    problems.add("bad expectation '" + item + "'");
                }
            }
        }
        if (lines == 0) problems.add("no ;! expectations");
        return problems;
    }

    public static void main(String[] args) throws IOException {
        System.out.println("=== ProgramTest ===");
        List<Program> all = programs();
        check("the catalog lists programs", !all.isEmpty());
        for (Program p : all) {
            List<String> problems = run(p);
            check(p.file() + (problems.isEmpty() ? "" : ": " + String.join("; ", problems)), problems.isEmpty());
        }
        finish("PROGRAM");
    }
}
