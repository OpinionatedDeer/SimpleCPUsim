package sim;

import java.util.*;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.Supplier;

public class MicroCodeLoader {

    // The fields each micro-op type takes, besides 'type'
    private static final Map<String, List<String>> FIELDS = Map.ofEntries(
            Map.entry("FetchNext", List.of("pc", "ir")),
            Map.entry("ClearIR", List.of("ir")),
            Map.entry("IncReg", List.of("reg")),
            Map.entry("DecReg", List.of("reg")),
            Map.entry("AndReg", List.of("r1", "r2")),
            Map.entry("OrReg", List.of("r1", "r2")),
            Map.entry("XorReg", List.of("r1", "r2")),
            Map.entry("Flag", List.of("name")),
            Map.entry("End", List.of()),
            Map.entry("Store", List.of("addr", "src")),
            Map.entry("Load", List.of("addr", "dst")),
            Map.entry("Copy", List.of("dst", "src", "dstAt", "srcAt", "bytes")),
            Map.entry("Set", List.of("reg", "value")),
            Map.entry("Append", List.of("reg", "src")),
            Map.entry("Add", List.of("r1", "r2", "cin")),
            Map.entry("Sub", List.of("r1", "r2", "cin")),
            Map.entry("Shl", List.of("reg")),
            Map.entry("Shr", List.of("reg")));

    /** Load microcode into a new ControlUnit without checking flag or register names. */
    public static ControlUnit load(String filePath) {
        return load(filePath, null, null);
    }

    /**
     * Load microcode into a new ControlUnit; on any error nothing is returned.
     * If flags is non-null, every Flag micro-op must name a defined flag.
     * If registers is non-null, every register a micro-op names must exist.
     */
    public static ControlUnit load(String filePath, Flags flags, Registers registers) {
        if (filePath == null) {
            throw new IllegalArgumentException("File path cannot be null");
        }
        return build(() -> YamlUtil.loadSection(filePath, "microcode"), flags, registers);
    }

    /** Like load, from YAML text instead of a file. */
    public static ControlUnit loadText(String yamlText, Flags flags, Registers registers) {
        if (yamlText == null) {
            throw new IllegalArgumentException("YAML text cannot be null");
        }
        return build(() -> YamlUtil.textSection(yamlText, "microcode"), flags, registers);
    }

    private static ControlUnit build(Supplier<Object> section, Flags flags, Registers registers) {
        ControlUnit cu = new ControlUnit();
        try {
            Object mcObj = section.get();
            if (!(mcObj instanceof Map)) {
                throw new RuntimeException("'microcode' must be a map");
            }
            Map<?, ?> microcode = (Map<?, ?>) mcObj;

            // Different keys (0x01, [1], "0x01") can spell the same instruction
            Set<Buffer> seen = new HashSet<>();

            for (Map.Entry<?, ?> entry : microcode.entrySet()) {

                Object key = entry.getKey();
                Buffer instruction = parseInstruction(key, "instruction " + key);
                String ctx = "instruction " + describe(instruction);

                if (!seen.add(instruction)) {
                    throw new RuntimeException(ctx + ": defined twice");
                }

                Object opsObj = entry.getValue();
                if (!(opsObj instanceof List)) {
                    throw new RuntimeException(ctx + ": micro-ops must be a list");
                }

                List<?> rawOps = (List<?>) opsObj;
                if (rawOps.isEmpty()) {
                    throw new RuntimeException(ctx + ": empty micro-op list");
                }

                List<MicroOp> microOps = new ArrayList<>();

                for (int i = 0; i < rawOps.size(); i++) {
                    Object obj = rawOps.get(i);
                    String opCtx = ctx + ", micro-op #" + (i + 1);

                    if (!(obj instanceof Map)) {
                        throw new RuntimeException(opCtx + ": invalid micro-op entry format");
                    }
                    Map<?, ?> opMap = (Map<?, ?>) obj;

                    microOps.add(parseOp(opMap, flags, registers, opCtx));
                }

                cu.register(instruction, microOps);
            }

        } catch (Exception e) {
            throw new RuntimeException("Microcode load failed: " + e.getMessage(), e);
        }
        return cu;
    }

