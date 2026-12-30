package sim;

import java.math.BigInteger;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The web UI's simulator session: one loaded machine, stepping, undo and reset, with every
 * answer as JSON text so the JS side needs no Java objects. Plain Java (tested on the JVM);
 * WebMain in the web project exports it to JavaScript.
 *
 * Single-threaded like the CPU: the page calls step() from a button or timer, never CPU.run().
 */
public class WebSession {

    /** Undo snapshots kept; older ones are dropped. */
    static final int HISTORY_LIMIT = 10_000;

    // SnakeYAML marks read "line N, column M"; the last one is where the problem is
    private static final Pattern LINE = Pattern.compile("line (\\d+), column \\d+");

    /** A CPU and the fault that halted it (null if none). */
    private record Snapshot(CPU cpu, String faultKind, String faultMessage, Buffer instrAt) {}

    private CPU cpu;
    private CPU initial;          // as loaded plus the assembled program, for reset()
    private CPU base;             // as loaded, without a program
    private Assembler assembler;  // from the 'assembler' section, or null
    private String name, description;
    private String pcReg;                       // cpu.pc, or null
    private Map<Integer, String> spaces;        // cpu.spaces, or null
    private String faultKind, faultMessage;
    private Buffer instrAt;       // cpu.pc at the start of the instruction in progress (or last run)
    private final Deque<Snapshot> history = new ArrayDeque<>();

    /**
     * Load a machine document. On success it replaces the current machine and clears history:
     * {"ok":true}. On failure the current machine stays: {"ok":false,"error":"...","line":N|null}.
     */
    public String load(String yamlText) {
        CPU loaded;
        try {
            loaded = MachineLoader.loadText(yamlText);
        } catch (RuntimeException e) {
            String msg = e.getMessage() != null ? e.getMessage() : e.toString();
            Json j = new Json().beginObject().key("ok").bool(false).key("error").str(msg).key("line");
            Integer line = errorLine(msg);
            if (line != null) j.num(line); else j.nul();
            return j.endObject().toString();
        }
        Map<?, ?> top = (Map<?, ?>) YamlUtil.parseText(yamlText);
        name = top.get("name") instanceof String s ? s : null;
        description = top.get("description") instanceof String s ? s : null;
        pcReg = null;
        spaces = null;
        if (top.get("cpu") instanceof Map<?, ?> c) {
            pcReg = c.get("pc") instanceof String p ? p : null;
            if (c.containsKey("spaces")) spaces = MachineLoader.parseSpaces(c.get("spaces"));
        }
        assembler = top.containsKey("assembler") ? AssemblerLoader.loadText(yamlText) : null;
        base = loaded;
        initial = loaded;
        cpu = loaded.copy();
        faultKind = faultMessage = null;
        instrAt = null;
        history.clear();
        return new Json().beginObject().key("ok").bool(true).endObject().toString();
    }

    /** 1-based YAML line of a syntax error, or null if the message has none. */
    static Integer errorLine(String message) {
        Matcher m = LINE.matcher(message);
        Integer line = null;
        while (m.find()) line = Integer.parseInt(m.group(1));
        return line;
    }

    /**
     * Assemble a program with the machine's assembler and put it in a fresh copy of the machine as loaded
     * (memory from the machine file stays unless the program overwrites it). Clears history.
     * {"ok":true,"listing":[{"line":N,"space":W,"address":A,"bytes":[...]}, ...]} or
     * {"ok":false,"error":"...","line":N|null,"column":N|null}; on failure the current machine stays.
     */
    public String assemble(String source) {
        if (base == null) return error("Load a machine first", null, null);
        if (assembler == null) return error("This machine has no 'assembler' section", null, null);
        Assembler.Program program;
        try {
            program = assembler.assemble(source);
        } catch (Assembler.AsmError e) {
            return error(e.getMessage(), e.line() > 0 ? e.line() : null, e.line() > 0 ? e.column() : null);
        } catch (RuntimeException e) {
            return error(e.getMessage() != null ? e.getMessage() : e.toString(), null, null);
        }
        CPU next = base.copy();
        for (Assembler.Cell c : program.cells()) {
            if (spaces != null && !spaces.containsKey(c.space())) {
                return error("the program writes a " + c.space() + "-byte address, but cpu.spaces declares widths "
                        + spaces.keySet(), null, null);
            }
            next.memory.write(address(c.space(), c.address(), next.getEndianness()), new Buffer(c.bytes()));
        }
        initial = next;
        cpu = next.copy();
        faultKind = faultMessage = null;
        instrAt = null;
        history.clear();
        Json j = new Json().beginObject().key("ok").bool(true).key("listing").beginArray();
        for (Assembler.Listing l : program.listing()) {
            j.beginObject().key("line").num(l.line()).key("space").num(l.space()).key("address").num(l.address())
                    .key("bytes").bytes(new Buffer(l.bytes())).endObject();
        }
        return j.endArray().endObject().toString();
    }

