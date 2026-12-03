package sim;

import java.util.List;
import java.util.Map;

public class FlagLoader {

    /**
     * Load flag definitions from YAML. Registers must already be loaded so
     * every referenced register and bit can be validated up front.
     */
    public static void load(String filePath, Flags flags, Registers registers) {
        if (filePath == null || flags == null || registers == null) {
            throw new IllegalArgumentException("File path, Flags and Registers cannot be null");
        }

        try {
            Object flagsObj = YamlUtil.loadSection(filePath, "flags");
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

                System.out.println("Added flag: " + name + " -> " + reg + "." + bit);
            }

        } catch (Exception e) {
            throw new RuntimeException("Flag load failed: " + e.getMessage(), e);
        }
    }

    private static String yamlKind(Object v) {
        if (v instanceof Boolean) return "a boolean";
        if (v instanceof Number) return "a number";
        if (v instanceof List) return "a list";
        if (v instanceof Map) return "a map";
        return "a " + v.getClass().getSimpleName();
    }
}
