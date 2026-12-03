package sim;

import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

public class FlagLoader {

    private static final List<String> KEYS = List.of("name", "expr", "target");
    private static final List<String> TARGET_KEYS = List.of("reg", "bit");

    /**
     * Load flag definitions from YAML into a new Flags; on any error nothing is returned.
     * Registers must already be loaded so every referenced register and bit can be validated up front.
     */
    public static Flags load(String filePath, Registers registers) {
        if (filePath == null || registers == null) {
            throw new IllegalArgumentException("File path and Registers cannot be null");
        }
        return build(() -> YamlUtil.loadSection(filePath, "flags"), registers);
    }

    /** Like load, from YAML text instead of a file. */
    public static Flags loadText(String yamlText, Registers registers) {
        if (yamlText == null || registers == null) {
            throw new IllegalArgumentException("YAML text and Registers cannot be null");
        }
        return build(() -> YamlUtil.textSection(yamlText, "flags"), registers);
    }

    private static Flags build(Supplier<Object> section, Registers registers) {
        Flags flags = new Flags();
        try {
            Object flagsObj = section.get();
            if (!(flagsObj instanceof List)) {
                throw new RuntimeException("'flags' must be a list");
            }

            List<?> rawFlags = (List<?>) flagsObj;

            for (int i = 0; i < rawFlags.size(); i++) {
                Object obj = rawFlags.get(i);
                String ctx = "flag #" + (i + 1);

                if (!(obj instanceof Map)) {
                    throw new RuntimeException(ctx + ": invalid flag entry format");
                }
                Map<?, ?> flag = (Map<?, ?>) obj;

                Object nameObj = flag.get("name");
                YamlUtil.rejectUnknownKeys(flag, KEYS,
                        nameObj instanceof String s && !s.isEmpty() ? "flag " + s + " (#" + (i + 1) + ")" : ctx);
                String name = YamlUtil.requireString(flag, "name", ctx);
                ctx = "flag " + name + " (#" + (i + 1) + ")";

                Object exprObj = flag.get("expr");
                if (exprObj == null) {
                    throw new RuntimeException(ctx + ": missing 'expr'");
                }
                // Strings only: YAML turns an unquoted 1, 01 or 0x1 into the same number, and true into a boolean
                if (!(exprObj instanceof String expr)) {
                    throw new RuntimeException(ctx + ": 'expr' must be a string; quote it (expr: \"...\"), got "
                            + yamlKind(exprObj) + " " + exprObj);
                }

                Object targetObj = flag.get("target");
                if (!(targetObj instanceof Map)) {
                    throw new RuntimeException(ctx + ": 'target' must be a map {reg, bit}");
                }
                Map<?, ?> target = (Map<?, ?>) targetObj;
                YamlUtil.rejectUnknownKeys(target, TARGET_KEYS, ctx + " target");

                String reg = YamlUtil.requireString(target, "reg", ctx + " target");
                int bit = YamlUtil.requireInt(target, "bit", ctx + " target");

                FlagDefinition def;
                try {
                    def = new FlagDefinition(name, expr, reg, bit);
                } catch (RuntimeException e) {
                    throw new RuntimeException(ctx + ": " + e.getMessage(), e);
                }
                def.validate(registers);
                try {
                    flags.define(def);
                } catch (RuntimeException e) {
                    throw new RuntimeException(ctx + ": " + e.getMessage(), e);
                }
            }

        } catch (Exception e) {
            throw new RuntimeException("Flag load failed: " + e.getMessage(), e);
        }
        return flags;
    }

    private static String yamlKind(Object v) {
        if (v instanceof Boolean) return "a boolean";
        if (v instanceof Number) return "a number";
        if (v instanceof List) return "a list";
        if (v instanceof Map) return "a map";
        return "a " + v.getClass().getSimpleName();
    }
}
