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
        return errorOf(() -> RegisterLoader.load(path));
    }

    private static String mcError(String content) {
        String path = yaml("mc.yaml", content);
        return errorOf(() -> MicroCodeLoader.load(path));
    }

    /** FlagLoader error against registers A (1 byte) and F (2 bytes). */
    private static String flagError(String content) {
        String path = yaml("flags.yaml", content);
        return errorOf(() -> FlagLoader.load(path, flagRegs()));
    }

    private static Registers flagRegs() {
        Registers r = new Registers();
        r.addReg("A", 1);
        r.addReg("F", 2);
        return r;
    }

    private static Registers regs(String file, String content) {
        return RegisterLoader.load(yaml(file, content));
    }

    /** Loaded registers, or null if the load throws. */
    private static Registers regsOrNull(String file, String content) {
        String path = yaml(file, content);
        return orNull(() -> RegisterLoader.load(path));
    }

    private static ControlUnit mc(String file, String content) {
        return MicroCodeLoader.load(yaml(file, content));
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

    public static void main(String[] args) throws IOException {
        System.out.println("=== LoaderTest ===");
        dir = Files.createTempDirectory("simloader");

        // --- Registers ---
        Registers ok = RegisterLoader.load(yaml("ok.yaml",
                "registers:\n  - name: A\n    size: 2\n    init: [0xFF, 255]\n"));
        check("init accepts 0xFF and 255", ok.read("A").equals(buf(0xFF, 0xFF)));

        // --- Loaders return a new object per call; a failed load returns nothing to clean up ---
        String twice = yaml("twice.yaml", "registers:\n  - {name: A, size: 1}\nmicrocode:\n  0x01:\n"
                + "    - {type: IncReg, reg: A}\nflags:\n  - {name: Z, expr: \"!A.0\", target: {reg: A, bit: 7}}\n");
        Registers r1 = RegisterLoader.load(twice), r2 = RegisterLoader.load(twice);
        r1.write("A", buf(0x05));
        Flags f1 = FlagLoader.load(twice, r1), f2 = FlagLoader.load(twice, r1);
        ControlUnit c1 = MicroCodeLoader.load(twice, f1, r1), c2 = MicroCodeLoader.load(twice, f1, r1);
        check("each load returns a new Registers / Flags / ControlUnit (one file can hold all three sections)",
                r1 != r2 && r2.read("A").equals(buf(0x00)) && f1 != f2 && f2.has("Z") && c1 != c2);

        String m;
        m = regError("registers:\n  - name: A\n    size: \"2\"\n");
        check("quoted size \"2\" rejected as a non-integer with register name", has(m, "register A", "'size'", "integer"));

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
                m != null && m.contains("instruction 01H") && m.contains("micro-op #1") && m.contains("'reg'"));

        m = mcError("microcode:\n  0x100:\n    - type: End\n");
        check("opcode 0x100 out of range", m != null && m.contains("out of range"));

        m = mcError("microcode:\n  0x01:\n    - type: Bogus\n");
        check("unknown type rejected", m != null && m.contains("unknown micro-op"));

        m = mcError("microcode:\n  0x01:\n    - reg: A\n");
        check("missing type rejected", m != null && m.contains("'type'"));

        check("missing file reported", throwsOn(() ->
                MicroCodeLoader.load(dir.resolve("nope.yaml").toString())));

        registerValues();
        registerErrors();
        microcodeShape();
        microcodeDispatch();
        microcodeRegisters();
        unknownKeys();
        flagLoader();
        integerFormats();
        duplicatesAndMerges();
        allLoaders();
        textLoaders();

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
        check("unquoted init 010 is decimal 10", octInit != null && octInit.read("A").equals(buf(10)));

        Registers octSize = regsOrNull("oct_size.yaml", "registers:\n  - name: A\n    size: 010\n");
        check("unquoted size 010 is decimal 10 bytes", octSize != null && octSize.read("A").getSize() == 10);

        Registers hexSize = regsOrNull("hex_size.yaml",
                "registers:\n  - {name: A, size: 0xFF}\n  - {name: B, size: 0xAb}\n  - {name: C, size: 3, init: [0xFF, 0xAb, 0xaB]}\n");
        check("unquoted 0xFF / mixed-case 0xAb work as size (255 / 171) and init bytes",
                hexSize != null && hexSize.read("A").getSize() == 255 && hexSize.read("B").getSize() == 171
                        && hexSize.read("C").equals(buf(0xFF, 0xAB, 0xAB)));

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
        check("negative size rejected naming register A and the size", has(m, "register A", "-1"));

        String huge = yaml("huge_size.yaml", "registers:\n  - name: A\n    size: 2147483647\n");
        Throwable t = thrown(() -> RegisterLoader.load(huge));
        check("size 2147483647 is a RuntimeException naming register A, the size and the 1 MiB limit",
                t instanceof RuntimeException && has(t.getMessage(), "register A", "2147483647", "1048576"));

        Registers max = regsOrNull("max_size.yaml", "registers:\n  - name: A\n    size: 1048576\n");
        check("size 1048576 (Registers.MAX_SIZE) loads",
                Registers.MAX_SIZE == 1048576 && max != null && max.read("A").getSize() == Registers.MAX_SIZE);
        check("size 1048577 rejected naming the register, the size and the limit",
                has(regError("registers:\n  - name: PC\n    size: 1\n  - name: BIG\n    size: 1048577\n"),
                        "register BIG", "1048577", "1048576"));
    }

    private static void microcodeShape() {
        // --- Microcode shape ---
        String m;
        check("empty file: missing 'microcode'", has(mcError(""), "Missing 'microcode'"));
        check("null or list 'microcode' is not a map",
                has(mcError("microcode:\n"), "must be a map") && has(mcError("microcode: []\n"), "must be a map"));

        m = mcError("microcode:\n  0x07: End\n");
        check("scalar op list rejected with instruction", has(m, "instruction 07H", "micro-ops must be a list"));
        m = mcError("microcode:\n  0x07:\n");
        check("null op list rejected with instruction", has(m, "instruction 07H", "must be a list"));
        m = mcError("microcode:\n  0x07: []\n");
        check("empty op list rejected with instruction", has(m, "instruction 07H", "empty micro-op list"));
        m = mcError("microcode:\n  0x07:\n    - End\n");
        check("scalar op entry rejected with micro-op #1", has(m, "instruction 07H", "micro-op #1", "invalid micro-op entry format"));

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
                named &= has(m, "instruction 07H", "micro-op #2", "(" + op[0] + ")", "'" + op[drop] + "'");
            }
            check(op[0] + ": each missing field names instruction, micro-op #2, type and field", named);
        }

        m = mcError("microcode:\n  [0x80, 0x50]:\n    - type: IncReg\n");
        check("instruction context is hex: [0x80, 0x50] is 8050H", has(m, "instruction 8050H", "micro-op #1") && !m.contains("[128, 80]"));
        check("empty key context is instruction [] (empty)",
                has(mcError("microcode:\n  []:\n    - type: IncReg\n"), "instruction [] (empty)", "micro-op #1", "'reg'"));

        m = mcError("microcode:\n  0x80:\n    - type: End\n    - {type: FetchNext, pc: PC, ir: PC}\n");
        check("FetchNext with pc == ir rejected at load with instruction 80H and micro-op #2",
                has(m, "Microcode load failed", "instruction 80H", "micro-op #2", "(FetchNext)", "PC"));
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

        String octMc = yaml("oct_mc.yaml", "microcode:\n  010:\n    - {type: IncReg, reg: A}\n");
        ControlUnit octCu = orNull(() -> MicroCodeLoader.load(octMc));
        check("unquoted opcode key 010 is decimal: IR 0A dispatches, IR 08 does not",
                octCu != null && stepWithIR(octCu, 10).reg.read("A").equals(buf(0x01))
                        && stepWithIR(octCu, 8).reg.read("A").equals(buf(0x00)));
        check("unquoted opcode key 010 is named instruction 0AH",
                has(mcError("microcode:\n  010:\n    - type: Bogus\n"), "instruction 0AH", "unknown micro-op"));

        String hexMc = yaml("hex_mc.yaml", "microcode:\n  0xFF:\n    - {type: IncReg, reg: A}\n  0xAb:\n    - {type: IncReg, reg: A}\n");
        ControlUnit hexCu = orNull(() -> MicroCodeLoader.load(hexMc));
        check("unquoted opcode keys 0xFF and mixed-case 0xAb dispatch IR FF and IR AB",
                hexCu != null
                        && stepWithIR(hexCu, 0xFF).reg.read("A").equals(buf(0x01))
                        && stepWithIR(hexCu, 0xAB).reg.read("A").equals(buf(0x01)));

        // Keys that construct differently but spell the same instruction are caught by MicroCodeLoader
        String inc = "    - {type: IncReg, reg: A}\n", dec = "    - {type: DecReg, reg: A}\n";
        check("opcode 0x01 and [0x01] both defined: rejected naming instruction 01H",
                has(mcError("microcode:\n  0x01:\n" + inc + "  [0x01]:\n" + dec), "instruction 01H", "defined twice"));
        check("opcode 0x01 and quoted \"0x01\" both defined: rejected naming instruction 01H",
                has(mcError("microcode:\n  0x01:\n" + inc + "  \"0x01\":\n" + dec), "instruction 01H", "defined twice"));
        check("opcode [0x80, 0x50] and [128, \"0x50\"] both defined: rejected naming instruction 8050H",
                has(mcError("microcode:\n  [0x80, 0x50]:\n" + inc + "  [128, \"0x50\"]:\n" + dec), "instruction 8050H", "defined twice"));
        // Keys that construct to the same value are duplicate YAML keys (line 4 is the second one)
        check("opcode 1 and 0x01 both defined: rejected as duplicate key 1 at line 4",
                has(mcError("microcode:\n  1:\n" + inc + "  0x01:\n" + dec), "Microcode load failed", "duplicate key 1", "line 4"));
        check("repeated opcode key 0x01: rejected as duplicate key 1 at line 4",
                has(mcError("microcode:\n  0x01:\n" + inc + "  0x01:\n" + dec), "Microcode load failed", "duplicate key 1", "line 4"));
        check("repeated 'microcode' section rejected as a duplicate key",
                has(mcError("microcode:\n  0x01:\n    - {type: End}\nmicrocode:\n  0x02:\n    - {type: End}\n"),
                        "Microcode load failed", "duplicate key microcode"));

        // --- Flag names in microcode ---
        String flagMc = yaml("flag_mc.yaml", "microcode:\n  0x07:\n    - type: Flag\n      name: SIGN\n");
        check("undefined Flag name accepted when no Flags is passed",
                errorOf(() -> MicroCodeLoader.load(flagMc)) == null);
        Flags sign = new Flags();
        sign.define(new FlagDefinition("ZERO", "1", "F", 1));
        check("undefined Flag name rejected when empty or other Flags are passed",
                has(errorOf(() -> MicroCodeLoader.load(flagMc, new Flags(), null)),
                        "flag not defined: SIGN", "micro-op #1")
                        && has(errorOf(() -> MicroCodeLoader.load(flagMc, sign, null)),
                        "flag not defined: SIGN", "micro-op #1"));
        sign.define(new FlagDefinition("SIGN", "1", "F", 0));
        check("defined Flag name accepted when Flags is passed",
                errorOf(() -> MicroCodeLoader.load(flagMc, sign, null)) == null);
    }

    private static void microcodeRegisters() {
        // --- Register names in microcode (checked when Registers is passed) ---
        Registers r = new Registers();
        r.addReg("PC", 1);
        r.addReg("IR", 0);
        r.addReg("A", 1);
        r.addReg("B", 1);

        String good = yaml("mc_regs_ok.yaml", "microcode:\n  []:\n    - {type: FetchNext, pc: PC, ir: IR}\n"
                + "  0x01:\n    - {type: IncReg, reg: A}\n    - {type: DecReg, reg: B}\n    - {type: AndReg, r1: A, r2: B}\n"
                + "    - {type: OrReg, r1: B, r2: A}\n    - {type: XorReg, r1: A, r2: A}\n    - {type: ClearIR, ir: IR}\n"
                + "    - {type: End}\n");
        check("microcode naming only existing registers loads when Registers is passed",
                errorOf(() -> MicroCodeLoader.load(good, null, r)) == null);

        String typo = yaml("mc_regs_typo.yaml", "microcode:\n  0x07:\n    - {type: IncReg, reg: TYPO}\n");
        check("unknown register accepted when no Registers is passed",
                errorOf(() -> MicroCodeLoader.load(typo)) == null
                        && errorOf(() -> MicroCodeLoader.load(typo, new Flags(), null)) == null);

        // Each case puts Nope in one field of an op placed after End, so it is micro-op #2
        String[][] opFields = {{"FetchNext", "pc", "ir"}, {"ClearIR", "ir"}, {"IncReg", "reg"}, {"DecReg", "reg"},
                {"AndReg", "r1", "r2"}, {"OrReg", "r1", "r2"}, {"XorReg", "r1", "r2"}};
        for (String[] op : opFields) {
            String[] valid = op[0].equals("FetchNext") ? new String[]{"PC", "IR"} : new String[]{"A", "B"};
            boolean named = true;
            for (int bad = 1; bad < op.length; bad++) {
                StringBuilder y = new StringBuilder("microcode:\n  0x07:\n    - type: End\n    - type: " + op[0] + "\n");
                for (int f = 1; f < op.length; f++) {
                    y.append("      ").append(op[f]).append(": ").append(f == bad ? "Nope" : valid[f - 1]).append('\n');
                }
                String path = yaml("mc_regs_bad.yaml", y.toString());
                String m = errorOf(() -> MicroCodeLoader.load(path, null, r));
                named &= has(m, "Microcode load failed", "instruction 07H", "micro-op #2", "(" + op[0] + ")",
                        "register not found: Nope");
            }
            check(op[0] + ": unknown register in each field rejected at load, naming instruction, "
                    + "micro-op #2, type and register", named);
        }
    }

    private static void unknownKeys() {
        // --- Unknown keys inside entries are rejected; close ones are reported as typos ---
        check("register typo 'inti' names the register and suggests 'init'",
                has(regError("registers:\n  - name: A\n    size: 1\n    inti: [0x05]\n"),
                        "Register load failed", "register A: unknown key 'inti' (did you mean 'init'?)"));
        check("register typo 'nmae' is reported as a typo, not as a missing 'name'",
                has(regError("registers:\n  - nmae: A\n    size: 1\n"), "register #1: unknown key 'nmae' (did you mean 'name'?)"));
        check("unrelated register key lists the allowed keys",
                has(regError("registers:\n  - {name: A, size: 1, colour: red}\n"),
                        "register A: unknown key 'colour' (allowed: name, size, init, hidden, bits)"));
        check("non-string key is unknown too",
                has(regError("registers:\n  - {name: A, size: 1, 1: x}\n"), "register A: unknown key '1'"));
        check("case typo 'Size' suggests 'size'",
                has(regError("registers:\n  - {name: A, Size: 1}\n"), "unknown key 'Size' (did you mean 'size'?)"));

        check("flag typo 'tareget' names the flag and suggests 'target'",
                has(flagError("flags:\n  - {name: CARRY, expr: \"1\", tareget: {reg: F, bit: 0}}\n"),
                        "Flag load failed", "flag CARRY (#1): unknown key 'tareget' (did you mean 'target'?)"));
        check("flag target typo 'regg' suggests 'reg'",
                has(flagError("flags:\n  - {name: CARRY, expr: \"1\", target: {regg: F, bit: 0}}\n"),
                        "flag CARRY (#1) target: unknown key 'regg' (did you mean 'reg'?)"));

        check("micro-op field typo 'regg' names instruction, op and type, suggests 'reg'",
                has(mcError("microcode:\n  0x07:\n    - {type: IncReg, regg: A}\n"),
                        "Microcode load failed", "instruction 07H, micro-op #1 (IncReg): unknown key 'regg' (did you mean 'reg'?)"));
        check("a field of another op type is unknown: End takes only 'type'",
                has(mcError("microcode:\n  0x07:\n    - {type: End, reg: A}\n"), "(End): unknown key 'reg' (allowed: type)"));
        check("FetchNext lists its own fields: type, pc, ir",
                has(mcError("microcode:\n  0x07:\n    - {type: FetchNext, pc: PC, ir: IR, extra: 1}\n"),
                        "(FetchNext): unknown key 'extra' (allowed: type, pc, ir)"));
        check("misspelt 'tpye' is reported as a typo of 'type', not as a missing 'type'",
                has(mcError("microcode:\n  0x07:\n    - {tpye: IncReg, reg: A}\n"),
                        "micro-op #1: unknown key 'tpye' (did you mean 'type'?)"));
        check("an unknown type is still reported as an unknown type, not as unknown keys",
                has(mcError("microcode:\n  0x07:\n    - {type: Bogus, foo: 1}\n"), "(Bogus): unknown micro-op type"));
        check("YAML merge keys (<<) are not unknown keys",
                regsOrNull("merge_ok.yaml", "b: &b {size: 1}\nregisters:\n  - {<<: *b, name: A}\n") != null);
    }

    private static void flagLoader() {
        // --- FlagLoader ---
        Flags fl = FlagLoader.load(yaml("flags_ok.yaml", "flags:\n  - name: Z\n    expr: \"!(A.0 | A.7)\"\n    target: { reg: F, bit: 15 }\n"
                + "  - {name: C, expr: \"prev.A.7 & !A.7\", target: {reg: F, bit: 0}}\n"), flagRegs());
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

        String emptyList = yaml("flags_empty.yaml", "flags: []\n");
        Flags none = orNull(() -> FlagLoader.load(emptyList, flagRegs()));
        check("empty flags list loads nothing", none != null && none.getFlagNames().isEmpty());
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

        check("duplicate flag name rejected with the entry index",
                has(flagError(head + "expr: \"1\", target: {reg: F, bit: 0}}\n" + "  - {name: CARRY, expr: \"0\", target: {reg: F, bit: 1}}\n"),
                        "already", "CARRY", "#2"));

        check("bit 16 of a 2-byte register rejected (expr and target)",
                has(flagError(head + "expr: \"F.16\", target: {reg: F, bit: 0}}\n"), "CARRY", "16", "out of range")
                        && has(flagError(head + "expr: \"1\", target: {reg: F, bit: 16}}\n"), "CARRY", "16", "out of range"));
        check("bit 2147483647 is a range error (expr and target)",
                has(flagError(head + "expr: \"A.2147483647\", target: {reg: F, bit: 0}}\n"), "CARRY", "2147483647", "out of range")
                        && has(flagError(head + "expr: \"1\", target: {reg: F, bit: 2147483647}}\n"), "CARRY", "2147483647", "out of range"));
        check("expression syntax error names flag and column",
                has(flagError(head + "expr: \"A.1 &\", target: {reg: F, bit: 0}}\n"), "CARRY", "column 6"));

        String octFlag = yaml("oct_flag.yaml", head + "expr: \"1\", target: {reg: F, bit: 010}}\n");
        Flags octFlags = orNull(() -> FlagLoader.load(octFlag, flagRegs()));
        check("unquoted target bit 010 is decimal 10", octFlags != null && octFlags.has("CARRY") && octFlags.get("CARRY").getTargetBit() == 10);

        Registers wide = flagRegs();
        wide.addReg("W", 32);
        String hexFlag = yaml("hex_flag.yaml", "flags:\n  - {name: HI, expr: \"1\", target: {reg: W, bit: 0xFF}}\n"
                + "  - {name: MID, expr: \"1\", target: {reg: W, bit: 0xAb}}\n");
        Flags hexFlags = orNull(() -> FlagLoader.load(hexFlag, wide));
        check("unquoted target bit 0xFF / mixed-case 0xAb are 255 / 171",
                hexFlags != null
                        && hexFlags.get("HI").getTargetBit() == 255 && hexFlags.get("MID").getTargetBit() == 171);

        check("expr bit index beyond int range names flag and column",
                has(flagError(head + "expr: \"A.0 | A.99999999999\", target: {reg: F, bit: 0}}\n"), "CARRY", "too large", "column 9"));

        String valid = "flags:\n  - {name: Z, expr: \"1\", target: {reg: F, bit: 0}}\n";
        check("non-map second flag entry reports flag #2", has(flagError(valid + "  - 5\n"), "flag #2", "invalid flag entry"));
        check("nameless second flag entry reports flag #2 and 'name'",
                has(flagError(valid + "  - {expr: \"1\", target: {reg: F, bit: 1}}\n"), "flag #2", "'name'"));
        String m = flagError(head + "expr: \"1\", target: {reg: 5, bit: 0}}\n");
        check("non-string target reg rejected with flag name", has(m, "CARRY", "reg"));
        check("non-string target reg is reported as the wrong type, not missing",
                has(m, "CARRY", "'reg'", "must be a string") && !m.contains("missing"));

        // --- expr must be a YAML string; constants too ("1"), since YAML turns 1, 01 and 0x1 into the same number ---
        String[] notStrings = {"true", "1", "0", "0x1", "1.5", "[A.0]", "{a: 1}"};
        boolean allRejected = true;
        for (String v : notStrings) {
            allRejected &= has(flagError(head + "expr: " + v + ", target: {reg: F, bit: 0}}\n"),
                    "Flag load failed", "CARRY", "'expr' must be a string", "quote");
        }
        check("non-string expr (bool, number, list, map) rejected: names flag, says 'expr' must be a quoted string",
                allRejected);
        String blockFlag = yaml("block_flag.yaml", "flags:\n  - name: Z\n    expr: |\n      !A.0 & !A.1\n"
                + "    target: {reg: F, bit: 0}\n");
        Flags block = orNull(() -> FlagLoader.load(blockFlag, flagRegs()));
        check("block scalar expr is a string and loads", block != null && block.has("Z"));
        check("unquoted expr starting with '!' says to quote it",
                has(flagError("flags:\n  - name: Z\n    expr: !A.0\n    target: {reg: F, bit: 0}\n"),
                        "Flag load failed", "unknown YAML tag !A.0", "quote"));
    }

    private static void integerFormats() {
        // --- Integer formats ---
        // Only decimal and 0x hex are YAML integers; YAML 1.1 binary, underscores and sexagesimal stay strings
        for (String v : new String[]{"0b101", "1_0", "1:30"}) {
            check(v + " rejected as init byte, size, opcode key and target bit, with context and value",
                    has(regError("registers:\n  - name: A\n    size: 1\n    init: [" + v + "]\n"), "register A init", "invalid byte", v)
                            && has(regError("registers:\n  - name: A\n    size: " + v + "\n"), "register A", "'size'", "integer", v)
                            && has(mcError("microcode:\n  " + v + ":\n    - type: End\n"), "instruction " + v, "invalid byte")
                            && has(flagError("flags:\n  - {name: CARRY, expr: \"1\", target: {reg: F, bit: " + v + "}}\n"),
                            "flag CARRY", "'bit'", "integer", v));
        }
        check("explicit !!int 0b101 rejected",
                has(regError("registers:\n  - name: A\n    size: !!int 0b101\n"), "Register load failed", "0b101", "decimal or 0x hex"));

        // Beyond int range: Long and BigInteger values are rejected, never truncated
        check("size beyond int range rejected naming register and value",
                has(regError("registers:\n  - name: A\n    size: 99999999999\n"), "register A", "'size'", "int range", "99999999999")
                        && has(regError("registers:\n  - name: A\n    size: 99999999999999999999999\n"),
                        "register A", "'size'", "int range", "99999999999999999999999")
                        && has(regError("registers:\n  - name: A\n    size: 0x100000001\n"), "register A", "'size'", "int range"));
        check("target bit beyond int range rejected naming flag and value",
                has(flagError("flags:\n  - {name: CARRY, expr: \"1\", target: {reg: F, bit: 99999999999}}\n"),
                        "flag CARRY", "'bit'", "int range", "99999999999"));
        check("opcode key beyond int range rejected naming the key",
                has(mcError("microcode:\n  99999999999:\n    - type: End\n"), "instruction 99999999999", "out of range"));
    }

    private static void duplicatesAndMerges() {
        // --- Duplicate keys, merges and aliases ---
        check("duplicate key inside a register entry rejected",
                has(regError("registers:\n  - name: A\n    size: 1\n    size: 2\n"), "Register load failed", "duplicate key size"));
        check("repeated 'registers' section rejected",
                has(regError("registers:\n  - {name: A, size: 1}\nregisters:\n  - {name: B, size: 1}\n"), "duplicate key registers"));
        check("duplicate key inside a micro-op map rejected (flow and block)",
                has(mcError("microcode:\n  0x01:\n    - {type: IncReg, reg: A, reg: B}\n"), "Microcode load failed", "duplicate key reg")
                        && has(mcError("microcode:\n  0x01:\n    - type: IncReg\n      reg: A\n      reg: B\n"), "duplicate key reg"));
        check("duplicate key inside a flag entry rejected",
                has(flagError("flags:\n  - {name: CARRY, name: X, expr: \"1\", target: {reg: F, bit: 0}}\n"),
                        "Flag load failed", "duplicate key name"));

        Registers merged = regsOrNull("merge_regs.yaml", "base: &b {size: 1, init: [0x05]}\nregisters:\n"
                + "  - <<: *b\n    name: A\n  - <<: *b\n    name: B\n    init: [0x07]\n");
        check("merge key << fills register fields; an explicit key overrides the merged one",
                merged != null && merged.read("A").equals(buf(0x05)) && merged.read("B").equals(buf(0x07)));

        String mergeMc = yaml("merge_mc.yaml", "microcode:\n  0x01:\n    - &inc {type: IncReg, reg: A}\n"
                + "    - {<<: *inc, reg: B}\n    - <<: *inc\n");
        Registers mr = new Registers();
        mr.addReg("IR", 0);
        mr.addReg("A", 1);
        mr.addReg("B", 1);
        mr.appendToReg("IR", (byte) 0x01);
        ControlUnit mergeCu = orNull(() -> MicroCodeLoader.load(mergeMc, null, mr));
        CPU mcpu = new CPU(new Memory(), mr, mergeCu != null ? mergeCu : new ControlUnit(), Endianness.LITTLE);
        boolean mergeOk = mergeCu != null
                && thrown(() -> { for (int i = 0; i < 3; i++) mcpu.step(); }) == null;
        check("merge key << in micro-op maps: IncReg A, IncReg B (override), IncReg A",
                mergeOk && mcpu.reg.read("A").equals(buf(0x02)) && mcpu.reg.read("B").equals(buf(0x01)));

        String aliasFlag = yaml("alias_flag.yaml", "t: &t {reg: F, bit: 3}\nflags:\n  - {name: CARRY, expr: \"1\", target: *t}\n");
        Flags aliased = orNull(() -> FlagLoader.load(aliasFlag, flagRegs()));
        check("YAML alias reuses a flag target",
                aliased != null
                        && aliased.get("CARRY").getTargetReg().equals("F") && aliased.get("CARRY").getTargetBit() == 3);
    }

    private record Loader(String section, String prefix, Consumer<String> load) {}

    private static void allLoaders() {
        // --- All loaders ---
        Map<String, Loader> loaders = new LinkedHashMap<>();
        loaders.put("RegisterLoader", new Loader("registers", "Register load failed: ",
                p -> RegisterLoader.load(p)));
        loaders.put("MicroCodeLoader", new Loader("microcode", "Microcode load failed: ",
                p -> MicroCodeLoader.load(p)));
        loaders.put("FlagLoader", new Loader("flags", "Flag load failed: ",
                p -> FlagLoader.load(p, new Registers())));

        String list = yaml("top_list.yaml", "- name: A\n  size: 1\n");
        String scalar = yaml("top_scalar.yaml", "registers\n");
        String missing = dir.resolve("missing.yaml").toString();
        for (Map.Entry<String, Loader> e : loaders.entrySet()) {
            Loader l = e.getValue();
            String ml = errorOf(() -> l.load().accept(list));
            String ms = errorOf(() -> l.load().accept(scalar));
            check(e.getKey() + ": top-level list or scalar says top level must be a map with '" + l.section() + "'",
                    has(ml, "top level", "map", "'" + l.section() + "'", "a list") && !ml.contains("cannot be cast")
                            && has(ms, "top level", "map", "'" + l.section() + "'") && !ms.contains("cannot be cast"));

            String mm = errorOf(() -> l.load().accept(missing));
            check(e.getKey() + ": missing file message says not found and names the file", has(mm, "not found", "missing.yaml"));

            check(e.getKey() + ": errors start with \"" + l.prefix().trim() + "\"",
                    ml != null && ml.startsWith(l.prefix()) && ms.startsWith(l.prefix()) && mm != null && mm.startsWith(l.prefix()));
        }
    }

    /** loadText (used by the web UI) must accept and reject exactly what load accepts and rejects. */
    private static void textLoaders() {
        // --- loadText ---
        String all = "registers:\n  - {name: A, size: 1, init: [0x05]}\n  - {name: IR, size: 0}\n"
                + "flags:\n  - {name: Z, expr: \"!A.0\", target: {reg: A, bit: 7}}\n"
                + "microcode:\n  []:\n    - {type: IncReg, reg: A}\n    - {type: Flag, name: Z}\n";
        Registers r = RegisterLoader.loadText(all);
        Flags f = FlagLoader.loadText(all, r);
        ControlUnit cu = MicroCodeLoader.loadText(all, f, r);
        CPU cpu = new CPU(new Memory(), r, cu, f, Endianness.BIG);
        cpu.step();
        cpu.step();
        check("loadText: registers, flags and microcode from one text run (A 05 -> 06, Z = !A.0 -> bit 7 set)",
                cpu.reg.read("A").equals(buf(0x86)));

        String[] bad = {
                "registers:\n  - {name: A, size: 1, inti: [1]}\n",
                "registers:\n  - {name: A, size: 1}\n  - {name: A, size: 1}\n",
                "registers: [\n",
                "registers:\n  - {name: A, size: 1}\nregisters: []\n",
                "flags:\n  - {name: Z, expr: !A.0, target: {reg: A, bit: 0}}\n",
                "flags:\n  - {name: Z, expr: \"B.0\", target: {reg: A, bit: 0}}\n",
                "microcode:\n  0x01:\n    - {type: IncReg, reg: B}\n",
                "microcode:\n  1: [{type: End}]\n  0x01: [{type: End}]\n",
                "- just a list\n",
                "",
        };
        Registers regs = new Registers();
        regs.addReg("A", 1);
        for (int i = 0; i < bad.length; i++) {
            String text = bad[i];
            String path = yaml("text" + i + ".yaml", text);
            String rf = errorOf(() -> RegisterLoader.load(path)), rt = errorOf(() -> RegisterLoader.loadText(text));
            String ff = errorOf(() -> FlagLoader.load(path, regs)), ft = errorOf(() -> FlagLoader.loadText(text, regs));
            String mf = errorOf(() -> MicroCodeLoader.load(path, null, regs));
            String mt = errorOf(() -> MicroCodeLoader.loadText(text, null, regs));
            check("loadText gives the same result as load for bad input #" + (i + 1),
                    java.util.Objects.equals(rf, rt) && java.util.Objects.equals(ff, ft) && java.util.Objects.equals(mf, mt)
                            && (rf != null || ff != null || mf != null));
        }
        check("loadText(null) is rejected", throwsOn(() -> RegisterLoader.loadText(null))
                && throwsOn(() -> FlagLoader.loadText(null, regs)) && throwsOn(() -> MicroCodeLoader.loadText(null, null, null)));
    }
}