    private static String error(String message, Integer line, Integer column) {
        Json j = new Json().beginObject().key("ok").bool(false).key("error").str(message).key("line");
        if (line != null) j.num(line); else j.nul();
        j.key("column");
        if (column != null) j.num(column); else j.nul();
        return j.endObject().toString();
    }

    /** A number as an address of the given width, in the CPU's byte order (BIG: most significant first). */
    static Buffer address(int width, long value, Endianness e) {
        byte[] b = new byte[width];
        for (int i = 0; i < width; i++) {
            byte v = (byte) (value >>> (8 * i));
            b[e == Endianness.BIG ? width - 1 - i : i] = v;
        }
        return new Buffer(b);
    }

    /** The live CPU (for tests in this package); null before a load. */
    CPU cpu() {
        return cpu;
    }

    public boolean isLoaded() {
        return cpu != null;
    }

    /** Run up to maxOps micro-ops, stopping early at a halt or fault. Returns how many ran. */
    public int step(int maxOps) {
        int ran = 0;
        while (ran < maxOps && cpu != null && !cpu.isHalted()) {
            stepOne();
            ran++;
        }
        return ran;
    }

    /** Run micro-ops until the current micro-op list finishes (or a halt/fault). Returns how many ran. */
    public int stepList() {
        int ran = 0;
        while (cpu != null && !cpu.isHalted()) {
            stepOne();
            ran++;
            // Lists are finite, so this ends; the cap only guards against a bug
            if (cpu.cu.getCurrentOps() == null || ran >= HISTORY_LIMIT) break;
        }
        return ran;
    }

    /** Most micro-ops stepInstruction runs before giving up (a runaway loop in microcode). */
    static final int INSTRUCTION_LIMIT = 1_000_000;

    /**
     * Run to the next instruction boundary: a point where the next step starts a micro-op list with an
     * empty instruction register (the fetch of a new instruction). Stops early at a halt or fault, or after
     * INSTRUCTION_LIMIT micro-ops. Returns how many ran.
     */
    public int stepInstruction() {
        int ran = 0;
        while (cpu != null && !cpu.isHalted() && ran < INSTRUCTION_LIMIT) {
            stepOne();
            ran++;
            if (atBoundary()) break;
        }
        return ran;
    }

    /** True between lists with an empty IR: the next step begins a new instruction. */
    boolean atBoundary() {
        if (cpu == null || cpu.cu.getCurrentOps() != null) return false;
        String ir = cpu.getInstructionRegister();
        return cpu.reg.has(ir) && cpu.reg.read(ir).getSize() == 0;
    }

    private void stepOne() {
        history.push(new Snapshot(cpu.copy(), faultKind, faultMessage, instrAt));
        if (history.size() > HISTORY_LIMIT) history.removeLast();
        if (pcReg != null && atBoundary() && cpu.reg.has(pcReg)) instrAt = cpu.reg.read(pcReg);
        try {
            cpu.step();
        } catch (CpuFault f) {
            faultKind = f.getKind().name();
            faultMessage = f.getMessage();
        } catch (Throwable t) {
            // An Error (e.g. out of memory) is rethrown by the CU after halting; report it, don't crash the page
            faultKind = "ERROR";
            faultMessage = t.toString();
        }
    }

    /** Go back one micro-op; false if there is nothing to undo. */
    public boolean undo() {
        Snapshot s = history.poll();
        if (s == null) return false;
        cpu = s.cpu();
        faultKind = s.faultKind();
        faultMessage = s.faultMessage();
        instrAt = s.instrAt();
        return true;
    }

    /** Back to the machine as loaded, clearing history. */
    public void reset() {
        if (initial == null) return;
        cpu = initial.copy();
        faultKind = faultMessage = null;
        instrAt = null;
        history.clear();
    }