    private static MicroOp parseOp(Map<?, ?> opMap, Flags flags, Registers registers, String ctx) {
        if (!opMap.containsKey("type")) {
            // A misspelt 'type' (e.g. 'tpye') would otherwise only show up as "missing 'type'"
            for (Object k : opMap.keySet()) {
                if ("type".equals(YamlUtil.closest(String.valueOf(k), List.of("type")))) {
                    throw new RuntimeException(ctx + ": unknown key '" + k + "' (did you mean 'type'?)");
                }
            }
        }
        String type = YamlUtil.requireString(opMap, "type", ctx);
        ctx = ctx + " (" + type + ")";

        // Every type needs a FIELDS entry: a type missing from it is unknown, so its keys can't go unchecked
        List<String> fields = FIELDS.get(type);
        if (fields == null) {
            throw new RuntimeException(ctx + ": unknown micro-op type");
        }
        List<String> allowed = new ArrayList<>(List.of("type"));
        allowed.addAll(fields);
        YamlUtil.rejectUnknownKeys(opMap, allowed, ctx);

        MicroOp op = buildOp(type, opMap, flags, ctx);
        if (registers != null) {
            for (String name : op.registers()) {
                if (!registers.has(name)) {
                    throw new RuntimeException(ctx + ": register not found: " + name);
                }
            }
            checkSizes(op, registers, ctx);
        }
        return op;
    }

    private static MicroOp buildOp(String type, Map<?, ?> opMap, Flags flags, String ctx) {
        switch (type) {
            case "FetchNext":
                return create(ctx, FetchNext::new,
                        YamlUtil.requireString(opMap, "pc", ctx),
                        YamlUtil.requireString(opMap, "ir", ctx));

            case "IncReg":
                return create(ctx, IncReg::new, YamlUtil.requireString(opMap, "reg", ctx));

            case "DecReg":
                return create(ctx, DecReg::new, YamlUtil.requireString(opMap, "reg", ctx));

            case "ClearIR":
                return create(ctx, ClearIR::new, YamlUtil.requireString(opMap, "ir", ctx));

            case "AndReg":
                return create(ctx, AndReg::new,
                        YamlUtil.requireString(opMap, "r1", ctx),
                        YamlUtil.requireString(opMap, "r2", ctx));

            case "OrReg":
                return create(ctx, OrReg::new,
                        YamlUtil.requireString(opMap, "r1", ctx),
                        YamlUtil.requireString(opMap, "r2", ctx));

            case "XorReg":
                return create(ctx, XorReg::new,
                        YamlUtil.requireString(opMap, "r1", ctx),
                        YamlUtil.requireString(opMap, "r2", ctx));

            case "Flag":
                String flagName = YamlUtil.requireString(opMap, "name", ctx);
                if (flags != null && !flags.has(flagName)) {
                    throw new RuntimeException(ctx + ": flag not defined: " + flagName);
                }
                return create(ctx, FlagOp::new, flagName);

            case "End":
                return new End();

            case "Store":
                return create(ctx, Store::new,
                        YamlUtil.requireString(opMap, "addr", ctx),
                        YamlUtil.requireString(opMap, "src", ctx));

            case "Load":
                return create(ctx, Load::new,
                        YamlUtil.requireString(opMap, "addr", ctx),
                        YamlUtil.requireString(opMap, "dst", ctx));

            case "Copy": {
                String dst = YamlUtil.requireString(opMap, "dst", ctx);
                String src = YamlUtil.requireString(opMap, "src", ctx);
                Integer dstAt = optionalInt(opMap, "dstAt", ctx);
                Integer srcAt = optionalInt(opMap, "srcAt", ctx);
                Integer bytes = optionalInt(opMap, "bytes", ctx);
                return create(ctx, () -> new Copy(dst, src, dstAt, srcAt, bytes));
            }

            case "Set": {
                String reg = YamlUtil.requireString(opMap, "reg", ctx);
                if (!opMap.containsKey("value")) {
                    throw new RuntimeException(ctx + ": missing 'value'");
                }
                Buffer value = parseInstruction(opMap.get("value"), ctx + " value");
                return create(ctx, () -> new SetReg(reg, value));
            }

            case "Append":
                return create(ctx, Append::new,
                        YamlUtil.requireString(opMap, "reg", ctx),
                        YamlUtil.requireString(opMap, "src", ctx));

            case "Add":
            case "Sub": {
                String r1 = YamlUtil.requireString(opMap, "r1", ctx);
                String r2 = YamlUtil.requireString(opMap, "r2", ctx);
                RegBit cin = opMap.containsKey("cin")
                        ? RegBit.parse(YamlUtil.requireString(opMap, "cin", ctx), ctx + " cin") : null;
                return create(ctx, () -> type.equals("Add") ? new Add(r1, r2, cin) : new Sub(r1, r2, cin));
            }

            case "Shl":
                return create(ctx, Shl::new, YamlUtil.requireString(opMap, "reg", ctx));

            case "Shr":
                return create(ctx, Shr::new, YamlUtil.requireString(opMap, "reg", ctx));

            default:
                throw new RuntimeException(ctx + ": unknown micro-op type");
        }
    }

