package sim;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Consumer;

import static sim.Check.*;

public class LoaderTest {

    private static Path dir;

    private static String yaml(String name, String content) {
        try {
            Path p = dir.resolve(name);
            Files.writeString(p, content);
            return p.toString();
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    private static String regError(String content) {
        String path = yaml("regs.yaml", content);
        return errorOf(() -> RegisterLoader.loadRegistersFromYaml(path, new Registers()));
    }

    private static String mcError(String content) {
        String path = yaml("mc.yaml", content);
        return errorOf(() -> MicroCodeLoader.load(path, new ControlUnit()));
    }

    /** FlagLoader error against registers A (1 byte) and F (2 bytes). */
    private static String flagError(String content) {
        String path = yaml("flags.yaml", content);
        return errorOf(() -> FlagLoader.load(path, new Flags(), flagRegs()));
    }

    private static Registers flagRegs() {
        Registers r = new Registers();
        r.addReg("A", 1);
        r.addReg("F", 2);
        return r;
    }

    private static Registers regs(String file, String content) {
        Registers r = new Registers();
        RegisterLoader.loadRegistersFromYaml(yaml(file, content), r);
        return r;
    }

    /** Loaded registers, or null if the load throws. */
    private static Registers regsOrNull(String file, String content) {
        String path = yaml(file, content);
        Registers r = new Registers();
        return thrown(() -> RegisterLoader.loadRegistersFromYaml(path, r)) == null ? r : null;
    }

    private static ControlUnit mc(String file, String content) {
        ControlUnit cu = new ControlUnit();
        MicroCodeLoader.load(yaml(file, content), cu);
        return cu;
    }

    /** One cu.step on a CPU with IR (declared size 0) holding ir, and A = 00; a fault is printed, not thrown. */
    private static CPU stepWithIR(ControlUnit cu, int... ir) {
        Registers r = new Registers();
        r.addReg("IR", 0);
        r.addReg("A", 1);
        for (int b : ir) r.appendToReg("IR", (byte) b);
        CPU cpu = new CPU(new Memory(), r, cu, Endianness.LITTLE);
        cpu.start();
        thrown(() -> cu.step(cpu, "IR"));
        return cpu;
    }

    /** m contains every part. */
    private static boolean has(String m, String... parts) {
        if (m == null) return false;
        for (String p : parts) if (!m.contains(p)) return false;
        return true;
    }

    /** m names instruction 0x07 in decimal or any hex spelling, so it survives a fix of [B15]. */
    private static boolean namesOp7(String m) {
        return m != null && m.matches("(?is).*instruction\\W*(0x)?0*7(?![0-9a-f]).*");
    }

    public static void main(String[] args) throws IOException {
        System.out.println("=== LoaderTest ===");
        dir = Files.createTempDirectory("simloader");

        // --- Registers ---
        Registers ok = new Registers();
        RegisterLoader.loadRegistersFromYaml(yaml("ok.yaml",
                "registers:\n  - name: A\n    size: 2\n    init: [0xFF, 255]\n"), ok);
        check("init accepts 0xFF and 255", ok.read("A").equals(buf(0xFF, 0xFF)));

        String m;
        m = regError("registers:\n  - name: A\n    size: \"2\"\n");
        check("string size rejected with register name", m != null && m.contains("register A") && m.contains("'size'"));

        m = regError("registers:\n  - name: A\n    size: 1\n    init: [0x1FF]\n");
        check("init 0x1FF out of range", m != null && m.contains("out of range"));

        m = regError("registers:\n  - name: A\n    size: 1\n    init: [-1]\n");
        check("init -1 out of range", m != null && m.contains("out of range"));

        m = regError("registers:\n  - name: A\n    size: 1\n    init: [zz]\n");
        check("init non-number rejected", m != null && m.contains("invalid byte"));

        m = regError("registers:\n  - size: 1\n");
        check("missing name rejected with index", m != null && m.contains("register #1") && m.contains("'name'"));

        // --- Microcode ---
        m = mcError("microcode:\n  0x01:\n    - type: IncReg\n");
        check("missing field names instruction, op and field",
                m != null && m.contains("instruction 1") && m.contains("micro-op #1") && m.contains("'reg'"));

        m = mcError("microcode:\n  0x100:\n    - type: End\n");
        check("opcode 0x100 out of range", m != null && m.contains("out of range"));

        m = mcError("microcode:\n  0x01:\n    - type: Bogus\n");
        check("unknown type rejected", m != null && m.contains("unknown micro-op"));

        m = mcError("microcode:\n  0x01:\n    - reg: A\n");
        check("missing type rejected", m != null && m.contains("'type'"));

        check("missing file reported", throwsOn(() ->
                MicroCodeLoader.load(dir.resolve("nope.yaml").toString(), new ControlUnit())));

        registerValues();
        registerErrors();
        microcodeShape();
        microcodeDispatch();
        flagLoader();
        allLoaders();

        finish("LOADER");
    }

    private static void registerValues() {
        // --- Register values ---
        Registers hex = regs("hex.yaml",
                "registers:\n  - name: A\n    size: 6\n    init: [0xFF, 0XfF, 255, \"0x80\", \"0X1f\", 128]\n");
        check("init spellings 0xFF, 0XfF, 255, quoted \"0x80\"/\"0X1f\" agree",
                hex.read("A").equals(buf(0xFF, 0xFF, 0xFF, 0x80, 0x1F, 0x80)));

        Registers quoted = regs("quoted_dec.yaml", "registers:\n  - name: A\n    size: 2\n    init: [\"010\", '010']\n");
        check("quoted \"010\" init is decimal 10", quoted.read("A").equals(buf(10, 10)));

        Registers octInit = regsOrNull("oct_init.yaml", "registers:\n  - name: A\n    size: 1\n    init: [010]\n");
        knownBug("[B9] unquoted init 010 is not octal (throws or 10)",
                octInit == null || octInit.read("A").equals(buf(10)));

        Registers octSize = regsOrNull("oct_size.yaml", "registers:\n  - name: A\n    size: 010\n");
        knownBug("[B9] unquoted size 010 is not octal (throws or 10 bytes)",
                octSize == null || octSize.read("A").getSize() == 10);

        check("size 0 with init [] loads an empty register",
                regs("empty_init.yaml", "registers:\n  - name: IR\n    size: 0\n    init: []\n").read("IR").getSize() == 0);

        // init is raw storage order; only arithmetic applies the CPU endianness
        Registers order = regs("order.yaml", "registers:\n  - name: A\n    size: 2\n    init: [0x00, 0xFF]\n");
        check("init [0x00, 0xFF] is stored as written", order.read("A").equals(buf(0x00, 0xFF)));
        for (Endianness e : Endianness.values()) {
            CPU c = new CPU(new Memory(), order.copy(), new ControlUnit(), e);
            new IncReg("A").execute(c);
            check(e + ": IncReg on loaded init [00 FF] carries per endianness",
                    c.reg.read("A").equals(e == Endianness.BIG ? buf(0x01, 0x00) : buf(0x01, 0xFF)));
        }
    }

    private static void registerErrors() {
        // --- Register errors ---
        String m;
        check("init shorter or longer than size names register and both sizes",
                has(regError("registers:\n  - name: A\n    size: 2\n    init: [1]\n"),
                        "register A", "init has 1 bytes, size is 2")
                        && has(regError("registers:\n  - name: A\n    size: 1\n    init: [1, 2]\n"),
                        "register A", "init has 2 bytes, size is 1"));

        check("non-list init rejected with register name",
                has(regError("registers:\n  - name: A\n    size: 1\n    init: 5\n"), "register A", "init must be a list"));

        check("init too large for int keeps register context and value",
                has(regError("registers:\n  - name: A\n    size: 1\n    init: [99999999999]\n"),
                        "register A init", "99999999999"));

        check("empty name rejected with index",
                has(regError("registers:\n  - name: \"\"\n    size: 1\n"), "register #1", "'name'"));
        check("fractional size rejected with register name",
                has(regError("registers:\n  - name: A\n    size: 1.5\n"), "register A", "'size'"));

        check("bad second entry reports register #2",
                has(regError("registers:\n  - name: A\n    size: 1\n  - B\n"), "register #2", "invalid register entry format"));

        check("duplicate register name rejected",
                has(regError("registers:\n  - name: ACC\n    size: 1\n  - name: ACC\n    size: 2\n"), "already exists", "ACC"));

        check("empty file / no section: missing 'registers'",
                has(regError(""), "Missing 'registers'") && has(regError("regs: []\n"), "Missing 'registers'"));
        check("null or scalar 'registers' is not a list",
                has(regError("registers:\n"), "must be a list") && has(regError("registers: 5\n"), "must be a list"));
        check("empty 'registers' list rejected", has(regError("registers: []\n"), "No registers defined"));

        m = regError("registers:\n  - name: PC\n    size: 1\n  - name: A\n    size: -1\n");
        check("negative size rejected", m != null);
        knownBug("[B11] negative size error names register A", has(m, "register A"));

        String huge = yaml("huge_size.yaml", "registers:\n  - name: A\n    size: 2147483647\n");
        Throwable t = thrown(() -> RegisterLoader.loadRegistersFromYaml(huge, new Registers()));
        knownBug("[B12] size 2147483647 is a RuntimeException naming register A",
                t instanceof RuntimeException && has(t.getMessage(), "register A"));
    }

    private static void microcodeShape() {
        // --- Microcode shape ---
        String m;
        check("empty file: missing 'microcode'", has(mcError(""), "Missing 'microcode'"));
        check("null or list 'microcode' is not a map",
                has(mcError("microcode:\n"), "must be a map") && has(mcError("microcode: []\n"), "must be a map"));

        m = mcError("microcode:\n  0x07: End\n");
        check("scalar op list rejected with instruction", namesOp7(m) && has(m, "micro-ops must be a list"));
        m = mcError("microcode:\n  0x07:\n");
        check("null op list rejected with instruction", namesOp7(m) && has(m, "must be a list"));
        m = mcError("microcode:\n  0x07: []\n");
        check("empty op list rejected with instruction", namesOp7(m) && has(m, "empty micro-op list"));
        m = mcError("microcode:\n  0x07:\n    - End\n");
        check("scalar op entry rejected with micro-op #1", namesOp7(m) && has(m, "micro-op #1", "invalid micro-op entry format"));

        check("null opcode key rejected", has(mcError("microcode:\n  ~:\n    - type: End\n"), "key", "null"));
        check("byte out of range inside a list key rejected",
                has(mcError("microcode:\n  [0x80, 0x100]:\n    - type: End\n"), "out of range"));

        // Each case drops one field from an op placed after End, so it is micro-op #2
        String[][] opFields = {{"FetchNext", "pc", "ir"}, {"ClearIR", "ir"}, {"IncReg", "reg"}, {"DecReg", "reg"},
                {"AndReg", "r1", "r2"}, {"OrReg", "r1", "r2"}, {"XorReg", "r1", "r2"}, {"Flag", "name"}};
        for (String[] op : opFields) {
            boolean named = true;
            for (int drop = 1; drop < op.length; drop++) {
                StringBuilder y = new StringBuilder("microcode:\n  0x07:\n    - type: End\n    - type: " + op[0] + "\n");
                for (int f = 1; f < op.length; f++) if (f != drop) y.append("      ").append(op[f]).append(": A\n");
                m = mcError(y.toString());
                named &= namesOp7(m) && has(m, "micro-op #2", "(" + op[0] + ")", "'" + op[drop] + "'");
            }
            check(op[0] + ": each missing field names instruction, micro-op #2, type and field", named);
        }

        m = mcError("microcode:\n  [0x80, 0x50]:\n    - type: IncReg\n");
        knownBug("[B15] instruction context is not printed as decimal [128, 80]", m != null && !m.contains("[128, 80]"));
    }

    private static void microcodeDispatch() {
        // --- Microcode dispatch ---
        // One instruction using all nine op types
        ControlUnit all = mc("all_ops.yaml", "microcode:\n  0x07:\n"
                + "    - {type: FetchNext, pc: PC, ir: IR}\n    - {type: ClearIR, ir: IR}\n"
                + "    - {type: IncReg, reg: A}\n    - {type: DecReg, reg: B}\n"
                + "    - {type: AndReg, r1: A, r2: C}\n    - {type: OrReg, r1: B, r2: C}\n"
                + "    - {type: XorReg, r1: C, r2: A}\n    - {type: Flag, name: Z}\n    - {type: End}\n");
        Registers ar = regs("all_regs.yaml", "registers:\n  - {name: PC, size: 1}\n  - {name: IR, size: 0}\n"
                + "  - {name: A, size: 1, init: [0x5B]}\n  - {name: B, size: 1, init: [0x44]}\n"
                + "  - {name: C, size: 1, init: [0x0A]}\n  - {name: F, size: 1}\n");
        ar.appendToReg("IR", (byte) 0x07);
        Flags af = new Flags();
        af.define(new FlagDefinition("Z", "1", "F", 3));
        Memory am = new Memory();
        am.write(buf(0x00), buf(0x42));
        CPU ac = new CPU(am, ar, all, af, Endianness.LITTLE);
        ac.start();
        String err = errorOf(() -> { for (int i = 0; i < 20 && ac.isRunning(); i++) ac.step(); });
        // A: 5B +1 = 5C, &0A = 08; B: 44 -1 = 43, |0A = 4B; C: 0A ^ 08 = 02; F bit 3 set.
        // Any single swapped op type, swapped r1/r2 or skipped op changes A, B or C.
        check("all nine op types load from YAML and run with their fields",
                err == null && ac.isHalted() && ac.reg.read("PC").equals(buf(0x01)) && ac.reg.read("IR").getSize() == 0
                        && ac.reg.read("A").equals(buf(0x08)) && ac.reg.read("B").equals(buf(0x4B))
                        && ac.reg.read("C").equals(buf(0x02)) && ac.reg.read("F").equals(buf(0x08)));

        CPU empty = stepWithIR(mc("empty_key.yaml", "microcode:\n  []:\n    - {type: IncReg, reg: A}\n"));
        check("key [] dispatches on an empty IR", empty.reg.read("A").equals(buf(0x01)));

        ControlUnit quoted = mc("quoted_key.yaml",
                "microcode:\n  [\"0x80\", \"0X50\"]:\n    - {type: IncReg, reg: A}\n  \"0x81\":\n    - {type: IncReg, reg: A}\n");
        check("quoted hex keys [\"0x80\", \"0X50\"] and \"0x81\" dispatch IR 80 50 and IR 81",
                stepWithIR(quoted, 0x80, 0x50).reg.read("A").equals(buf(0x01))
                        && stepWithIR(quoted, 0x81).reg.read("A").equals(buf(0x01)));

        CPU alias = stepWithIR(mc("alias.yaml", "microcode:\n  0x01: &inc\n    - {type: IncReg, reg: A}\n  0x02: *inc\n"), 0x02);
        check("YAML alias reuses an op list under another opcode", alias.reg.read("A").equals(buf(0x01)));

        ControlUnit octCu = new ControlUnit();
        String octMc = yaml("oct_mc.yaml", "microcode:\n  010:\n    - {type: IncReg, reg: A}\n");
        boolean octThrew = thrown(() -> MicroCodeLoader.load(octMc, octCu)) != null;
        knownBug("[B9] unquoted opcode key 010 is not octal (throws or IR 0A dispatches)",
                octThrew || stepWithIR(octCu, 10).reg.read("A").equals(buf(0x01)));

        knownBug("[B10] opcode 0x01 and [0x01] both defined is rejected",
                mcError("microcode:\n  0x01:\n    - {type: IncReg, reg: A}\n  [0x01]:\n    - {type: DecReg, reg: A}\n") != null);
        knownBug("[B10] opcode 1 and 0x01 both defined is rejected",
                mcError("microcode:\n  1:\n    - {type: IncReg, reg: A}\n  0x01:\n    - {type: DecReg, reg: A}\n") != null);
        knownBug("[B10] repeated opcode key is rejected",
                mcError("microcode:\n  0x01:\n    - {type: IncReg, reg: A}\n  0x01:\n    - {type: DecReg, reg: A}\n") != null);
        knownBug("[B10] repeated 'microcode' section is rejected",
                mcError("microcode:\n  0x01:\n    - {type: End}\nmicrocode:\n  0x02:\n    - {type: End}\n") != null);

        // --- Flag names in microcode ---
        String flagMc = yaml("flag_mc.yaml", "microcode:\n  0x07:\n    - type: Flag\n      name: SIGN\n");
        check("undefined Flag name accepted when no Flags is passed",
                errorOf(() -> MicroCodeLoader.load(flagMc, new ControlUnit())) == null);
        Flags sign = new Flags();
        sign.define(new FlagDefinition("ZERO", "1", "F", 1));
        check("undefined Flag name rejected when empty or other Flags are passed",
                has(errorOf(() -> MicroCodeLoader.load(flagMc, new ControlUnit(), new Flags())),
                        "flag not defined: SIGN", "micro-op #1")
                        && has(errorOf(() -> MicroCodeLoader.load(flagMc, new ControlUnit(), sign)),
                        "flag not defined: SIGN", "micro-op #1"));
        sign.define(new FlagDefinition("SIGN", "1", "F", 0));
        check("defined Flag name accepted when Flags is passed",
                errorOf(() -> MicroCodeLoader.load(flagMc, new ControlUnit(), sign)) == null);
    }

    private static void flagLoader() {
        // --- FlagLoader ---
        Flags fl = new Flags();
        FlagLoader.load(yaml("flags_ok.yaml", "flags:\n  - name: Z\n    expr: \"!(A.0 | A.7)\"\n    target: { reg: F, bit: 15 }\n"
                + "  - {name: C, expr: \"prev.A.7 & !A.7\", target: {reg: F, bit: 0}}\n"), fl, flagRegs());
        check("valid flags load; last bit of a 2-byte target accepted",
                fl.has("Z") && fl.has("C") && fl.get("Z").getTargetReg().equals("F") && fl.get("Z").getTargetBit() == 15);
        for (Endianness e : Endianness.values()) {
            CPU c = new CPU(new Memory(), flagRegs(), new ControlUnit(), fl, e);
            fl.evaluate("Z", c);
            boolean set = c.reg.read("F").equals(e == Endianness.BIG ? buf(0x80, 0x00) : buf(0x00, 0x80));
            c.reg.write("A", buf(0x80));
            fl.evaluate("Z", c);
            check(e + ": loaded Z sets F bit 15 when A is 00, clears it when A is 80",
                    set && c.reg.read("F").equals(buf(0x00, 0x00)));
        }

        Flags none = new Flags();
        String emptyList = yaml("flags_empty.yaml", "flags: []\n");
        check("empty flags list loads nothing",
                errorOf(() -> FlagLoader.load(emptyList, none, flagRegs())) == null && none.getFlagNames().isEmpty());
        check("comment-only file: missing 'flags' section", has(flagError("# only a comment\n"), "Missing 'flags' section"));
        check("null or scalar 'flags' is not a list",
                has(flagError("flags:\n"), "must be a list") && has(flagError("flags: 5\n"), "must be a list"));

        String head = "flags:\n  - {name: CARRY, ";
        check("unknown register in expr names flag and register",
                has(flagError(head + "expr: \"A.0 & Nope.3\", target: {reg: F, bit: 0}}\n"), "CARRY", "Nope", "not found"));
        check("unknown target register names flag and register",
                has(flagError(head + "expr: \"1\", target: {reg: Nope, bit: 0}}\n"), "CARRY", "Nope", "not found"));

        check("missing expr names the flag", has(flagError(head + "target: {reg: F, bit: 0}}\n"), "CARRY", "expr"));
        check("non-map target names the flag", has(flagError(head + "expr: \"1\", target: F.0}\n"), "CARRY", "target"));
        check("target without reg names the flag", has(flagError(head + "expr: \"1\", target: {bit: 0}}\n"), "CARRY", "reg"));
        check("target without bit names the flag", has(flagError(head + "expr: \"1\", target: {reg: F}}\n"), "CARRY", "bit"));
        check("negative target bit rejected with flag name",
                has(flagError(head + "expr: \"1\", target: {reg: F, bit: -1}}\n"), "CARRY", "bit"));
        check("quoted target bit rejected with flag name",
                has(flagError(head + "expr: \"1\", target: {reg: F, bit: \"0\"}}\n"), "CARRY", "bit"));

        check("duplicate flag name rejected",
                has(flagError(head + "expr: \"1\", target: {reg: F, bit: 0}}\n" + "  - {name: CARRY, expr: \"0\", target: {reg: F, bit: 1}}\n"),
                        "already", "CARRY"));

        check("bit 16 of a 2-byte register rejected (expr and target)",
                has(flagError(head + "expr: \"F.16\", target: {reg: F, bit: 0}}\n"), "CARRY", "16", "out of range")
                        && has(flagError(head + "expr: \"1\", target: {reg: F, bit: 16}}\n"), "CARRY", "16", "out of range"));
        check("bit 2147483647 is a range error (expr and target)",
                has(flagError(head + "expr: \"A.2147483647\", target: {reg: F, bit: 0}}\n"), "CARRY", "2147483647", "out of range")
                        && has(flagError(head + "expr: \"1\", target: {reg: F, bit: 2147483647}}\n"), "CARRY", "2147483647", "out of range"));
        check("expression syntax error names flag and column",
                has(flagError(head + "expr: \"A.1 &\", target: {reg: F, bit: 0}}\n"), "CARRY", "column 6"));

        Flags octFlags = new Flags();
        String octFlag = yaml("oct_flag.yaml", head + "expr: \"1\", target: {reg: F, bit: 010}}\n");
        boolean octThrew = thrown(() -> FlagLoader.load(octFlag, octFlags, flagRegs())) != null;
        knownBug("[B9] unquoted target bit 010 is not octal (throws or bit 10)",
                octThrew || octFlags.get("CARRY").getTargetBit() == 10);

        String valid = "flags:\n  - {name: Z, expr: \"1\", target: {reg: F, bit: 0}}\n";
        String entry2 = "(?s).*(?<!\\d)2(?!\\d).*";
        String m = flagError(valid + "  - 5\n");
        knownBug("[B14] non-map second flag entry reports its index", m != null && m.matches(entry2));
        m = flagError(valid + "  - {expr: \"1\", target: {reg: F, bit: 1}}\n");
        knownBug("[B14] nameless second flag entry reports its index", m != null && m.matches(entry2));
        m = flagError(head + "expr: \"1\", target: {reg: 5, bit: 0}}\n");
        check("non-string target reg rejected with flag name", has(m, "CARRY", "reg"));
        knownBug("[B14] non-string target reg is not reported as missing", has(m, "CARRY", "reg") && !m.contains("missing"));
    }

    private static void allLoaders() {
        // --- All loaders ---
        Map<String, Consumer<String>> loaders = new LinkedHashMap<>();
        loaders.put("RegisterLoader", p -> RegisterLoader.loadRegistersFromYaml(p, new Registers()));
        loaders.put("MicroCodeLoader", p -> MicroCodeLoader.load(p, new ControlUnit()));
        loaders.put("FlagLoader", p -> FlagLoader.load(p, new Flags(), new Registers()));

        String list = yaml("top_list.yaml", "- name: A\n  size: 1\n");
        String scalar = yaml("top_scalar.yaml", "registers\n");
        String missing = dir.resolve("missing.yaml").toString();
        for (Map.Entry<String, Consumer<String>> l : loaders.entrySet()) {
            String ml = errorOf(() -> l.getValue().accept(list));
            String ms = errorOf(() -> l.getValue().accept(scalar));
            knownBug("[B13] " + l.getKey() + ": top-level list or scalar gives no raw cast error",
                    ml != null && !ml.contains("cannot be cast") && ms != null && !ms.contains("cannot be cast"));

            String mm = errorOf(() -> l.getValue().accept(missing));
            knownBug("[B16] " + l.getKey() + ": missing file message says not found",
                    mm != null && mm.toLowerCase().matches("(?s).*(not found|no such file|not exist).*"));
        }
    }
}