    /** Everything the page shows, as JSON (see web/site/app.js for the consumer). */
    public String state() {
        Json j = new Json().beginObject();
        j.key("loaded").bool(cpu != null);
        if (cpu == null) return j.endObject().toString();

        j.key("name").str(name).key("description").str(description);
        j.key("endianness").str(cpu.getEndianness().name());
        j.key("ir").str(cpu.getInstructionRegister());
        j.key("halted").bool(cpu.isHalted());
        j.key("cuState").str(cpu.cu.getState().name());
        j.key("steps").str(cpu.getIteration().toString());
        j.key("undo").num(history.size());
        j.key("pc").str(pcReg);
        j.key("hasAssembler").bool(assembler != null);
        j.key("atBoundary").bool(atBoundary());
        j.key("instrAt");
        if (instrAt == null) j.nul(); else j.bytes(instrAt);
        j.key("spaces");
        if (spaces == null) {
            j.nul();
        } else {
            j.beginArray();
            for (Map.Entry<Integer, String> e : spaces.entrySet()) {
                j.beginObject().key("width").num(e.getKey()).key("name").str(e.getValue()).endObject();
            }
            j.endArray();
        }

        j.key("fault");
        if (faultKind == null) {
            j.nul();
        } else {
            j.beginObject().key("kind").str(faultKind).key("message").str(faultMessage).endObject();
        }

        MicroOp last = cpu.cu.getLastOp();
        j.key("lastOp").str(last != null ? last.toString() : null);

        j.key("current");
        List<MicroOp> ops = cpu.cu.getCurrentOps();
        if (ops == null) {
            j.nul();
        } else {
            j.beginObject().key("instruction").bytes(cpu.cu.getCurrentInstruction())
                    .key("next").num(cpu.cu.getNextOpIndex()).key("ops").beginArray();
            for (MicroOp op : ops) j.str(op.toString());
            j.endArray().endObject();
        }

        j.key("registers").beginArray();
        Registers prev = cpu.getPrevRegisters();
        for (String r : cpu.reg.getRegisterNames()) {
            j.beginObject().key("name").str(r).key("declared").num(cpu.reg.getDeclaredSize(r))
                    .key("bytes").bytes(cpu.reg.read(r)).key("prev").bytes(prev.read(r))
                    .key("hidden").bool(cpu.reg.isHidden(r));
            Map<Integer, String> bits = cpu.reg.getBitNames(r);
            if (!bits.isEmpty()) {
                j.key("bits").beginArray();
                for (Map.Entry<Integer, String> b : bits.entrySet()) {
                    j.beginObject().key("bit").num(b.getKey()).key("name").str(b.getValue()).endObject();
                }
                j.endArray();
            }
            j.endObject();
        }
        j.endArray();

        // Values only; names, expressions and targets are in info()
        j.key("flags").beginArray();
        for (String f : cpu.flags.getFlagNames()) {
            FlagDefinition d = cpu.flags.get(f);
            Buffer target = cpu.reg.read(d.getTargetReg());
            j.bool(d.getTargetBit() < target.getSize() * 8L && target.getBit(d.getTargetBit(), cpu.getEndianness()));
        }
        j.endArray();

        // Numeric address order (endian-aware): HashMap order differs between the JVM and TeaVM
        List<Map.Entry<Buffer, Buffer>> cells = new ArrayList<>(cpu.memory.getMemoryMap().entrySet());
        Endianness en = cpu.getEndianness();
        cells.sort(Comparator.comparingInt((Map.Entry<Buffer, Buffer> e) -> e.getKey().getSize())
                .thenComparing(e -> unsigned(e.getKey(), en)));
        j.key("memory").beginArray();
        for (Map.Entry<Buffer, Buffer> e : cells) {
            j.beginArray().bytes(e.getKey()).bytes(e.getValue()).endArray();
        }
        j.endArray();

        return j.endObject().toString();
    }

    /**
     * What doesn't change while stepping, for the page to fetch once per load: the microcode, the flag
     * definitions (in state()'s order) and the registers FetchNext reads addresses from.
     */
    public String info() {
        Json j = new Json().beginObject();
        if (cpu == null) return j.endObject().toString();
        Set<String> pcs = new LinkedHashSet<>();
        for (List<MicroOp> list : cpu.cu.getMicrocode().values()) {
            for (MicroOp op : list) {
                if (op instanceof FetchNext f) pcs.add(f.pcRegister());
            }
        }
        j.key("pcs").beginArray();
        for (String pc : pcs) j.str(pc);
        j.endArray();

        j.key("flags").beginArray();
        for (String f : cpu.flags.getFlagNames()) {
            FlagDefinition d = cpu.flags.get(f);
            j.beginObject().key("name").str(f).key("expr").str(d.getSource()).key("reg").str(d.getTargetReg())
                    .key("bit").num(d.getTargetBit()).endObject();
        }
        j.endArray();

        j.key("microcode").beginArray();
        for (Map.Entry<Buffer, List<MicroOp>> e : cpu.cu.getMicrocode().entrySet()) {
            j.beginObject().key("key").bytes(e.getKey()).key("ops").beginArray();
            for (MicroOp op : e.getValue()) j.str(op.toString());
            j.endArray().endObject();
        }
        j.endArray();
        return j.endObject().toString();
    }

    /** The buffer as an unsigned number (BIG: last byte least significant; LITTLE: first). */
    static BigInteger unsigned(Buffer b, Endianness e) {
        byte[] d = b.getData();
        byte[] be = new byte[d.length + 1];   // leading 0 keeps it non-negative
        for (int i = 0; i < d.length; i++) {
            be[i + 1] = e == Endianness.BIG ? d[i] : d[d.length - 1 - i];
        }
        return new BigInteger(be);
    }
}