    /** Checks that need declared register sizes: a Set's length and a carry-in bit's range. */
    private static void checkSizes(MicroOp op, Registers registers, String ctx) {
        if (op instanceof SetReg set) {
            String reg = set.registers().get(0);
            int declared = registers.getDeclaredSize(reg);
            if (declared != 0 && set.length() != declared) {
                throw new RuntimeException(ctx + ": value has " + set.length() + " byte(s), register " + reg
                        + " is " + declared);
            }
        }
        if (op instanceof ArithRegOp arith && arith.carryIn() != null) {
            RegBit cin = arith.carryIn();
            long bits = registers.getDeclaredSize(cin.reg()) * 8L;
            if (cin.bit() >= bits) {
                throw new RuntimeException(ctx + ": cin bit " + cin.bit() + " out of range for register "
                        + cin.reg() + " (" + bits + " bits)");
            }
        }
    }

    private static Integer optionalInt(Map<?, ?> map, String key, String ctx) {
        return map.containsKey(key) ? YamlUtil.requireInt(map, key, ctx) : null;
    }

    // The fields are read (and checked) before create() is called, so only a
    // constructor's own error is wrapped with the instruction and micro-op context.
    private static MicroOp create(String ctx, Function<String, MicroOp> ctor, String field) {
        return create(ctx, () -> ctor.apply(field));
    }

    private static MicroOp create(String ctx, BiFunction<String, String, MicroOp> ctor, String f1, String f2) {
        return create(ctx, () -> ctor.apply(f1, f2));
    }

    private static MicroOp create(String ctx, Supplier<MicroOp> ctor) {
        try {
            return ctor.get();
        } catch (RuntimeException e) {
            throw new RuntimeException(ctx + ": " + e.getMessage(), e);
        }
    }

    /** Same format as the control unit's faults: 8050H, or [] (empty). */
    private static String describe(Buffer instruction) {
        return instruction.getSize() == 0 ? "[] (empty)" : instruction.toHexString();
    }

    private static Buffer parseInstruction(Object key, String ctx) {

        if (key == null) {
            throw new RuntimeException("Instruction key cannot be null");
        }

        if (key instanceof List) {
            List<?> list = (List<?>) key;

            byte[] data = new byte[list.size()];

            for (int i = 0; i < list.size(); i++) {
                data[i] = YamlUtil.parseByte(list.get(i), ctx);
            }

            return new Buffer(data);
        }

        return new Buffer(new byte[]{YamlUtil.parseByte(key, ctx)});
    }
}
